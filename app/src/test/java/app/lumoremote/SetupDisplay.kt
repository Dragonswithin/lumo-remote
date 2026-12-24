/**
 * Serves a paired TV's setup and privacy menus synchronously to JVM tests. State and requests live
 * only in this fixture. Invalid PINs and unauthorized reads fail like rejected device calls.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*

internal class SetupDisplay : SetupNetwork {
    var pin = "fixture-cert"
    var authenticate = true
    var writes = 0
    var power: Int? = 1
    var powerRead: () -> Unit = {}
    var powerMode = "Eco Mode"
    var modeWrites = 0
    var offerQuickStart = true
    var ignoreFirstModeWrite = false
    var viewing = "On"
    var challenge = json("CHALLENGE_TYPE" to 1, "PAIRING_REQ_TOKEN" to 7)
    var refusal: String? = null
    val paths = mutableListOf<String>()

    override fun deviceName() = "Test phone"

    var discovered = emptyList<DiscoveredDevice>()
    val info = json("SETTINGS_ROOT" to "tv_settings", "MODEL_NAME" to "Display", "SERIAL_NUMBER" to "fixture")

    override fun discover(
        type: WifiDevice,
        budget: DiscoveryBudget,
        heard: (List<DiscoveredDevice>) -> Unit,
    ): List<DiscoveredDevice> {
        announced.forEach(heard)
        return discovered
    }

    /** What the search reports before it ends, oldest first. */
    var announced = emptyList<List<DiscoveredDevice>>()

    override fun lanAddress(input: String) = input

    var hotspot: SetupHotspot? = null

    override fun setupHotspot() = checkNotNull(hotspot)

    override fun exchange(
        device: Endpoint,
        method: String,
        path: String,
        body: JSONObject?,
    ): DeviceReply {
        paths.add(path)
        if (path != INFO) assertEquals(pin, device.pin)
        fun listing(vararg items: JSONObject) = json("ITEMS" to JSONArray(items.toList()))
        val r =
            when (path) {
                INFO -> listing(json("VALUE" to info))
                "/pairing/start" -> {
                    refusal?.let { SmartCastProtocol.requireSuccess(it) }
                    json("ITEM" to challenge)
                }
                "/pairing/cancel" -> JSONObject()
                "/pairing/pair" -> {
                    assertEquals(
                        challenge.getInt("PAIRING_REQ_TOKEN"),
                        body!!.getInt("PAIRING_REQ_TOKEN"),
                    )
                    if (body.string("RESPONSE_VALUE") != "0123") throw RemoteException("Wrong PIN")
                    json("ITEM" to json("AUTH_TOKEN" to "fixture-token"))
                }
                "/menu_native/static/tv_settings/system",
                "/menu_native/dynamic/tv_settings/system",
                "/menu_native/dynamic/tv_settings/system/power_mode" -> {
                    assertEquals("fixture-token", device.auth)
                    if (method == "PUT") {
                        assertTrue(offerQuickStart)
                        assertEquals(71, body!!.getInt("HASHVAL"))
                        modeWrites++
                        if (modeWrites != 1 || !ignoreFirstModeWrite)
                            powerMode = body.getString("VALUE")
                    }
                    listing(
                        json(
                            "CNAME" to "power_mode",
                            "TYPE" to "T_LIST_V1",
                            "HASHVAL" to 71,
                            "VALUE" to powerMode,
                            "ELEMENTS" to
                                JSONArray(
                                    if (offerQuickStart) listOf("Eco Mode", "Quick Start")
                                    else listOf("Eco Mode")
                                ),
                        )
                    )
                }
                INPUT + "s" -> {
                    assertEquals("fixture-token", device.auth)
                    if (!authenticate) throw RemoteException("Unauthorized")
                    listing(json("VALUE" to JSONArray()))
                }
                "/state/device/power_mode" -> {
                    powerRead()
                    listing(json("CNAME" to "power_mode", "VALUE" to power))
                }
                else -> {
                    if ("advertising" in path) listing()
                    else {
                        if (method == "PUT") {
                            writes++
                            viewing = body!!.getString("VALUE")
                        }
                        listing(
                            json(
                                "CNAME" to "smart_interactivity",
                                "TYPE" to "T_LIST_V1",
                                "HASHVAL" to 4,
                                "VALUE" to viewing,
                                "ELEMENTS" to JSONArray(listOf("Off", "On")),
                            )
                        )
                    }
                }
            }
        return DeviceReply(r, pin)
    }
}
