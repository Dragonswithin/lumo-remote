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
        val remote = PictureModes(Device(this, Endpoint("tv", 7345, "picture-test")))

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
            val save =
                json(
                    "CNAME" to "save_picture_mode",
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
                        if (method == "PUT") current = body!!.getString("VALUE")
                        listOf(mode)
                    }
                    "picture" -> listOf(mode, level)
                    "brightness" -> {
                        if (method == "PUT") brightness[current] = body!!.getInt("VALUE")
                        listOf(level)
                    }
                    "picture_mode_edit" -> listOf(save)
                    "save_picture_mode" -> {
                        if (method == "PUT") {
                            if (!acceptSave) throw RemoteException("Save declined.")
                            val name = body!!.getString("VALUE")
                            brightness[name] = brightness.getValue(current)
                            current = name
                            // A device can save successfully, then drop its reply.
                            throw IOException("Lost reply.")
                        }
                        listOf(save)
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
