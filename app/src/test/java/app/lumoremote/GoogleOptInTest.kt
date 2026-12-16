/**
 * Verifies a single TV's explicit Google privacy request and conservative readback on the JVM.
 * Synchronous simulated replies keep everything in memory. Unexpected paths and writes fail tests.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GoogleOptInTest {
    private val endpoint = Endpoint("192.0.2.50", 7345, "pin", "paired")
    private val offer = GoogleOptIn("tv", endpoint.host)
    private val base = "/menu_native/dynamic/tv_settings/cast"
    private val path = "$base/$GOOGLE_PRIVACY"
    private val static = base.replace("/dynamic/", "/static/")
    private val power = json("CNAME" to "power_mode", "VALUE" to 1)
    private val terms = json("CNAME" to "tos_accepted", "VALUE" to "TRUE")
    private fun row() = json(
        "TYPE" to "T_STRING_V1", "CNAME" to GOOGLE_PRIVACY, "HASHVAL" to 41, "VALUE" to "FALSE",
    )
    private val menu = row()
    private val metadata = json("CNAME" to GOOGLE_PRIVACY)
    private var current = row().put("HASHVAL", 73)
    private var response = row().put("VALUE", "TRUE")
    private var omitListing = false
    private var duplicate = false
    private var failOn = ""
    private val requests = mutableListOf<String>()
    private val changes = mutableListOf<JSONObject>()
    private val network = DeviceTransport { peer, method, url, payload ->
        assertEquals(endpoint, peer)
        requests.add("$method $url")
        val values = JSONArray()
        if (method == "PUT") {
            assertEquals(path, url)
            changes += requireNotNull(payload)
            if (failOn == "PUT") throw IOException()
            current = response
        } else {
            assertEquals("GET", method)
            assertNull(payload)
            when (url) {
                "/state/device/power_mode" -> values.put(power)
                "$base/tos_accepted" -> values.put(terms)
                static -> values.put(metadata)
                base -> if (!omitListing) values.put(menu)
                path -> {
                    if (failOn == "readback" && changes.isNotEmpty()) throw IOException()
                    values.put(current)
                    if (duplicate) values.put(current)
                }
                else -> error("unexpected path")
            }
        }
        DeviceReply(json("ITEMS" to values), "pin")
    }
    private val tv = Device(network, endpoint)

    private fun page(): TvCastSetup {
        val setting = Menus(tv, "tv").items("cast")[GOOGLE_PRIVACY]
        return tv.readCastSetup(target = offer.tvId, advertised = setting)
    }

    private fun submit() = tv.optInToGoogle(offer) { true }

    @Test
    fun reviewOpensOnlyTheFixedPolicyAndIsBoundToATvAndAddress() {
        assertEquals("https://policies.google.com/privacy", GOOGLE_POLICY_URL)
        val selected = RemoteDevice(offer.tvId, "tv", offer.host, "Test TV", false, null, null)
        assertEquals(offer, page().offer)
        assertTrue(offer.matches(selected))
        assertFalse(offer.matches(selected.copy(id = "another")))
        assertFalse(offer.matches(selected.copy(kind = "soundbar")))
        assertFalse(offer.matches(selected.copy(host = "192.0.2.52")))
        assertNull(tv.readCastSetup().offer)
        assertTrue(changes.isEmpty())
    }

    @Test
    fun confirmedWriteUsesTheFreshLeafHashOnceAndChecksTheSameTv() {
        assertEquals(offer, page().offer)
        requests.clear()
        current.put("HASHVAL", 91).put("VALUE", "false")
        response.put("VALUE", "true")
        submit()
        assertEquals(
            listOf(
                "GET /state/device/power_mode", "GET $base/tos_accepted", "GET $static", "GET $base",
                "GET $path", "PUT $path", "GET $path",
            ),
            requests,
        )
        val body = changes.single()
        assertEquals(3, body.length())
        assertEquals("TRUE", body.get("VALUE"))
        assertEquals("MODIFY", body.get("REQUEST"))
        assertEquals(91, body.get("HASHVAL"))
        assertEquals(TvCastSetup(TvTerms.ACCEPTED, true), page())
        assertThrows(IllegalArgumentException::class.java) { submit() }
        assertEquals(1, changes.size)
    }

    @Test
    fun aChangedDestinationMissingPairingOrCancellationPreventsSubmission() {
        val moved = endpoint.copy(host = "192.0.2.51")
        for (peer in listOf(moved, endpoint.copy(auth = null), endpoint.copy(pin = null))) {
            assertThrows(IllegalArgumentException::class.java) {
                Device(network, peer).optInToGoogle(offer) { true }
            }
        }
        assertThrows(IllegalArgumentException::class.java) { tv.optInToGoogle(offer) { false } }
        assertTrue(requests.isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            tv.optInToGoogle(offer) { requests.lastOrNull() != "GET $path" }
        }
        assertEquals("GET $path", requests.last())
        assertTrue(changes.isEmpty())
    }

    @Test
    fun pendingOrUnverifiedTermsAndStandbyNeverGetWrites() {
        for (value in listOf("FALSE", "unknown", "")) {
            terms.put("VALUE", value)
            assertNull(page().offer)
            assertThrows(IllegalArgumentException::class.java) { submit() }
        }
        terms.put("VALUE", "TRUE")
        for (value in listOf(0, 2)) {
            power.put("VALUE", value)
            assertThrows(IllegalStateException::class.java) { submit() }
        }
        assertTrue(changes.isEmpty())
    }

    @Test
    fun unsupportedFieldsStayReadOnlyEvenWhenTheEarlierReviewWasValid() {
        assertNotNull(page().offer)
        fun blocked() {
            assertNull(page().offer)
            assertThrows(IllegalArgumentException::class.java) { submit() }
        }
        for ((field, value) in listOf(
            "VALUE" to "Off", "VALUE" to false, "VALUE" to "TRUE", "VALUE" to 0,
            "ENABLED" to false, "READONLY" to true, "TYPE" to "T_ACTION_V1",
            "CNAME" to "tos_accepted", "HASHVAL" to JSONObject.NULL, "HASHVAL" to "", "HASHVAL" to json(),
        )) {
            current = row().put(field, value)
            blocked()
        }
        current = row()
        duplicate = true
        blocked()
        duplicate = false
        omitListing = true
        blocked()
        omitListing = false
        menu.put("VALUE", "TRUE")
        blocked()
        menu.put("VALUE", "FALSE").put("ENABLED", false)
        blocked()
        menu.remove("ENABLED")
        metadata.put("READONLY", true)
        blocked()
        assertTrue(changes.isEmpty())
    }

    @Test
    fun noAcknowledgementOrUncertainReplyMeansCheckAgainWithoutRetrying() {
        for (failure in listOf("PUT", "readback", "off", "on", "other")) {
            changes.clear()
            failOn = failure
            current = row()
            response = when (failure) {
                "off" -> row()
                "on" -> row().put("VALUE", "On")
                "other" -> row().put("VALUE", "TRUE").put("CNAME", "tos_accepted")
                else -> row().put("VALUE", "TRUE")
            }
            val error = assertThrows(Exception::class.java) { submit() }
            assertEquals(R.string.cast_choice_unconfirmed, error.userMessage().id)
            assertEquals(1, changes.size)
        }
    }

    @Test
    fun genericEditorsCannotSendGoogleOrCastTermsChoicesToEitherDevice() {
        for (kind in listOf("tv", "soundbar")) {
            for (field in listOf(GOOGLE_PRIVACY, "tos_accepted")) {
                assertThrows(IllegalArgumentException::class.java) {
                    Menus(tv, kind).change("cast", field, "TRUE")
                }
            }
        }
        assertTrue(requests.isEmpty())
    }
}
