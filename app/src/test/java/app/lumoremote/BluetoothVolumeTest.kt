/**
 * Checks the TV's Bluetooth volume report and the older speaker-setting fallback on the JVM.
 * Scripted replies only. Unexpected reads, guessed destinations and swallowed I/O failures fail
 * the test. Nothing is persisted and no radio or worker is used.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BluetoothVolumeTest {
    @Test
    fun aBarThatAcceptsKeysWithoutReportingItsLevelNeverShowsTheSavedSpeakerLevel() {
        val volume = json("VALUE" to 22, "ENABLED" to "FALSE")
        val mute = json("VALUE" to "On", "ENABLED" to "FALSE")
        val audio = mapOf("volume" to AdvertisedSetting(volume, volume), "mute" to AdvertisedSetting(mute, mute))
        assertEquals(22, audio.volumeReading("tv").level)
        assertEquals(VolumeReading(null, 100, false), audio.volumeReading("tv", BluetoothVolume.SOUNDBAR))
        assertTrue(BluetoothVolume.SOUNDBAR.adjustable)
        mute.remove("ENABLED")
        assertEquals(VolumeReading(null, 100, true), audio.volumeReading("tv", BluetoothVolume.SOUNDBAR))
        volume.remove("ENABLED")
        volume.put("READONLY", "TRUE").put("VALUE", 35)
        mute.remove("VALUE")
        assertEquals(VolumeReading(35, 100, false), audio.volumeReading("tv", BluetoothVolume.SOUNDBAR))
    }

    private fun read(reply: JSONObject): BluetoothVolume {
        val paths = mutableListOf<String>()
        val result = BluetoothVolume.read({ path ->
            paths.add(path)
            reply
        }) { error("A supported endpoint must not consult the saved route") }
        assertEquals(listOf("/lumo/volume"), paths)
        return result
    }

    private fun report(target: Any?, version: Any? = 1) =
        json("ITEM" to json("VERSION" to version, "TARGET" to target))

    @Test
    fun onlyVersionOneWithAnExactLiveTargetEnablesAdjustment() {
        assertEquals(BluetoothVolume.TV, read(report("TV")))
        assertEquals(BluetoothVolume.SOUNDBAR, read(report("SOUNDBAR")))
        assertEquals(BluetoothVolume.NONE, read(report("NONE")))
        assertTrue(BluetoothVolume.TV.adjustable)
        assertTrue(BluetoothVolume.SOUNDBAR.adjustable)
        assertFalse(BluetoothVolume.NONE.adjustable)
        assertFalse(BluetoothVolume.CHECKING.adjustable)
        for (version in listOf(null, 0, 2, "1", 1.0, true))
            assertEquals(BluetoothVolume.NONE, read(report("TV", version)))
        for (target in listOf(null, "", "tv", "TV ", "Soundbar", "BOTH", "CHECKING", 1, true))
            assertEquals(BluetoothVolume.NONE, read(report(target)))
    }

    @Test
    fun malformedOrDeniedReportsNeverUseTheLegacyFallback() {
        for (reply in listOf(
            json(), json("ITEM" to null), json("ITEM" to JSONArray()),
            json("ITEM" to json("TARGET" to "TV")), json("ITEM" to json("VERSION" to 1)),
        )) assertEquals(BluetoothVolume.NONE, read(reply))
        for (failure in listOf("BLOCKED", "INVALID_PARAMETER", "AUTH_TOKEN_INVALID", "BUSY", null)) {
            val result = BluetoothVolume.read({ path ->
                assertEquals("/lumo/volume", path)
                throw RemoteException("Refused", failure)
            }) { error("Only URI_NOT_FOUND permits a fallback") }
            assertEquals(BluetoothVolume.NONE, result)
        }
        assertThrows(IOException::class.java) {
            BluetoothVolume.read({ throw IOException("Lost link") }) { error("No fallback after transport failure") }
        }
    }

    private fun legacy(saved: VolumeRoute, speakers: () -> JSONObject): BluetoothVolume {
        val paths = mutableListOf<String>()
        val result = BluetoothVolume.read({ path ->
            paths.add(path)
            if (path == "/lumo/volume") throw RemoteException("Missing", "URI_NOT_FOUND")
            speakers()
        }) { saved }
        val expected = mutableListOf("/lumo/volume")
        if (saved.output != VolumeOutput.SOUNDBAR) expected.add("/menu_native/dynamic/tv_settings/audio/tv_speakers")
        assertEquals(expected, paths)
        return result
    }

    @Test
    fun olderTvRequiresExplicitOnAndNeverSubstitutesSpeakersForASavedBar() {
        val bar = VolumeRoute(VolumeOutput.SOUNDBAR, "bar")
        assertEquals(BluetoothVolume.NONE, legacy(bar) { error("Never redirect a bar-only key") })
        for (saved in listOf(VolumeRoute(), VolumeRoute(VolumeOutput.BOTH, "bar", sync = true))) {
            for (value in listOf("On", "Auto", "Off", "on", "On ", null, true, 1)) {
                val target = legacy(saved) { json("ITEMS" to JSONArray().put(json("VALUE" to value))) }
                assertEquals(if (value == "On") BluetoothVolume.TV else BluetoothVolume.NONE, target)
            }
            assertEquals(BluetoothVolume.NONE, legacy(saved) { json() })
            assertEquals(BluetoothVolume.NONE, legacy(saved) { json("ITEMS" to JSONArray()) })
            assertEquals(BluetoothVolume.NONE, legacy(saved) { throw RemoteException("Refused", "BLOCKED") })
        }
    }
}
