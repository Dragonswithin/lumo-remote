/**
 * Checks the handset's light thresholds, brightness cap and saved switch on the JVM. Synthetic
 * readings and memory files require no sensors or disk. JUnit reports all failed expectations.
 */
package app.lumoremote

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class DarkRoomTest {
    @Test
    fun dimsImmediatelyAndKeepsThePreviousStateBetweenThresholds() {
        assertTrue(DarkRoom.detect(0f, false))
        assertTrue(DarkRoom.detect(10f, false))
        assertFalse(DarkRoom.detect(10.1f, false))
        assertFalse(DarkRoom.detect(20f, false))
        assertTrue(DarkRoom.detect(20f, true))
        assertTrue(DarkRoom.detect(24.9f, true))
        assertFalse(DarkRoom.detect(25f, true))
        assertFalse(DarkRoom.detect(5000f, true))
        for (invalid in listOf(-1f, Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)) {
            assertFalse(DarkRoom.detect(invalid, true))
            assertFalse(DarkRoom.detect(invalid, false))
        }
    }

    @Test
    fun capsOnlyBrighterValuesAndKeepsAnAlreadyDimOrUnknownPreference() {
        for (setting in listOf(-1, 0, 1, 8, 256, Int.MAX_VALUE)) assertEquals(
            -1f,
            DarkRoom.brightness(setting, -1f),
            0f,
        )
        for (setting in 1..255) {
            val value = DarkRoom.brightness(setting, -1f)
            assertTrue(value == -1f || value in 0f..(setting - 1) / 254f)
        }
        assertEquals(0.03f, DarkRoom.brightness(255, -1f), 0f)
        assertEquals(0.03f, DarkRoom.brightness(102, -1f), 0f)
        assertEquals(0.01f, DarkRoom.brightness(255, 0.01f), 0f)
        assertEquals(0.03f, DarkRoom.brightness(255, 0.5f), 0f)
    }

    @Test
    fun defaultsOnAndRemembersOneChoiceAcrossDevicesAndRestart() {
        val file = MemoryFile()
        fun open() = DeviceStore(file, { "fixture" }, { null }, {})
        val store = open()
        assertTrue(publicDevices(store.snapshot()).autoDim)
        val tv =
            store.update {
                remember(it, "tv", json("host" to "display", "pin" to "p", "auth" to "test"))
            }
        assertTrue(publicDevices(open().snapshot()).autoDim)
        assertFalse(store.saveAutoDim(false).autoDim)
        store.update { remember(it, "soundbar", json("host" to "bar", "pin" to "p")) }
        val reopened = open()
        assertFalse(publicDevices(reopened.snapshot()).autoDim)
        reopened.update { selectDevice(it, tv) }
        assertFalse(publicDevices(reopened.snapshot()).autoDim)
        file.fail = true
        assertThrows(IOException::class.java) { reopened.saveAutoDim(true) }
        assertFalse(publicDevices(reopened.snapshot()).autoDim)
        file.fail = false
        assertTrue(reopened.saveAutoDim(true).autoDim)
        assertTrue(publicDevices(open().snapshot()).autoDim)
    }
}
