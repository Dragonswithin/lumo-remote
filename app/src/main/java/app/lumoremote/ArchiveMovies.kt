/**
 * Keeps one active movie and one candidate from existing WebView responses. Request workers own
 * byte delivery. Only the UI can confirm a candidate using the main player's exact source and
 * clock. Stale clocks and ranges cannot revive retired movies. No disk or network access.
 */
package app.lumoremote

import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

internal class ArchiveMovies(private val live: () -> Boolean) {
    private data class Slots(val current: Movie? = null, val pending: Movie? = null)

    private val slots = AtomicReference(Slots())
    val current get() = slots.get().current
    val pending get() = slots.get().pending

    inner class Movie(val url: URI) {
        val poll = MovieClock.script(url)
        val decoding = AtomicBoolean()
        @Volatile var bytes: MovieWindow? = null
            private set
        @Volatile var clock: MovieClock? = null
            private set
        @Volatile var generation = 0
            private set
        @Volatile var retryAt = 0L
        var failures = 0

        fun selected() = live() && current === this

        private fun retained(): Boolean {
            val pair = slots.get()
            return live() && (pair.current === this || pair.pending === this)
        }

        @Synchronized
        fun window(size: Long): MovieWindow? {
            if (!retained()) return null
            val stored = bytes
            if (stored != null) return stored.takeIf { it.size == size }
            return MovieWindow(size, { pending === this }, ::retained).also { bytes = it }
        }

        // UI only. A seek can complete between polls without ever reporting "seeking".
        fun observe(next: MovieClock?, now: Long): Boolean {
            if (!live()) return false
            val pair = slots.get()
            val fresh = next?.takeIf { it.currentUs(now) != null }
            if (pair.current !== this) {
                if (pair.pending !== this || fresh == null || pair.current?.clock != null) return false
                if (!slots.compareAndSet(pair, Slots(this))) return false
            }
            val previous = clock
            if (previous != null) {
                val expected = fresh?.let { previous.currentUs(it.observedNs) }
                if (expected == null || abs(expected - fresh.timeUs) > 250_000L) {
                    generation++
                    retryAt = 0L
                }
            }
            clock = fresh
            return fresh != null
        }
    }

    fun request(url: URI): Movie? {
        while (live()) {
            val pair = slots.get()
            pair.current?.takeIf { it.url == url }?.let { return it }
            pair.pending?.takeIf { it.url == url }?.let { return it }
            val movie = Movie(url)
            val next = if (pair.current == null) Slots(movie) else pair.copy(pending = movie)
            if (slots.compareAndSet(pair, next)) return movie
        }
        return null
    }

    fun reset() {
        slots.set(Slots())
    }
}
