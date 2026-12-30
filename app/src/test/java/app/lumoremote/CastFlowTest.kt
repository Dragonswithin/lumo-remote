/**
 * Drives [CastFlow] with encoder output alone, fixed waits or a modeled network of limited speed. The model has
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
            assertEquals(30, flow.fps)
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
            flow.encoded(0, i * CAST_REPEAT_US)
            flow.confirmed(if (i < 5) 10 * MS else 300 * MS)
            flow.update(i * CAST_REPEAT_US * 1000, null)
        }
        assertEquals(CastVideo.HD.rate, flow.rate)
        assertEquals(CastVideo.FULL_30, flow.video)
        assertEquals(30, flow.fps)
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
            flow.encoded(0, i * CAST_REPEAT_US)
            flow.confirmed(300 * MS)
            flow.update(cut + i * CAST_REPEAT_US * 1000, null)
        }
        assertEquals(7_000_000, flow.rate)
        assertEquals(CastVideo.FULL_60, flow.video)
    }

    @Test
    fun aPhoneThatFallsBehindSendsHalfThePicturesAndRetriesAfterTenCalmSeconds() {
        val flow = CastFlow(CastVideo.FULL_60, 0)
        // The encoder's clock may differ from ours, so only a growing distance means a delay.
        var now = pictures(flow, 0, 10, late = 5_000) { 20 }
        assertEquals(CastVideo.FULL_60, flow.video)
        now = pictures(flow, now, 1, late = 5_150) { 20 }
        assertEquals(CastVideo.FULL_30, flow.video)
        assertEquals(CastVideo.FULL_30.rate, flow.rate)
        now = pictures(flow, now, 9, late = 5_000) { 20 }
        assertEquals(CastVideo.FULL_30, flow.video)
        now = pictures(flow, now, 1, late = 5_000) { 20 }
        assertEquals(CastVideo.FULL_60, flow.video)
        now = pictures(flow, now, 1, late = 5_150) { 20 }
        now = pictures(flow, now, 9, late = 5_000) { 20 }
        assertEquals(CastVideo.FULL_30, flow.video)
        pictures(flow, now, 1, late = 5_000) { 20 }
        assertEquals(CastVideo.FULL_60, flow.video)
    }

    @Test
    fun twoSlowSecondsStepDownWithoutNeedingFeedbackOrRisingLatency() {
        for (actual in listOf(1, 6, 10, 12, 19)) {
            val flow = CastFlow(CastVideo.FULL_60, 0)
            output(flow, 0, 1, actual) {}
            assertEquals(60, flow.fps)
            output(flow, 1, 2, actual) {}
            assertEquals("output $actual fps", 30, flow.fps)
            assertEquals(CastVideo.FULL_30, flow.video)
            output(flow, 2, 3, actual) {}
            assertEquals(30, flow.fps)
            output(flow, 3, 4, actual) {}
            assertEquals(15, flow.fps)
            assertEquals(CastVideo.FULL_30, flow.video)
        }
    }

    @Test
    fun twentyPicturesPerSecondAndShortDipsDoNotTriggerAChange() {
        val flow = CastFlow(CastVideo.FULL_60, 0)
        output(flow, 0, 4, 20)
        output(flow, 4, 5, 19)
        output(flow, 5, 6, 20)
        output(flow, 6, 7, 6)
        assertEquals(60, flow.fps)
    }

    @Test
    fun twentyPicturesInEachOfTwoLongerWindowsFallBelowTwentyPerSecond() {
        val flow = CastFlow(CastVideo.FULL_30, 0)
        for (i in 1..40) {
            val now = i * 52L * MS // Twenty pictures in 1040 ms.
            flow.encoded(0, now / 1000)
            flow.update(now, null)
            assertEquals(if (i < 40) 30 else 15, flow.fps)
        }
    }

    @Test
    fun aMissedPollDoesNotCountAsTwoSlowSamples() {
        val flow = CastFlow(CastVideo.FULL_30, 0)
        flow.encoded(0, 0)
        flow.update(2_000 * MS, null)
        output(flow, 2, 3, 10)
        assertEquals(30, flow.fps)
        output(flow, 3, 4, 10)
        assertEquals(15, flow.fps)
    }

    @Test
    fun fifteenPicturesPerSecondKeepBothDisplaySizesAndLimitTheBitRate() {
        for (video in listOf(CastVideo.FULL_30, CastVideo.HD)) {
            val flow = CastFlow(video, 0)
            output(flow, 0, 4, 30)
            output(flow, 4, 9, 5)
            assertEquals(15, flow.fps)
            assertEquals(video, flow.video)
            assertEquals(video.rate / 2, flow.rate)
            output(flow, 9, 20, 15)
            assertEquals(30, flow.fps)
            assertEquals(video, flow.video)
        }
    }

    @Test
    fun sustainedOverloadUsesTheNegotiatedSmallerSizeOnlyAtTheLowestStep() {
        val flow = CastFlow(CastVideo.FULL_60, 0, canScaleDown = true)
        output(flow, 0, 2, 9)
        assertEquals(CastVideo.FULL_30, flow.video)
        output(flow, 2, 4, 12)
        assertEquals(CastVideo.HD, flow.video)
        assertEquals(15, flow.fps)
        assertEquals(1_500_000, flow.rate)
        output(flow, 4, 13, 15)
        assertEquals(CastVideo.HD, flow.video)
        assertEquals(15, flow.fps)
        output(flow, 13, 14, 15)
        assertEquals(CastVideo.HD, flow.video)
        assertEquals(30, flow.fps)
        output(flow, 14, 23, 30)
        assertEquals(CastVideo.HD, flow.video)
        output(flow, 23, 24, 30)
        assertEquals(CastVideo.FULL_30, flow.video)
        assertEquals(30, flow.fps)
        output(flow, 24, 34, 30)
        assertEquals(CastVideo.FULL_60, flow.video)
        val fallback = CastFlow(CastVideo.FULL_30, 0, canScaleDown = true)
        fallback.fallback()
        output(fallback, 0, 2, 8)
        output(fallback, 2, 12, 15)
        assertEquals(CastVideo.HD, fallback.video)
        assertEquals(30, fallback.fps)
        // If output is still only 15 fps after recovery, two slow seconds lower the cap again.
        output(fallback, 12, 14, 15)
        assertEquals(15, fallback.fps)
        assertEquals(CastVideo.HD, fallback.video)
    }

    @Test
    fun aFullHdRetryWithTwentyFiveExpiredPicturesPerSecondStepsBackDownWithinOneSecond() {
        val flow = CastFlow(CastVideo.FULL_30, 0, canScaleDown = true)
        output(flow, 0, 2, 12)
        output(flow, 2, 12, 15)
        assertEquals(CastVideo.HD, flow.video)
        assertEquals(30, flow.fps)
        output(flow, 12, 22, 30)
        assertEquals(CastVideo.FULL_30, flow.video)
        // Even a fresh encoder that starts with a fixed backlog must be recognized before the 7 s timeout.
        for (i in 1..19) {
            discarded(flow, 22_000 + i * 40L, 310_000)
            assertEquals(30, flow.fps)
        }
        discarded(flow, 22_800, 310_000)
        assertEquals(15, flow.fps)
        assertEquals(CastVideo.HD, flow.video)
        assertTrue(flow.rate <= CastVideo.HD.rate / 2)
    }

    @Test
    fun continuousExpiryNeedsNewEvidenceAtEachStepAndHonorsTheDisplayLimit() {
        val flow = CastFlow(CastVideo.FULL_60, 0)
        for (i in 1..48) {
            discarded(flow, 1_000 + i * 34L, CAST_ENCODER_BUDGET_US + 1)
            val expected = when {
                i < 24 -> 60
                i < 48 -> 30
                else -> 15
            }
            assertEquals("after $i expired pictures", expected, flow.fps)
            assertEquals(1080, flow.video.height)
        }
    }

    @Test
    fun onlyAUsableKeyBreaksTheWaitDespiteTimelyDependentPictures() {
        for (recover in listOf(false, true)) {
            val flow = CastFlow(CastVideo.FULL_30, 0, canScaleDown = true)
            val clock = CastVideoClock(0)
            for (i in 0..15) {
                val now = (1000 + i * 50L) * MS
                val key = i % 5 == 0
                val age = if (key && !(recover && i == 10)) 130 * MS else 100 * MS
                val captured = (now - age) / 1000
                val pts = clock.timestamp(captured, now, key)
                flow.encoded(age, captured, waitingForKeyFrame = clock.needsKeyFrame)
                if (pts == null) flow.dropped(now) else flow.confirmed(20 * MS)
                flow.update(now, null)
                assertEquals(if (recover || i < 15) 30 else 15, flow.fps)
            }
            assertEquals(if (recover) CastVideo.FULL_30 else CastVideo.HD, flow.video)
        }
    }

    @Test
    fun briefExpiryQuietIntervalsAndNetworkDiscardsCannotSustainEncoderOverload() {
        val flow = CastFlow(CastVideo.FULL_30, 0, canScaleDown = true)
        // One timely capture resets each run even when the packet queue rejects every picture.
        for (i in 1..100) {
            val age = if (i % 15 == 0) CAST_ENCODER_BUDGET_US else 310_000L
            discarded(flow, 1_000 + i * 40L, age)
        }
        flow.update(5_900 * MS, null)
        discarded(flow, 6_000, 310_000)
        assertEquals(CastVideo.FULL_30, flow.video)
        assertEquals(30, flow.fps)
        repeat(30) { discarded(flow, 6_107 + it * 107L, 310_000) }
        assertEquals(30, flow.fps)
    }

    private fun discarded(flow: CastFlow, nowMs: Long, ageUs: Long) {
        val now = nowMs * MS
        flow.encoded(ageUs * 1000, now / 1000 - ageUs, waitingForKeyFrame = ageUs > CAST_ENCODER_BUDGET_US)
        flow.dropped(now)
        flow.update(now, null)
    }

    @Test
    fun recoveryNeedsTenHealthySecondsAtEachStepAndCannotUseStillOrMissingPictures() {
        val flow = CastFlow(CastVideo.FULL_60, 0)
        output(flow, 0, 4, 12)
        output(flow, 4, 18, 13)
        assertEquals(15, flow.fps)
        output(flow, 18, 30, 10)
        output(flow, 30, 42, 0)
        output(flow, 42, 51, 14)
        assertEquals(15, flow.fps)
        output(flow, 51, 52, 14)
        assertEquals(30, flow.fps)
        output(flow, 52, 61, 30)
        assertEquals(30, flow.fps)
        output(flow, 61, 62, 30)
        assertEquals(60, flow.fps)
    }

    @Test
    fun aQuietDisplayDoesNotStepDownAndRepeatedPicturesCannotRecoverOrCutTheRate() {
        val flow = CastFlow(CastVideo.FULL_30, 0)
        output(flow, 0, 3, 0)
        assertEquals(30, flow.fps)
        output(flow, 3, 5, 10)
        assertEquals(15, flow.fps)
        val rate = flow.rate
        // Deliver repeats in batches. Twelve pictures per second on the worker could look like motion.
        for (i in 1L..48) {
            repeat(3) {
                flow.encoded(0, (i * 3 + it) * CAST_REPEAT_US)
                flow.confirmed(300 * MS)
            }
            flow.update((5000 + i * 250) * MS, null)
        }
        assertEquals(rate, flow.rate)
        assertEquals(15, flow.fps)
    }

    @Test
    fun recoveryNeedsForwardConfirmationInEverySecond() {
        val flow = CastFlow(CastVideo.FULL_60, 0)
        output(flow, 0, 2, 10)
        output(flow, 2, 14, 30) {}
        assertEquals(30, flow.fps)
        output(flow, 14, 23, 30)
        output(flow, 23, 24, 30) {}
        output(flow, 24, 33, 30)
        assertEquals(30, flow.fps)
        output(flow, 33, 34, 30)
        assertEquals(60, flow.fps)
    }

    @Test
    fun dropsCountForEncoderThroughputButRestartTheCalmInterval() {
        val flow = CastFlow(CastVideo.FULL_60, 0)
        output(flow, 0, 2, 10, flow::dropped)
        assertEquals(30, flow.fps)
        output(flow, 2, 14, 30, flow::dropped)
        assertEquals(30, flow.fps)
        output(flow, 14, 24, 30) { now ->
            if (now == 23_900 * MS) flow.dropped(now) else flow.confirmed(20 * MS)
        }
        output(flow, 24, 33, 30)
        assertEquals(30, flow.fps)
        output(flow, 33, 34, 30)
        assertEquals(60, flow.fps)
    }

    @Test
    fun receiverPressureAloneStopsAtThirtyPicturesPerSecond() {
        val flow = CastFlow(CastVideo.FULL_60, 0)
        val start = pictures(flow, 0, 5) { 20 }
        pictures(flow, start, 7) { 300 }
        assertEquals(CastVideo.FULL_30, flow.video)
        assertEquals(30, flow.fps)
        assertTrue(flow.rate < CastVideo.FULL_30.rate)
    }

    /** Actual output at a constant rate, polling the worker every 10 ms even when it has no picture. */
    private fun output(
        flow: CastFlow,
        from: Int,
        until: Int,
        fps: Int,
        deliver: (Long) -> Unit = { flow.confirmed(20 * MS) },
    ) {
        for (tick in from * 100 + 1..until * 100) {
            val now = tick * 10L * MS
            if (tick * fps / 100 > (tick - 1) * fps / 100) {
                flow.encoded(0, now / 1000)
                deliver(now)
            }
            flow.update(now, null)
        }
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
