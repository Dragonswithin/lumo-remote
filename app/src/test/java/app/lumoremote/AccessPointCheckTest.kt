/**
 * Tests settlement, missing readings and later reversals of the setup network on the JVM.
 * These checks do no I/O, persist nothing and fail through JUnit assertions.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

internal class AccessPointCheckTest {
    @Test
    fun slowShutdownNeedsConsecutiveReadingsAndALaterRestartIsVisible() {
        var check = AccessPointCheck(false)
        for (active in listOf(true, true, null, true, false, false)) {
            check = check.read(active)
            assertTrue(check.checking)
            assertNull(check.message)
        }
        check = check.read(false)
        assertFalse(check.checking)
        assertNull(check.message)
        assertEquals(R.string.access_point_restarted, check.read(true).message)
        assertEquals(R.string.issue_hotspot_unconfirmed, check.read(null).message)
    }

    @Test
    fun transientChangesAreNotMistakenForAStopOrStart() {
        val stop = AccessPointCheck(false).read(false).read(true)
        assertFalse(stop.checking)
        assertEquals(R.string.access_point_restarted, stop.message)
        val start = AccessPointCheck(true).read(true).read(null).read(false)
        assertEquals(R.string.access_point_stopped, start.message)
    }

    @Test
    fun unknownAndUnchangedStatusesAreDifferentAndCanRecoverLater() {
        var check = AccessPointCheck(true)
        repeat(6) { check = check.read(null) }
        assertFalse(check.checking)
        assertEquals(R.string.issue_hotspot_unconfirmed, check.message)
        assertEquals(R.string.access_point_still_off, check.read(false).message)
        val first = check.read(true)
        assertTrue(first.checking)
        assertTrue(first.read(null).read(true).read(true).checking)
        val ready = first.read(true).read(true)
        assertFalse(ready.checking)
        assertNull(ready.message)
    }
}
