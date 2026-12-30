/**
 * Fits a running cast to what the network and the phone manage. The media worker reports encoder output
 * before discarding any late pictures, and separately reports receiver confirmations. It applies
 * [CastFlow.rate], [CastFlow.video] and [CastFlow.fps]. Sustained low output or unusable pictures halve
 * the picture rate down to 15 fps. At that cap, a compatible display can step down to HD. Ten calm
 * seconds with forward confirmations restore one step in picture rate or size. Times use a steady clock in
 * nanoseconds except for codec presentation timestamps and repeat intervals in microseconds. No storage.
 */
package app.lumoremote

/** Keep repeats off the 100 ms cadence of a genuine ten-picture-per-second source. */
internal const val CAST_REPEAT_US = 107_000L

/** Reserve the other half of the playout delay for transmission and decoding. */
internal const val CAST_ENCODER_BUDGET_US = CAST_DELAY * 1000L / 2

internal class CastFlow(private var best: CastVideo, start: Long, private val canScaleDown: Boolean = false) {
    var video = best
        private set

    /** The lowest cap also works on receivers that require a fixed resolution. */
    var fps = best.fps
        private set
    private val ceiling get() = video.rate * fps / video.fps

    /** Bits per second. Every network in use so far carried [CastVideo.HD], so more than that has to prove itself. */
    var rate = CastVideo.HD.rate
        private set

    private val network = Queue(start)
    private val encoder = Queue(start)
    private val output = Output(start)
    private var pictures = 0
    private var sampled = start
    private var next = start + PERIOD
    private var full: Long? = null

    /** The larger encoder failed at startup. Never retry that size on the live display. */
    fun fallback() {
        best = CastVideo.HD
        video = best
        fps = best.fps
        rate = best.rate
    }

    /** Report every output before discarding it. Only the capture clock can signal [waitingForKeyFrame]. */
    fun encoded(late: Long, timeUs: Long = NO_TIME, waitingForKeyFrame: Boolean = false) {
        if (!output.picture(timeUs, late, waitingForKeyFrame)) return
        pictures++
        encoder.add(late)
    }

    /** A discarded picture still counts toward encoder output, but interrupts recovery. */
    fun dropped(now: Long) = output.disturbed(now)

    /** The receiver advanced its checkpoint to a picture sent [wait] ago. */
    fun confirmed(wait: Long) {
        output.confirmed = true
        network.add(wait)
    }

    /** [oldest] is how long the oldest picture without a confirmation has been waiting. */
    fun update(now: Long, oldest: Long?) {
        // Sample independently of the network's backoff. A fast receiver can still have a slow encoder.
        if (output.slow(now, fps) && fps > 15) {
            reduce(now)
            return
        }
        if (now < next) return
        next = now + PERIOD
        val waits = network.standing(now, oldest)
        val late = encoder.standing(now, null)
        // Count moving pictures per unit of time, including during the longer wait after a rate cut.
        val moving = pictures * SECOND >= (if (fps == 15) 12 else 16) * (now - sampled)
        sampled = now
        pictures = 0
        if (late || waits) output.disturbed(now)
        if (!moving) return
        if (waits) {
            full = now
            rate = maxOf(rate / 10 * 7, LEAST)
            next = now + 2 * PERIOD // The queue has to drain before it can be judged again.
        }
        if (video.slower != null && (late || waits && rate < video.rate / 2)) {
            reduce(now)
        } else if (!waits && !late) grow(now)
    }

    private fun reduce(now: Long) {
        val form = if (fps == 30 && canScaleDown) CastVideo.HD else video.slower ?: video
        change(now, form, fps / 2)
    }

    private fun change(now: Long, form: CastVideo, target: Int) {
        video = form
        fps = target
        rate = minOf(rate, ceiling)
        pictures = 0
        sampled = now
        next = maxOf(next, now + PERIOD)
        network.clearSample()
        encoder.clearSample()
        output.reset(now)
    }

    private fun grow(now: Long) {
        val last = full
        if (last != null && now - last < CALM) return
        rate = minOf(rate + best.rate / if (last == null) 20 else 80, ceiling)
        if (rate < ceiling || !output.ready(now)) return
        // Recover 30 fps at the current size before asking for the extra pixels of Full HD.
        when {
            fps < video.fps -> change(now, video, video.fps)
            video == CastVideo.HD && best != CastVideo.HD -> change(now, CastVideo.FULL_30, 30)
            video != best -> change(now, best, best.fps)
        }
    }

    /** Consecutive seconds of actual output, including frames that never reach the packet queue. */
    private class Output(private var since: Long) {
        var confirmed = false
        private var previous = NO_TIME
        private var frames = 0
        private var repeats = 0
        private var slowFor = 0L
        private var blockedSince = NO_TIME
        private var lastBlocked = NO_TIME
        private var calmSince = since
        private var calmSamples = 0

        fun picture(timeUs: Long, late: Long, waitingForKeyFrame: Boolean): Boolean {
            val repeat = previous != NO_TIME && timeUs != NO_TIME &&
                timeUs - previous in CAST_REPEAT_US - 1000..CAST_REPEAT_US + 1000
            frames++
            if (repeat) repeats++
            previous = timeUs
            // After a late key frame, even timely dependents are unusable. Quiet intervals,
            // duplicate stills and network-only drops cannot establish a run of blocked pictures.
            if (!repeat && timeUs != NO_TIME && (waitingForKeyFrame || late / 1000 > CAST_ENCODER_BUDGET_US)) {
                val now = timeUs * 1000 + late
                if (blockedSince == NO_TIME || now - lastBlocked > PERIOD) blockedSince = now
                lastBlocked = now
            } else blockedSince = NO_TIME
            return !repeat
        }

        fun slow(now: Long, fps: Int): Boolean {
            if (fps > 15 && blockedSince != NO_TIME && lastBlocked - blockedSince >= 3 * PERIOD) return true
            val elapsed = now - since
            if (elapsed < SECOND) return false
            // A still page can go quiet completely. Slower genuine output, even 1 fps, still counts.
            val still = frames == 0 || repeats * 2 > frames
            val enough = frames * SECOND >= elapsed * (if (fps == 15) 14 else 20)
            // A single delayed poll cannot establish two consecutive seconds of slow output.
            val missed = elapsed >= 2 * SECOND
            if (still || !enough || !confirmed || missed) disturbed(now) else calmSamples++
            confirmed = false
            slowFor = if (still || enough || missed) 0 else slowFor + elapsed
            since = now
            frames = 0
            repeats = 0
            return slowFor >= 2 * SECOND
        }

        fun disturbed(now: Long) {
            calmSince = now
            calmSamples = 0
            confirmed = false
        }

        fun ready(now: Long) = calmSamples >= 10 && now - calmSince >= 10 * SECOND

        fun reset(now: Long) {
            since = now
            disturbed(now)
            previous = NO_TIME
            blockedSince = NO_TIME
            frames = 0
            repeats = 0
            slowFor = 0
        }
    }

    /**
     * Recognizes a queue in which even the quickest picture of a period has to wait. It is compared with the best
     * wait of the last seconds, so a receiver that is always slow, or was at first quicker, is not taken for one.
     */
    private class Queue(private var since: Long) {
        private var quickest = Long.MAX_VALUE
        private var best = Long.MAX_VALUE
        private var before = Long.MAX_VALUE

        fun add(wait: Long) {
            quickest = minOf(quickest, wait)
        }

        fun clearSample() {
            quickest = Long.MAX_VALUE
        }

        fun standing(now: Long, oldest: Long?): Boolean {
            if (quickest == Long.MAX_VALUE) quickest = oldest ?: return false
            best = minOf(best, quickest)
            val waited = quickest - minOf(best, before)
            clearSample()
            if (now - since >= MEMORY) {
                since = now
                before = best
                best = Long.MAX_VALUE
            }
            return waited > LIMIT
        }
    }

    private companion object {
        const val NO_TIME = Long.MIN_VALUE
        const val SECOND = 1_000_000_000L
        const val PERIOD = SECOND / 4
        const val CALM = 5 * SECOND
        const val MEMORY = 20 * SECOND
        const val LIMIT = SECOND / 10 // Well before a picture misses its time on the TV, see CAST_DELAY.
        const val LEAST = 600_000
    }
}
