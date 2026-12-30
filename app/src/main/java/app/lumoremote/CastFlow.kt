/**
 * Fits a running cast to what the network and the phone manage. The media worker reports how long pictures wait
 * for the receiver's confirmation and how late the encoder delivers them, then applies [CastFlow.rate] and
 * [CastFlow.video]. Too long a wait lowers the bit rate at once, and it returns in small steps. Too few bits
 * for every picture, or an encoder that falls behind, halve the pictures per second. If the first encoder
 * cannot start, the worker can fall back to HD before creating the display. Its size then stays fixed.
 * One worker owns each instance. Times are nanoseconds of one steady clock. Nothing is saved.
 */
package app.lumoremote

internal class CastFlow(private var best: CastVideo, start: Long) {
    var video = best
        private set

    /** Bits per second. Every network in use so far carried [CastVideo.HD], so more than that has to prove itself. */
    var rate = CastVideo.HD.rate
        private set

    private val network = Queue(start)
    private val encoder = Queue(start)
    private var pictures = 0
    private var sampled = start
    private var next = start + PERIOD
    private var full: Long? = null
    private var slowed = start
    private var patience = 30 * SECOND

    /** The larger encoder failed at startup. Never retry that size on the live display. */
    fun fallback() {
        best = CastVideo.HD
        video = best
        rate = best.rate
    }

    /** The encoder delivered a picture [late] after it was drawn. A constant difference between clocks is fine. */
    fun encoded(late: Long) {
        pictures++
        encoder.add(late)
    }

    /** The receiver confirmed a picture [wait] after it was sent. */
    fun confirmed(wait: Long) = network.add(wait)

    /** [oldest] is how long the oldest picture without a confirmation has been waiting. */
    fun update(now: Long, oldest: Long?) {
        if (now < next) return
        next = now + PERIOD
        val waits = network.standing(now, oldest)
        val late = encoder.standing(now, null)
        // The encoder repeats a still page ten times a second. Count pictures per unit of time,
        // including during the longer wait after a rate cut or a delayed visit by the worker.
        val moving = pictures * PERIOD >= 4 * (now - sampled)
        sampled = now
        pictures = 0
        if (!moving) return
        val slower = video.slower
        if (waits) {
            full = now
            rate = maxOf(rate / 10 * 7, LEAST)
            next = now + 2 * PERIOD // The queue has to drain before it can be judged again.
        }
        if (slower != null && (late || waits && rate < video.rate / 2)) {
            video = slower
            rate = minOf(rate, slower.rate)
            slowed = now
        } else if (!waits) grow(now)
    }

    private fun grow(now: Long) {
        val last = full
        if (last != null && now - last < CALM) return
        rate = minOf(rate + best.rate / if (last == null) 20 else 80, video.rate)
        if (video == best || rate < video.rate || now - maxOf(slowed, last ?: slowed) < patience) return
        video = best
        patience *= 2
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

        fun standing(now: Long, oldest: Long?): Boolean {
            if (quickest == Long.MAX_VALUE) quickest = oldest ?: return false
            best = minOf(best, quickest)
            val waited = quickest - minOf(best, before)
            quickest = Long.MAX_VALUE
            if (now - since >= MEMORY) {
                since = now
                before = best
                best = Long.MAX_VALUE
            }
            return waited > LIMIT
        }
    }

    private companion object {
        const val SECOND = 1_000_000_000L
        const val PERIOD = SECOND / 4
        const val CALM = 5 * SECOND
        const val MEMORY = 20 * SECOND
        const val LIMIT = SECOND / 10 // Well before a picture misses its time on the TV, see CAST_DELAY.
        const val LEAST = 600_000
    }
}
