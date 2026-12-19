/**
 * Checks when the phone's volume buttons follow the TV, how Android's volume directions and panel
 * levels map to remote actions, and how device levels scale into the session's 0–100 panel range. Pure JVM checks
 * with synthetic inputs; no MediaSession, network or storage is used.
 */
package app.lumoremote

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvVolumeKeysTest {
    private fun input(id: String, selected: Boolean) = TvInput(id, id.uppercase(), "", true, selected)

    @Test
    fun onlyAnOnTvShowingASmartCastAppOrCastTakesTheButtons() {
        val cast = listOf(input("hdmi1", false), input("cast", true))
        assertTrue(volumeKeysApply(DevicePower.ON, cast))
        assertTrue(volumeKeysApply(DevicePower.ON, listOf(input("smartcast", true))))
        assertFalse(volumeKeysApply(DevicePower.OFF, cast))
        assertFalse(volumeKeysApply(DevicePower.UNKNOWN, cast))
        assertFalse(volumeKeysApply(DevicePower.ON, listOf(input("hdmi1", true), input("cast", false))))
        assertFalse(volumeKeysApply(DevicePower.ON, emptyList()))
        // An ambiguous selection never claims the phone's buttons.
        assertFalse(volumeKeysApply(DevicePower.ON, listOf(input("hdmi1", true), input("cast", true))))
    }

    @Test
    fun directionsMapToRemoteVolumeActionsAndOthersAreIgnored() {
        assertEquals("up", volumeKeyAction(AudioManager.ADJUST_RAISE))
        assertEquals("down", volumeKeyAction(AudioManager.ADJUST_LOWER))
        assertEquals("mute", volumeKeyAction(AudioManager.ADJUST_TOGGLE_MUTE))
        assertNull(volumeKeyAction(AudioManager.ADJUST_SAME))
        assertNull(volumeKeyAction(AudioManager.ADJUST_MUTE))
        assertNull(volumeKeyAction(AudioManager.ADJUST_UNMUTE))
    }

    @Test
    fun aPanelLevelMovesOneStepTowardTheRequestedLevel() {
        assertEquals("up", volumeStepAction(26, 60))
        assertEquals("down", volumeStepAction(26, 0))
        assertNull(volumeStepAction(26, 26))
    }

    @Test
    fun panelLevelScalesTvAndSoundbarRangesAndSkipsUnknownLevels() {
        assertEquals(20, volumePanelLevel(VolumeReading(20, 100, false)))
        assertEquals(100, volumePanelLevel(VolumeReading(35, 35, false)))
        assertEquals(51, volumePanelLevel(VolumeReading(18, 35, false)))
        assertEquals(0, volumePanelLevel(VolumeReading(-3, 35, false)))
        assertEquals(100, volumePanelLevel(VolumeReading(140, 100, false)))
        assertNull(volumePanelLevel(VolumeReading(null, 100, false)))
    }
}
