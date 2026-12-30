/**
 * Checks which series of power readings mean that the TV has removed this phone. In memory only. A TV
 * that is off, out of reach or busy, and one wrong answer, must never ask the viewer to pair again.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class RemovedPhoneTest {
    private val phone = RemovedPhone()
    private val on = PowerReading(DevicePower.ON)
    private val off = PowerReading(DevicePower.OFF)
    /** Out of reach, or busy with a setup. */
    private val silent = PowerReading(DevicePower.UNKNOWN)
    private val refused = PowerReading(DevicePower.UNKNOWN, refused = true)

    private fun after(vararg readings: PowerReading): Boolean {
        phone.clear()
        readings.forEach(phone::read)
        return phone.confirmed
    }

    @Test
    fun aTvThatIsOnOffOrSilentHasNotRemovedThePhone() {
        for (reading in listOf(on, off, silent)) assertFalse(after(reading, reading, reading))
    }

    @Test
    fun oneRefusalIsNotEnoughAndTwoHaveToFollowEachOther() {
        assertFalse(after(refused))
        for (between in listOf(on, off, silent)) {
            assertFalse(after(on, refused, between, refused, between))
            assertTrue(after(refused, between, refused, refused))
        }
    }

    @Test
    fun aRemovedPhoneStaysRemovedUntilTheTvAnswersItAgain() {
        assertTrue(after(refused, refused, silent, silent))
        for (answer in listOf(on, off)) assertFalse(after(refused, refused, answer))
        assertFalse(after(refused, refused, on, refused))
        phone.clear()
        assertFalse(phone.confirmed)
    }
}
