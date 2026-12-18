package com.howmuch.app.domain.engine

import com.google.crypto.tink.subtle.AesGcmHkdfStreaming
import java.io.*
import java.security.*
import java.util.zip.*
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** HME2 v1. Fixed KDF cost. Tink derives a new per-file key and authenticates the final segment. */
internal object StreamEnvelope {
    const val MAGIC = 0x484d4532
    private val rng = SecureRandom()

    private fun primitive(password: String, salt: ByteArray): AesGcmHkdfStreaming {
        require(password.isNotBlank())
        val spec = PBEKeySpec(password.toCharArray(), salt, 600000, 256)
        val key = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
            finally { spec.clearPassword() }
        return try { AesGcmHkdfStreaming(key, "HmacSha256", 32, 65536, 0) }
            finally { key.fill(0) }
    }

    fun write(out: OutputStream, password: String, records: (DataOutputStream) -> Unit) {
        val salt = ByteArray(16).also(rng::nextBytes)
        val header = java.nio.ByteBuffer.allocate(21).putInt(MAGIC).put(1).put(salt).array()
        out.write(header)
        val cipher = primitive(password, salt).newEncryptingStream(out, header)
        DataOutputStream(BufferedOutputStream(GZIPOutputStream(cipher, 32768), 65536)).use(records)
    }

    fun <T> read(input: InputStream, password: String, limit: Long, records: (DataInputStream) -> T): T {
        val header = ByteArray(21).also { DataInputStream(input).readFully(it) }
        require(java.nio.ByteBuffer.wrap(header).int == MAGIC && header[4].toInt() == 1)
        val cipher = primitive(password, header.copyOfRange(5,21)).newDecryptingStream(input, header)
        val zipped = GZIPInputStream(cipher, 32768)
        val bounded = object : InputStream() {
            var left = limit
            override fun read(): Int = zipped.read().also { if (it >= 0) require(--left >= 0) }
            override fun read(b: ByteArray, off: Int, len: Int) = zipped.read(b, off, len).also {
                if (it > 0) { left -= it; require(left >= 0) }
            }
            override fun close() = zipped.close()
        }
        return DataInputStream(BufferedInputStream(bounded,65536)).use {
            val result = records(it)
            require(it.read() == -1 && cipher.read() == -1)
            result
        }
    }
}

internal fun InputStream.streamDigest(): String {
    val md = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(65536)
    while (true) {
        val n = read(buf)
        if (n < 0) break
        require(n > 0)
        md.update(buf, 0, n)
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}
