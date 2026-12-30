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
        LibraryOp.SEARCH -> visit.begin(op, 100, home + source.fromStart("Film"))
        else -> visit.begin(op, 100, home, film, page)
    }

    @Test
    fun pullRefreshReplacesPaginationWithTheSameFolderOrSearchAtZero() {
        val mark = LibraryBookmark(LibraryViewport(22, 25, 23, 10), mapOf(0 to 0, 20 to 29), 40)
        for (op in listOf(LibraryOp.LIST, LibraryOp.SEARCH)) {
            visit.reset(ready)
            val folder = if (op == LibraryOp.SEARCH) source.fromStart("Artist") else source
            val scrolled = folder.copy(bookmark = mark)
            val old = checkNotNull(visit.begin(op, 0, home + scrolled))
            assertEquals(29, old.request.offset)
            val refresh = checkNotNull(visit.begin(op, 1, home + scrolled.fromStart()))
            assertEquals(old.request.copy(seq = old.request.seq + 1, offset = 0), refresh.request)
            assertEquals(home + folder, refresh.destination)
        }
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
        assertNull(visit.begin(LibraryOp.SEARCH, 150, lost.destination, bluetooth = true))
        assertEquals(search.request.seq, visit.poll(lost).request.seq)
        visit.reset()
        org.junit.Assert.assertThrows(IllegalStateException::class.java) { visit.poll(lost) }
    }

    @Test
    fun aDisconnectedChildDoesNotTurnItsParentSearchIntoAnUnfilteredListAtTheWrongOffset() {
        visit.reset(ready)
        val folder = LibraryLocation("ab".repeat(16), "Album")
        val path = home + source + source.fromStart("Song") + folder
        val job = checkNotNull(visit.begin(LibraryOp.LIST, 100, path))
        val lost = visit.disconnect(job)
        assertEquals(home + source.copy(label = "") + folder.copy(label = ""), lost.destination)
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
        assertEquals(LibraryRequest(ready.visit, 43, LibraryOp.LIST, "ROOT", limit = 20), root.request)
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
    fun playPollsTwiceAt250msThenEverySecondWithoutSpendingAnotherSequence() {
        visit.reset(ready)
        val sent = checkNotNull(begin(LibraryOp.PLAY))
        val start = sent.started
        assertEquals(250L, sent.waitMs(start))
        assertEquals(250L, sent.waitMs(start + 29_750))
        assertNull(sent.waitMs(start + 29_751))
        val poll = visit.poll(sent)
        assertEquals(sent.copy(polls = 1), poll)
        assertEquals(250L, poll.waitMs(start + 250))
        val next = visit.poll(poll)
        assertEquals(sent.copy(polls = 2), next)
        assertEquals(1_000L, next.waitMs(start + 500))
        assertEquals(1_000L, next.waitMs(start + 29_000))
        assertNull(next.waitMs(start + 29_001))
        assertNull(next.waitMs(start + 30_000))
        assertEquals(42L, visit.access?.next)
    }

    @Test
    fun onlyPlayGetsAcceleratedPolls() {
        for (op in LibraryOp.entries - LibraryOp.PLAY) {
            visit.reset(if (op == LibraryOp.ASK) ready.copy(state = LibraryState.ALLOW_ON_TV) else ready)
            val sent = checkNotNull(begin(op))
            assertEquals(500L, sent.waitMs(sent.started))
            assertEquals(500L, sent.waitMs(sent.started + 29_500))
            assertNull(sent.waitMs(sent.started + 29_501))
            val poll = visit.poll(sent)
            assertEquals(1_000L, poll.waitMs(sent.started + 500))
            assertEquals(1_000L, visit.poll(poll).waitMs(sent.started + 1500))
        }
    }

    @Test
    fun aFinalPlayRefusalOnAPollAfterLossIsNeverUncertain() {
        visit.reset(ready)
        val first = checkNotNull(begin(LibraryOp.PLAY))
        val lost = visit.disconnect(first)
        assertEquals(250L, lost.waitMs(first.started))
        val poll = visit.poll(lost)
        assertEquals(250L, poll.waitMs(first.started + 250))
        for (reply in listOf(LibraryPlayFailure.BUSY, LibraryPlayFailure.UNAVAILABLE, LibraryStarted("1.2.3"))) {
            assertFalse(poll.needsPlayback(reply))
            assertFalse(poll.needsNewVisit(reply))
        }
        assertTrue(poll.needsPlayback(LibraryState.STALE))
        assertTrue(poll.needsPlayback(LibraryState.CLOSED))
        assertFalse(poll.needsPlayback(LibraryState.ALLOW_ON_TV))
        assertFalse(poll.needsNewVisit(LibraryState.ALLOW_ON_TV))
        assertEquals(first.request.seq, poll.request.seq)
        assertEquals(42L, visit.access?.next)
    }

    @Test
    fun anOfflinePlayUsesTheOriginalDeadlineEvenIfThePollCallbackRunsLate() {
        visit.reset(ready)
        val sent = checkNotNull(begin(LibraryOp.PLAY))
        val receipt = checkNotNull(sent.play)
        assertTrue(sent.destination.isEmpty())
        assertEquals(30_000L, receipt.remaining(sent.started))
        assertEquals(LibraryRead.PLAYBACK, sent.nextRead(sent.started + 30_000))
        val poll = visit.poll(visit.disconnect(sent))
        assertSame(receipt, poll.play)
        assertEquals(LibraryRead.RESULT, poll.nextRead(sent.started + 29_999))
        assertEquals(1L, receipt.remaining(sent.started + 29_999))
        assertEquals(LibraryRead.PROBE, poll.nextRead(sent.started + 30_000))
        assertEquals(0L, receipt.remaining(sent.started + 31_000))
        assertEquals(LibraryRead.PROBE, poll.nextRead(sent.started + 31_000))
        val again = visit.disconnect(poll)
        assertSame(receipt, again.play)
        assertEquals(LibraryRead.PROBE, again.nextRead(sent.started + 45_000))
    }

    @Test
    fun aDroppedPageCanOnlyReopenAListWithAReachableParent() {
        visit.reset(ready)
        val normal = checkNotNull(begin(LibraryOp.LIST))
        assertFalse(normal.needsNewVisit(page))
        val detached = visit.disconnect(normal)
        assertFalse(detached.needsNewVisit(page))
        assertTrue(detached.needsNewVisit(LibraryState.STALE))
        val search = visit.disconnect(checkNotNull(begin(LibraryOp.SEARCH)))
        assertTrue(search.needsNewVisit(page))
        assertEquals(LibraryRead.RESULT, search.nextRead(search.started + 29_999))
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
            assertEquals(LibraryRequest(other.visit, 1, LibraryOp.LIST, "ROOT", limit = 20), root.request)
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
    fun interruptedListAndSearchKeepTheirOffsetButGetASmallNewRequestOnBluetooth() {
        for (op in listOf(LibraryOp.LIST, LibraryOp.SEARCH)) {
            visit.reset(ready)
            val location = if (op == LibraryOp.LIST) source else source.fromStart("Song")
            val cursor = LibraryCursor(300, 300)
            val first = checkNotNull(visit.begin(op, 50, home + location, continuation = cursor))
            assertTrue(first.wide)
            visit.reset(ready.copy(next = 42))
            val next = checkNotNull(visit.begin(op, 100, first.destination, continuation = cursor, bluetooth = true))
            assertEquals(first.request.copy(seq = 42, limit = 8), next.request)
            assertFalse(next.wide)
        }
    }

    @Test
    fun anExpiredFolderReturnsToItsParentOnceAndALostPageRetainsNoTitles() {
        visit.reset(ready)
        val folder = checkNotNull(visit.begin(LibraryOp.LIST, 10, home + source))
        assertEquals(home, folder.restore())
        val lost = visit.disconnect(folder)
        assertTrue(lost.destination.all { it.label.isEmpty() && it.query.isEmpty() })
        assertNull(lost.restore())
        val refreshed = checkNotNull(visit.begin(LibraryOp.LIST, 30, home, refreshed = true))
        assertNull(refreshed.restore())
        val title = checkNotNull(begin(LibraryOp.TITLE))
        assertEquals(title.destination, title.restore())
    }

    @Test
    fun searchesRequireAQueryableSourceAndAValidTermAndRefreshTheSameOffset() {
        visit.reset(ready)
        assertNull(visit.begin(LibraryOp.SEARCH, 0, home + source.copy(searchable = false).fromStart("Film")))
        for (term in listOf("", "  \n", "x".repeat(129))) {
            assertNull(visit.begin(LibraryOp.SEARCH, 0, home + source.fromStart(term)))
        }
        val spot = LibraryBookmark(LibraryViewport(3, 4), mapOf(0 to 0, 3 to 3))
        val location = source.fromStart("Film").copy(bookmark = spot)
        val destination = home + location
        val search = checkNotNull(visit.begin(LibraryOp.SEARCH, 0, destination, refreshed = true))
        assertEquals(LibraryRequest(ready.visit, 41, LibraryOp.SEARCH, source.ref, 3, 20, "Film"), search.request)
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
