/**
 * Exercises the Lumo Hub status read synchronously against a fake worker transport.
 * Nothing is saved. Network or pairing errors must reach the caller.
 */
package app.lumoremote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LumoForegroundTest {
    private val hub = TvInput("lumohub", "Lumo Hub", "", true, true)
    private var reads = 0
    private var reply = JSONObject()
    private var failure: Exception? = null
    private val tv = Device(
        DeviceTransport { _, method, path, body ->
            reads++
            assertEquals("GET", method)
            assertEquals("/app/current", path)
            assertNull(body)
            failure?.let { throw it }
            DeviceReply(reply, "")
        },
        Endpoint("tv.invalid", 7345),
    )

    private fun state(namespace: Any, id: String, message: Any = JSONObject.NULL): TvState {
        val app = json("NAME_SPACE" to namespace, "APP_ID" to id, "MESSAGE" to message)
        reply = json("ITEM" to json("TYPE" to "T_APP_V1", "VALUE" to app))
        return checkNotNull(tv.hubState(listOf(hub)))
    }

    @Test
    fun presentedProgramsDoNotBecomeStockShortcutsOrPlaybackProfiles() {
        assertEquals("Lumo Hub", state(3, "lumohub").sourceLabel)
        val player = state(3, "lumoplayer")
        assertEquals("Lumo Player", player.sourceLabel)
        assertEquals("3/lumoplayer", player.foregroundApp)
        assertFalse(player.smartCast)
        assertNull(player.app)
        assertNull(player.playbackProfileId)
        assertEquals("Web · photos-2", state(4, "web.photos-2").sourceLabel)
        assertEquals("Lumo Hub · scores", state(3, "app.scores").sourceLabel)
        assertEquals(4, reads)
    }

    @Test
    fun theDesktopIsNamedButHasNoShortcutAndCannotBeOpened() {
        val desktop = state(4, "web.desktop")
        assertEquals("Desktop", desktop.sourceLabel)
        assertEquals("4/web.desktop", desktop.foregroundApp)
        assertTrue(desktop.showsDesktop)
        for (other in listOf(state(4, "web.photos"), state(3, "web.desktop"), state(3, "lumohub")))
            assertFalse(other.showsDesktop)
        assertNull(desktop.shortcut)
        assertFalse(isTvAppId("lumo:web.desktop"))
        assertThrows(IllegalStateException::class.java) { tv.openInstalled("lumo:web.desktop") { true } }
        assertEquals("One read for each state, no launch", 4, reads)
        state(4, "web.desktop")
        reply.getJSONObject("ITEM").put("NAME", "\u0007Pay here")
        assertEquals("Desktop", tv.hubState(listOf(hub))?.sourceLabel)
        assertEquals("Lumo Hub", state(3, "web.desktop").sourceLabel)
        // An ordinary web app keeps its shortcut.
        assertEquals("lumo:web.photos", state(4, "web.photos").shortcut)
    }

    @Test
    fun noReadOnStockConflictingDisabledOrUnselectedInputs() {
        for (id in listOf("hdmi1", "cast", "smartcast", "chromecast", "unknown")) {
            val input = hub.copy(id = id, customName = "Lumo Hub")
            assertNull(tv.hubState(listOf(input)))
            assertNull(tv.hubState(listOf(input, hub)))
        }
        assertNull(tv.hubState(listOf(hub.copy(enabled = false))))
        assertNull(tv.hubState(listOf(hub.copy(selected = false))))
        assertEquals(0, reads)
    }

    @Test
    fun overlaysOlderBuildsAndConflictingResultsKeepTheSource() {
        reply = json("ITEM" to json("TYPE" to "T_APP_V1", "VALUE" to JSONObject.NULL))
        assertEquals("Lumo Hub", tv.hubState(listOf(hub))?.sourceLabel)
        assertEquals("A menu over the desktop", false, tv.hubState(listOf(hub))?.showsDesktop)
        for (result in listOf(
            state(3, "web.photos"), state(8, "hdmi1"), state(3, "app.letters.1.2"),
            state(4, "web.screen"), state(4, "web.https://example.invalid"), state(0, "lumoplayer"),
            state("3", "lumoplayer"), state(4, "web.photos", "private"), state(4, "web." + "a".repeat(33)),
        )) {
            assertNull(result.foregroundApp)
            assertEquals("Lumo Hub", result.sourceLabel)
        }
        failure = RemoteException("", "URI_NOT_FOUND")
        assertEquals("Lumo Hub", tv.hubState(listOf(hub))?.sourceLabel)
        failure = RemoteException("", "REQUIRES_PAIRING")
        assertThrows(RemoteException::class.java) { tv.hubState(listOf(hub)) }
        failure = java.io.IOException()
        assertThrows(java.io.IOException::class.java) { tv.hubState(listOf(hub)) }
    }
}
