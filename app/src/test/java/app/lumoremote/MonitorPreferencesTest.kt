/**
 * Models Android's memory and disk values separately on the JUnit thread. No file or service is
 * used. Assertions catch a silent failure, a revived service or an incorrect retry after Stop.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class MonitorPreferencesTest {
    private val disk = mutableMapOf<String, Boolean>()
    private val results = mutableListOf<Boolean>()
    private var writable = true
    private var throws = false

    private fun launch(): MonitorPreferences {
        val memory = disk.toMutableMap()
        return MonitorPreferences(
            { memory[it] ?: false },
            {
                check(!throws)
                memory.putAll(it)
                if (writable) disk.putAll(memory)
                writable
            },
            results::add,
        )
    }

    @Test
    fun aFailedStopStillTakesEffectAndRetrySavesBothSwitchesForNextLaunch() {
        val preferences = launch()
        preferences.background(true)
        writable = false
        preferences.background(false)
        preferences.volumeKeys(true)
        assertFalse(preferences.backgroundEnabled())
        assertTrue(preferences.volumeKeysEnabled())
        assertTrue(launch().backgroundEnabled())
        assertFalse(launch().volumeKeysEnabled())
        writable = true
        preferences.retry()
        preferences.retry()
        assertFalse(launch().backgroundEnabled())
        assertTrue(launch().volumeKeysEnabled())
        assertEquals(listOf(true, false, false, true), results)
    }

    @Test
    fun anExceptionBeforeAndroidUpdatesMemoryKeepsTheNewestChoiceUntilSaved() {
        val preferences = launch()
        preferences.background(true)
        throws = true
        preferences.background(false)
        preferences.volumeKeys(true)
        assertFalse(preferences.backgroundEnabled())
        assertTrue(preferences.volumeKeysEnabled())
        throws = false
        preferences.volumeKeys(false)
        assertEquals(listOf(true, false, false, true), results)
        assertFalse(launch().backgroundEnabled())
        assertFalse(launch().volumeKeysEnabled())
    }
}
