/**
 * Checks the in-memory Player visit, page history, polling deadlines and visible artwork on
 * the JVM. Uses explicit times with no waits, storage or network. JUnit reports broken invariants.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class LibraryVisitTest {
    private val visit = LibraryVisit()
    private val ready = LibraryAccess(LibraryState.READY, "ab".repeat(16), 41)
    private val source = LibraryLocation("cd".repeat(16), "Source", searchable = true)
    private val home = listOf(LibraryLocation())
    private val film = LibraryRow(
        "12".repeat(16), "film", "Title", "", 120_000, 10_000, setOf("PLAY", "TITLE", "ART", "RESUME"),
    )
    private val page = LibraryPage("34".repeat(16), listOf(film), null)

    private fun begin(op: LibraryOp): LibraryJob? = when (op) {
        LibraryOp.ASK, LibraryOp.LIST -> visit.begin(op, 100, home)
        LibraryOp.SEARCH -> visit.begin(op, 100, home + source.search("Film"))
        else -> visit.begin(op, 100, home, film, page)
    }

    @Test
    fun unopenedAndClosedVisitsCannotAskOrBrowse() {
        assertEquals(5_000L, LIBRARY_RECHECK_MS)
        for (access in listOf(null, LibraryAccess(LibraryState.CLOSED))) {
            visit.reset(access)
            for (op in LibraryOp.entries) assertNull(begin(op))
            assertEquals(access, visit.access)
            assertNull(visit.job)
        }
    }

    @Test
    fun lostSearchKeepsOnlyPollDataAndCannotBeRevivedAfterLeaving() {
        visit.reset(ready)
        val search = checkNotNull(begin(LibraryOp.SEARCH))
        val lost = visit.disconnect(search)
        assertTrue(lost.lost)
        assertTrue(lost.destination.isEmpty())
        assertTrue(lost.request.query.isEmpty())
        assertEquals(search.request.seq, visit.poll(lost).request.seq)
        visit.reset()
        org.junit.Assert.assertThrows(IllegalStateException::class.java) { visit.poll(lost) }
    }

    @Test
    fun consentAllowsOnePendingAskAndNoAutomaticFollowUp() {
        val waiting = ready.copy(state = LibraryState.ALLOW_ON_TV)
        visit.reset(waiting)
        for (op in LibraryOp.entries - LibraryOp.ASK) assertNull(begin(op))
        val ask = checkNotNull(begin(LibraryOp.ASK))
        assertFalse(ask.replaceable)
        assertEquals(41L, ask.request.seq)
        for (op in LibraryOp.entries) assertNull(begin(op))
        assertSame(ask, visit.job)
        visit.finish()
        assertNull(visit.job)
        assertEquals(waiting.copy(next = 42), visit.access)
        assertNull(begin(LibraryOp.LIST))
        assertEquals(42L, checkNotNull(begin(LibraryOp.ASK)).request.seq)
        visit.reset(ready.copy(next = 43))
        assertNull(begin(LibraryOp.ASK))
        val root = checkNotNull(begin(LibraryOp.LIST))
        assertEquals(LibraryRequest(ready.visit, 43, LibraryOp.LIST, "ROOT", limit = 8), root.request)
    }

    @Test
    fun foregroundWorkSupersedesReadsAndPicturesEvenDuringPolling() {
        for (old in listOf(LibraryOp.LIST, LibraryOp.SEARCH, LibraryOp.TITLE, LibraryOp.ART)) {
            for (new in listOf(LibraryOp.LIST, LibraryOp.SEARCH, LibraryOp.TITLE, LibraryOp.PLAY)) {
                visit.reset(ready)
                val pending = visit.poll(checkNotNull(begin(old)))
                assertTrue(pending.replaceable)
                assertEquals(old == LibraryOp.ART, pending.art)
                assertNull(begin(LibraryOp.ART))
                assertSame(pending, visit.job)
                val replacement = checkNotNull(begin(new))
                assertSame(replacement, visit.job)
                assertEquals(new, replacement.op)
                assertEquals(42L, replacement.request.seq)
                assertFalse(replacement.poll)
                assertEquals(43L, visit.access?.next)
            }
        }
    }

    @Test
    fun playBindsTheListAndNoActionCanReplaceOrRepeatIt() {
        visit.reset(ready)
        val play = checkNotNull(visit.begin(LibraryOp.PLAY, 100, home, film, page, resume = true))
        val expected = LibraryRequest(ready.visit, 41, LibraryOp.PLAY, film.ref, list = page.list, resume = true)
        assertEquals(expected, play.request)
        assertFalse(play.replaceable)
        for (op in LibraryOp.entries) assertNull(begin(op))
        val pending = visit.poll(play)
        for (op in LibraryOp.entries) assertNull(begin(op))
        assertSame(pending, visit.job)
        assertEquals(42L, visit.access?.next)
        visit.finish()
        val start = checkNotNull(begin(LibraryOp.PLAY))
        assertEquals(play.request.copy(seq = 42, resume = false), start.request)
    }

    @Test
    fun staleOrUnsupportedActionsLeaveThePreviousJobAndSequenceAlone() {
        visit.reset(ready)
        val reading = checkNotNull(begin(LibraryOp.LIST))
        val missing = page.copy(rows = emptyList())
        for (op in listOf(LibraryOp.TITLE, LibraryOp.PLAY)) {
            assertNull(visit.begin(op, 200, home, null, page))
            assertNull(visit.begin(op, 200, home, film, null))
            assertNull(visit.begin(op, 200, home, film, missing))
            assertNull(visit.begin(op, 200, home, film.copy(flags = emptySet()), page))
        }
        val startOnly = film.copy(flags = setOf("PLAY"))
        assertNull(visit.begin(LibraryOp.PLAY, 200, home, startOnly, page, resume = true))
        assertSame(reading, visit.job)
        visit.finish()
        assertNull(visit.begin(LibraryOp.ART, 200, home, film, missing))
        assertNull(visit.begin(LibraryOp.ART, 200, home, startOnly, page))
        assertEquals(42L, visit.access?.next)
    }

    @Test
    fun pollingKeepsTheOriginalClockAndRequestWithoutSpendingAnotherSequence() {
        visit.reset(ready)
        val sent = checkNotNull(begin(LibraryOp.PLAY))
        val start = sent.started
        assertEquals(500L, sent.waitMs(start))
        assertEquals(500L, sent.waitMs(start + 29_500))
        assertNull(sent.waitMs(start + 29_501))
        val poll = visit.poll(sent)
        assertEquals(sent.copy(poll = true), poll)
        assertEquals(1_000L, poll.waitMs(start + 500))
        val next = visit.poll(poll)
        assertEquals(poll, next)
        assertEquals(1_000L, next.waitMs(start + 29_000))
        assertNull(next.waitMs(start + 29_001))
        assertNull(next.waitMs(start + 30_000))
        assertEquals(42L, visit.access?.next)
    }

    @Test
    fun leavingOrLosingConsentCancelsWorkAndANewVisitUsesTheTvsSequence() {
        for (after in listOf(null, LibraryAccess(LibraryState.CLOSED), ready.copy(state = LibraryState.ALLOW_ON_TV))) {
            visit.reset(ready)
            visit.poll(checkNotNull(begin(LibraryOp.PLAY)))
            visit.reset(after)
            assertNull(visit.job)
            assertNull(begin(LibraryOp.LIST))
            assertNull(begin(LibraryOp.PLAY))
            val other = LibraryAccess(LibraryState.READY, "ef".repeat(16), 1)
            visit.reset(other)
            assertNull(visit.job)
            val root = checkNotNull(begin(LibraryOp.LIST))
            assertEquals(LibraryRequest(other.visit, 1, LibraryOp.LIST, "ROOT"), root.request)
        }
    }

    @Test
    fun sequenceNeverWrapsWithinAVisit() {
        visit.reset(ready.copy(next = 0))
        assertNull(begin(LibraryOp.LIST))
        visit.reset(ready.copy(next = 0xffff_ffffL))
        assertEquals(0xffff_ffffL, checkNotNull(begin(LibraryOp.TITLE)).request.seq)
        visit.finish()
        assertNull(begin(LibraryOp.LIST))
    }

    @Test
    fun previousUsesReportedPageStartsAndSearchBeginsANewHistory() {
        val middle = source.advance(3)
        val last = middle.advance(5)
        assertFalse(source.previous)
        assertTrue(last.previous)
        assertEquals(5, last.offset)
        assertEquals(middle, last.back())
        assertEquals(source, last.back().back())
        val search = last.search("Film")
        assertEquals(source.copy(query = "Film"), search)
        assertFalse(search.previous)
        assertEquals(search, search.advance(2).back())
    }

    @Test
    fun searchesRequireAQueryableSourceAndAValidTermAndRefreshTheSameOffset() {
        visit.reset(ready)
        assertNull(visit.begin(LibraryOp.SEARCH, 0, home + source.copy(searchable = false).search("Film")))
        for (term in listOf("", "  \n", "x".repeat(129))) {
            assertNull(visit.begin(LibraryOp.SEARCH, 0, home + source.search(term)))
        }
        val location = source.search("Film").advance(3)
        val destination = home + location
        val search = checkNotNull(visit.begin(LibraryOp.SEARCH, 0, destination, refreshed = true))
        assertEquals(LibraryRequest(ready.visit, 41, LibraryOp.SEARCH, source.ref, 3, 8, "Film"), search.request)
        assertEquals(destination, search.destination)
        assertTrue(search.refreshed)
    }

    @Test
    fun artworkRequiresContinuousVisibilityAndOnlyOneAttemptPerVisit() {
        val pictures = LibraryPictures()
        val a = film.ref
        val b = "56".repeat(16)
        pictures.visible(setOf(a), 100)
        pictures.visible(setOf(a, b), 200)
        assertNull(pictures.firstReady(399))
        assertEquals(a, pictures.firstReady(400))
        pictures.attempted(a)
        pictures.visible(setOf(a), 499)
        pictures.visible(setOf(a, b), 500)
        assertNull(pictures.firstReady(799))
        assertEquals(b, pictures.firstReady(800))
        pictures.attempted(b)
        pictures.visible(emptySet(), 900)
        pictures.visible(setOf(a, b), 1_000)
        assertNull(pictures.firstReady(2_000))
        pictures.clear()
        assertNull(pictures.firstReady(3_000))
        pictures.visible(setOf(a), 3_000)
        assertNull(pictures.firstReady(3_299))
        assertEquals(a, pictures.firstReady(3_300))
    }
}
