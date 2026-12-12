/**
 * Exercises per-input Full UHD Color discovery, selection and readback against in-memory firmware.
 * The tests run synchronously on the JVM and perform no disk or network I/O.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TvInputsTest {
    private val colors = mutableMapOf("hdmi1" to "On", "hdmi3" to "Off", "hdmi4" to "Off")
    private val writes = mutableListOf<Pair<String, String>>()
    private var selected = "hdmi1"
    private var readOnly = setOf("hdmi4")
    private var acceptInput = true
    private var acceptColor = true

    private fun listing(vararg items: JSONObject) = json("ITEMS" to JSONArray(items.toList()))

    private val tv =
        Device(
            { _, method, path, body ->
                val key = path.substringAfterLast('/')
                val input = path.substringAfter("/devices/").substringBefore('/')
                val response =
                    when {
                        path == INPUT + "s" -> {
                            val rows =
                                listOf(
                                        "hdmi1",
                                        "hdmi2",
                                        "hdmi3",
                                        "hdmi4",
                                        "hdmi5",
                                        "hdmi6",
                                        "cast",
                                        "airplay",
                                    )
                                    .map {
                                        json(
                                            "CNAME" to it,
                                            "NAME" to it.uppercase(),
                                            "SELECTED" to (it == selected),
                                            "ENABLED" to (it != "hdmi6"),
                                            "CUSTOM_NAME" to
                                                if (it == "hdmi1" || it == "hdmi3") "Console"
                                                else "",
                                        )
                                    }
                            listing(json("VALUE" to JSONArray(rows)))
                        }
                        path == INPUT -> {
                            if (method == "PUT") {
                                assertEquals(59, body!!.getInt("HASHVAL"))
                                val name = body.getString("VALUE")
                                writes += key to name
                                if (acceptInput) selected = name.lowercase()
                            }
                            listing(json("VALUE" to selected.uppercase(), "HASHVAL" to 59))
                        }
                        input == "hdmi5" -> throw RemoteException("Menu unavailable.")
                        input == "hdmi2" -> listing()
                        input in colors -> {
                            val item = json("CNAME" to "hdmi_color")
                            if (path.startsWith("/menu_native/static/")) {
                                // The static default differs from the live value on the initially
                                // selected input.
                                item
                                    .put("TYPE", "T_LIST_V1")
                                    .put("ELEMENTS", JSONArray(listOf("Off", "On")))
                                    .put("VALUE", "Off")
                            } else {
                                if (method == "PUT") {
                                    assertEquals("hdmi_color", key)
                                    assertEquals(input, selected)
                                    assertEquals(37, body!!.getInt("HASHVAL"))
                                    val value = body.getString("VALUE")
                                    writes += input to value
                                    if (acceptColor) colors[input] = value
                                }
                                item
                                    .put("VALUE", colors[input])
                                    .put("HASHVAL", 37)
                                    .put("READONLY", input in readOnly)
                            }
                            listing(item)
                        }
                        else -> error("Unexpected fixture path $path")
                    }
                DeviceReply(response, "fixture")
            },
            Endpoint("192.0.2.12", 7345, "fixture", "fixture-token"),
        )

    @Test
    fun offersBothChoicesForEachWritablePortAndHighlightsOnlyTheActiveCombination() {
        val options = tv.inputOptions()
        assertEquals(
            listOf(
                "Console (hdmi1) · UHD On",
                "Console (hdmi1) · UHD Off",
                "HDMI2",
                "Console (hdmi3) · UHD On",
                "Console (hdmi3) · UHD Off",
                "HDMI4",
                "HDMI5",
                "CAST",
            ),
            options.map { it.label },
        )
        assertEquals("Console (hdmi1) · UHD On", options.single { it.selected }.label)
        selected = "hdmi2"
        assertEquals("HDMI2", tv.inputOptions().single { it.selected }.label)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun selectsThenAppliesOnTheChosenPortAndSkipsRedundantWrites() {
        assertTrue(tv.selectInput("hdmi3", UhdColor.ON))
        assertEquals(listOf("current_input" to "HDMI3", "hdmi3" to "On"), writes)
        assertTrue(tv.selectInput("hdmi3", UhdColor.ON))
        assertEquals(2, writes.size)
        assertTrue(tv.selectInput("hdmi3", UhdColor.OFF))
        assertEquals("hdmi3" to "Off", writes.last())
        assertEquals("Console (hdmi3) · UHD Off", tv.inputOptions().single { it.selected }.label)
        assertEquals("On", colors["hdmi1"])
    }

    @Test
    fun staleOptionsAndRejectedSwitchesCannotChangeAnotherPort() {
        tv.inputOptions()
        readOnly = readOnly + "hdmi3"
        for (id in listOf("hdmi2", "hdmi3", "cast", "hdmi6", "../hdmi3")) {
            assertThrows(IllegalStateException::class.java) { tv.selectInput(id, UhdColor.ON) }
        }
        assertTrue(writes.isEmpty())
        readOnly = emptySet()
        acceptInput = false
        assertFalse(tv.selectInput("hdmi3", UhdColor.ON))
        assertEquals(listOf("current_input" to "HDMI3"), writes)
        assertEquals("Off", colors["hdmi3"])
    }

    @Test
    fun failedColorReadbackIsReportedAndRetryOnTheNowSelectedInputIsSafe() {
        acceptColor = false
        assertThrows(IllegalArgumentException::class.java) { tv.selectInput("hdmi3", UhdColor.ON) }
        assertEquals("hdmi3", selected)
        assertEquals("Off", colors["hdmi3"])
        acceptColor = true
        assertTrue(tv.selectInput("hdmi3", UhdColor.ON))
        assertEquals(1, writes.count { it.first == "current_input" })
    }
}
