package com.howmuch.app.domain.engine

import kotlinx.serialization.Serializable
import java.io.InputStream

@Serializable
internal data class OwnedDocument(val id: String, val length: Int, val digest: String)

internal interface BackupDirectory {
    fun create(name: String): String
    fun write(id: String, bytes: ByteArray)
    fun read(id: String): InputStream
    fun remove(id: String): Boolean
}

/** Persist ownership only after reading every byte. A replacement or unreadable file is never pruned. */
internal fun BackupDirectory.addVerified(
    name: String, bytes: ByteArray, owned: List<OwnedDocument>,
    remember: (List<OwnedDocument>) -> Unit
): Boolean {
    val id = create(name)
    require(id.isNotBlank() && owned.none { it.id == id })
    val new = OwnedDocument(id, bytes.size, digestOf(bytes))
    write(id, bytes)
    check(read(id).use { it.matchesContent(new.length, new.digest) })
    val all = owned + new
    remember(all)
    if (all.size <= BackupArchive.KEEP) return true
    var rotated = true
    for (old in all.dropLast(BackupArchive.KEEP)) {
        val deleted = runCatching {
            read(old.id).use { it.matchesContent(old.length, old.digest) } && remove(old.id)
        }.getOrDefault(false)
        if (!deleted) rotated = false
    }
    remember(all.takeLast(BackupArchive.KEEP))
    return rotated
}
