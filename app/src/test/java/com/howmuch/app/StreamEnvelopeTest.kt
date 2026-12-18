package com.howmuch.app

import com.howmuch.app.domain.engine.StreamEnvelope
import java.io.*
import java.util.Random
import org.junit.Assert.*
import org.junit.Test

class StreamEnvelopeTest {
    @Test fun largeRoundTripAndFailures() {
        val file = File.createTempFile("hme2", ".tmp")
        val key = "synthetic-only-21"
        val size = 32L * 1024 * 1024
        fun generate(n: Long, random: Boolean, consume: (ByteArray, Int) -> Unit) {
            val bytes = ByteArray(65536)
            val rng = Random(41)
            var left = n
            while (left > 0) {
                if (random) rng.nextBytes(bytes)
                val block = minOf(bytes.size.toLong(),left).toInt()
                consume(bytes,block)
                left -= block
            }
        }
        fun read(n: Long, random: Boolean, password: String = key, limit: Long = n) {
            file.inputStream().use { input ->
                StreamEnvelope.read(input,password,limit) { stream ->
                    val block = ByteArray(65536)
                    generate(n,random) { bytes,length ->
                        stream.readFully(block,0,length)
                        assertEquals(0,java.util.Arrays.compare(bytes,0,length,block,0,length))
                    }
                }
            }
        }
        try {
            for ((n,random) in listOf(size-1 to false,size to false,size+1 to true)) {
                file.outputStream().use { out ->
                    StreamEnvelope.write(out,key) { stream -> generate(n,random) { b,k -> stream.write(b,0,k) } }
                }
                if (random) assertTrue(file.length() > size)
                read(n,random)
                assertTrue(runCatching { read(n,random,limit=n-1) }.isFailure)
            }
            fun fails(password: String = key) = assertTrue(runCatching { read(size+1,true,password) }.isFailure)
            fails("wrong")
            RandomAccessFile(file,"rw").use {
                val a = ByteArray(65536)
                val b = ByteArray(65536)
                it.seek(21); it.readFully(a); it.readFully(b)
                it.seek(21); it.write(b); it.write(a)
                fails()
                it.seek(21); it.write(a); it.write(b)
                it.seek(100); val original = it.read()
                it.seek(100); it.write(original xor 1)
                fails()
                it.seek(100); it.write(original)
                it.setLength(it.length()-1)
                fails()
            }
        } finally { file.delete() }
    }
}
