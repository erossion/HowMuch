package com.howmuch.app

import com.howmuch.app.domain.engine.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupArchiveTest {
    @get:Rule val root = TemporaryFolder()
    private val epoch = 1768903200000L
    private val original = byteArrayOf(1, 2, 3, 4)

    @Test fun archiveOnlyRotatesAfterSuccessfulCheck() {
        val dir = root.newFolder("daily")
        val keep = dir.resolve("manual.hmenc").apply { writeBytes(original) }
        val storage = BackupArchive(dir)
        val files = (0..8).map { storage.save(byteArrayOf(it.toByte()), epoch + it) }
        assertEquals(files.takeLast(7).reversed(), storage.copies())
        assertTrue(files.take(2).none { it.exists() })
        assertTrue(runCatching { storage.save(byteArrayOf(), epoch + 10) }.isFailure)
        assertEquals(7, storage.copies().size)
        assertTrue(runCatching { storage.load("../manual.hmenc") }.isFailure)
        assertArrayEquals(byteArrayOf(8), storage.load(files.last().name))
        assertArrayEquals(original, keep.readBytes())
    }

    @Test fun readbackRejectsWrongContentOrLength() {
        val digest = digestOf(original)
        fun matches(bytes: ByteArray) = bytes.inputStream().matchesContent(original.size, digest)
        assertTrue(matches(original))
        assertFalse(matches(original.copyOf(3)))
        assertFalse(matches(original.copyOf(5)))
        assertFalse(matches(byteArrayOf(1, 2, 3, 5)))
    }

    @Test fun onlyExpiredOwnedImportFilesAreCleanable() {
        val dir = root.newFolder("cache")
        fun create(name: String, age: Long) = dir.resolve(name).apply {
            writeBytes(original)
            assertTrue(setLastModified(epoch - age))
        }
        val old = create("howmuch_pkg_123.zip", 86400001)
        create("howmuch_xlsx_456.xlsx", 3000)
        create("personal.zip", 86400001)
        create("snapshot-test.hmenc", 86400001)
        val occupied = dir.resolve("howmuch_unzip_789").apply { mkdir() }
        occupied.resolve("bill.csv").writeBytes(original)
        occupied.setLastModified(epoch - 86400001)
        assertEquals(listOf(old), staleImports(dir, epoch))
    }

    @Test fun invalidTrialAndChangedLedgerKeepLiveData() = runTest {
        val db = InMemoryAccountingStore()
        val provider = LocalEncryptedBackupProvider(db, Json { encodeDefaults = true })
        val originalData = provider.exportSnapshot("synthetic")
        val changed = db.accounts.values.first().copy(id = "new-account")
        db.upsertAccount(changed)
        var savedPrevious = false
        assertFalse(provider.restore(originalData, "synthetic", preflight = { error("trial failed") }) {
            savedPrevious = true
        }.success)
        assertFalse(savedPrevious)
        assertEquals(changed,db.getAccountById(changed.id))
        val concurrent = changed.copy(balanceCents = 12345L)
        val result = provider.restore(originalData, "synthetic", preflight = {
            db.upsertAccount(concurrent)
        }) { savedPrevious = true }
        assertFalse(savedPrevious)
        assertFalse(result.success)
        assertTrue(result.message.contains("预检期间"))
        assertEquals(concurrent,db.getAccountById(changed.id))
    }

    private class FakeFolder : BackupDirectory {
        val files = mutableMapOf<String, ByteArray>()
        var lostGrant = false
        var truncate = false
        var owned = emptyList<OwnedDocument>()
        fun send(index: Int) = addVerified("copy-$index", byteArrayOf(index.toByte(), 42), owned) { owned = it }
        override fun create(name: String): String {
            if (lostGrant) throw SecurityException("grant lost")
            return name
        }
        override fun write(id: String, bytes: ByteArray) {
            files[id] = if (truncate) bytes.copyOf(1) else bytes
        }
        override fun read(id: String) = files.getValue(id).inputStream()
        override fun remove(id: String) = files.remove(id) != null
    }

    @Test fun interruptedOrUnauthorizedCopiesNeverRotate() {
        val dir = FakeFolder()
        repeat(7) { assertTrue(dir.send(it)) }
        val before = dir.owned
        dir.truncate = true
        assertTrue(runCatching { dir.send(7) }.isFailure)
        dir.lostGrant = true
        assertTrue(runCatching { dir.send(8) }.isFailure)
        assertEquals(before, dir.owned)
        assertTrue(before.all { it.id in dir.files })
    }

    @Test fun externalRotationPreservesModifiedAndUnmanagedDocuments() {
        val dir = FakeFolder()
        dir.files["manual"] = original
        repeat(7) { assertTrue(dir.send(it)) }
        dir.files["copy-0"] = byteArrayOf(8, 9)
        assertFalse(dir.send(7))
        assertTrue(dir.send(8))
        assertArrayEquals(byteArrayOf(8, 9), dir.files["copy-0"])
        assertArrayEquals(original, dir.files["manual"])
        assertFalse("copy-1" in dir.files)
        assertEquals((2..8).map { "copy-$it" }, dir.owned.map { it.id })
        assertTrue(runCatching { dir.send(8) }.isFailure)
    }
}
