/**
 * Checks the handoff between a WebView range and the read-only movie window. The test thread
 * uses memory streams and verifies bounded waits at gaps. No files or network. JUnit
 * reports a second skip, missing byte, stale read or leaked connection.
 */
package app.lumoremote

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class MovieStreamTest {
    @Test
    fun theServerAppliedTheRangeAndWebViewConsumesItOnlyOnce() {
        val offset = 3_000_000_000L
        val data = byteArrayOf(1, 2, 3, 4)
        val body = data.inputStream()
        var closes = 0
        val window = MovieWindow(offset + data.size) { true }
        val stream = MovieInput(body, offset, data.size.toLong(), window, { true }) { closes++ }
        assertEquals(offset, stream.skip(offset))
        assertEquals(data.size, body.available())
        assertEquals(1, stream.read())
        val copy = ByteArray(4)
        assertEquals(1, window.read(offset, copy, 0, 4) { true })
        assertEquals(3, body.available())
        assertEquals(3, stream.read(copy, 1, 3))
        assertArrayEquals(data, copy)
        assertEquals(-1, stream.read())
        assertEquals(4, window.read(offset, copy, 0, 4) { true })
        assertArrayEquals(data, copy)
        stream.close()
        assertEquals(1, closes)
    }

    @Test
    fun skipsAfterInitialAlignmentAreRealAndReadsStopAtTheDeclaredLength() {
        val body = byteArrayOf(3, 4, 5, 6).inputStream()
        val stream = MovieInput(body, 1, 3, null, { true }) {}
        assertEquals(1L, stream.skip(1))
        assertEquals(1L, stream.skip(1))
        assertArrayEquals(byteArrayOf(4, 5), stream.readBytes())
        assertEquals(1, body.available())
    }

    @Test
    fun missingRangesAreNotFilledWithZeroAndClosedReadersStopImmediately() {
        var live = true
        val window = MovieWindow(1_000_000) { live }
        val data = byteArrayOf(1, 2, 3, 4)
        val copy = ByteArray(4)
        window.append(32767, data, 0, 2)
        window.append(32770, data, 3, 1)
        assertEquals(1, window.read(32767, copy, 0, 4) { true })
        assertEquals(1, window.read(32768, copy, 1, 3) { true })
        assertEquals(-1, window.read(32769, copy, 2, 2) { false })
        window.append(32769, data, 2, 1)
        assertEquals(2, window.read(32769, copy, 2, 2) { true })
        assertArrayEquals(data, copy)
        assertEquals(-1, window.read(window.size, copy, 0, 1) { true })
        live = false
        assertEquals(-1, window.read(32767, copy, 0, 1) { true })
    }

    @Test
    fun anExtractorProbeAtAGapEndsJustThatReadAndLaterRangesStillWork() {
        val bytes = byteArrayOf(7, 1)
        val window = MovieWindow(200_000L) { true }
        window.append(0, bytes, 0, 2)
        window.append(104_448, bytes, 0, 2)
        val output = ByteArray(2)
        assertEquals(-1, window.read(81_920, output, 0, 2) { true })
        assertEquals(2, window.read(104_448, output, 0, 2) { true })
        assertArrayEquals(bytes, output)
        window.append(81_920, bytes, 0, 2)
        assertEquals(2, window.read(81_920, output, 0, 2) { true })
    }

    @Test
    fun cancellationAndReadFailureDisconnectExactlyOnce() {
        val data = byteArrayOf(1, 2).inputStream()
        var closes = 0
        val stopped = MovieInput(data, 0, 2, null, { false }) { closes++ }
        assertEquals(-1, stopped.read())
        assertEquals(2, data.available())
        stopped.close()
        assertEquals(1, closes)
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("Interrupted")
        }
        val stream = MovieInput(broken, 0, 2, null, { true }) { closes++ }
        assertThrows(IOException::class.java) { stream.read() }
        stream.close()
        assertEquals(2, closes)
    }

    @Test
    fun largeMovieIndexesSurviveBufferRotationAtEitherEndOfAFile() {
        val block = ByteArray(32768)
        val indexSize = 18 * 1024 * 1024
        val fileSize = 6L * 1024 * 1024 * 1024
        for (start in listOf(24L, fileSize - indexSize - 3)) {
            val window = MovieWindow(fileSize) { true }
            val prefix = ByteBuffer.allocate(40).putInt(24).putInt(0x66747970) // ftyp
            prefix.position(24)
            if (start > 24L) prefix.putInt(1).putInt(0x6d646174).putLong(start - 24) // extended mdat
            window.append(0, prefix.array(), 0, prefix.position())
            val header = ByteBuffer.allocate(8).putInt(indexSize).putInt(0x6d6f6f76).array()
            window.append(start, header, 0, 3)
            window.append(start + 3, header, 3, 5)
            val table = start + 6 * 1024 * 1024L
            window.append(table, byteArrayOf(43), 0, 1)
            for (index in 2048..3456) window.append(index.toLong() * block.size, block, 0, block.size)
            val sample = ByteArray(1)
            assertEquals(1, window.read(table, sample, 0, 1) { true })
            assertEquals(43, sample[0].toInt())
            assertEquals(1, window.read(3456L * block.size, sample, 0, 1) { true })
        }
    }

    @Test
    fun anInvalidBoxCannotPinAnUnboundedRangeOrBlockPlayback() {
        val window = MovieWindow(Long.MAX_VALUE) { true }
        val invalid = ByteBuffer.allocate(16).putInt(1).putInt(0x6d6f6f76).putLong(Long.MIN_VALUE).array()
        window.append(0, invalid, 0, 16)
        val sample = ByteArray(1)
        val data = ByteArray(32768) { 1 }
        for (i in 0..831) window.append(1_000_000L + i * data.size, data, 0, data.size)
        assertEquals(-1, window.read(1_000_000L, sample, 0, 1) { true })
        assertEquals(1, window.read(1_000_000L + 831 * data.size, sample, 0, 1) { true })
    }

    @Test
    fun readingPlayedBlocksMustNotEvictTheNextPartOfTheMovie() {
        val block = ByteArray(32768)
        val window = MovieWindow(1800L * block.size) { true }
        fun append(index: Int) {
            block[0] = index.toByte()
            window.append(index.toLong() * block.size, block, 0, block.size)
        }
        val byte = ByteArray(1)
        fun expect(index: Int) {
            assertEquals(1, window.read(index.toLong() * block.size, byte, 0, 1) { true })
            assertEquals(index.toByte(), byte[0])
        }
        for (index in 0..767) append(index)
        for (index in 0..500) expect(index)
        for (index in 768..800) append(index)
        for (index in 501..800) expect(index)
    }

    @Test
    fun aLongStreamRetainsMetadataAndRecentMovieData() {
        val block = ByteArray(32768)
        val window = MovieWindow(1200L * block.size) { true }
        window.append(window.size - 1, byteArrayOf(81), 0, 1)
        for (index in 0..960) {
            block[0] = (index + 1).toByte()
            window.append(index.toLong() * block.size, block, 0, block.size)
        }
        val byte = ByteArray(1)
        for ((position, value) in listOf(0L to 1, window.size - 1 to 81, 960L * block.size to 961)) {
            assertEquals(1, window.read(position, byte, 0, 1) { true })
            assertEquals(value.toByte(), byte[0])
        }
    }
}
