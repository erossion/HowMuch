package com.howmuch.app.domain.engine

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/** Finish and verify the new private copy before rotating older backups. */
internal class BackupArchive(private val folder: File) {
    companion object {
        const val KEEP = 7
        private val stamp = Regex("""snapshot-[0-9]{13}-[0-9a-f-]{36}\.hmenc""")
    }

    fun copies(): List<File> = folder.listFiles().orEmpty()
        .filter { it.isFile && stamp.matches(it.name) && it.canonicalFile.parentFile == folder.canonicalFile }
        .sortedByDescending { it.name }

    fun save(bytes: ByteArray, now: Long = System.currentTimeMillis()): File {
        require(bytes.isNotEmpty())
        check(folder.isDirectory || folder.mkdirs())
        val name = "snapshot-$now-${UUID.randomUUID()}.hmenc"
        require(stamp.matches(name))
        val next = File(folder, name)
        val temp = File(folder, "$name.partial")
        check(temp.createNewFile())
        try {
            temp.outputStream().use { it.write(bytes); it.fd.sync() }
            check(temp.inputStream().use { it.matchesContent(bytes.size, digestOf(bytes)) })
            check(temp.renameTo(next))
            (listOf(next) + copies().filterNot { it == next }).drop(KEEP).forEach { it.delete() }
            return next
        } finally {
            temp.delete()
        }
    }

    fun load(name: String): ByteArray {
        val copy = copies().singleOrNull { it.name == name } ?: error("备份已轮换，请刷新")
        return copy.inputStream().use { it.readBounded() }
    }
}

internal fun InputStream.matchesContent(size: Int, expected: String): Boolean {
    val md = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(8192)
    var left = size
    while (true) {
        val n = read(buffer)
        if (n < 0) break
        if (n == 0 || n > left) return false
        md.update(buffer, 0, n)
        left -= n
    }
    return left == 0 && md.digest().joinToString("") { "%02x".format(it) } == expected
}

internal fun staleImports(cache: File, now: Long): List<File> {
    val pattern = Regex("""howmuch_(pkg_-?\d+\.zip|xlsx_-?\d+\.xlsx|unzip_-?\d+)""")
    return cache.listFiles().orEmpty().filter {
        pattern.matches(it.name) && it.lastModified() in 1..(now - 86_400_000L) &&
            it.canonicalFile == it.absoluteFile && (it.isFile || (it.isDirectory && it.listFiles()?.isEmpty() == true))
    }
}
