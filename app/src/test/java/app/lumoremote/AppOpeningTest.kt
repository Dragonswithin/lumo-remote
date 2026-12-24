/**
 * Checks when a start counts as opening Lumo, with a manual clock on the JVM. A wrong answer could turn a
 * TV back on by itself.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class AppOpeningTest {
    private var now = 500_000L
    private val opening = AppOpening { now }

    @Test
    fun aFirstStartAndAReturnAfterAMinuteAreOpenings() {
        assertTrue(opening.opened())
        opening.leave(screenOn = true)
        now += SAME_VISIT_MS - 1
        assertFalse("Rotation or a quick look at another app", opening.opened())
        now += 1
        assertTrue(opening.opened())
    }

    @Test
    fun unlockingAPhoneThatStillShowsLumoIsNeverAnOpening() {
        opening.leave(screenOn = false)
        now += 10 * 3_600_000L
        assertFalse(opening.opened())
        val restored = AppOpening { now }.apply { restore(opening.left, opening.locked) }
        assertFalse(restored.opened())
        now = 1_000
        assertTrue("The phone restarted since", restored.opened())
    }
}
