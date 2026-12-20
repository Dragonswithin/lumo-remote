/**
 * Checks the handset's light thresholds, adjustable brightness cap and saved switch and level on
 * the JVM. Synthetic readings and memory files require no sensors or disk. JUnit reports all
 * failed expectations.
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
    fun chosenLevelSetsTheCapAndNeverBrightensADimmerPhone() {
        assertEquals(0.01f, DarkRoom.brightness(255, -1f, 1), 0f)
        assertEquals(0.12f, DarkRoom.brightness(255, -1f, 12), 0f)
        assertEquals(0.3f, DarkRoom.brightness(255, 0.9f, 30), 0f)
        assertEquals(0.05f, DarkRoom.brightness(255, 0.05f, 30), 0f)
        // System setting 26 is about 9.8% of full brightness.
        assertEquals(-1f, DarkRoom.brightness(26, -1f, 12), 0f)
        assertEquals(0.05f, DarkRoom.brightness(26, -1f, 5), 0f)
        assertEquals(0.01f, DarkRoom.brightness(255, -1f, -4), 0f)
        assertEquals(0.3f, DarkRoom.brightness(255, -1f, 500), 0f)
    }

    @Test
    fun levelStartsAtThreePercentAndIsSavedWithinItsRange() {
        val file = MemoryFile()
        fun open() = DeviceStore(file, { "fixture" }, { null }, {})
        val store = open()
        assertEquals(3, publicDevices(store.snapshot()).autoDimLevel)
        assertEquals(12, store.saveAutoDimLevel(12).autoDimLevel)
        assertEquals(12, publicDevices(open().snapshot()).autoDimLevel)
        assertFalse(store.saveAutoDim(false).autoDim)
        assertEquals(12, publicDevices(open().snapshot()).autoDimLevel)
        assertEquals(30, store.saveAutoDimLevel(99).autoDimLevel)
        assertEquals(1, store.saveAutoDimLevel(0).autoDimLevel)
        file.fail = true
        assertThrows(IOException::class.java) { store.saveAutoDimLevel(20) }
        assertEquals(1, publicDevices(store.snapshot()).autoDimLevel)
        file.fail = false
        file.replace("""{"devices":[],"auto_dim_level":77}""".toByteArray())
        assertEquals(30, publicDevices(open().snapshot()).autoDimLevel)
    }

    @Test
    fun cancelledOrFailedPreviewsReturnToTheSavedSliderAndWindowInAnyLight() {
        val file = MemoryFile()
        fun open() = DeviceStore(file, { "fixture" }, { null }, {})
        val store = open()
        val saved = store.saveAutoDimLevel(11).autoDimLevel
        file.fail = true
        for (dark in listOf(false, true)) {
            var slider = saved
            var window = -1f
            val preview = DimPreview(saved) { level, active ->
                slider = level
                window = if (active || dark) DarkRoom.brightness(255, -1f, level) else -1f
            }
            preview.show(22)
            assertEquals(22, slider)
            assertEquals(0.22f, window, 0f)
            val requested = checkNotNull(preview.finish())
            assertThrows(IOException::class.java) { store.saveAutoDimLevel(requested) }
            assertEquals(11, slider)
            assertEquals(if (dark) 0.11f else -1f, window, 0f)
            assertEquals(slider, publicDevices(open().snapshot()).autoDimLevel)
            preview.show(7)
            preview.finish() // Lifecycle pause or navigation discards this draft.
            assertNull(preview.finish())
            assertEquals(11, slider)
            assertEquals(if (dark) 0.11f else -1f, window, 0f)
        }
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
