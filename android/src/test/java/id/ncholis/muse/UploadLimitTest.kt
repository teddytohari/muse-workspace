package id.ncholis.muse

import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.*
import org.junit.Test

class UploadLimitTest {
    @Test fun acceptsInputBelowLimit() {
        val source = ByteArray(99) { it.toByte() }
        assertArrayEquals(source, readLimitedBytes(ByteArrayInputStream(source), 100))
    }

    @Test fun acceptsInputAtExactLimit() {
        val source = ByteArray(100) { it.toByte() }
        assertArrayEquals(source, readLimitedBytes(ByteArrayInputStream(source), 100))
    }

    @Test fun rejectsOneByteOverLimit() {
        val source = ByteArray(101) { it.toByte() }
        assertNull(readLimitedBytes(ByteArrayInputStream(source), 100))
    }

    @Test fun rejectsFileLargerThanOneReadBufferWithoutBufferingItAll() {
        val limit = 15 * 1024 * 1024
        val source = ByteArray(limit + 32 * 1024 + 10)
        val tracked = object : InputStream() {
            private var offset = 0
            var bytesRead = 0
                private set

            override fun read(): Int {
                if (offset >= source.size) return -1
                bytesRead++
                return source[offset++].toInt() and 0xff
            }

            override fun read(buffer: ByteArray, start: Int, length: Int): Int {
                if (offset >= source.size) return -1
                val count = minOf(length, source.size - offset)
                source.copyInto(buffer, start, offset, offset + count)
                offset += count
                bytesRead += count
                return count
            }
        }
        assertNull(readLimitedBytes(tracked, limit))
        assertEquals(limit + 1, tracked.bytesRead)
    }

    @Test fun supportsZeroByteLimit() {
        assertArrayEquals(byteArrayOf(), readLimitedBytes(ByteArrayInputStream(byteArrayOf()), 0))
        assertNull(readLimitedBytes(ByteArrayInputStream(byteArrayOf(1)), 0))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeLimit() {
        readLimitedBytes(ByteArrayInputStream(byteArrayOf()), -1)
    }
}
