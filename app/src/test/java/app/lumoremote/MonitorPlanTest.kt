/**
 * Exercises task eligibility with synthetic TV and soundbar selections and player changes on the
 * JVM. These checks use no Android services, network or storage. JUnit reports unsafe targets.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class MonitorPlanTest {
    private val bar = RemoteDevice("b", "soundbar", "bar", "Soundbar", false, null, null)
    private val tv = RemoteDevice("one", "tv", "tv", "TV", false, null, VolumeRoute())
    private val linked = tv.copy(volume = VolumeRoute(VolumeOutput.BOTH, bar.id, true))
    private val group = DeviceRoster(listOf(linked, bar), "all", true, null, showAllDevices = true)

    @Test
    fun noIdlePollerForAnUnavailableTargetOrMissingPermission() {
        assertFalse(DeviceRoster(emptyList(), null, false, null).monitorPlan(true, true).active)
        assertFalse(group.copy(selected = bar.id).monitorPlan(true, true).active)
        assertFalse(group.copy(selected = linked.id).monitorPlan(true, false).active)
        assertFalse(
            group.copy(devices = listOf(tv, bar), selected = tv.id).monitorPlan(false, true).active
        )
        assertFalse(
            group
                .copy(devices = listOf(linked), selected = linked.id)
                .monitorPlan(false, true)
                .active
        )
        assertFalse(
            group.copy(devices = group.devices + tv.copy(id = "two")).monitorPlan(true, true).active
        )
    }

    @Test
    fun homeCanFollowOneGroupedTvWhileSyncRequiresItsOwnRemote() {
        assertEquals(MonitorPlan("TV", home = true), group.monitorPlan(true, true))
        assertFalse(group.monitorPlan(false, true).active)
        val single = group.copy(selected = linked.id)
        assertEquals(MonitorPlan("TV", home = true, sync = true), single.monitorPlan(true, true))
        assertEquals(MonitorPlan("TV", sync = true), single.monitorPlan(false, true))
    }

    @Test
    fun pendingTermsSuspendOnlyTheAffectedTvHomeAction() {
        val blocked = group.copy(devices = listOf(linked.copy(termsPending = true), bar))
        assertFalse(blocked.monitorPlan(true, true).active)
        val selected = blocked.copy(selected = linked.id)
        assertEquals(MonitorPlan("TV", sync = true), selected.monitorPlan(true, true))
        val other = tv.copy(id = "other", model = "Other")
        val switched = selected.copy(devices = selected.devices + other, selected = other.id)
        assertEquals(MonitorPlan("Other", home = true), switched.monitorPlan(true, true))
    }

    @Test
    fun homeInputReplacesOnlyTheBlockedAppWhileKeepingVolumeSync() {
        for (restricted in
            listOf(linked.copy(termsPending = true), linked.copy(appsEnabled = false))) {
            val input = restricted.copy(homeInput = "hdmi2")
            val saved = group.copy(devices = listOf(input, bar), selected = input.id)
            val plan = MonitorPlan("TV", sync = true, input = true)
            assertEquals(plan, saved.monitorPlan(true, true))
            assertEquals(plan, saved.monitorPlan(false, true))
            assertFalse(saved.monitorPlan(true, false).active)
            assertEquals(
                MonitorPlan("TV", input = true),
                saved.copy(selected = "all").monitorPlan(true, true),
            )
            assertFalse(saved.copy(selected = bar.id).monitorPlan(true, true).active)
            val disabled = group.copy(devices = listOf(restricted.copy(homeInput = ""), bar))
            assertFalse(disabled.monitorPlan(true, true).active)
        }
        val allowed = group.copy(devices = listOf(tv.copy(homeInput = "tuner"), bar))
        assertFalse(allowed.monitorPlan(false, true).active)
        assertEquals(MonitorPlan("TV", home = true), allowed.monitorPlan(true, true))
        val chosen = tv.copy(homeInput = "tuner", homePrefersInput = true)
        val preferred = group.copy(devices = listOf(chosen, bar))
        assertEquals(MonitorPlan("TV", input = true), preferred.monitorPlan(true, true))
        assertEquals(MonitorPlan("TV", input = true), preferred.monitorPlan(false, true))
        assertFalse(preferred.monitorPlan(true, false).active)
        val cleared = group.copy(devices = listOf(chosen.copy(homeInput = ""), bar))
        assertEquals(MonitorPlan("TV", home = true), cleared.monitorPlan(true, true))
    }

    @Test
    fun lostOrReplacedPlayerCannotBecomeAnOrdinaryTvKey() {
        val session = PlayingSession("id", "Title", "", 1.0, 30.0, false, true, "profile", "Player")
        assertNull(playbackProblem(null, PlayerRead("Player", null)))
        assertNull(playbackProblem(session, PlayerRead("Player", session.copy(paused = true))))
        assertNotNull(playbackProblem(session, PlayerRead("Player", null)))
        assertNotNull(playbackProblem(null, PlayerRead("Player", null, failed = true)))
        assertNotNull(playbackProblem(session, PlayerRead("Player", session.copy(id = "new"))))
        assertNotNull(
            playbackProblem(session, PlayerRead("Player", session.copy(profileId = "new")))
        )
        assertNotNull(playbackProblem(session, PlayerRead("Player", null), retry = true))
        assertNull(playbackProblem(null, PlayerRead("Player", null), retry = true))
        assertNull(
            playbackProblem(session, PlayerRead("Player", session.copy(id = "new")), retry = true)
        )
        assertFalse(samePlayer(null, null))
        assertEquals("0:00", playbackTime(-1.0))
        assertEquals("1:40", playbackTime(100.0))
        assertEquals("1:00:00", playbackTime(3600.0))
    }

    @Test
    fun phoneVolumeButtonsNeedOptInPermissionAndOneTv() {
        val single = group.copy(devices = listOf(tv), selected = tv.id)
        assertEquals(MonitorPlan("TV", volumeKeys = true), single.monitorPlan(false, true, true))
        assertTrue(single.monitorPlan(false, true, true).active)
        assertFalse(single.monitorPlan(false, true, false).active)
        assertFalse(single.monitorPlan(false, false, true).active)
        assertFalse(DeviceRoster(emptyList(), null, false, null).monitorPlan(false, true, true).active)
        // A group with exactly one TV follows it, like Home; two TVs leave no unique target.
        assertTrue(group.monitorPlan(false, true, true).volumeKeys)
        assertFalse(
            group.copy(devices = group.devices + tv.copy(id = "two")).monitorPlan(true, true, true).active
        )
    }

    @Test
    fun lastInputReturnFollowsTheTvsOptInAndNeedsPermission() {
        val opted = tv.copy(returnLastInput = true)
        val single = group.copy(devices = listOf(opted), selected = opted.id)
        assertEquals(MonitorPlan("TV", lastInput = true), single.monitorPlan(false, true))
        assertTrue(single.monitorPlan(false, true).active)
        assertFalse(single.monitorPlan(false, false).active)
        assertFalse(group.copy(devices = listOf(tv), selected = tv.id).monitorPlan(false, true).active)
        assertTrue(group.copy(devices = listOf(opted, bar)).monitorPlan(false, true).lastInput)
    }
}
