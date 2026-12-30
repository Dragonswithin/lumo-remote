/**
 * Supplies synthetic stereo samples and a fake idle wait on the JVM. No devices, files or timing
 * dependencies. JUnit detects mixed blocks, stalled reads and samples submitted after cancellation.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class AppCastAudioTest {
    @Test
    fun partialReadsPreserveBothChannelsAndSubmitIndependentBlocksIncludingSilence() {
        val blocks = mutableListOf<ByteArray>()
        var reads = 0
        var waits = 0
        readAppAudio({ blocks.size < 2 }, { blocks += it }, { waits++ }) { samples, offset, count ->
            assertEquals(PCM_BYTES / 2, offset + count)
            when (++reads) {
                1 -> {
                    samples[0] = 0x1234
                    samples[1] = -2
                    2
                }
                2 -> 0
                3 -> {
                    assertEquals(2, offset)
                    samples[offset] = 1
                    samples[samples.lastIndex] = Short.MIN_VALUE
                    count
                }
                else -> {
                    assertEquals(0, offset)
                    samples.fill(0)
                    count
                }
            }
        }
        assertEquals(1, waits)
        val expected = ByteArray(PCM_BYTES)
        byteArrayOf(0x34, 0x12, -2, -1, 1).copyInto(expected)
        expected[expected.lastIndex] = Byte.MIN_VALUE
        assertArrayEquals(expected, blocks.first())
        assertArrayEquals(ByteArray(PCM_BYTES), blocks.last())
    }

    @Test
    fun cancellationDiscardsTheReadInProgressWithoutWaitingOrSubmitting() {
        var active = true
        val unexpected = { fail("Cancelled read must stop immediately") }
        readAppAudio({ active }, { unexpected() }, unexpected) { _, _, count ->
            active = false
            count
        }
        assertFalse(active)
        readAppAudio({ active }, { unexpected() }, unexpected) { _, _, _ -> error("Unexpected read") }
    }

    @Test
    fun rejectsReadErrorsIncompleteStereoPairsAndOversizedReads() {
        for (result in listOf(-6, -3, 1, PCM_BYTES / 2 + 2)) {
            assertThrows(IllegalStateException::class.java) {
                readAppAudio({ true }, { fail("Invalid block") }, { fail("Unexpected wait") }) { _, _, _ -> result }
            }
        }
    }

    @Test
    fun emptyReadsWaitAndEventuallyFailEvenAfterAPartialBlock() {
        var waits = 0
        assertThrows(IllegalStateException::class.java) {
            readAppAudio({ true }, { fail("Partial block") }, { waits++ }) { _, offset, _ ->
                if (offset == 0) 2 else 0
            }
        }
        assertEquals(600, waits)
    }
}
