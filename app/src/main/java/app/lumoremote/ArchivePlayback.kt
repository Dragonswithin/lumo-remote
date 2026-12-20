/**
 * Coordinates one Spelunkr cast. WebView request workers deliver the same public movie bytes
 * to the page and a bounded memory window. The UI reads only player timing and level. A dedicated
 * worker decodes while those readings are current. No storage. Errors leave the picture running.
 */
package app.lumoremote

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import java.util.concurrent.locks.LockSupport

internal class ArchivePlayback(
    private val page: TvPage,
    private val source: CastAudio.Source,
) {
    @Volatile private var closed = false
    private val live get() = !closed && source.active()
    private val movies = ArchiveMovies { live }
    private var checking: ArchiveMovies.Movie? = null

    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        if (!live || request.isForMainFrame || page.webOrigin != ArchiveLink.PLAYER) return null
        val link = ArchiveLink.parse(request.method, request.url.toString(), request.requestHeaders) ?: return null
        val movie = movies.request(link.url) ?: return null
        return ArchiveResponse.open(link, { !closed }, movie::window)
    }

    fun start(view: WebView) {
        fun update() {
            if (!live) return
            val movie = movies.current
            if (movie != null && checking == null && view.url?.let(page::allowsNavigation) == true) {
                checkPlayer(view, movie)
            }
            view.postDelayed({ update() }, 100)
        }
        update()
    }

    /** A preload gets a turn only when the main player no longer confirms the current movie. */
    private fun checkPlayer(view: WebView, movie: ArchiveMovies.Movie) {
        checking = movie
        val observed = System.nanoTime()
        view.evaluateJavascript(movie.poll) { value ->
            if (checking !== movie) return@evaluateJavascript
            checking = null
            if (!live || view.url?.let(page::allowsNavigation) != true) return@evaluateJavascript
            val now = System.nanoTime()
            if (!movie.observe(MovieClock.read(value, observed), now)) {
                if (movie.selected()) movies.pending?.let { checkPlayer(view, it) }
                return@evaluateJavascript
            }
            val window = movie.bytes ?: return@evaluateJavascript
            if (now < movie.retryAt || !movie.decoding.compareAndSet(false, true)) return@evaluateJavascript
            val token = movie.generation
            RemoteWorker.CAST_SOUNDTRACK.executor.execute { decode(movie, window, token) }
        }
    }

    fun reset() {
        checking = null
        movies.reset()
    }

    fun close() {
        closed = true
        reset()
    }

    private fun decode(movie: ArchiveMovies.Movie, window: MovieWindow, token: Int) {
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
