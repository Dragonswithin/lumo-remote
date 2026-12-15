/**
 * Exercises TV playback matching with in-memory Jellyfin replies on the JVM. No I/O or storage.
 * JUnit reports any match to an idle, unrelated or ambiguous browser behind a proxy.
 */
package app.lumoremote

import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JellyfinSessionsTest {
    private val tv = PairedDevice("id", "tv", "Example Display", Endpoint("192.0.2.1", 7345))
    private val target = JellyfinTarget(tv, listOf(tv))
    private val agent = "Mozilla/5.0 CrKey/1 VIZIO SmartCast(Conjure/1 FW/1 Model/Example Display)"
    private val proxy = "192.0.2.2:443"

    private fun browser(
        text: String = agent,
        timestamp: String = "|1234567890000",
        address: String = proxy,
        client: String = "Jellyfin Web",
    ) =
        json(
            "Client" to client,
            "DeviceId" to Base64.getEncoder().encodeToString((text + timestamp).toByteArray()),
            "RemoteEndPoint" to address,
            "NowPlayingItem" to json("Name" to "Video"),
        )

    private fun JellyfinTarget.match(vararg sessions: JSONObject) =
        selectSession(sessions.toList()) { it == host }

    @Test
    fun sharedAddressRequiresTheExactSmartCastBrowserAndModel() {
        val desktop = browser("Mozilla/5.0 Chrome/1")
        val phone = browser("Mozilla/5.0 Android/1")
        val another = browser(agent.replace("Display", "Display Plus"))
        val expected = browser(agent.replace("Display", "DISPLAY"))
        assertNull(target.match(desktop, phone, another))
        assertSame(expected, target.match(desktop, expected, phone, another))
        assertNull(target.match(expected.put("NowPlayingItem", JSONObject.NULL), desktop))
        assertNull(target.match(expected.put("NowPlayingItem", JSONObject()), phone))
        assertNull(target.match(expected.apply { remove("NowPlayingItem") }, another))
    }

    @Test
    fun validBrowserFormatsDoNotDependOnStableTimestampsOrPadding() {
        val fixed = browser(timestamp = "")
        val refreshed = browser(timestamp = "|4321098765432")
        val unpadded = browser().apply { put("DeviceId", string("DeviceId").trimEnd('=')) }
        for (row in listOf(fixed, refreshed, unpadded)) assertSame(row, target.match(row))
    }

    @Test
    fun unrelatedClientsAndMalformedIdsCannotIdentifyATv() {
        for (row in
            listOf(
                browser(client = "Other client"),
                browser("Mozilla/5.0 (Model/Example Display)"),
                browser(agent.removePrefix("Mozilla/5.0 ")),
                browser(agent.replace("SmartCast", "Other")),
                browser(timestamp = "|invalid"),
                browser().put("DeviceId", "!!bad base64!!"),
                browser().put("DeviceId", "a".repeat(4097)),
                browser().put("DeviceId", JSONObject.NULL),
                browser().apply { remove("Client") },
            )) assertNull(target.match(row))
    }

    @Test
    fun duplicatedOrUnknownModelCannotIdentifyATvByProxy() {
        val same = tv.copy(id = "other", model = " example display ")
        val player = browser()
        assertNull(JellyfinTarget(tv, listOf(tv, same)).match(player))
        assertSame(
            player,
            JellyfinTarget(tv, listOf(tv, same.copy(kind = "soundbar"))).match(player),
        )
        for (name in listOf("", " ", WifiDevice.TV.genericModel)) {
            val unknown = tv.copy(model = name)
            assertNull(
                JellyfinTarget(unknown, listOf(unknown))
                    .match(browser(agent.replace(tv.model, name)))
            )
        }
        val second = browser(timestamp = "|4321098765432")
        assertNull(target.match(player, second))
        assertNull(target.match(player, second.put("NowPlayingItem", JSONObject.NULL)))
    }

    @Test
    fun sharedAliasCannotMakeTheDesktopAnIdleTvsPlayer() {
        val idle = browser().put("NowPlayingItem", JSONObject.NULL)
        val desktop = browser("Mozilla/5.0 Desktop")
        assertNull(target.selectSession(listOf(idle, desktop)) { it == "192.0.2.2" })
        val unknown = tv.copy(model = WifiDevice.TV.genericModel)
        val direct = browser(address = tv.endpoint.host)
        assertSame(direct, JellyfinTarget(unknown, listOf(unknown)).match(direct))
    }

    @Test
    fun directSessionOverridesAliasesAndAnotherTvsAddressIsNeverEligible() {
        val direct = browser(address = target.host)
        val alias = browser()
        fun pick() = target.selectSession(listOf(alias, direct)) { it == "192.0.2.2" }
        assertSame(direct, pick())
        direct.remove("NowPlayingItem")
        assertNull(pick())
        val other = tv.copy(id = "elsewhere", model = "Other", endpoint = Endpoint("192.0.2.2", 7345))
        val both = JellyfinTarget(tv, listOf(tv, other))
        assertNull(both.selectSession(listOf(alias)) { true })
        assertNull(both.match(alias))
    }

    @Test
    fun modelFallbackCannotClaimAnotherTvsReservedAlias() {
        val other = tv.copy(id = "other", model = "Other", endpoint = Endpoint("192.0.2.8", 7345))
        val aliases = setOfNotNull(numericAddress("192.0.2.2"), numericAddress("2001:db8::3"))
        val scoped = JellyfinTarget(tv, listOf(tv, other), aliases)
        assertNull(scoped.match(browser()))
        assertNull(scoped.match(browser(address = "[2001:db8:0::3]:443")))
        val own = browser(address = tv.endpoint.host)
        assertSame(own, scoped.match(browser(), own))
    }

    @Test
    fun directOrExplicitTvAddressTakesPriorityButNeverSelectsAConflictingModel() {
        val fromTv = browser(address = target.host)
        val fromProxy = browser()
        assertSame(fromTv, target.match(fromProxy, fromTv))
        val alias = browser(address = "[2001:db8::3]:443")
        assertSame(alias, target.selectSession(listOf(fromProxy, alias)) { it == "2001:db8::3" })
        assertNull(target.match(browser(agent.replace("Display", "Other"), address = target.host)))
        assertNull(target.match(fromTv.put("NowPlayingItem", JSONObject.NULL), fromProxy))
        assertNull(
            target.match(fromTv.put("NowPlayingItem", json("Name" to "Video")), fromTv.copyJson())
        )
    }
}
