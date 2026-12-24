/**
 * Exercises soundbar address changes on a simulated LAN. Tests use in-memory files on the JVM
 * and fail on unpinned connections, unexpected writes or changes to the saved volume route.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SoundbarReconnectTest {
    private val wifi = "10.0.2.3"
    private val wired = "10.0.2.4"
    private val other = "10.0.2.5"
    private val file = MemoryFile()
    private fun load() = DeviceStore(file, { "phone" }, { null }, {})
    private val store = load()
    private val tv = store.update {
        remember(it, "tv", json("host" to "10.0.2.2", "pin" to "screen", "auth" to "tv-only"))
    }
    private fun addBar(host: String, serial: String) = store.update {
        remember(it, "soundbar", json("host" to host, "pin" to "speaker", "serial" to serial, "model" to "Example"))
    }
    private val bar = addBar(wifi, "fixture-b")
    private val route = VolumeRoute(VolumeOutput.BOTH, bar, sync = true, share = 38)
    private val serialPath = BAR_AUDIO + "system/system_information/speaker_information/serial_number"
    private var active = true
    private var announced = listOf(wired)
    private var certificate = "speaker"
    private var settingsRoot = "audio_settings"
    private var inInfo = false
    private var power = 1
    private var afterPower: () -> Unit = {}
    private var scans = 0
    private val calls = mutableListOf<Pair<String, String>>()
    private val numbers = mutableMapOf<String, Any>(wifi to "fixture-b", wired to "fixture-b")
    private val net = object : SetupNetwork by SetupDisplay() {
        override fun discover(
            type: WifiDevice,
            budget: DiscoveryBudget,
            heard: (List<DiscoveredDevice>) -> Unit,
        ): List<DiscoveredDevice> {
            assertEquals(WifiDevice.SOUNDBAR, type)
            scans++
            return announced.map { DiscoveredDevice(it, "Example") }
        }

        override fun exchange(device: Endpoint, method: String, path: String, body: JSONObject?): DeviceReply {
            assertEquals("GET", method)
            assertNull(body)
            assertNull(device.auth)
            assertEquals("speaker", device.pin)
            assertEquals(9000, device.port)
            assertTrue(isLanIpv4(device.host))
            calls += device.host to path
            val value = when (path) {
                INFO -> json("SETTINGS_ROOT" to settingsRoot, "MODEL_NAME" to "Example").apply {
                    if (inInfo) put("SERIAL_NUMBER", numbers[device.host])
                }
                serialPath -> numbers[device.host] ?: throw IOException()
                "/state/device/power_mode" -> power.also { afterPower() }
                else -> error("Unexpected read")
            }
            val item = json("CNAME" to path.substringAfterLast('/'), "VALUE" to value)
            return DeviceReply(json("ITEMS" to JSONArray().put(item)), certificate)
        }
    }

    private fun JSONObject.barRow() = rows("devices").single { it.string("id") == bar }

    private fun reconnect(selected: String = bar, from: String = wifi) =
        net.reconnectDevice(store, bar, from, selected) { active }

    @Test
    fun nativeDiscoverySeparatesSoundbarsFromDisplaysEvenWithoutACastModel() {
        val tv = RemoteService.forDevice(WifiDevice.TV).single()
        val (native, cast) = RemoteService.forDevice(WifiDevice.SOUNDBAR)
        assertEquals("_viziocast._tcp", tv.type)
        assertEquals(tv.type, native.type)
        assertEquals("_googlecast._tcp", cast.type)
        val audio = mapOf("dt" to "2", "name" to "Speaker")
        val display = mapOf("dt" to "0", "mdl" to "Panel")
        assertEquals("Speaker", native.label(9000, audio, "Audio"))
        assertNull(native.label(7345, audio, "Audio"))
        assertNull(native.label(9000, display, "Display"))
        assertNull(tv.label(9000, audio, "Audio"))
        assertEquals("Panel", tv.label(9000, display, "Display"))
        assertEquals("Panel", tv.label(7345, display - "dt", "Display"))
        assertNull(tv.label(8009, display, "Display"))
        assertNull(cast.label(8009, mapOf("md" to "Other speaker"), "Audio"))
        for (name in listOf("Test Sound Bar", "Soundbar", "SB123")) {
            assertEquals(name, cast.label(8009, mapOf("md" to name), "Audio"))
        }
    }

    @Test
    fun speakerInformationIdentifiesTheSameRemoteOnEthernetAndBackOnWifi() {
        store.update { saveVolumeRoute(it, tv, route) }
        val before = store.snapshot()
        numbers[other] = "same-model-other-speaker"
        announced = listOf(wifi, "192.0.2.1", "other.invalid", other, wired, wired)
        assertEquals(wired, reconnect())
        assertEquals(listOf(other, wired), calls.filter { it.second == serialPath }.map { it.first })
        before.barRow().put("host", wired)
        assertEquals(before.toString(), load().snapshot().toString())
        announced = listOf(wifi)
        power = 0
        assertEquals(wifi, reconnect(from = wired))
        before.barRow().put("host", wifi)
        assertEquals(before.toString(), load().snapshot().toString())
    }

    @Test
    fun visibleTvRecoversOnlyItsActiveVolumeBarWithoutSwitchingRemotes() {
        inInfo = true
        store.update { selectDevice(it, tv) }
        val roster = publicDevices(store.snapshot())
        assertEquals(bar, roster.volumeBar?.id)
        assertEquals(wired, reconnect(tv))
        assertEquals(wired, publicDevices(load().snapshot()).volumeBar?.host)
        assertEquals(tv, load().snapshot().string("selected"))
        assertTrue(calls.none { it.second == serialPath })
        store.update { saveVolumeRoute(it, tv, route) }
        announced = listOf(wifi)
        assertEquals(wifi, reconnect(tv, wired))
        assertEquals(route, publicDevices(load().snapshot()).current?.volume)
        store.update { saveVolumeRoute(it, tv, VolumeRoute(VolumeOutput.TV, bar)) }
        announced = listOf(wired)
        assertNull(publicDevices(store.snapshot()).volumeBar)
        assertNull(reconnect(tv))
        assertNull(reconnect())
        assertEquals(2, scans)
    }

    @Test
    fun sameModelDifferentSerialOrMultipleMatchesLeaveTheLinkAlone() {
        val before = store.snapshot().toString()
        for (value in listOf("another", "000", "N/A", "unknown", "", 14)) {
            numbers[wired] = value
            assertNull(reconnect())
        }
        numbers.remove(wired)
        assertNull(reconnect())
        numbers[wired] = "fixture-b"
        numbers[other] = "fixture-b"
        announced = listOf(wired, other)
        assertNull(reconnect())
        assertTrue(calls.none { it.second.endsWith("power_mode") })
        assertEquals(before, load().snapshot().toString())
    }

    @Test
    fun wrongCertificateOrSettingsRootStopsBeforeTheSpeakerMenu() {
        val before = store.snapshot().toString()
        certificate = "different"
        assertNull(reconnect())
        certificate = "speaker"
        settingsRoot = "tv_settings"
        assertNull(reconnect())
        assertEquals(listOf(wired to INFO, wired to INFO), calls)
        assertEquals(before, store.snapshot().toString())
    }

    @Test
    fun unconfirmedPowerOrCancelledSearchDoesNotPublishAnAddress() {
        val before = store.snapshot().toString()
        power = -1
        assertNull(reconnect())
        power = 1
        afterPower = { active = false }
        assertNull(reconnect())
        assertNull(reconnect())
        assertEquals(2, scans)
        assertEquals(before, load().snapshot().toString())
    }

    @Test
    fun changesToTheVolumeLinkWhileReadingCancelTheMoveEvenAfterSwitchingBack() {
        val second = addBar(other, "second")
        store.update {
            selectDevice(it, tv)
            saveVolumeRoute(it, tv, route)
        }
        val before = store.snapshot().toString()
        afterPower = {
            store.update { saveVolumeRoute(it, tv, route.copy(barId = second)) }
            store.update { saveVolumeRoute(it, tv, route) }
        }
        assertNull(reconnect(tv))
        assertEquals(before, load().snapshot().toString())
    }

    @Test
    fun olderRemoteLearnsSpeakerSerialOnlyAtTheOriginalPinnedAddress() {
        store.update {
            it.barRow().remove("serial")
            selectDevice(it, tv)
        }
        assertTrue(publicDevices(store.snapshot()).volumeBar!!.needsIdentity)
        assertNull(reconnect(tv))
        assertEquals(0, scans)
        certificate = "other"
        assertThrows(IllegalArgumentException::class.java) { net.identify(store, bar) }
        assertFalse(load().snapshot().barRow().has("serial"))
        certificate = "speaker"
        assertFalse(net.identify(store, bar).volumeBar!!.needsIdentity)
        assertEquals("fixture-b", load().snapshot().barRow().string("serial"))
        assertTrue(calls.all { it.first == wifi })
        assertEquals(wired, reconnect(tv))
    }
}
