/**
 * Checks app picker pins, routing, sound consent and cancellation on the JVM. Uses only in-memory
 * records, with no Android prompts, stored grants or receiver I/O. JUnit reports stale sessions.
 */
package app.lumoremote

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class AppCastTest {
    private val blank = ShortcutList(emptyList(), emptyList())
    private val tv = RemoteDevice("one", "tv", "display", "TV", false, null, null)

    @Test
    fun androidBefore17HidesThePickerAndItsPinWithoutRemovingTheSavedPin() {
        assertTrue(appCastAvailable(APP_CAST_API))
        assertFalse(appCastAvailable(APP_CAST_API - 1))
        val saved = blank.toggled(CAST_APP_ID, "Watch together").toggled("42", "Films")
        assertEquals(listOf("42"), saved.remotePins(true, appCast = false).map { it.value.app })
        assertEquals(saved.pins, saved.remotePins(true).map { it.value })
        assertEquals(listOf(CAST_APP_ID, "42"), saved.pins.map { it.app })
    }

    @Test
    fun optionalPickerPinRoundTripsOnJustOneTvAndNeverBecomesAHomeAppOrWebsite() {
        val devices = JSONArray()
        for (id in listOf("one", "two")) {
            devices.put(json("kind" to "tv", "id" to id, "shortcuts" to JSONArray()))
        }
        val state = json("selected" to "one", "devices" to devices)
        assertEquals(blank, shortcuts(state))
        val label = "Watch together"
        val expected = blank.toggled(CAST_APP_ID, label)
        saveShortcuts(state, expected, emptySet())
        val stored = shortcuts(state.copyJson())
        assertEquals(expected, stored)
        assertEquals(ShortcutDestination.CAST, stored.destination(CAST_APP_ID))
        assertEquals(guidance(R.string.cast_app_action, label), stored.openLabel(CAST_APP_ID, label))
        assertNull(stored.phoneUrl(CAST_APP_ID))
        assertEquals(stored.pins, stored.remotePins(true).map { it.value })
        assertTrue(stored.remotePins(false).isEmpty())
        assertTrue(launchable(emptyMap(), state).isEmpty())
        assertEquals("", state.homeApp())
        assertThrows(IllegalArgumentException::class.java) { TvPage.from(stored, CAST_APP_ID) }
        state.put("selected", "two")
        assertEquals(blank, shortcuts(state))
        state.put("selected", "one")
        assertEquals(blank, saveShortcuts(state, stored.toggled(CAST_APP_ID, label), emptySet()))
        assertThrows(IllegalArgumentException::class.java) {
            saveShortcuts(state, blank.toggled("local:unknown", label), emptySet())
        }
    }

    @Test
    fun pickerTapsFromAppsAndPinsAreConsumedBeforeSmartCastLaunch() {
        val dispatched = mutableListOf<String>()
        val actions = WebsiteActions({ fail("unexpected browser request") }, { dispatched.add(it) })
        assertTrue(actions.open(blank, CAST_APP_ID))
        assertTrue(actions.open(blank.toggled(CAST_APP_ID, "Mirror"), CAST_APP_ID))
        assertFalse(actions.open(blank, "42"))
        assertEquals(listOf(CAST_APP_ID, CAST_APP_ID), dispatched)
    }

    @Test
    fun targetMustStillBeTheSameAllowedIndividualTvAfterConsent() {
        assertTrue(tv.allowsAppCast("one"))
        assertFalse(tv.allowsAppCast("two"))
        assertFalse(tv.copy(termsPending = true).allowsAppCast("one"))
        assertFalse(tv.copy(appsEnabled = false).allowsAppCast("one"))
        assertFalse(tv.copy(kind = "soundbar").allowsAppCast("one"))
        assertFalse(tv.copy(id = "all").allowsAppCast("all"))
        assertFalse(tv.copy(id = "").allowsAppCast(""))
        assertFalse(null.allowsAppCast("one"))
    }

    @Test
    fun permissionIsPerShareAndAnAudioFailureLeavesThePictureRunning() {
        val state = AppCastState()
        val share = checkNotNull(state.begin("one", withSound = true))
        assertEquals(R.string.cast_app_sound_connecting, share.detail)
        state.connected(share)
        assertTrue(state.sound(share, true))
        assertEquals(R.string.cast_app_sound_active, share.detail)
        assertTrue(state.sound(share, false))
        assertFalse(state.sound(share, true))
        assertFalse(state.sound(share, false))
        assertTrue(share.receiving)
        assertTrue(share.active)
        assertEquals(R.string.cast_app_sound_unavailable, share.detail)
        state.finish(share)
        val quiet = checkNotNull(state.begin("one", withSound = false))
        assertEquals(R.string.cast_app_connecting, quiet.detail)
        state.connected(quiet)
        assertFalse(state.sound(share, true))
        assertFalse(state.sound(quiet, true))
        assertFalse(quiet.withSound)
        assertEquals(R.string.cast_app_active, quiet.detail)
    }

    @Test
    fun aVideoOnlyAnswerOrRevokedPermissionCannotTurnOnSound() {
        val state = AppCastState()
        val share = checkNotNull(state.begin("one", withSound = true))
        state.connected(share)
        assertTrue(state.sound(share, false))
        assertEquals(R.string.cast_app_sound_unavailable, share.detail)
        state.finish(share)
        val next = checkNotNull(state.begin("two", withSound = true))
        assertFalse(state.sound(share, true))
        assertEquals(R.string.cast_app_sound_connecting, next.detail)
        state.finish(next)
        assertFalse(state.sound(next, true))
    }

    @Test
    fun lateCallbacksNeverReplaceAnActiveSessionOrReviveAnOldOne() {
        val state = AppCastState()
        assertNull(state.begin("all"))
        assertNull(state.begin("  "))
        val first = checkNotNull(state.begin("one"))
        assertTrue(first.active)
        assertFalse(first.receiving)
        assertNull(state.begin("two"))
        state.connected(first)
        assertTrue(first.receiving)
        val failure = Guidance(R.string.cast_lost)
        state.finish(first, failure)
        assertFalse(first.active)
        assertEquals(failure, state.problem)
        assertNull(state.session)
        val next = checkNotNull(state.begin("one"))
        assertNotEquals(first.ticket, next.ticket)
        assertNull(state.problem)
        state.finish(first, failure)
        state.connected(first)
        assertSame(next, state.session)
        assertTrue(next.active)
        assertFalse(next.receiving)
        assertNull(state.problem)
        state.finish(next)
        assertFalse(next.active)
        assertNull(state.session)
    }
}
