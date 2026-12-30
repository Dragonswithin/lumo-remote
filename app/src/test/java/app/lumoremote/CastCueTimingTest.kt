/**
 * Uses synthetic tone and flash offsets to check the watcher's signed time limits on the JVM.
 * No codecs, input or persistence. Assertions reject missing data and swapped early/late bounds.
 */
package app.lumoremote

import app.lumoremote.testing.CastCueTiming
import org.junit.Assert.*
import org.junit.Test

class CastCueTimingTest {
    @Test
    fun theNormalCheckUsesTheSameEightyMillisecondsInBothDirections() {
        assertTrue(CastCueTiming(listOf(-80_000, 80_000)).synchronized)
        for (us in listOf(-80_001L, 80_001L)) assertFalse(CastCueTiming(listOf(us)).synchronized)
        assertFalse(CastCueTiming(emptyList()).synchronized)
    }

    @Test
    fun theLoadCheckNeedsSixPairsTimelyAdaptationAndASignedMedian() {
        val times = listOf(125_000L, 42_000, -60_000, -20_000, 48_000, 75_000)
        val result = CastCueTiming(times)
        assertEquals(45_000.0, checkNotNull(result.medianUs), 0.0)
        assertTrue(result.underLoad(4_000_000))
        assertFalse(result.underLoad(4_000_001))
        assertFalse(result.underLoad(null))
        assertFalse(CastCueTiming(times.drop(1)).underLoad(100))
        assertFalse(CastCueTiming(times + 45_001L).underLoad(100))
        assertFalse(CastCueTiming(List(7) { -45_001L }).underLoad(100))
        assertFalse(CastCueTiming(emptyList()).underLoad(100))
    }

    @Test
    fun eightyFiveMillisecondsEarlyFailsAndTheSameAmountLateCanPass() {
        val other = List(5) { 0L }
        assertFalse(CastCueTiming(other + -85_000L).underLoad(100))
        assertTrue(CastCueTiming(other + 85_000L).underLoad(100))
        assertFalse(CastCueTiming(other + 125_001L).underLoad(100))
    }
}
