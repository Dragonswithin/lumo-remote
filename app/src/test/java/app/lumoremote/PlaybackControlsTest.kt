/**
 * Verifies TV keys, held seeks and Jellyfin command decisions in memory on the JVM. No I/O or
 * persisted state. JUnit reports stale targets, incorrect commands or an unintended fallback.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class PlaybackControlsTest {
    private val current =
        PlayingSession("session", "Movie", "", 5.0, 90.0, false, true, itemId = "item")
    private val cast = TvInput("cast", "SmartCast", "", enabled = true, selected = true)
    private val app = TvState(listOf(cast), "example", "Example", null, "5/1")

    @Test
    fun playbackIsBlockedUntilAConfirmedSessionOrExplicitTvChoice() {
        val page = app.copy(playbackProfileId = "movies")
        val session = current.copy(profileId = "movies")
        fun allowed(
            tv: TvState? = page,
            video: PlayingSession? = null,
            preferTv: Boolean = false,
            checking: Boolean = false,
            problem: String? = null,
        ) = playbackReady(tv, "movies", video, preferTv, checking, problem)
        assertFalse(allowed())
        assertFalse(allowed(checking = true))
        assertFalse(allowed(null, session))
        assertFalse(allowed(page.copy(playbackKnown = false), session))
        assertFalse(allowed(video = session, checking = true))
        assertFalse(allowed(video = session, problem = "Waiting"))
        assertFalse(allowed(video = session.copy(profileId = "other")))
        assertTrue(allowed(video = session))
        assertTrue(allowed(preferTv = true))
        assertFalse(playbackReady(app.copy(playbackKnown = false), null, null, false, false, null))
        assertTrue(playbackReady(app, null, null, false, false, null))
        val shared = app.copy(ambiguousPlayer = true)
        assertFalse(playbackReady(shared, null, null, false, false, null))
        assertTrue(playbackReady(shared, null, null, true, false, null))
    }

    @Test
    fun onlyAnUnambiguousSmartCastInputCanShowPlaybackEvenWithAStaleApp() {
        val hdmi = TvInput("hdmi1", "HDMI-1", "SmartCast", enabled = true, selected = true)
        assertTrue(app.smartCast)
        assertTrue(app.copy(inputs = listOf(cast.copy(id = "SmartCast"))).smartCast)
        assertTrue(app.copy(app = null, foregroundApp = null).smartCast)
        for (inputs in
            listOf(
                emptyList(),
                listOf(hdmi),
                listOf(cast, hdmi),
                listOf(cast.copy(selected = false)),
                listOf(cast.copy(enabled = false)),
                listOf(cast.copy(id = "tuner")),
                listOf(cast.copy(id = "airplay")),
            )) {
            val state = app.copy(inputs = inputs)
            assertFalse(state.smartCast)
        }
        assertFalse(app.copy(inputs = emptyList()).hasInputs)
        assertTrue(app.copy(inputs = listOf(hdmi)).hasInputs)
    }

    @Test
    fun onlyExplicitPlayOrPauseChangesTheToggleDuringSeeking() {
        for (showPause in listOf(false, true)) {
            assertTrue(showPauseAfterKey(showPause, "play"))
            assertFalse(showPauseAfterKey(showPause, "pause"))
            for (key in listOf("seek-forward", "seek-back", "volume-up", "ok")) {
                assertEquals(showPause, showPauseAfterKey(showPause, key))
            }
            for (key in listOf("back", "home", "exit")) {
                assertFalse(showPauseAfterKey(showPause, key))
            }
        }
    }

    @Test
    fun aSlowTvNeverAccumulatesRepeats() {
        val hold = SeekHold()
        assertTrue(hold.begin())
        repeat(5) { assertFalse(hold.begin()) }
        hold.complete()
        assertTrue(hold.begin())
    }

    @Test
    fun releaseBeforeTheReplyPreventsLateRepeats() {
        val hold = SeekHold()
        assertTrue(hold.begin())
        hold.cancel()
        assertFalse(hold.active)
        hold.complete()
        assertFalse(hold.begin())
        val next = SeekHold()
        assertTrue(next.begin())
        assertFalse(hold.active)
    }

    @Test
    fun toggleUsesTheLatestServerStateRatherThanTheLastScreenUpdate() {
        val pause = PlayerCommand.Toggle.prepare(current, current)
        assertEquals("PlayPause", pause.path)
        val paused = current.copy(paused = true)
        assertEquals(paused, pause.next)
        val resume = PlayerCommand.Toggle.prepare(paused, current)
        assertEquals("PlayPause", resume.path)
        assertEquals(current, resume.next)
    }

    @Test
    fun stoppingEvenANonSeekableVideoReturnsToIdleWithoutALostPlayer() {
        for (paused in listOf(false, true)) {
            val stop =
                PlayerCommand.Stop.prepare(current.copy(paused = paused, canSeek = false), current)
            assertEquals("Stop", stop.path)
            assertNull(stop.next)
            assertNull(playbackProblem(stop.next, PlayerRead("Example", null)))
            assertNull(playbackProblem(stop.next, PlayerRead("Example", current.copy(id = "new"))))
        }
    }

    @Test
    fun onlyAnOldReportOfTheStoppedItemWaitsAndTheWaitIsBounded() {
        val video = current.copy(profileId = "server")
        val stop = StoppingVideo(video, 100)
        assertTrue(stop.waitingFor(video.copy(paused = true), 1200))
        assertFalse(stop.waitingFor(null, 150))
        assertFalse(stop.waitingFor(video.copy(itemId = "next"), 200))
        assertFalse(stop.waitingFor(video.copy(id = "another"), 250))
        assertFalse(stop.waitingFor(video.copy(profileId = "other"), 300))
        assertFalse(stop.waitingFor(video, 4100))
    }

    @Test
    fun noCommandIsSentToAReplacementPlayerOrEpisode() {
        val expected = current.copy(serverName = "Example", profileId = "profile")
        for (new in listOf(current.copy(id = "elsewhere"), current.copy(itemId = "other"))) {
            for (command in
                listOf(PlayerCommand.Toggle, PlayerCommand.Stop, PlayerCommand.Seek(10.0))) {
                assertThrows(IllegalArgumentException::class.java) {
                    command.prepare(new, expected)
                }
            }
        }
    }

    @Test
    fun seekIsValidatedClampedAndSentInTicks() {
        for ((requested, result) in listOf(-4.0 to 0.0, 12.5 to 12.5, 91.0 to 90.0)) {
            val request = PlayerCommand.Seek(requested).prepare(current, current)
            assertEquals("Seek?seekPositionTicks=${(result * 10_000_000).toLong()}", request.path)
            assertEquals(current.copy(position = result), request.next)
        }
        val live = current.copy(duration = 0.0)
        assertEquals(
            "Seek?seekPositionTicks=150000000",
            PlayerCommand.Seek(15.0).prepare(live, current).path,
        )
        for (position in listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) {
                PlayerCommand.Seek(position).prepare(current, current)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            PlayerCommand.Seek(2.0).prepare(current.copy(canSeek = false), current)
        }
    }
}
