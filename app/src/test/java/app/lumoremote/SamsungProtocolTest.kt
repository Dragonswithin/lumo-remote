/**
 * Checks the Samsung remote channel's messages: the channel address, key, typing and app
 * commands, the events a TV sends back, its answers to a connection request and about its apps,
 * and the wake-up packet. Pure JVM assertions with made-up identifiers, no network and no saved
 * state.
 */
package app.lumoremote

import java.net.SocketTimeoutException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SamsungProtocolTest {
    private fun params(command: String) = JSONObject(command).getJSONObject("params")

    @Test
    fun channelAddressCarriesTheShownNameAndOnlyAWellFormedToken() {
        assertEquals(
            "/api/v2/channels/samsung.remote.control?name=THVtbyBSZW1vdGU%3D",
            SamsungProtocol.channelPath("Lumo Remote", null),
        )
        assertTrue(SamsungProtocol.channelPath("Lumo Remote", "12345678").endsWith("%3D&token=12345678"))
        assertEquals("name=Pj4%2F", SamsungProtocol.channelPath(">>?", null).substringAfter('?'))
        for (token in listOf("", "1 2", "a&b=c", "x".repeat(129))) {
            assertThrows(IllegalArgumentException::class.java) { SamsungProtocol.channelPath("Lumo Remote", token) }
        }
        assertThrows(IllegalArgumentException::class.java) { SamsungProtocol.channelPath(" ", null) }
    }

    @Test
    fun lumoKeysMapToSamsungNamesAndUnknownOnesToNothing() {
        assertEquals("KEY_ENTER", SamsungProtocol.keyName("ok"))
        assertEquals("KEY_RETURN", SamsungProtocol.keyName("back"))
        assertEquals("KEY_VOLUP", SamsungProtocol.keyName("volume-up"))
        assertEquals("KEY_SOURCE", SamsungProtocol.keyName("source"))
        assertEquals("KEY_GUIDE", SamsungProtocol.keyName("guide"))
        assertEquals("KEY_CH_LIST", SamsungProtocol.keyName("channel-list"))
        assertEquals("KEY_TOOLS", SamsungProtocol.keyName("tools"))
        assertEquals("KEY_STOP", SamsungProtocol.keyName("stop"))
        assertEquals("KEY_POWER", SamsungProtocol.keyName("power-off"))
        assertEquals("KEY_7", SamsungProtocol.keyName("7"))
        // Power on is the wake-up packet, and the TV has no dash key in the published lists.
        assertNull(SamsungProtocol.keyName("power-on"))
        assertNull(SamsungProtocol.keyName("dash"))
        // Every SmartCast key is either mapped or known to be missing.
        val names = TvKey.entries.map { it.name.lowercase().replace('_', '-') }
        val missing = names.filter { SamsungProtocol.keyName(it) == null }
        assertEquals(listOf("power-on", "dash"), missing)
    }

    @Test
    fun keyCommandsNameTheActionAndRefuseAnythingThatIsNotAKeyName() {
        val click = JSONObject(SamsungProtocol.key("KEY_HOME"))
        assertEquals("ms.remote.control", click.getString("method"))
        assertEquals("Click", click.getJSONObject("params").getString("Cmd"))
        assertEquals("KEY_HOME", click.getJSONObject("params").getString("DataOfCmd"))
        assertEquals("SendRemoteKey", click.getJSONObject("params").getString("TypeOfRemote"))
        assertEquals("false", click.getJSONObject("params").getString("Option"))
        assertEquals("Press", params(SamsungProtocol.key("KEY_VOLUP", SamsungKeyAction.PRESS)).getString("Cmd"))
        assertEquals("Release", params(SamsungProtocol.key("KEY_VOLUP", SamsungKeyAction.RELEASE)).getString("Cmd"))
        for (name in listOf("HOME", "KEY_", "KEY_home", "KEY_A\",\"x\":\"y")) {
            assertThrows(IllegalArgumentException::class.java) { SamsungProtocol.key(name) }
        }
    }

    @Test
    fun typingIsSentEncodedAndBoundedAndEndsWithItsOwnCommand() {
        val typed = params(SamsungProtocol.text("Tést 1"))
        assertEquals("VMOpc3QgMQ==", typed.getString("Cmd"))
        assertEquals("base64", typed.getString("DataOfCmd"))
        assertEquals("SendInputString", typed.getString("TypeOfRemote"))
        assertEquals("SendInputEnd", params(SamsungProtocol.textEnd()).getString("TypeOfRemote"))
        val tooLong = "a".repeat(MAX_TYPED_CHARS + 1)
        assertThrows(IllegalArgumentException::class.java) { SamsungProtocol.text(tooLong) }
    }

    @Test
    fun appCommandsAskForTheListAndStartEachKindOfApp() {
        val list = JSONObject(SamsungProtocol.installedApps())
        assertEquals("ms.channel.emit", list.getString("method"))
        assertEquals("ed.installedApp.get", list.getJSONObject("params").getString("event"))
        assertEquals("host", list.getJSONObject("params").getString("to"))
        val web = params(SamsungProtocol.launch(SamsungApp("111299001912", "Video", deepLink = true)))
        assertEquals("ed.apps.launch", web.getString("event"))
        assertEquals("DEEP_LINK", web.getJSONObject("data").getString("action_type"))
        assertEquals("111299001912", web.getJSONObject("data").getString("appId"))
        val browser = SamsungApp("org.example.browser", "Browser", deepLink = false)
        val native = params(SamsungProtocol.launch(browser))
        assertEquals("NATIVE_LAUNCH", native.getJSONObject("data").getString("action_type"))
        assertThrows(IllegalArgumentException::class.java) { SamsungProtocol.launch(SamsungApp("a b", "Bad", true)) }
    }

    @Test
    fun eventsFromTheTvBecomeTypedResults() {
        assertEquals(
            SamsungEvent.Connected("12345678"),
            SamsungProtocol.event("""{"event":"ms.channel.connect","data":{"token":"12345678","clients":[]}}"""),
        )
        val plain = SamsungProtocol.event("""{"event":"ms.channel.connect","data":{}}""")
        assertEquals(SamsungEvent.Connected(null), plain)
        assertEquals(
            SamsungEvent.Connected(null),
            SamsungProtocol.event("""{"event":"ms.channel.connect","data":{"token":"bad token"}}"""),
        )
        assertEquals(SamsungEvent.Unauthorized, SamsungProtocol.event("""{"event":"ms.channel.unauthorized"}"""))
        assertEquals(
            SamsungEvent.Failed("unrecognized method value : ms.remote.control"),
            SamsungProtocol.event(
                """{"event":"ms.error","data":{"message":"unrecognized method value : ms.remote.control"}}"""
            ),
        )
        assertEquals(
            SamsungEvent.Other("ms.channel.clientConnect"),
            SamsungProtocol.event("""{"event":"ms.channel.clientConnect"}"""),
        )
        assertEquals(SamsungEvent.Other(""), SamsungProtocol.event("{}"))
        assertThrows(RemoteException::class.java) { SamsungProtocol.event("not json") }
    }

    @Test
    fun aConnectionRequestWaitsForTheTvsAnswerPastOtherEvents() {
        fun answer(vararg events: String): SamsungEvent.Connected {
            val replies = events.map { """{"event":"$it","data":{"token":"12345678"}}""" }.iterator()
            return SamsungProtocol.awaitAccepted { if (replies.hasNext()) replies.next() else null }
        }
        fun refusal(vararg events: String) =
            assertThrows(RemoteException::class.java) { answer(*events) }
        assertEquals("12345678", answer("ms.channel.connect").token)
        // Reported from TVs with their browser open: these arrive before the answer.
        assertEquals("12345678", answer("ms.remote.touchEnable", "ms.remote.touchDisable", "ms.channel.connect").token)
        assertEquals(Guidance(R.string.issue_pair_again), refusal("ms.channel.unauthorized").userMessage())
        // The TV ends the request by itself, or keeps silent until the phone gives up.
        assertEquals(Guidance(R.string.samsung_not_let_in), refusal("ms.channel.timeOut").userMessage())
        val silent =
            assertThrows(RemoteException::class.java) {
                SamsungProtocol.awaitAccepted { throw SocketTimeoutException() }
            }
        assertEquals(Guidance(R.string.samsung_not_let_in), silent.userMessage())
        assertNull(refusal("ms.error").result)
        assertNull(refusal().result)
        assertNull(refusal(*Array(16) { "ms.remote.touchEnable" }, "ms.channel.connect").result)
    }

    @Test
    fun appListKeepsUsableRowsAndRefusesAnOversizedOne() {
        val rows =
            """[{"appId":"111299001912","app_type":2,"name":" Video "},
               {"appId":"org.example.browser","app_type":4,"name":"Browser"},
               {"appId":"bad id","name":"Bad"},{"appId":"3201","name":""},7]"""
        val apps = SamsungProtocol.event("""{"event":"ed.installedApp.get","data":{"data":$rows}}""")
        assertEquals(
            SamsungEvent.Apps(
                listOf(SamsungApp("111299001912", "Video", true), SamsungApp("org.example.browser", "Browser", false))
            ),
            apps,
        )
        assertEquals(SamsungEvent.Apps(emptyList()), SamsungProtocol.event("""{"event":"ed.installedApp.get"}"""))
        val many = (1..501).joinToString(",") { """{"appId":"$it","name":"App"}""" }
        assertThrows(RemoteException::class.java) {
            SamsungProtocol.event("""{"event":"ed.installedApp.get","data":{"data":[$many]}}""")
        }
    }

    @Test
    fun anAnswerAboutAnAppSaysWhetherTheTvHasItAndShowsIt() {
        assertEquals("/api/v2/applications/org.example.browser", SamsungProtocol.appPath("org.example.browser"))
        assertThrows(IllegalArgumentException::class.java) { SamsungProtocol.appPath("../channels") }
        fun state(reply: String, status: Int = 200) = SamsungProtocol.appState(status, reply)
        assertEquals(SamsungAppState.SHOWN, state("""{"id":"1","running":true,"visible":true}"""))
        // An app can keep running behind another one.
        assertEquals(SamsungAppState.HIDDEN, state("""{"id":"1","running":true,"visible":false}"""))
        assertEquals(SamsungAppState.SHOWN, state("""{"id":"1","running":"true"}"""))
        assertEquals(SamsungAppState.INSTALLED, state("""{"id":"1","name":"Video"}"""))
        assertEquals(SamsungAppState.MISSING, state("""{"code":404,"message":"Not found error."}""", 404))
        assertNull(state("""{"visible":true}""", 500))
        assertNull(state("<html>"))
    }

    @Test
    fun appPathsAndButtonLabelsAcceptOnlyUsableApps() {
        val app = SamsungApp("abc.1", "Video", true)
        assertTrue(SamsungProtocol.validApp(app))
        for (id in listOf(".", "..", "a/b", "a ?b", "", "x".repeat(129))) {
            assertFalse(SamsungProtocol.validApp(app.copy(id = id)))
            assertThrows(IllegalArgumentException::class.java) { SamsungProtocol.appPath(id) }
            assertThrows(IllegalArgumentException::class.java) { SamsungProtocol.launch(app.copy(id = id)) }
        }
        for (name in listOf(" ", " a", "Remote\n", "\u202eVideo", "x".repeat(101)))
            assertFalse(SamsungProtocol.validApp(app.copy(name = name)))
        val rows = """[{"appId":null,"name":"Bad"},{"appId":"1234","name":null},{"appId":"..","name":"TV"}]"""
        val event = SamsungProtocol.event("""{"event":"ed.installedApp.get","data":{"data":$rows}}""")
        assertEquals(SamsungEvent.Apps(emptyList()), event)
    }

    @Test
    fun descriptionNamesASamsungTvAndRefusesAnythingElse() {
        val reply =
            """{"device":{"type":"Samsung SmartTV","name":" Den TV ","modelName":"QN00TEST",
               "wifiMac":"02:00:5e:10:00:ff","TokenAuthSupport":"true"},"name":"Den TV"}"""
        val expected = SamsungInfo("Den TV", "QN00TEST", "02:00:5e:10:00:ff", advertisesToken = true)
        assertEquals(expected, SamsungProtocol.info(reply))
        assertEquals(expected, SamsungProtocol.info(reply.replace("\"true\"", "true")))
        assertEquals(expected.copy(advertisesToken = false), SamsungProtocol.info(reply.replace("true", "false")))
        val wired =
            """{"device":{"type":"Samsung SmartTV","modelName":"QN00TEST","wifiMac":"none","PowerState":"standby"}}"""
        assertEquals(SamsungInfo("", "QN00TEST", null, DevicePower.OFF), SamsungProtocol.info(wired))
        assertEquals(DevicePower.OFF, SamsungProtocol.info(wired.replace("standby", "OFF")).power)
        assertEquals(DevicePower.ON, SamsungProtocol.info(wired.replace("standby", "On")).power)
        assertEquals(DevicePower.UNKNOWN, SamsungProtocol.info(wired.replace("standby", "starting")).power)
        for (other in listOf("not json", "{}", """{"device":{"type":"Samsung SmartTV","modelName":" "}}""",
            """{"device":{"type":"Samsung Soundbar","modelName":"X1"}}""",
            """{"device":{"type":"Samsung SmartTV","modelName":null}}""",
            """{"device":{"type":"Other TV","modelName":"X1"}}""")) {
            assertThrows(RemoteException::class.java) { SamsungProtocol.info(other) }
        }
    }

    @Test
    fun earlyModelDescriptionsDoNotNeedPowerMacNetworkOrOperatingSystemFields() {
        val tv = json("type" to "Samsung SmartTV", "modelName" to "UE48JU6400")
        fun read() = SamsungProtocol.info(json("device" to tv).toString())
        assertEquals(SamsungInfo("", "UE48JU6400", null), read())
        tv.put("modelName", "UE55LS003").put("model", "17_KANTM_UHD")
            .put("TokenAuthSupport", "true").put("FrameTVSupport", "true")
        val frame = SamsungInfo("", "UE55LS003", null, advertisesToken = true)
        assertEquals(frame, read())
        tv.put("PowerState", JSONObject.NULL).put("wifiMac", "none").put("networkType", "none")
        assertEquals(frame, read())
    }

    @Test
    fun aWakeAddressCanBeCopiedFromTheTvWithoutSeparatorsButCannotBeAnotherKindOfAddress() {
        for (value in listOf("02005e1000ff", "02:00:5E:10:00:FF", "02-00-5e-10-00-ff"))
            assertEquals("02:00:5e:10:00:ff", SamsungProtocol.wakeAddress(value))
        for (bad in listOf(
            "none", "null", "10.0.2.2", "Room TV", "000000000000", "FFFFFFFFFFFF", "01005e1000ff",
            "02:00-5e:10:00:ff", "02005e1000f", "02005e1000ff0", "02005e1000fg", "02:00:5e:10:00:ff\n",
        )) assertNull(bad, SamsungProtocol.wakeAddress(bad))
        assertNull(SamsungProtocol.mac("02005e1000ff"))
    }

    @Test
    fun wakePacketRepeatsTheHardwareAddressSixteenTimes() {
        val packet = SamsungProtocol.wakePacket("02:00:5e:10:00:ff")
        assertEquals(102, packet.size)
        assertTrue(packet.take(6).all { it == 0xFF.toByte() })
        val address = listOf(0x02, 0x00, 0x5e, 0x10, 0x00, 0xff).map(Int::toByte)
        assertEquals(List(16) { address }.flatten(), packet.drop(6))
        assertEquals(packet.toList(), SamsungProtocol.wakePacket("02-00-5E-10-00-FF").toList())
        assertEquals("02:00:5e:10:00:ff", SamsungProtocol.mac("02-00-5E-10-00-FF"))
        for (mac in listOf("", "02:00:5e:10:00", "02:00:5e:10:00:gg", "0200.5e10.00ff",
            "00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff", "01:00:5e:10:00:ff")) {
            assertNull(SamsungProtocol.mac(mac))
            assertThrows(IllegalArgumentException::class.java) { SamsungProtocol.wakePacket(mac) }
        }
    }
}
