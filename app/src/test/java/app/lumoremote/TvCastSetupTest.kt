/**
 * Tests per-TV Cast status and independent consent fields with simulated replies on the JVM.
 * No storage or network calls. JUnit fails on unexpected requests or ambiguous conclusions.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class TvCastSetupTest {
    private val root = "/menu_native/dynamic/tv_settings/cast/"
    private val primary = Endpoint("192.0.2.50", 7345, "pin", "paired")
    private val other = primary.copy(host = "192.0.2.51")
    private var policy = json(
        "TYPE" to "T_STRING_V1", "CNAME" to GOOGLE_PRIVACY, "VALUE" to "FALSE", "HASHVAL" to 10,
    )
    private var terms = json("CNAME" to "tos_accepted", "VALUE" to "TRUE")
    private var missing = ""
    private val reads = mutableListOf<String>()
    private val transport = DeviceTransport { device, method, path, body ->
        assertEquals("GET", method)
        assertNull(body)
        assertTrue(path.startsWith(root))
        val key = path.substringAfterLast('/')
        reads += key
        if (key == missing) throw IOException("Unavailable")
        val item = when (key) {
            "tos_accepted" -> if (device == primary) terms else terms.copyJson().put("VALUE", "false")
            GOOGLE_PRIVACY -> if (device == primary) policy else policy.copyJson().put("VALUE", "TRUE")
            else -> error("Unexpected request")
        }
        DeviceReply(json("ITEMS" to JSONArray().put(item)), "pin")
    }

    @Test
    fun acceptedTermsAndAnOffPrivacyChoiceRemainIndependentAndSpecificToEachTv() {
        val first = Device(transport, primary).readCastSetup()
        assertEquals(TvCastSetup(TvTerms.ACCEPTED, false), first)
        assertEquals(R.string.cast_opt_in_off, first.label)
        assertEquals(R.string.privacy_terms_accepted, first.terms.label)
        assertEquals(R.string.cast_terms_accepted, first.help)
        val second = Device(transport, other).readCastSetup()
        assertEquals(TvCastSetup(TvTerms.PENDING, true), second)
        assertEquals(R.string.cast_opt_in_on, second.label)
        assertEquals(R.string.privacy_terms_pending, second.terms.label)
        assertEquals(R.string.cast_terms_pending, second.help)
        assertEquals(listOf("tos_accepted", GOOGLE_PRIVACY, "tos_accepted", GOOGLE_PRIVACY), reads)
    }

    @Test
    fun unreadableOrMismatchedReportsNeverCountAsAnOptOutOrConsent() {
        val tv = Device(transport, primary)
        missing = GOOGLE_PRIVACY
        assertEquals(TvCastSetup(TvTerms.ACCEPTED, null), tv.readCastSetup())
        missing = "tos_accepted"
        val unknown = tv.readCastSetup()
        assertEquals(TvCastSetup(TvTerms.UNKNOWN, false), unknown)
        assertEquals(R.string.cast_terms_unknown, unknown.help)
        assertEquals(R.string.privacy_terms_unknown, unknown.terms.label)
        missing = ""
        terms.put("CNAME", GOOGLE_PRIVACY)
        policy.put("CNAME", "tos_accepted")
        assertEquals(TvCastSetup(TvTerms.UNKNOWN, null), tv.readCastSetup())
        policy.put("CNAME", GOOGLE_PRIVACY).put("TYPE", "T_ACTION_V1")
        assertEquals(R.string.cast_opt_in_unknown, tv.readCastSetup().label)
        policy.put("TYPE", "T_STRING_V1").put("VALUE", "unreported")
        assertNull(tv.readCastSetup().googleOptIn)
    }

    @Test
    fun settingsCopiesCannotTransferConsentOrSetupBroadcastsToAnyDevice() {
        for (type in WifiDevice.entries) {
            assertFalse(type.backupFolder("cast"))
            for (field in listOf("tos_accepted", GOOGLE_PRIVACY, "soft_ap_status", "soft_ap_mode")) {
                for (kind in listOf(ControlKind.CHOICE, ControlKind.RANGE, ControlKind.TEXT)) {
                    val value = if (kind == ControlKind.RANGE) "1" else "On"
                    assertThrows(IllegalArgumentException::class.java) {
                        SavedSetting(type, "cast/$field", "Cast setting", kind, value)
                    }
                }
            }
        }
    }

    @Test
    fun reviewReusesTheFreshAppTermsCheckAndRereadsThePrivacyChoice() {
        val tv = Device(transport, primary)
        assertEquals(false, tv.readCastSetup(TvTerms.ACCEPTED).googleOptIn)
        policy.put("VALUE", "On")
        assertEquals(true, tv.readCastSetup(TvTerms.ACCEPTED).googleOptIn)
        assertEquals(listOf(GOOGLE_PRIVACY, GOOGLE_PRIVACY), reads)
    }
}
