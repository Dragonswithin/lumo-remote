/**
 * Exercises per-TV routing, one-step key delivery and proportional previews on the JVM. Uses
 * in-memory JSON and recorded wire traffic only. Missing devices and invalid choices must fail.
 */
package app.lumoremote

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class VolumeRouteTest {
    private val state = json("devices" to JSONArray(), "linked_volume" to true)

    private fun add(kind: String, host: String): String =
        remember(
            state,
            kind,
            json("host" to host, "model" to "Example", "pin" to host, "auth" to "test"),
        )

    private fun route(tv: String) = publicDevices(state).devices.single { it.id == tv }.volume!!

    @Test
    fun soleBarRemainsAssociatedWhenMoreDevicesAreAddedInEitherOrder() {
        val a = add("tv", "a")
        assertEquals(VolumeRoute(), route(a))
        val b = add("soundbar", "b")
        val c = add("tv", "c")
        val expected = VolumeRoute(VolumeOutput.SOUNDBAR, b)
        assertEquals(expected, route(a))
        assertEquals(expected, route(c))
        val d = add("soundbar", "d")
        assertEquals(expected, route(a))
        assertEquals(expected, route(c))
        val linked = VolumeRoute(VolumeOutput.BOTH, d, true, 40)
        saveVolumeRoute(state, c, linked)
        val other = add("tv", "other")
        assertEquals(VolumeRoute(), route(other))
        assertEquals(linked, route(c))
        selectDevice(state, a)
        assertEquals(a, publicDevices(state).activeTv?.id)
        assertEquals("Example · a", publicDevices(state).let { it.label(it.current!!) })
        setGroupVisible(state, true)
        selectDevice(state, "all")
        assertNull(publicDevices(state).activeTv)
        removeDevice(state, b)
        assertEquals(VolumeOutput.TV, route(a).output)
        assertEquals(VolumeRoute(), route(other))
        assertEquals(VolumeOutput.SOUNDBAR, route(add("tv", "new")).output)
        assertEquals(linked, route(c))
        assertEquals(c, add("tv", "c"))
        assertEquals(linked, route(c))
        removeDevice(state, d)
        assertEquals(VolumeRoute(share = 40), route(c))
        add("soundbar", "d")
        assertEquals(VolumeOutput.TV, route(c).output)
    }

    @Test
    fun legacyGroupFlagIsNotConsentAndInvalidTargetsNeverWrite() {
        val bar = add("soundbar", "bar")
        val tv = add("tv", "tv")
        state.put("linked_volume", true)
        assertEquals(VolumeRoute(VolumeOutput.SOUNDBAR, bar), route(tv))
        for (bad in
            listOf(
                VolumeRoute(VolumeOutput.BOTH, "absent"),
                VolumeRoute(VolumeOutput.BOTH, tv),
                VolumeRoute(VolumeOutput.SOUNDBAR),
                VolumeRoute(sync = true),
                VolumeRoute(share = 101),
            )) assertThrows(IllegalArgumentException::class.java) {
            saveVolumeRoute(state, tv, bad)
        }
        assertThrows(IllegalArgumentException::class.java) {
            saveVolumeRoute(state, bar, VolumeRoute())
        }
        saveVolumeRoute(state, tv, VolumeRoute())
        add("soundbar", "bar2")
        assertEquals(VolumeRoute(), route(tv))
    }

    @Test
    fun bluetoothRoutesAreTemporaryAndCannotOverwriteTheSavedBarOrSync() {
        val tv = add("tv", "tv")
        val bar = add("soundbar", "bar")
        val saved = VolumeRoute(VolumeOutput.BOTH, bar, sync = true, share = 30)
        saveVolumeRoute(state, tv, saved)
        val before = state.toString()
        for (target in BluetoothVolume.entries) {
            val current = saved.forControl(true, target)
            assertEquals(target, current.bluetooth)
            assertEquals(VolumeOutput.TV, current.output)
            assertNull(current.activeBarId)
            assertFalse(current.sync)
            assertEquals(30, current.share)
            assertEquals(if (target == BluetoothVolume.NONE) bar else null, current.barId)
            assertThrows(IllegalArgumentException::class.java) { saveVolumeRoute(state, tv, current) }
            assertEquals(before, state.toString())
            assertEquals(saved, route(tv))
            assertSame(saved, saved.forControl(false, target))
        }
    }

    @Test
    fun bluetoothSendsExactlyOneRelativeKeyToTheTvForEachAdjustableTarget() {
        val sent = mutableListOf<Int>()
        val transport = DeviceTransport { endpoint, method, path, body ->
            assertEquals("tv", endpoint.host)
            assertEquals("PUT", method)
            assertEquals("/key_command/", path)
            val keys = requireNotNull(body).getJSONArray("KEYLIST")
            assertEquals(1, body.length())
            assertEquals(1, keys.length())
            val key = keys.getJSONObject(0)
            assertEquals(3, key.length())
            assertEquals("KEYPRESS", key.getString("ACTION"))
            assertEquals(5, key.getInt("CODESET"))
            sent.add(key.getInt("CODE"))
            DeviceReply(json(), "pin")
        }
        val tv = Device(transport, Endpoint("tv", 7345, "pin", "auth"))
        val saved = VolumeRoute(VolumeOutput.BOTH, "bar", sync = true)
        val controls = VolumeControls()
        for (target in BluetoothVolume.entries) {
            val current = saved.forControl(true, target)
            for ((action, code) in listOf("up" to 1, "down" to 0, "mute" to 4)) {
                sent.clear()
                if (target == BluetoothVolume.TV || target == BluetoothVolume.SOUNDBAR) {
                    val result = controls.adjust(action, tv, null, false, current)
                    assertTrue(result.meterDelivered(current))
                    assertEquals(listOf(code), sent)
                } else {
                    assertThrows(IllegalArgumentException::class.java) {
                        controls.adjust(action, tv, null, false, current)
                    }
                    assertTrue(sent.isEmpty())
                }
            }
        }
    }

    @Test
    fun aBarLostAfterTheReadingNeverCausesASecondPressOrAnAbsoluteWrite() {
        val saved = VolumeRoute(VolumeOutput.SOUNDBAR, "bar")
        val shown = saved.forControl(true, BluetoothVolume.SOUNDBAR)
        val requests = mutableListOf<String>()
        val transport = DeviceTransport { endpoint, method, path, body ->
            requests.add("${endpoint.host} $method $path")
            assertEquals(1, requireNotNull(body).rows("KEYLIST").single().getInt("CODE"))
            throw RemoteException("Output changed", "BLOCKED")
        }
        val tv = Device(transport, Endpoint("tv", 7345, "pin", "auth"))
        val bar = Device(transport, Endpoint("bar", 9000, "pin"))
        val controls = VolumeControls()
        assertThrows(RemoteException::class.java) { controls.adjust("up", tv, bar, false, shown) }
        val fixed = saved.forControl(true, BluetoothVolume.NONE)
        assertThrows(IllegalArgumentException::class.java) { controls.adjust("up", tv, bar, false, fixed) }
        assertEquals(listOf("tv PUT /key_command/"), requests)
    }

    @Test
    fun adjustmentHonorsEachOutputWithSpeakersOnOffStandbyAndOfflineBar() {
        val sent = mutableListOf<String>()
        var speakers = "On"
        var offline = false
        val transport = DeviceTransport { endpoint, _, path, body ->
            if (endpoint.host == "bar" && offline) throw java.io.IOException("fixture")
            if (path == "/key_command/") {
                sent += endpoint.host + body!!.rows("KEYLIST").single().getInt("CODE")
                DeviceReply(json(), "pin")
            } else {
                assertEquals(TV_AUDIO + "tv_speakers", path)
                DeviceReply(json("ITEMS" to JSONArray().put(json("VALUE" to speakers))), "pin")
            }
        }
        val tv = Device(transport, Endpoint("tv", 7345, "pin", "auth"))
        val bar = Device(transport, Endpoint("bar", 9000, "pin"))
        val volume = VolumeControls()
        val both = VolumeRoute(VolumeOutput.BOTH, "bar")
        val soundbar = both.copy(output = VolumeOutput.SOUNDBAR)
        fun press(route: VolumeRoute, standby: Boolean = false): List<String> {
            sent.clear()
            volume.adjust("up", tv, bar, standby, route)
            return sent.toList()
        }
        assertEquals(listOf("bar1"), press(soundbar))
        assertEquals(listOf("tv1"), press(VolumeRoute()))
        assertEquals(listOf("bar1", "tv1"), press(both))
        assertEquals(listOf("bar1"), press(both.copy(sync = true)))
        assertEquals(listOf("bar1"), press(both, true))
        speakers = "Off"
        assertEquals(listOf("bar1"), press(both))
        for (saved in listOf(VolumeRoute(), soundbar, both, both.copy(sync = true))) {
            assertEquals(listOf("tv1"), press(saved.forControl(true, BluetoothVolume.SOUNDBAR)))
            assertSame(saved, saved.forControl(false, BluetoothVolume.NONE))
        }
        assertThrows(IllegalArgumentException::class.java) {
            press(soundbar.forControl(true, BluetoothVolume.SOUNDBAR), standby = true)
        }
        assertTrue(sent.isEmpty())
        offline = true
        speakers = "On"
        assertTrue(press(soundbar).isEmpty())
        assertEquals(listOf("tv1"), press(both))
    }

    @Test
    fun syncSkipsBothLevelReadsWhenTheTvSpeakersAreOff() {
        val requests = mutableListOf<String>()
        val network = DeviceTransport { peer, method, path, _ ->
            assertEquals("tv", peer.host)
            assertEquals("GET", method)
            requests += path
            DeviceReply(json("ITEMS" to JSONArray().put(json("VALUE" to "Off"))), "pin")
        }
        val tv = Device(network, Endpoint("tv", 7345, "pin", "paired"))
        val bar = Device(network, Endpoint("bar", 9000, "pin"))
        val preview = syncPreview(tv, bar)
        assertFalse(preview.speakersOn)
        assertNull(preview.target(50))
        val controls = VolumeControls()
        val route = VolumeRoute(VolumeOutput.BOTH, "bar", sync = true)
        repeat(3) { controls.monitor(tv, bar, route) { true } }
        assertEquals(List(4) { TV_AUDIO + "tv_speakers" }, requests)
        controls.monitor(tv, bar, route.copy(output = VolumeOutput.SOUNDBAR, sync = false)) { true }
        assertEquals(4, requests.size)
    }

    @Test
    fun monitorDiscardsCanceledOrChangedReadingsAndWaitsForTwoFreshOnesBeforeRetry() {
        val cases = listOf("power_mode", "tv_speakers", "volume", "tv", "bar", "manual", "restart", "none")
        for (cancelAt in cases) {
            val controls = VolumeControls()
            var active = true
            var finalReads = false
            val batches = mutableListOf<Int>()
            val transport = DeviceTransport { peer, _, path, body ->
                val name = path.substringAfterLast('/')
                if (name == "power_mode") finalReads = true
                if (finalReads && name == cancelAt) active = false
                if (name == "volume" && cancelAt == "manual") controls.exclusive { Unit }
                val items = JSONArray()
                fun value(key: String, level: Any) {
                    items.put(json("CNAME" to key, "VALUE" to level))
                }
                when (name) {
                    "power_mode" -> value(name, 1)
                    "tv_speakers" -> value(name, "On")
                    "volume" -> value(name, if (cancelAt == "tv") 11 else 10)
                    "audio" -> {
                        val changed = finalReads && cancelAt == "bar"
                        value("volume", if (peer.host == "tv") 10 else if (changed) 20 else 28)
                    }
                    else -> {
                        assertEquals("/key_command/", path)
                        batches.add(body!!.rows("KEYLIST").size)
                    }
                }
                DeviceReply(json("ITEMS" to items), "fixture")
            }
            val tv = Device(transport, Endpoint("tv", 7345, "fixture", "test"))
            val bar = Device(transport, Endpoint("bar", 9000, "fixture"))
            val route = VolumeRoute(VolumeOutput.BOTH, "bar", true, 50)
            if (cancelAt == "restart") {
                var oldOwner = true
                controls.monitor(tv, bar, route) { oldOwner }
                oldOwner = false
                controls.monitor(tv, bar, route) { true }
                assertFalse(finalReads)
                assertTrue(batches.isEmpty())
                continue
            }
            repeat(3) { controls.monitor(tv, bar, route) { active } }
            assertTrue(cancelAt, finalReads)
            assertEquals(cancelAt, if (cancelAt == "none") listOf(30) else emptyList(), batches)
        }
    }

    @Test
    fun previewRespectsReportedRangesAndRequiresEnabledSpeakersAndBothLevels() {
        val preview = SyncPreview(VolumeReading(7, 100, false), VolumeReading(14, 35, false), true)
        assertEquals(20, preview.target(50))
        assertNull(preview.copy(speakersOn = false).target(50))
        assertNull(preview.copy(television = preview.television.copy(level = null)).target(50))
        assertNull(preview.copy(bar = preview.bar.copy(level = null)).target(50))
        assertEquals(15, volumeTarget(12, 50, 48, 120))
        assertThrows(IllegalArgumentException::class.java) { volumeTarget(10, 30, 0, 20) }
        assertThrows(IllegalArgumentException::class.java) { volumeTarget(10, 110) }
    }
}
