package com.howmuch.app.domain.engine

import java.io.InputStream
import java.io.ByteArrayOutputStream

/** Stop streaming before the limit, including providers with no reported size. */
internal fun InputStream.readBounded(limit: Int = 32 * 1024 * 1024): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(count <= limit - result.size()) { "文件超过 Beta 处理上限，请按月份拆分" }
        result.write(buffer, 0, count)
    }
    return result.toByteArray()
}
