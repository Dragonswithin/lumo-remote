/**
 * Verifies on the JVM how a TV with Lumo TV reports and changes its choices for Google Chromecast.
 * A simulated TV answers in memory. Unexpected paths and writes fail the test.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LumoTvPrivacyTest {
    private val cast = "/menu_native/dynamic/tv_settings/cast"
    private val about = "/menu_native/dynamic/tv_settings/$TV_INFORMATION"
    private val values = CastChoice.entries.associate { it.setting to "Off" }.toMutableMap()
    private var software: String? = LUMO_TV
    private var failOn = ""
    private var readOnly = false
    private var ignoresChanges = false
    private val written = mutableListOf<String>()
    private val requested = mutableListOf<String>()

    private fun row(name: String) = json(
        "CNAME" to name, "TYPE" to "T_LIST_V1", "VALUE" to values.getValue(name), "HASHVAL" to 7 + written.size,
        "ELEMENTS" to JSONArray(listOf("Off", "On")),
    ).apply { if (readOnly) put("READONLY", "TRUE") }

    private val tv = Device(DeviceTransport { _, method, url, payload ->
        val rows = mutableListOf<JSONObject>()
        val name = url.removePrefix("$cast/")
        requested += url
        if (url == failOn) throw IOException()
        when {
            method == "PUT" -> {
                assertTrue(url, name in values)
                assertEquals("MODIFY", payload!!.getString("REQUEST"))
                assertEquals(7 + written.size, payload.getInt("HASHVAL"))
                if (!ignoresChanges) values[name] = payload.getString("VALUE")
                written += "$name=${payload.getString("VALUE")}"
            }
            url == "/state/device/power_mode" -> rows += json("CNAME" to "power_mode", "VALUE" to 1)
            url == about -> software?.let { rows += json("CNAME" to TV_SOFTWARE, "VALUE" to it) }
            url == cast -> rows += values.keys.map(::row)
            name in values -> rows += row(name)
            else -> error("unexpected $url")
        }
        DeviceReply(json("ITEMS" to JSONArray(rows)), "pin")
    }, Endpoint("192.0.2.50", 7345, "pin", "paired"))

    @Test
    fun nothingIsAcceptedOrReportedUntilTheOwnerSaysSo() {
        val privacy = tv.lumoTvPrivacy()!!
        assertEquals(false, privacy.accepted)
        assertEquals(mapOf(CastChoice.USAGE to false, CastChoice.CRASHES to false), privacy.reports)
        assertTrue(written.isEmpty())
    }

    @Test
    fun acceptingAndWithdrawingChangeOnlyTheTerms() {
        tv.choose(CastChoice.TERMS, true)
        assertEquals(LumoTvPrivacy(mapOf(CastChoice.TERMS to true, CastChoice.USAGE to false,
            CastChoice.CRASHES to false)), tv.lumoTvPrivacy())
        tv.choose(CastChoice.TERMS, true)
        tv.choose(CastChoice.TERMS, false)
        assertEquals(listOf("google_terms=On", "google_terms=Off"), written)
        assertEquals(false, tv.lumoTvPrivacy()?.accepted)
    }

    @Test
    fun aChoiceThatTheTvDoesNotConfirmFails() {
        ignoresChanges = true
        assertThrows(IllegalStateException::class.java) { tv.choose(CastChoice.TERMS, true) }
        readOnly = true
        assertThrows(IllegalArgumentException::class.java) { tv.choose(CastChoice.TERMS, true) }
        assertEquals(1, written.size)
    }

    @Test
    fun aTvWithoutChromecastHasNothingToAccept() {
        values.clear()
        val privacy = tv.lumoTvPrivacy()!!
        assertNull(privacy.accepted)
        assertTrue(privacy.reports.isEmpty())
    }

    @Test
    fun otherTvsKeepTheirOwnPage() {
        for (name in listOf(null, "SmartCast")) {
            software = name
            assertNull(tv.lumoTvPrivacy())
        }
        software = LUMO_TV
        failOn = about
        assertNull(tv.lumoTvPrivacy())
        assertTrue("another TV was asked for Lumo TV's choices", requested.none { it.startsWith(cast) })
    }

    @Test
    fun lumoTvThatDoesNotListItsChoicesIsNotTakenForOneWithoutChromecast() {
        failOn = cast
        assertThrows(IOException::class.java) { tv.lumoTvPrivacy() }
    }

    @Test
    fun theMenusStillRefuseEveryChangeUnderCast() {
        assertThrows(IllegalArgumentException::class.java) { Menus(tv, "tv").change("cast", "google_terms", "On") }
        assertTrue(written.isEmpty())
    }
}
