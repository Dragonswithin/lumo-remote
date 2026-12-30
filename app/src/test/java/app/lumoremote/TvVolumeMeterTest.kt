/**
 * Checks the visible destination, unavailable notices and key state on the JVM.
 * No workers, storage, device or display. JUnit reports mismatched presentation states.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class TvVolumeMeterTest {
    @Test
    fun checkingAndFixedOutputsDisableEveryVolumeKey() {
        for (bar in listOf(null, "bar")) {
            val saved = VolumeRoute(barId = bar)
            val checking = saved.forControl(true, BluetoothVolume.CHECKING)
            val fixed = saved.forControl(true, BluetoothVolume.NONE)
            assertEquals(R.string.label_checking, checking.meterNotice)
            assertEquals(
                if (bar == null) R.string.bluetooth_volume_fixed else R.string.bluetooth_needs_wifi,
                fixed.meterNotice,
            )
            for (enabled in listOf(true, false)) {
                assertFalse(checking.volumeKeysEnabled(enabled))
                assertFalse(fixed.volumeKeysEnabled(enabled))
            }
        }
    }

    @Test
    fun bluetoothNamesTheLiveDestinationAndNeedsAnAvailableTv() {
        val tv = VolumeRoute(VolumeOutput.SOUNDBAR, "bar").forControl(true, BluetoothVolume.TV)
        val bar = VolumeRoute().forControl(true, BluetoothVolume.SOUNDBAR)
        assertEquals(R.string.device_tv, tv.meterOutput.label)
        assertEquals(R.string.device_soundbar, bar.meterOutput.label)
        for (route in listOf(tv, bar)) {
            assertNull(route.meterNotice)
            assertTrue(route.volumeKeysEnabled(true))
            assertFalse(route.volumeKeysEnabled(false))
        }
    }

    @Test
    fun wifiKeepsTheSavedOutputAndAllowsAnIndependentSoundbarWithTheTvOff() {
        for (output in VolumeOutput.entries) {
            val route = VolumeRoute(output, if (output == VolumeOutput.TV) null else "bar")
            val source = if (output == VolumeOutput.TV) VolumeOutput.TV else VolumeOutput.SOUNDBAR
            assertEquals(output, route.keyOutput)
            assertEquals(source.label, route.meterOutput.label)
            assertNull(route.meterNotice)
            assertTrue(route.volumeKeysEnabled(true))
            assertEquals(output != VolumeOutput.TV, route.volumeKeysEnabled(false))
        }
    }
}
