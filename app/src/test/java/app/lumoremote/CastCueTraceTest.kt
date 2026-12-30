/**
 * Exercises synthetic Cast cues on a manual JVM clock. No codecs, speakers, devices, waits or storage.
 * Assertions distinguish missing audio from a skipped picture and retain the original packet-based score.
 */
package app.lumoremote

import app.lumoremote.testing.CastCueTiming
import app.lumoremote.testing.CastCueTrace
import org.junit.Assert.*
import org.junit.Test

class CastCueTraceTest {
    @Test
    fun firstPartialBlockAndPicturesBoundTheEarlyTimeWithoutChangingTheReportedOffset() {
        val trace = CastCueTrace()
        trace.block(915_000, 700, 3, 720)
        trace.block(935_000, 1000, 12, 9)
        trace.block(955_000, 990, 12, 8)
        trace.block(975_000, 10, 0, -1)
        trace.picture(16, 933_333)
        trace.picture(212, 1_000_000)
        assertEquals(listOf(915_000L), trace.tones)
        val report = trace.report()
        assertTrue(report.contains("toneUs=915000,riseUs=930000,darkUs=933333,flashUs=1000000"))
        assertEquals("controlEarlyUs=-85000,-73792 splitTone=absent splitFlash=present", trace.controls())
        assertEquals(report, trace.report())
    }

    @Test
    fun sameCallbackCanMissTheLoadLimitAtFifteenFramesPerSecond() {
        // A 20 ms audio block straddles the redraw. The leading part is quiet. At 15 Hz
        // the first frame with the flash can be nearly one frame interval after the redraw.
        fun delta(crossing: Int, waitUs: Long): Long {
            val start = 6_000_000L
            val trace = CastCueTrace()
            trace.block(start, 800, 1, crossing)
            trace.block(start + 20_000, 1000, 12, 10)
            trace.block(start + 40_000, 1000, 12, 10)
            val redraw = start + crossing * 1000 / 48
            val picture = redraw + waitUs
            val clock = CastVideoClock(0)
            val ticks = checkNotNull(clock.timestamp(picture, (picture + 45_000) * 1000, true))
            return trace.tones.single() - ticks * 1000 / 90
        }
        val offsets = listOf(delta(888, 66_500), delta(672, 59_800))
        assertEquals(listOf(-85_000L, -73_800L), offsets)
        assertEquals(2, CastCueTiming(offsets).early)
        assertEquals(0, CastCueTiming(listOf(delta(888, 16_500), delta(672, 9_800))).early)
    }

    @Test
    fun senderStallCanLoseACueWithItsPictureIntact() {
        // An 80 ms tone ends just before a stalled sender resumes. Move only the drain deadline.
        fun run(resumeMs: Long): CastCueTrace {
            val trace = CastCueTrace()
            val audio = CastAudio()
            val track = audio.begin().track
            repeat(4) { i ->
                track.queued((11_000L + i * 20) * 1_000_000)
                track.write(byteArrayOf(1))
            }
            audio.drain(0, resumeMs * 1_000_000) { frame, ticks ->
                val pts = ticks * 1000 / 48
                if (frame.size == 1) trace.block(pts, 1000, 12, 10) else trace.block(pts, 0, 0, -1)
            }
            trace.picture(12, 10_933_333)
            trace.picture(225, 11_000_000)
            return trace
        }
        val intact = run(11_100)
        assertEquals(listOf(11_040_000L), intact.tones)
        val missed = run(11_120)
        assertTrue(missed.tones.isEmpty())
        assertTrue(11_000_000L in missed.schedule)
        val slot = missed.report().split(' ').single { it.startsWith("s11[") }
        assertTrue(slot.contains("full=1,toneUs=-1"))
        assertTrue(slot.contains("flashUs=11000000"))
    }

    @Test
    fun latePageStartupLeavesTheMissingSlotInThePictureSchedule() {
        val trace = CastCueTrace()
        trace.block(7_240_000, 900, 12, 3)
        trace.block(7_260_000, 900, 12, 3)
        trace.picture(16, 12_170_000)
        trace.picture(220, 12_258_000)
        val slot = trace.report().split(' ').single { it.startsWith("s11[") }
        assertTrue(slot.contains("toneUs=-1,riseUs=-1,darkUs=12170000,flashUs=12258000"))
    }

    @Test
    fun silentAndMissingPicturesHaveDifferentEvidence() {
        val trace = CastCueTrace()
        trace.block(1_000_000, 0, 0, -1)
        trace.picture(10, 966_667)
        trace.picture(220, 1_000_000)
        trace.block(6_000_000, 700, 12, 1)
        trace.block(6_020_000, 700, 12, 1)
        val slots = trace.report().split(' ')
        assertEquals(8, slots.size)
        assertTrue(slots.first().contains("toneUs=-1,riseUs=-1,darkUs=966667,flashUs=1000000"))
        assertTrue(slots[1].contains("toneUs=6000000,riseUs=6000020,darkUs=-1,flashUs=-1"))
    }
}
