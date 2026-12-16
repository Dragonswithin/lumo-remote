/**
 * Coordinates one Spelunkr cast. WebView request workers deliver the same public movie bytes
 * to the page and a bounded memory window. The UI reads only player timing and level. A dedicated
 * worker decodes while those readings are current. No storage. Errors leave the picture running.
 */
package app.lumoremote

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.math.abs

internal class ArchivePlayback(
    private val page: TvPage,
    private val source: CastAudio.Source,
) {
    private val current = AtomicReference<Movie?>()
    @Volatile private var closed = false
    private val live get() = !closed && source.active()

    private inner class Movie(val url: URI) {
        val poll = MovieClock.script(url)
        val decoding = AtomicBoolean()
        @Volatile var bytes: MovieWindow? = null
        @Volatile var clock: MovieClock? = null
        @Volatile var generation = 0
        @Volatile var retryAt = 0L
        var failures = 0
        var pending = false

        fun selected() = live && current.get() === this

        // Only request workers share this lock. A late range cannot replace a newer program.
        @Synchronized
        fun window(size: Long): MovieWindow? {
            if (!selected()) return null
            val stored = bytes
            if (stored != null) return stored.takeIf { it.size == size }
            return MovieWindow(size, ::selected).also { bytes = it }
        }

        // UI only. A seek can complete between polls without ever reporting "seeking".
        fun update(next: MovieClock?) {
            val previous = clock
            if (previous != null) {
                val expected = next?.let { previous.currentUs(it.observedNs) }
                if (expected == null || abs(expected - next.timeUs) > 250_000L) generation++
            }
            clock = next
            val window = bytes ?: return
            if (next == null || System.nanoTime() < retryAt || !decoding.compareAndSet(false, true)) return
            val token = generation
            RemoteWorker.CAST_SOUNDTRACK.executor.execute { decode(this, window, token) }
        }
    }

    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        if (!live || request.isForMainFrame || page.webOrigin != ArchiveLink.PLAYER) return null
        val link = ArchiveLink.parse(request.method, request.url.toString(), request.requestHeaders) ?: return null
        val movie = current.updateAndGet { old ->
            if (closed || old?.url == link.url) old else Movie(link.url)
        } ?: return null
        return ArchiveResponse.open(link, { !closed }, movie::window)
    }

    fun start(view: WebView) {
        fun update() {
            if (!live) return
            val movie = current.get()
            if (movie != null && !movie.pending && view.url?.let(page::allowsNavigation) == true) {
                val observed = System.nanoTime()
                movie.pending = true
                view.evaluateJavascript(movie.poll) { value ->
                    movie.pending = false
                    if (movie.selected()) movie.update(MovieClock.read(value, observed))
                }
            }
            view.postDelayed({ update() }, 100)
        }
        update()
    }

    fun reset() {
        current.set(null)
    }

    fun close() {
        closed = true
        reset()
    }

    private fun decode(movie: Movie, window: MovieWindow, token: Int) {
        fun active() = movie.selected() && token == movie.generation &&
            movie.clock?.currentUs(System.nanoTime()) != null

        var delivered = false
        try {
            val position = movie.clock?.currentUs(System.nanoTime()) ?: return
            val decoder = MovieDecoder(::active) { data, time ->
                while (active()) {
                    val clock = movie.clock ?: break
                    val lead = time - (clock.currentUs(System.nanoTime()) ?: break)
                    if (lead !in -700_000L..500_000L) break
                    if (lead < -15_000L) return@MovieDecoder true
                    // Leave three 20 ms frames for the Opus worker and sender's startup buffer.
                    if (lead <= 60_000L) {
                        adjustMovieLevel(data, clock.level)
                        source.selectMovie(true).submit(data)
                        delivered = true
                        return@MovieDecoder true
                    }
                    LockSupport.parkNanos(minOf(15_000L, lead - 60_000L) * 1000)
                }
                false
            }
            decoder.play(window, position + 50_000)
        } catch (_: Exception) {
            // The browser may still be filling a gap. Only retry against the in-memory window.
        } finally {
            source.selectMovie(false)
            if (delivered || !active()) {
                movie.failures = 0
            } else {
                movie.failures = minOf(5, movie.failures + 1)
                movie.retryAt = System.nanoTime() + (150_000_000L shl movie.failures)
            }
            movie.decoding.set(false)
        }
    }
}
