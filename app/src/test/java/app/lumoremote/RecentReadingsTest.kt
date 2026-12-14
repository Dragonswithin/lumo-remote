/**
 * Tests group observations with a controlled clock. JVM-only, no I/O or persistence. Stale, failed
 * and invalidated values must never be presented as observed.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class RecentReadingsTest {
    @Test
    fun distinctSourcesExpireIndependentlyWithoutRepeatingReads() {
        var time = 20L
        val recent = RecentReadings { time }
        recent.recordPower("tv", DevicePower.ON)
        recent.recordLevel("bar", 10, true)
        time += 10_000
        recent.recordPower("bar", DevicePower.ON)
        assertEquals(MemberStatus(DevicePower.ON, null), recent.snapshot()["tv"])
        assertEquals(
            MemberStatus(DevicePower.ON, ObservedVolume(10, true)),
            recent.snapshot()["bar"],
        )
        time += 20_000
        assertEquals(mapOf("bar" to MemberStatus(DevicePower.ON, null)), recent.snapshot())
        time += 10_000
        assertTrue(recent.snapshot().isEmpty())
    }

    @Test
    fun failuresAndOutgoingCommandsInvalidateAffectedReadings() {
        val recent = RecentReadings { 0 }
        recent.recordLevel("tv", 50, true)
        recent.recordPower("tv", DevicePower.OFF)
        assertEquals(MemberStatus(DevicePower.OFF, null), recent.snapshot()["tv"])
        recent.recordPower("tv", DevicePower.UNKNOWN)
        assertTrue(recent.snapshot().isEmpty())
        recent.recordPower("bar", DevicePower.ON)
        recent.recordLevel("bar", 12, false)
        recent.invalidate(power = false)
        assertEquals(MemberStatus(DevicePower.ON, null), recent.snapshot()["bar"])
        recent.recordLevel("bar", 24, false)
        recent.recordLevel("bar", null, false)
        assertNull(recent.snapshot()["bar"]?.volume)
        recent.invalidate(power = true)
        assertTrue(recent.snapshot().isEmpty())
    }
}
