/**
 * Exercises the library's single playback check and user decision against an in-memory TV.
 * Synchronous JVM tests, no devices, persisted data or real time. Extra commands fail the test.
 */
package app.lumoremote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LibraryPlayTest {
    private val row = LibraryRow("ab".repeat(16), "film", "New", "", null, 1000, setOf("PLAY", "RESUME"))
    private val starts = mutableListOf<Pair<LibraryRow, Boolean>>()
    private val play = LibraryPlay { selected, resume -> starts += selected to resume }
    private var item = json("state" to "idle")
    private var checks = 0
    private val tv = Device(
        DeviceTransport { _, method, path, body ->
            assertEquals("GET", method)
            assertEquals("/lumo/player", path)
            assertNull(body)
            checks++
            DeviceReply(json("ITEM" to item), "")
        },
        Endpoint("tv.invalid", 7345),
    )

    private fun tap(resume: Boolean = false) {
        val tap = checkNotNull(play.begin(row, resume))
        play.checked(tap, LumoPlayback.replacementWarning(tv))
    }

    @Test
    fun currentFilmOrPausedVideoCanBeCancelledWithoutAnyCommand() {
        for (kind in listOf("film", "video")) for (state in listOf("plays", "paused")) {
            item = json("state" to state, "kind" to kind, "title" to "Old\n title")
            tap()
            assertEquals("Old title", play.question?.title)
            assertTrue(play.busy)
            assertNull(play.begin(row, true))
            play.cancel()
            play.confirm()
            assertNull(play.question)
            assertFalse(play.busy)
            assertTrue(starts.isEmpty())
        }
        assertEquals(4, checks)
    }

    @Test
    fun idleMusicBooksAndPhotosProceedImmediately() {
        tap()
        for (kind in listOf("song", "chapter", "photo")) {
            item = json("state" to "plays", "kind" to kind)
            tap()
            assertFalse(play.busy)
            assertNull(play.question)
        }
        assertEquals(List(4) { row to false }, starts)
    }

    @Test
    fun unknownStateAndFailedChecksRequireExplicitApprovalWithoutATitle() {
        for (reply in listOf(JSONObject(), json("state" to "future"), json("state" to "plays", "kind" to "video"))) {
            item = reply
            tap()
            assertNull(checkNotNull(play.question).title)
            play.cancel()
        }
        val tap = checkNotNull(play.begin(row, false))
        play.checked(tap, PlaybackWarning())
        play.checked(tap, null)
        assertTrue(starts.isEmpty())
        assertNull(checkNotNull(play.question).title)
        play.confirm()
        assertEquals(listOf(row to false), starts)
    }

    @Test
    fun filmEndingDuringTheQuestionStillResumesOnceWithoutCheckingOrStoppingAgain() {
        item = json("state" to "plays", "kind" to "film", "title" to "Earlier")
        tap(resume = true)
        assertEquals("Earlier", play.question?.title)
        item = json("state" to "idle")
        play.confirm()
        play.confirm()
        assertEquals(1, checks)
        assertEquals(listOf(row to true), starts)
        assertFalse(play.busy)
    }

    @Test
    fun leavingOrLosingAccessDiscardsTheCheckEvenIfTheSameItemIsSelectedAgain() {
        val first = checkNotNull(play.begin(row, false))
        play.cancel()
        val second = checkNotNull(play.begin(row, true))
        play.checked(first, null)
        play.confirm()
        assertTrue(starts.isEmpty())
        play.checked(second, null)
        assertEquals(listOf(row to true), starts)
    }
}
