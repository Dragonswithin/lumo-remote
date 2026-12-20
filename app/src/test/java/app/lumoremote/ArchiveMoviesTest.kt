/**
 * Interleaves public movie ranges with synthetic main-player readings on the JUnit thread. Uses
 * only memory, without a WebView, decoder or network. Stale promotion or misplaced bytes fail.
 */
package app.lumoremote

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class ArchiveMoviesTest {
    private var live = true
    private val movies = ArchiveMovies { live }
    private val now = 1_000_000_000L
    private val size = 128L * 1024 * 1024
    private val sample = ByteArray(1)

    private fun url(name: String) = URI("https://archive.org/download/example/$name.mp4")

    private fun request(name: String) = checkNotNull(movies.request(url(name)))

    private fun range(movie: ArchiveMovies.Movie, position: Long, value: Int) {
        val data = byteArrayOf(value.toByte()).inputStream()
        var closed = 0
        MovieInput(data, position, 1, movie.window(size), { live }) { closed++ }.use {
            assertEquals(value, it.read())
            assertEquals(-1, it.read())
        }
        assertEquals(1, closed)
    }

    private fun expect(window: MovieWindow, position: Long, value: Int) {
        assertEquals(1, window.read(position, sample, 0, 1) { true })
        assertEquals(value, sample[0].toInt())
    }

    @Test
    fun aPreloadAndASeekDoNotReplaceTheCurrentMovieWithoutAMatchingClock() {
        val a = request("first")
        range(a, 0, 41)
        val clock = MovieClock(0, now, 800)
        assertTrue(a.observe(clock, now))
        val window = checkNotNull(a.bytes)
        val b = request("second")
        range(b, 0, 42)
        assertSame(a, movies.current)
        assertSame(b, movies.pending)
        assertTrue(a.selected())
        assertFalse(b.selected())
        assertFalse(b.observe(clock, now))
        assertEquals(0, a.generation)
        range(request("first"), 45_000, 43)
        assertSame(a, request("first"))
        assertSame(b, request("second"))
        assertNull(a.window(size + 1))
        assertTrue(a.observe(MovieClock(9_000_000, now + 1000, 700), now + 1000))
        assertEquals(1, a.generation)
        expect(window, 0, 41)
        expect(window, 45_000, 43)
        assertFalse(a.observe(null, now + 2000))
        assertFalse(b.observe(null, now + 2000))
        assertFalse(b.observe(clock, now + 500_000_000))
        assertSame(a, movies.current)
        assertTrue(b.observe(clock, now + 3000))
        assertSame(b, movies.current)
        assertNull(movies.pending)
        assertFalse(a.selected())
        assertNull(a.window(size))
        assertEquals(-1, window.read(0, sample, 0, 1) { true })
        expect(checkNotNull(b.bytes), 0, 42)
    }

    @Test
    fun newerPreloadAndNavigationDiscardLateCallbacksAndRanges() {
        val a = request("a")
        val b = request("b")
        val retired = checkNotNull(b.window(size))
        val c = request("c")
        assertFalse(b.observe(MovieClock(0, now, 200), now))
        assertNull(b.window(size))
        assertEquals(-1, retired.read(0, sample, 0, 1) { true })
        assertSame(a, movies.current)
        assertSame(c, movies.pending)
        movies.reset()
        assertNull(movies.current)
        assertNull(movies.pending)
        assertFalse(c.observe(MovieClock(0, now, 200), now))
        assertNull(a.window(size))
        live = false
        assertNull(movies.request(url("d")))
    }

    @Test
    fun preloadBytesRotateInASmallerWindowAndGrowOnlyAfterPromotion() {
        request("a")
        val b = request("b")
        val bytes = checkNotNull(b.window(size))
        val data = ByteArray(32768) { 37 }
        fun append(i: Int) = bytes.append(i.toLong() * data.size, data, 0, data.size)
        for (i in 0..200) append(i)
        expect(bytes, 0, 37)
        assertEquals(-1, bytes.read(10L * data.size, sample, 0, 1) { true })
        expect(bytes, 200L * data.size, 37)
        assertTrue(b.observe(MovieClock(0, now, 250), now))
        for (i in 201..500) append(i)
        expect(bytes, 200L * data.size, 37)
        expect(bytes, 500L * data.size, 37)
    }
}
