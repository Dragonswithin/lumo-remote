/**
 * Tests device contracts with in-memory firmware replies on the JVM. No files or network are used.
 * JUnit reports assertion failures.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PictureAndWifiTest {
    private fun listing(vararg items: JSONObject) = json("ITEMS" to JSONArray(items.toList()))

    private class PictureTv(private val acceptSave: Boolean) : DeviceTransport {
        val brightness = mutableMapOf("Standard" to 50, "Cinema" to 40)
        var current = "Cinema"
        var input = "hdmi1"
        var lostReads = 0
        var saves = 0
        var onSave: () -> Unit = {}
        var onActionRead: () -> Unit = {}
        var tunerEnabled = true
        var tunerWritable = true
        val actions = mutableListOf<String>()
        val device = Device(this, Endpoint("tv", 7345, "picture-test"))
        val remote = PictureModes(device) { port, mode, original ->
            assertEquals(input, port)
            assertEquals(current, mode)
            val before = brightness.getValue(mode).toString()
            assertEquals(before, original["picture/brightness"])
            return@PictureModes { assertEquals(before, brightness.getValue(mode).toString()) }
        }

        override fun exchange(
            device: Endpoint,
            method: String,
            path: String,
            body: JSONObject?,
        ): DeviceReply {
            val name = path.substringAfterLast('/')
            val mode =
                json(
                    "CNAME" to "picture_mode",
                    "VALUE" to current,
                    "HASHVAL" to 23,
                    "ELEMENTS" to JSONArray(brightness.keys.toList()),
                    "TYPE" to "T_LIST_V1",
                )
            val level =
                json(
                    "CNAME" to "brightness",
                    "VALUE" to brightness.getValue(current),
                    "HASHVAL" to 31,
                    "MINIMUM" to 0,
                    "MAXIMUM" to 100,
                    "INCREMENT" to 1,
                    "TYPE" to "T_VALUE_V1",
                )
            fun tool(action: String) =
                json(
                    "CNAME" to action,
                    "TYPE" to "T_ACTION_V1",
                    "HASHVAL" to 43,
                    "VALUE" to "T_ACTION_V1",
                )
            val items =
                when (name) {
                    "deviceinfo" ->
                        listOf(
                            json(
                                "VALUE" to
                                    json(
                                        "SYSTEM_PICTURE_MODES" to
                                            JSONArray(listOf("Standard", "Cinema"))
                                    )
                            )
                        )
                    "current_inputs" ->
                        listOf(
                            json(
                                "VALUE" to
                                    JSONArray()
                                        .put(
                                            json(
                                                "CNAME" to input,
                                                "NAME" to input,
                                                "SELECTED" to true,
                                            )
                                        )
                            )
                        )
                    "picture_mode" -> {
                        if (method == "GET" && saves > 0 && lostReads > 0) {
                            lostReads--
                            throw IOException("Lost mode read")
                        }
                        if (method == "PUT") current = body!!.getString("VALUE")
                        listOf(mode)
                    }
                    "picture" -> listOf(mode, level)
                    "more_picture" -> emptyList()
                    "color_calibration" -> listOf(tool(RESET_TUNER).put("ENABLED", tunerEnabled))
                    RESET_TUNER -> {
                        if (method == "PUT") {
                            assertEquals("ACTION", body!!.getString("REQUEST"))
                            assertEquals(43, body.getInt("HASHVAL"))
                            assertEquals("T_ACTION_V1", body.getString("VALUE"))
                            actions += name
                        } else onActionRead()
                        listOf(tool(name).put("READONLY", !tunerWritable))
                    }
                    "brightness" -> {
                        if (method == "PUT") brightness[current] = body!!.getInt("VALUE")
                        listOf(level)
                    }
                    "picture_mode_edit" ->
                        listOf(
                            tool("save_picture_mode"),
                            tool("delete_picture_mode"),
                            tool("reset_picture_mode"),
                        )
                    "delete_picture_mode",
                    "reset_picture_mode" -> {
                        if (method == "PUT") {
                            assertEquals("ACTION", body!!.getString("REQUEST"))
                            assertEquals(43, body.getInt("HASHVAL"))
                            actions += body.getString("VALUE")
                            val level = brightness.remove(current)!!
                            if (name == "delete_picture_mode") current = "Standard"
                            else {
                                current = current.removeSuffix("*")
                                brightness[current] = level
                            }
                        } else onActionRead()
                        listOf(tool(name))
                    }
                    "save_picture_mode" -> {
                        if (method == "PUT") {
                            saves++
                            onSave()
                            if (!acceptSave) throw RemoteException("Save declined.")
                            val name = body!!.getString("VALUE")
                            brightness[name] = brightness.getValue(current)
                            current = name
                            // A device can save successfully, then drop its reply.
                            throw IOException("Lost reply.")
                        }
                        listOf(tool(name))
                    }
                    else -> error(path)
                }
            return DeviceReply(json("ITEMS" to JSONArray(items)), "picture-test")
        }

        fun draft() =
            PictureDraft(
                "Evening",
                "Standard",
                remote.current().context,
                mapOf("picture/brightness" to "27"),
            )
    }

    @Test
    fun calibrationResetRequiresTheCurrentContextAndBothLivePermissions() {
        val tv = PictureTv(false)
        val shown = tv.remote.current()
        val menu = Menus(tv.device, "tv")
        assertThrows(IllegalArgumentException::class.java) { menu.action(CALIBRATION, RESET_TUNER) }
        tv.tunerEnabled = false
        assertThrows(IllegalArgumentException::class.java) { tv.remote.resetTuner(shown) }
        tv.tunerEnabled = true
        tv.tunerWritable = false
        assertThrows(IllegalArgumentException::class.java) { tv.remote.resetTuner(shown) }
        tv.tunerWritable = true
        tv.onActionRead = { tv.input = "hdmi2" }
        assertThrows(IllegalArgumentException::class.java) { tv.remote.resetTuner(shown) }
        tv.onActionRead = { tv.current = "Standard" }
        tv.input = "hdmi1"
        assertThrows(IllegalArgumentException::class.java) { tv.remote.resetTuner(shown) }
        assertTrue(tv.actions.isEmpty())
        tv.onActionRead = {}
        tv.remote.resetTuner(tv.remote.current())
        assertEquals(listOf(RESET_TUNER), tv.actions)
    }

    @Test
    fun pictureActionsUseTheExactModeNameAndConfirmReadback() {
        val tv = PictureTv(false)
        tv.current = "Custom*"
        tv.brightness[tv.current] = 42
        val action = "delete_picture_mode"
        assertEquals("Standard", tv.remote.action(action, tv.remote.current()))
        assertEquals(listOf("Custom*"), tv.actions)
        assertThrows(IllegalArgumentException::class.java) {
            tv.remote.action(action, tv.remote.current())
        }
        tv.current = "Cinema*"
        tv.brightness[tv.current] = 51
        assertEquals("Cinema", tv.remote.action("reset_picture_mode", tv.remote.current()))
        assertEquals(listOf("Custom*", "Cinema*"), tv.actions)
    }

    @Test
    fun modeActionsRejectLateChangesOfInputModeOrModificationMarker() {
        for (action in listOf("delete_picture_mode", "reset_picture_mode")) {
            val tv = PictureTv(false)
            for (name in listOf("Day*", "Day", "Night*")) tv.brightness[name] = 42
            tv.current = "Day*"
            val shown = tv.remote.current()
            for (replacement in listOf("Night*", "Day", "Day*")) {
                tv.current = "Day*"
                tv.onActionRead = {
                    tv.current = replacement
                    if (replacement == "Day*") tv.input = "hdmi2"
                }
                val error = assertThrows(IllegalArgumentException::class.java) {
                    tv.remote.action(action, shown)
                }
                assertEquals(R.string.issue_picture_changed, error.userMessage().id)
            }
            assertThrows(IllegalArgumentException::class.java) {
                Menus(tv.device, "tv").action(EDIT_MODES, action)
            }
            assertTrue(tv.actions.isEmpty())
        }
    }

    @Test
    fun customModeKeepsItsDraftAndRestoresStartingPresetAfterLostReply() {
        val tv = PictureTv(true)
        assertEquals("Evening", tv.remote.create(tv.draft()))
        assertEquals("Evening", tv.current)
        assertEquals(mapOf("Standard" to 50, "Cinema" to 40, "Evening" to 27), tv.brightness)
    }

    @Test
    fun failedSaveRestoresTheOriginalInputModeAndPresetValues() {
        val tv = PictureTv(false)
        assertThrows(RemoteException::class.java) { tv.remote.create(tv.draft()) }
        assertEquals("Cinema", tv.current)
        assertEquals(mapOf("Standard" to 50, "Cinema" to 40), tv.brightness)
    }

    @Test
    fun lostSaveReplyAndModeReadsNeverResendAndRestoreTheStartingPreset() {
        for (saved in listOf(false, true)) {
            val tv = PictureTv(saved)
            tv.lostReads = 2
            val outcome = runCatching { tv.remote.create(tv.draft()) }
            assertEquals(1, tv.saves)
            assertEquals(0, tv.lostReads)
            assertEquals(50, tv.brightness["Standard"])
            assertEquals(if (saved) "Evening" else "Cinema", tv.current)
            assertEquals(saved, outcome.isSuccess)
        }
    }

    @Test
    fun unknownSaveOrChangedInputWarnsWithoutBlindlyRestoring() {
        for (changedInput in listOf(false, true)) {
            val tv = PictureTv(false)
            tv.onSave = { if (changedInput) tv.input = "cast" else tv.lostReads = 10 }
            val failure = assertThrows(IllegalStateException::class.java) {
                tv.remote.create(tv.draft())
            }
            val message = failure.userMessage()
            assertEquals(R.string.issue_restore_picture, message.id)
            assertEquals("Standard, Brightness", message.arguments.single())
            assertEquals(1, tv.saves)
            assertEquals("Standard", tv.current)
            assertEquals(27, tv.brightness["Standard"])
        }
    }

    @Test
    fun changingInputInvalidatesAnOpenPictureDraft() {
        val tv = PictureTv(true)
        val draft = tv.draft()
        tv.input = "cast"
        assertThrows(IllegalArgumentException::class.java) { tv.remote.create(draft) }
        assertEquals("Cinema", tv.current)
        assertEquals(2, tv.brightness.size)
    }

    @Test
    fun soundbarJoinUsesAdvertisedAccessPointAndFreshHashes() {
        val operations = mutableListOf<String>()
        val fake = DeviceTransport { _, method, path, body ->
            val name = path.substringAfterLast('/')
            val leaf =
                json(
                    "CNAME" to name,
                    "VALUE" to "T_ACTION_V1",
                    "HASHVAL" to 61,
                    "TYPE" to "T_ACTION_V1",
                )
            if (name == "wireless_access_points")
                leaf.put("VALUE", JSONArray().put(json("NAME" to "LAN", "EM" to "WPA2")))
            if (method == "PUT") {
                operations.add(name)
                assertEquals(61, body!!.getInt("HASHVAL"))
                if (name == "current_access_point")
                    assertEquals("LAN", body.rows("VALUE").single().string("NAME"))
                if (name == "set_wifi_password") {
                    assertEquals("example-only", body.getString("VALUE"))
                    throw IOException("Hotspot disconnected")
                }
            }
            DeviceReply(listing(leaf), "pin")
        }
        val bar = DeviceWifi(Device(fake, Endpoint("bar", 9000, "pin")), WifiDevice.SOUNDBAR)
        bar.join("LAN", "example-only")
        assertEquals(
            listOf(
                "start_ap_search",
                "current_access_point",
                "set_wifi_password",
                "stop_ap_search",
            ),
            operations,
        )
        operations.clear()
        assertThrows(IllegalArgumentException::class.java) { bar.join("LAN", "") }
        assertEquals(listOf("start_ap_search", "stop_ap_search"), operations)
    }
}
