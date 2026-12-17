package com.howmuch.app

import com.howmuch.app.domain.engine.LocalEncryptedBackupProvider
import com.howmuch.app.domain.engine.readBounded
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class BackupSafetyTest {
    private val json = Json { encodeDefaults = true }
    @Test fun blankPasswordAndDamagedDataFailClosed() = runTest {
        val store = InMemoryAccountingStore()
        val provider = LocalEncryptedBackupProvider(store, json)
        val prior = store.accounts.toMap()
        assertTrue(runCatching { provider.exportSnapshot(" ") }.isFailure)
        assertFalse(provider.importSnapshot("{}".toByteArray(), null).success)
        val bytes = provider.exportSnapshot("synthetic")
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        assertFalse(provider.importSnapshot(bytes, "synthetic").success)
        assertEquals(prior, store.accounts)
    }

    @Test fun replacementCanRestorePreviousLedger() = runTest {
        val store = InMemoryAccountingStore()
        val provider = LocalEncryptedBackupProvider(store, json)
        val original = provider.exportSnapshot("synthetic")
        val item = store.accounts.values.first().copy(id = "extra")
        store.upsertAccount(item)
        var undo = byteArrayOf()
        assertTrue(provider.restore(original, "synthetic") { undo = it }.success)
        assertNull(store.getAccountById("extra"))
        assertTrue(provider.importSnapshot(undo, "synthetic").success)
        assertEquals(item, store.getAccountById("extra"))
    }

    @Test fun boundedReadsRejectOversizedStreams() {
        val bytes = byteArrayOf(1, 2, 3)
        assertArrayEquals(bytes, bytes.inputStream().readBounded(3))
        assertTrue(runCatching { bytes.inputStream().readBounded(2) }.isFailure)
    }
}
