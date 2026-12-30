/**
 * Exercises detection, silence, progress between replies, seek confirmation and item-bound controls on a fake
 * paired transport. JVM only, no network or persistence. JUnit reports wire or targeting mistakes.
 */
package app.lumoremote

import java.util.concurrent.CancellationException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LumoPlaybackTest {
    private val hub = TvInput("lumohub", "Lumo Hub", "", true, true)
    private val player = TvState(listOf(hub), null, "Lumo Player", null, "3/lumoplayer")
    private val peer = Endpoint("tv.invalid", 7345)
    private val commands = mutableListOf<JSONObject>()
    private var item = json(
        "state" to "plays",
        "kind" to "song",
        "id" to "1.2.3",
        "title" to "Track",
        "about" to "Artist",
        "position_ms" to 1250,
        "length_ms" to 92111,
        "seekable" to true,
        "previous" to true,
        "next" to true,
    )
    private val tv = Device(
        DeviceTransport { endpoint, method, path, body ->
            assertSame(peer, endpoint)
            assertEquals("/lumo/player", path)
            if (method == "GET") {
                assertNull(body)
                DeviceReply(json("ITEM" to item), "")
            } else {
                assertEquals("PUT", method)
                commands.add(checkNotNull(body))
                if (body.opt("id") != item.opt("id")) throw RemoteException("", "INVALID_PARAMETER")
                DeviceReply(json("ITEM" to item), "")
            }
        },
        peer,
    )

    @Test
    fun aMissingPlayResultRequiresTheChosenKindAndFullTitleToBePlayingOrPaused() {
        val row = LibraryRow("ab".repeat(16), "song", "Track", "", null, null, setOf("PLAY"))
        val request = LibraryPlayReceipt(row, 100L)
        assertFalse(request.matches(null))
        val track = checkNotNull(LumoPlayback.read(tv))
        assertTrue(request.matches(track))
        assertEquals(track.kind, track.seeking(8.0).kind)
        assertFalse(LibraryPlayReceipt(row.copy(kind = "chapter"), 100L).matches(track))
        assertFalse(LibraryPlayReceipt(row.copy(name = "Track 2"), 100L).matches(track))
        item.put("state", "paused")
        assertTrue(request.matches(LumoPlayback.read(tv)))
        for (state in listOf("waits", "opening", "idle")) {
            item.put("state", state)
            assertFalse(request.matches(LumoPlayback.read(tv)))
        }
    }

    @Test
    fun theHubIdAllowsDiscoveryEvenWhileTheSourceLabelIsStale() {
        val hdmi = TvInput("hdmi1", "HDMI-1", "Lumo Hub", true, true)
        val installed = hub.copy(selected = false)
        assertTrue(player.pollLumoPlayer)
        assertTrue(player.copy(playbackProfileId = "old").pollLumoPlayer)
        assertTrue(player.copy(foregroundApp = null).pollLumoPlayer)
        assertTrue(player.copy(inputs = listOf(hdmi, installed), foregroundApp = "8/hdmi1").pollLumoPlayer)
        assertFalse(player.copy(playbackKnown = false).pollLumoPlayer)
        for (inputs in listOf(
            emptyList(), listOf(hdmi), listOf(hub.copy(id = "cast")), listOf(hub.copy(id = "smartcast"), installed),
            listOf(hub.copy(enabled = false)), listOf(hub, hub),
        )) assertFalse(player.copy(inputs = inputs).pollLumoPlayer)
    }

    @Test
    fun onlyUnsupportedOrUnpairedTvsEndPolling() {
        assertEquals(1000L, nextLumoRead(0))
        assertEquals(680L, nextLumoRead(320))
        assertEquals(150L, nextLumoRead(1900))
        for (code in listOf("BUSY", "BLOCKED", "FAILURE")) assertFalse(RemoteException("", code).endsLumoWatch())
        for (code in listOf(
            "URI_NOT_FOUND", "INVALID_PARAMETER", "NOT_SUPPORTED", "REQUIRES_PAIRING",
            "UNAUTHORIZED", "AUTH_TOKEN_INVALID",
        )) {
            assertTrue(RemoteException("", code).endsLumoWatch())
        }
        assertFalse(java.io.IOException().endsLumoWatch())
    }

    @Test
    fun oneLostAnswerKeepsTheItemAndTheNextReplyRenewsIt() {
        val watch = LumoWatch()
        val playing = checkNotNull(LumoPlayback.read(tv))
        assertNull(watch.frame(0))
        watch.answer(playing, 100)
        assertEquals(1000L, watch.failed())
        assertEquals(LumoFrame(playing, 100, true, 1), watch.frame(2099))
        assertEquals(LumoFrame(playing, 100, false, 6000), watch.frame(2100))
        watch.answer(playing, 2250)
        assertEquals(LumoFrame(playing, 2250, true, 2000), watch.frame(2250))
    }

    @Test
    fun eightSecondsWithoutAnAnswerClearTheItemEvenWithAReadInFlight() {
        val watch = LumoWatch()
        val playing = checkNotNull(LumoPlayback.read(tv))
        watch.answer(playing, 500)
        assertEquals(LumoFrame(playing, 500, false, 1), watch.frame(8499))
        assertNull(watch.frame(8500))
        watch.seek(10.0)
        assertNull(watch.frame(9000))
    }

    @Test
    fun aSlowSeekHoldsItsTargetWithoutRenewingControlUntilTheAnswer() {
        val watch = LumoWatch()
        val playing = checkNotNull(LumoPlayback.read(tv))
        watch.answer(playing, 100)
        watch.seek(43.125)
        val pending = checkNotNull(watch.frame(3200))
        assertFalse(pending.enabled)
        assertEquals(100L, pending.observedAt)
        assertEquals(4900L, pending.delay)
        assertTrue(pending.item.waiting)
        assertEquals(43.125, pending.item.session.position, 0.0)
        item.put("position_ms", 43125)
        val confirmed = checkNotNull(playing.send(tv, LumoAction.SEEK, 43.125))
        watch.answer(confirmed, 3200)
        assertEquals(LumoFrame(confirmed, 3200, true, 2000), watch.frame(3200))
        assertFalse(confirmed.waiting)
        assertEquals(43.125, confirmed.session.position, 0.0)
    }

    @Test
    fun answersResetBackoffAndIdleHidesControlsImmediately() {
        val watch = LumoWatch()
        val delays = listOf(1000L, 1000L, 4000L, 4000L)
        assertEquals(delays, List(4) { watch.failed() })
        watch.answer(LumoPlayback.read(tv), 12000)
        assertNotNull(watch.frame(12000))
        assertEquals(delays, List(4) { watch.failed() })
        watch.answer(null, 12500)
        assertNull(watch.frame(12500))
        assertEquals(delays, List(4) { watch.failed() })
    }

    @Test
    fun clockAdvancesWithoutAReplyAndStopsForPauseBufferingAndEnd() {
        fun after(ms: Long): Double {
            val current = checkNotNull(LumoPlayback.read(tv))
            return current.session.positionAfter(ms, current.waiting)
        }
        assertEquals(1.5, after(250), 0.0)
        assertEquals(2.75, after(1500), 0.0)
        item.put("position_ms", 91900)
        assertEquals(92.111, after(500), 0.0)
        item.put("length_ms", JSONObject.NULL)
        assertEquals(92.4, after(500), 0.0)
        assertFalse(checkNotNull(LumoPlayback.read(tv)).session.canSeek)
        for (state in listOf("paused", "waits", "opening")) {
            item.put("state", state)
            assertEquals(91.9, after(1500), 0.0)
        }
    }

    @Test
    fun theSliderHoldsTheWireTargetUntilTheTvReportsItsPosition() {
        val current = checkNotNull(LumoPlayback.read(tv))
        val request = 73.2539
        val preview = current.seeking(request)
        assertFalse(preview.session.canSeek)
        assertEquals(73.254, preview.session.positionAfter(900, preview.waiting), 0.0)
        assertEquals(0.0, current.seeking(-15.0).session.position, 0.0)
        assertEquals(92.111, current.seeking(110.0).session.position, 0.0)
        item.put("state", "opening").put("position_ms", 73254)
        val opening = checkNotNull(current.send(tv, LumoAction.SEEK, request))
        assertEquals(73254L, commands.single().getLong("position_ms"))
        assertEquals(preview.session.position, opening.session.positionAfter(250, opening.waiting), 0.0)
        item.put("state", "plays")
        val confirmed = checkNotNull(LumoPlayback.read(tv))
        assertEquals(73.754, confirmed.session.positionAfter(500, confirmed.waiting), 0.0)
        item = json("state" to "idle", "id" to current.session.id)
        assertNull(confirmed.send(tv, LumoAction.STOP))
    }

    @Test
    fun everyKindUsesTheSameTimeUnitsAndTransientMetadata() {
        for (kind in listOf("song", "film", "video", "chapter")) {
            item.put("kind", kind)
            val current = checkNotNull(LumoPlayback.read(tv))
            val session = current.session
            assertEquals("Track", session.title)
            assertEquals("Artist", session.subtitle)
            assertEquals("1.2.3", session.itemId)
            assertEquals("", session.profileId)
            assertEquals(1.25, session.position, 0.0)
            assertEquals(92.111, session.duration, 0.0)
            assertFalse(current.waiting)
            assertFalse(session.paused)
            assertTrue(session.canSeek && current.previous && current.next)
        }
        item.put("state", "paused").put("length_ms", JSONObject.NULL).put("seekable", false)
        val session = checkNotNull(LumoPlayback.read(tv)).session
        assertTrue(session.paused)
        assertFalse(session.canSeek)
        assertEquals(0.0, session.duration, 0.0)
        assertEquals(1.25, session.position, 0.0)
    }

    @Test
    fun everyCommandNamesTheObservedItemAndOnlySeekIncludesAnAbsolutePosition() {
        val current = checkNotNull(LumoPlayback.read(tv))
        for (action in LumoAction.entries) {
            current.send(tv, action, if (action == LumoAction.SEEK) 3.456 else null)
            val body = commands.last()
            assertEquals("1.2.3", body.getString("id"))
            assertEquals(action.name.lowercase(), body.getString("action"))
            if (action == LumoAction.SEEK) {
                assertEquals(3, body.length())
                assertEquals(3456L, body.getLong("position_ms"))
            } else assertEquals(2, body.length())
        }
        current.send(tv, LumoAction.SEEK, -8.75)
        assertEquals(0L, commands.last().getLong("position_ms"))
        current.send(tv, LumoAction.SEEK, 98.0)
        assertEquals(92111L, commands.last().getLong("position_ms"))
        assertThrows(IllegalArgumentException::class.java) { current.send(tv, LumoAction.SEEK, Double.NaN) }
        assertEquals(8, commands.size)
    }

    @Test
    fun openingAndWaitingAllowOnlyStopAndTheLastTrackCannotAdvance() {
        for (state in listOf("opening", "waits")) {
            item.put("state", state)
            val loading = checkNotNull(LumoPlayback.read(tv))
            assertTrue(loading.waiting)
            assertFalse(loading.session.canSeek || loading.previous || loading.next)
            for (action in LumoAction.entries - LumoAction.STOP) {
                assertThrows(IllegalArgumentException::class.java) { loading.send(tv, action, 1.0) }
            }
            loading.send(tv, LumoAction.STOP)
        }
        item.put("state", "plays").put("seekable", false).put("next", false).put("previous", false)
        val last = checkNotNull(LumoPlayback.read(tv))
        for (action in listOf(LumoAction.SEEK, LumoAction.NEXT, LumoAction.PREVIOUS)) {
            assertThrows(IllegalArgumentException::class.java) { last.send(tv, action, 1.0) }
        }
        assertEquals(2, commands.size)
    }

    @Test
    fun staleAndCancelledCommandsNeverRetryAgainstTheNextSong() {
        val previous = checkNotNull(LumoPlayback.read(tv))
        item.put("id", "1.2.4")
        assertThrows(RemoteException::class.java) { previous.send(tv, LumoAction.NEXT) }
        val next = checkNotNull(LumoPlayback.read(tv))
        assertNotEquals(previous.session.id, next.session.id)
        val closed = tv.whileActive { false }
        assertThrows(CancellationException::class.java) { next.send(closed, LumoAction.STOP) }
        assertThrows(CancellationException::class.java) { LumoPlayback.read(closed) }
        assertEquals("1.2.3", commands.single().getString("id"))
    }

    @Test
    fun malformedOrIdleReportsOfferNoTransport() {
        val good = item
        for ((key, value) in listOf(
            "id" to "1..3", "id" to "1.2.3/other", "id" to "1.2." + "3".repeat(21),
            "state" to "stopped", "kind" to "unknown", "position_ms" to -1, "position_ms" to 1.5,
            "length_ms" to "30", "title" to "t".repeat(65), "about" to 7,
            "previous" to "true", "next" to 0, "seekable" to 1,
        )) {
            item = good.copyJson().put(key, value)
            assertNull(key, LumoPlayback.read(tv))
        }
        item = good.copyJson().put("title", "🎵".repeat(64))
        assertNotNull(LumoPlayback.read(tv))
        item = json("state" to "idle")
        assertNull(LumoPlayback.read(tv))
        assertTrue(commands.isEmpty())
    }
}
