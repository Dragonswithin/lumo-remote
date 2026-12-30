/**
 * Drives [CastFlow] with pictures over a modeled network of limited speed, and with fixed waits. The model has
 * a finite queue, asks again for lost packets and sends key frames nine times as large as others. Virtual time
 * and a fixed random seed keep it repeatable. No sockets, encoder or real clock.
 */
package app.lumoremote

import kotlin.math.max
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

private const val MS = 1_000_000L

class CastFlowTest {
    @Test
    fun encoderStartupFallbackKeepsTheSmallerDisplayEvenOnAGoodNetwork() {
        for (requested in listOf(CastVideo.FULL_60, CastVideo.FULL_30)) {
            val flow = CastFlow(requested, 0)
            flow.fallback()
            assertEquals(CastVideo.HD, flow.video)
            assertEquals(CastVideo.HD.rate, flow.rate)
            pictures(flow, 0, 65) { 20 }
            assertEquals(CastVideo.HD, flow.video)
            assertEquals(CastVideo.HD.rate, flow.rate)
        }
    }

    @Test
    fun aGoodNetworkGetsTheFullRateWithinSeconds() {
        for (video in CastVideo.entries) {
            val cast = ModeledCast(video)
            assertEquals(CastVideo.HD.rate, cast.flow.rate)
            cast.run(120) {
                if (it > 10_000) assertEquals(video.rate, cast.flow.rate)
                assertEquals(video, cast.flow.video)
                30e6
            }
            assertEquals(0.0, cast.late(0), 0.0)
        }
    }

    @Test
    fun aSlowNetworkGetsWhatItCarries() {
        for (megabits in listOf(8.0, 5.0, 3.0, 2.0, 1.5)) {
            val cast = ModeledCast(CastVideo.FULL_60)
            cast.run(120) { megabits * 1e6 }
            assertTrue("$megabits: ${cast.late(10_000)}", cast.late(10_000) < 0.1)
            assertTrue("$megabits: ${cast.mean}", cast.mean in megabits * 0.5e6..megabits * 1e6)
            assertEquals(1080, cast.flow.video.height)
            if (megabits <= 5) assertEquals(CastVideo.FULL_30, cast.flow.video)
        }
        val small = ModeledCast(CastVideo.HD)
        small.run(120) { 2e6 }
        assertTrue("${small.late(10_000)}", small.late(10_000) < 0.05)
        assertTrue(small.mean in 1e6..2e6)
    }

    @Test
    fun everythingReturnsOnceTheNetworkDoes() {
        val cast = ModeledCast(CastVideo.FULL_60)
        cast.run(40) { 20e6 }
        cast.run(20) { 4e6 }
        assertEquals(CastVideo.FULL_30, cast.flow.video)
        assertTrue(cast.flow.rate < 4_000_000)
        cast.run(120) { 20e6 }
        assertEquals(CastVideo.FULL_60, cast.flow.video)
        assertEquals(CastVideo.FULL_60.rate, cast.flow.rate)
    }

    @Test
    fun onlyAWaitBeyondTheReceiversOwnCountsAsAQueue() {
        val flow = CastFlow(CastVideo.FULL_60, 0)
        var now = pictures(flow, 0, 60) { 220 + it % 60 }
        assertEquals(CastVideo.FULL_60.rate, flow.rate)
        now = pictures(flow, now, 5) { if (it % 15 == 0L) 230 else 900 }
        assertEquals("one quick picture means no queue", CastVideo.FULL_60.rate, flow.rate)
        now = pictures(flow, now, 1) { 340 }
        assertTrue(flow.rate < CastVideo.FULL_60.rate)
        // Fewer bits don't help, so this has become the receiver's own time.
        now = pictures(flow, now, 100) { 340 }
        assertEquals(CastVideo.FULL_60.rate, flow.rate)
        assertEquals(CastVideo.FULL_60, flow.video)
    }

    @Test
    fun picturesWithoutAnyConfirmationCount() {
        val flow = CastFlow(CastVideo.HD, 0)
        val now = pictures(flow, 0, 10) { 20 }
        for (i in 1..12) {
            flow.encoded(0)
            flow.update(now + i * 33 * MS, i * 33 * MS)
        }
        assertTrue(flow.rate < CastVideo.HD.rate)
    }

    @Test
    fun aPageThatStandsStillChangesNothing() {
        val flow = CastFlow(CastVideo.FULL_30, 0)
        for (i in 1L..200) {
            flow.encoded(0)
            flow.confirmed(if (i < 5) 10 * MS else 300 * MS)
            flow.update(i * 100 * MS, null)
        }
        assertEquals(CastVideo.HD.rate, flow.rate)
        assertEquals(CastVideo.FULL_30, flow.video)
    }

    @Test
    fun stillFramesAfterARateCutDoNotCountAsMotionDuringTheLongerWindow() {
        val flow = CastFlow(CastVideo.FULL_60, 0)
        val start = pictures(flow, 0, 10) { 20 }
        repeat(15) {
            flow.encoded(0)
            flow.confirmed(300 * MS)
        }
        val cut = start + 250 * MS
        flow.update(cut, null)
        assertEquals(7_000_000, flow.rate)
        for (i in 1L..20) {
            flow.encoded(0)
            flow.confirmed(300 * MS)
            flow.update(cut + i * 100 * MS, null)
        }
        assertEquals(7_000_000, flow.rate)
        assertEquals(CastVideo.FULL_60, flow.video)
    }

    @Test
    fun aPhoneThatFallsBehindSendsHalfThePicturesAndTriesAgainLater() {
        val flow = CastFlow(CastVideo.FULL_60, 0)
        // The encoder's clock may differ from ours, so only a growing distance means a delay.
        var now = pictures(flow, 0, 10, late = 5_000) { 20 }
        assertEquals(CastVideo.FULL_60, flow.video)
        now = pictures(flow, now, 1, late = 5_150) { 20 }
        assertEquals(CastVideo.FULL_30, flow.video)
        assertEquals(CastVideo.FULL_30.rate, flow.rate)
        now = pictures(flow, now, 25, late = 5_000) { 20 }
        assertEquals(CastVideo.FULL_30, flow.video)
        now = pictures(flow, now, 10, late = 5_000) { 20 }
        assertEquals(CastVideo.FULL_60, flow.video)
        now = pictures(flow, now, 1, late = 5_150) { 20 }
        now = pictures(flow, now, 50, late = 5_000) { 20 }
        assertEquals("each new attempt waits longer", CastVideo.FULL_30, flow.video)
        pictures(flow, now, 15, late = 5_000) { 20 }
        assertEquals(CastVideo.FULL_60, flow.video)
    }

    /** Pictures at 60 per second for [seconds] with a wait and an encoder delay in milliseconds. */
    private fun pictures(flow: CastFlow, from: Long, seconds: Int, late: Long = 0, wait: (Long) -> Long): Long {
        for (i in 1L..seconds * 60) {
            flow.encoded(late * MS)
            flow.confirmed(wait(i) * MS)
            flow.update(from + i * 1000 * MS / 60, null)
            assertTrue("never more bits than the form allows", flow.rate <= flow.video.rate)
        }
        return from + seconds * 1000 * MS
    }

    /** One cast over a link that serves packets in order. Times in milliseconds, sizes in bytes. */
    private class ModeledCast(video: CastVideo) {
        private class Sent(val at: Double, val confirmed: Double)

        val flow = CastFlow(video, 0)
        private val random = Random(1)
        private val waiting = ArrayDeque<Sent>()
        private val waits = mutableListOf<Pair<Int, Double>>()
        private var now = 0
        private var next = 0.0
        private var nextKey = 0
        private var workerFree = 0.0
        private var linkFree = 0.0
        private var encoderRate = flow.rate.toDouble()
        private var bits = 0.0

        val mean get() = bits * 1000 / now

        /** The share of pictures since [from] that would miss their time on the TV. */
        fun late(from: Int): Double {
            val later = waits.filter { it.first >= from }
            return later.count { it.second > 200 } / later.size.toDouble()
        }

        fun run(seconds: Int, speed: (Int) -> Double) {
            repeat(seconds * 1000) {
                val link = speed(now)
                if (now >= next) picture(link)
                while (waiting.isNotEmpty() && waiting.first().confirmed <= now) {
                    val wait = max(0.0, now - waiting.removeFirst().at)
                    flow.confirmed((wait * MS).toLong())
                    waits += now to wait
                }
                flow.update(now * MS, waiting.firstOrNull()?.let { (max(0.0, now - it.at) * MS).toLong() })
                now++
            }
        }

        private fun picture(link: Double) {
            next += 1000.0 / flow.video.fps
            encoderRate += (flow.rate - encoderRate) * 1000 / flow.video.fps / 150 // Encoders follow with a delay.
            val key = now >= nextKey
            if (key) nextKey = now + 1000
            val size = encoderRate / 8 / (flow.video.fps + 8) * (if (key) 9 else 1) * random.nextDouble(0.7, 1.3)
            bits += size * 8
            flow.encoded(20 * MS)
            val begin = max(now.toDouble(), workerFree)
            val packets = (size / 1181).toInt() + 1
            var done = begin
            for (i in 0 until packets) {
                var at = begin + i * 0.25
                val time = 1200 * 8000 / link
                val full = { (linkFree - at) / time * 1200 > 100_000 }
                val first = !full()
                for (retry in 1..3) if (full()) at += 40
                linkFree = if (first) max(linkFree, at) + time else linkFree + time
                done = max(done, max(at, linkFree) + time)
            }
            workerFree = begin + packets * 0.25
            waiting += Sent(workerFree, max(done + 8, waiting.lastOrNull()?.confirmed ?: 0.0))
        }
    }
}
