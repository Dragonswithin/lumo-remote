/**
 * Tests remote order, grouped commands, volume destinations and offline results with in-memory
 * devices. JVM workers are time-bounded and shut down after use. No persistence. JUnit reports
 * failures.
 */
package app.lumoremote

import java.io.IOException
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GroupAndVolumeTest {
    @Test
    fun arrowsAndSwipesUseTheSelectedDeviceAndWrapAtTheGroup() {
        val ids = listOf("tv1", "bar1", "tv2", "bar2")
        val devices =
            ids.map { id ->
                val kind = if (id.startsWith("tv")) "tv" else "soundbar"
                RemoteDevice(id, kind, "", "Example", false, null, null)
            }
        val roster = DeviceRoster(devices, "tv1", true, null, showAllDevices = true)
        val order = ids + "all"
        for ((current, next) in (order + order.first()).zipWithNext()) {
            assertEquals(next, roster.copy(selected = current).adjacentRemote(true))
            assertEquals(current, roster.copy(selected = next).adjacentRemote(false))
        }
        assertNull(roster.copy(selected = null).adjacentRemote(true))
        assertNull(roster.copy(selected = "gone").adjacentRemote(false))
        assertNull(roster.copy(devices = devices.take(1)).adjacentRemote(false))
        assertNull(roster.copy(devices = emptyList()).adjacentRemote(true))
    }

    @Test
    fun mixedGroupsDispatchExactlyOnceByMakerAndOnlySmartCastTvsGetEcoChecks() {
        val first = PairedDevice("v", "tv", "Display", Endpoint("10.0.2.8", 7345, "p", "a"))
        val second = PairedDevice("s", "tv", "TV", Endpoint("10.0.2.9", 8002, "p", "b", DeviceMaker.SAMSUNG))
        val group = DeviceGroup("all", "", setOf(first.id, second.id))
        val devices = listOf(first, second)
        val stock = mutableListOf<String>()
        val transport = DeviceTransport { peer, method, _, _ ->
            assertEquals(first.endpoint, peer)
            stock += method
            DeviceReply(json(), "p")
        }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val remote = GroupRemote(transport, pool, SoundbarStandby { 0L })
            assertTrue(remote.inEcoMode(devices).isEmpty())
            assertEquals(listOf("GET"), stock)
            val sent = mutableListOf<PairedDevice>()
            val volume = remote.send(devices, "volume-down", group, samsungKey = { sent.add(it) })
            assertEquals(listOf(second), sent)
            assertEquals(listOf("GET", "PUT"), stock)
            assertEquals(listOf(Delivery(first.id, null), Delivery(second.id, null)), volume)
            val off = remote.send(devices, "power-off", group, samsungKey = { false }) { member, wanted ->
                assertEquals(first, member)
                assertEquals(DevicePower.OFF, wanted)
                true
            }
            assertFalse(off.first().already)
            assertTrue(off.last().already)
            val missing = remote.send(devices, "volume-up", group)
            assertEquals(Guidance(R.string.issue_group_action), missing.last().error)
            assertNull(missing.first().error)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun groupRunsConcurrentlyAndReportsEveryMemberIncludingOffline() {
        val rows =
            (1..4).map {
                val tv = it % 2 == 1
                PairedDevice(
                    it.toString(),
                    if (tv) "tv" else "soundbar",
                    "Fixture",
                    Endpoint(
                        "192.0.2." + it,
                        if (tv) 7345 else 9000,
                        "pin",
                        if (tv) "test" else null,
                    ),
                )
            }
        val barrier = CyclicBarrier(rows.size)
        val transport = DeviceTransport { peer, method, path, body ->
            assertEquals("PUT", method)
            assertEquals("/key_command/", path)
            assertEquals(11, body!!.rows("KEYLIST").single().getInt("CODESET"))
            assertEquals(if (peer.port == 7345) "test" else null, peer.auth)
            barrier.await(3, TimeUnit.SECONDS)
            if (peer == rows.last().endpoint) throw IOException("Offline")
            DeviceReply(json(), "pin")
        }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val group = GroupRemote(transport, pool, SoundbarStandby { 0L })
            val everyone = DeviceGroup("all", "", rows.map { it.id }.toSet())
            assertEquals(
                listOf(null, null, null, IOException().userMessage()),
                group.send(rows, "power-on", everyone).map { it.error },
            )
            assertThrows(IllegalArgumentException::class.java) {
                group.send(rows.take(1), "power-on", everyone)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun volumeMeterUsesLiveValuesAndTheOutputRange() {
        val bar = PairedDevice("speaker", "soundbar", "", Endpoint("speaker", 9000, "pin"))
        val tv = PairedDevice("display", "tv", "", Endpoint("display", 7345, "pin", "token"))
        var maximum: Int? = 48
        var minimum = 0
        val transport = DeviceTransport { _, _, path, _ ->
            val items = JSONArray()
            if (path.contains("/static/")) {
                items.put(
                    json(
                        "CNAME" to "volume",
                        "MINIMUM" to minimum,
                        "MAXIMUM" to maximum,
                        "VALUE" to 0,
                    )
                )
            } else {
                items.put(json("CNAME" to "volume", "VALUE" to 12))
                items.put(json("CNAME" to "mute", "VALUE" to "On"))
            }
            DeviceReply(json("ITEMS" to items), "pin")
        }
        assertEquals(VolumeReading(12, 48, true), bar.readVolume(transport))
        minimum = -12
        maximum = 12
        assertEquals(VolumeReading(12, 35, true), bar.readVolume(transport))
        maximum = null
        assertEquals(VolumeReading(12, 35, true), bar.readVolume(transport))
        assertEquals(VolumeReading(12, 100, true), tv.readVolume(transport))
    }

    @Test
    fun theMeterReusesOnlyTheCurrentBarsRangeAndNeverAnOldLevelOrMute() {
        val bar = PairedDevice("a", "soundbar", "", Endpoint("speaker", 9000, "pin"))
        val tv = PairedDevice("tv", "tv", "", Endpoint("display", 7345, "pin", "token"))
        val old = DeviceVolume("a", VolumeReading(12, 48, true))
        val reads = mutableListOf<String>()
        var level = json("CNAME" to "volume")
        val transport = DeviceTransport { _, method, path, _ ->
            assertEquals("GET", method)
            reads += path
            val item = if (path.contains("/static/")) json("CNAME" to "volume", "MAXIMUM" to 60) else level
            DeviceReply(json("ITEMS" to JSONArray().put(item)), "pin")
        }
        assertEquals(VolumeReading(null, 48, false), bar.meter(transport, old).reading)
        assertEquals(listOf(BAR_AUDIO + "audio"), reads)
        level = json("CNAME" to "volume", "VALUE" to 17, "MAXIMUM" to 50)
        assertEquals(VolumeReading(17, 50, false), bar.meter(transport, old).reading)
        level.put("MINIMUM", -12)
        assertEquals(VolumeReading(17, 35, false), bar.meter(transport, old).reading)
        reads.clear()
        level = json("CNAME" to "volume", "VALUE" to 11)
        val other = bar.meter(transport, old.copy(id = "other"))
        assertEquals(VolumeReading(11, 60, false), other.reading)
        assertEquals(2, reads.size)
        assertEquals(VolumeReading(11, 60, false), tv.meter(transport, old.copy(id = tv.id)).reading)
        assertEquals(4, reads.size)
    }

    @Test
    fun tvOnlyRemoteSendsAllThreeVolumeKeysToTheTv() {
        val codes = mutableListOf<Int>()
        val tv =
            Device(
                DeviceTransport { _, _, path, body ->
                    assertEquals("/key_command/", path)
                    codes.add(body!!.rows("KEYLIST").single().getInt("CODE"))
                    DeviceReply(json(), "pin")
                },
                Endpoint("display", 7345, "pin", "token"),
            )
        val volume = VolumeControls()
        for (action in listOf("up", "down", "mute")) volume.adjust(
            action,
            tv,
            null,
            tvLocked = false,
            VolumeRoute(),
        )
        assertEquals(listOf(1, 0, 4), codes)
    }

    @Test
    fun standbyVolumeOnlyTouchesThePairedSoundbar() {
        val tv =
            Device(
                { _, _, _, _ -> throw AssertionError("TV request in standby") },
                Endpoint("display", 7345, "pin", "token"),
            )
        val keys = mutableListOf<Int>()
        val bar =
            Device(
                { _, _, path, body ->
                    if (path == "/key_command/")
                        keys += body!!.rows("KEYLIST").single().getInt("CODE")
                    DeviceReply(json("ITEMS" to JSONArray().put(json("VALUE" to 12))), "pin")
                },
                Endpoint("speaker", 9000, "pin"),
            )
        val volume = VolumeControls()
        for (action in listOf("up", "down", "mute")) {
            assertThrows(IllegalArgumentException::class.java) {
                volume.adjust(action, tv, null, tvLocked = true, VolumeRoute())
            }
        }
        assertNull(
            volume
                .adjust("up", tv, bar, true, VolumeRoute(VolumeOutput.SOUNDBAR, "speaker"))
                .soundbarError
        )
        assertEquals(listOf(1), keys)
        // Even a failed bar mute must never fall back to a key on the sleeping TV.
        assertNotNull(
            volume
                .adjust("mute", tv, bar, true, VolumeRoute(VolumeOutput.SOUNDBAR, "speaker"))
                .soundbarError
        )
    }

    @Test
    fun bothRetainsIndependentTvStepWithBarOfflineAndPlaybackWorksWithoutJellyfin() {
        val seen = mutableListOf<JSONObject>()
        val tv =
            Device(
                DeviceTransport { _, _, path, body ->
                    if (path == TV_AUDIO + "tv_speakers")
                        DeviceReply(json("ITEMS" to JSONArray().put(json("VALUE" to "On"))), "pin")
                    else {
                        seen.add(body!!)
                        DeviceReply(json(), "pin")
                    }
                },
                Endpoint("fixture", 7345, "pin", "token"),
            )
        val bar =
            Device(
                DeviceTransport { _, _, _, _ -> error("Soundbar offline") },
                Endpoint("fixture", 9000, "pin"),
            )
        val result =
            VolumeControls()
                .adjust("down", tv, bar, false, VolumeRoute(VolumeOutput.BOTH, "speaker"))
        assertNull(result.televisionError)
        assertEquals(IllegalStateException().userMessage(), result.soundbarError)
        assertEquals(0, seen.single().rows("KEYLIST").single().getInt("CODE"))
        val state = json()
        assertNull(Jellyfin.playing(state) { error("TV should not be queried") })
        tv.key("play", "tv")
        assertEquals(2, seen.last().rows("KEYLIST").single().getInt("CODESET"))
    }
}
