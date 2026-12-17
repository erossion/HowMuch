package com.howmuch.app.ui.settings

import android.content.Context
import android.net.Uri
import java.security.MessageDigest

internal fun Context.writeVerified(uri: Uri, bytes: ByteArray) {
    val out = contentResolver.openOutputStream(uri, "wt") ?: error("无法打开输出文件")
    out.use { it.write(bytes) }
    val digest = MessageDigest.getInstance("SHA-256")
    val expected = digest.digest(bytes)
    val input = contentResolver.openInputStream(uri) ?: error("无法回读，请保留原备份")
    input.use {
        val buffer = ByteArray(8192)
        var size = 0L
        while (true) {
            val n = it.read(buffer)
            if (n < 0) break
            size += n
            check(size <= bytes.size) { "文件长度不符" }
            digest.update(buffer, 0, n)
        }
        check(size == bytes.size.toLong() && MessageDigest.isEqual(expected, digest.digest())) { "回读校验失败" }
    }
}
