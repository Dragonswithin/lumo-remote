/**
 * Checks what a Samsung TV's remote sends and how it keeps its channel, against in-memory fakes:
 * taps, holds, group commands, a reconnect after the TV closes it, no resend after a failure, the saved
 * token, the TV's app list, power readings and the wake-up packet. JVM tests with one short-lived
 * reader thread per fake channel and no network.
 */
package app.lumoremote

import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SamsungRemoteTest {
    private inner class Link(override val token: String?) : SamsungLink {
        val events = LinkedBlockingQueue<Any>()
        val sent = mutableListOf<JSONObject>()
        var failNext = false

        @Volatile var closed = false

        override fun send(command: String) {
            if (failNext) throw IOException()
            sent += JSONObject(command)
        }

        override fun next(): SamsungEvent? = events.poll(5, TimeUnit.SECONDS) as? SamsungEvent

        override fun close() {
            closed = true
            events.offer(Unit)
        }
    }

    private val opened = mutableListOf<Link>()
    private val tokens = mutableListOf<String?>()
    private val woken = mutableListOf<String>()
    private val savedTokens = mutableListOf<Pair<String, String>>()
    private var handsOut: String? = null
    private var listed: SamsungEvent? = null
    private var info: () -> SamsungInfo = { SamsungInfo("Den TV", "QN00TEST", null) }

    private val television =
        object : SamsungTv {
            override val seenFingerprint: String? = null

            override fun info(timeoutMs: Int) = info()

            override fun appState(id: String, timeoutMs: Int) = error("The remote asks about no app.")

            override fun openApp(id: String, timeoutMs: Int) = error("The remote opens apps over its channel.")

            override fun pair(name: String, timeoutMs: Int) = error("The remote never pairs.")

            override fun cancel() = Unit

            override fun open(name: String, token: String?, timeoutMs: Int): SamsungLink {
                assertEquals("Test phone", name)
                tokens += token
                val link = Link(handsOut ?: token)
                listed?.let(link.events::offer)
                return link.also { opened += it }
            }

            override fun wake(mac: String) {
                woken += mac
            }
        }

    private val endpoints = mutableListOf<Endpoint>()
    private var stillPaired = true
    private val remote =
        SamsungRemote(
            { television.also { _ -> endpoints += it } },
            { "Test phone" },
            { stillPaired },
        ) { device, token ->
            savedTokens += device.id to token
        }
    private val tv =
        PairedDevice("tv", "tv", "QN00TEST", Endpoint("10.0.2.9", 8002, "cert", "12345678", DeviceMaker.SAMSUNG))

    private fun message(action: () -> Unit) = assertThrows(Exception::class.java) { action() }.userMessage()

    private fun keys(link: Link) = link.sent.map { it.getJSONObject("params").string("DataOfCmd") }

    private fun awaitClosed(link: Link) {
        link.events.offer(Unit)
        repeat(100) { if (!link.closed) Thread.sleep(10) }
    }

    @Test
    fun leavingPairingDuringAReconnectionDiscardsTheLinkBeforeSendingAnyKey() {
        stillPaired = false
        assertEquals(Guidance(R.string.issue_active_pairing_changed), message { remote.press(tv, "up") })
        assertTrue(opened.single().closed)
        assertTrue(opened.single().sent.isEmpty())
        stillPaired = true
        remote.press(tv, "down")
        assertEquals(listOf("KEY_DOWN"), keys(opened.last()))
        remote.release(tv.id)
    }

    @Test
    fun keysShareOneChannelOpenedWithTheSavedTokenAndCertificate() {
        remote.press(tv, "home")
        remote.press(tv, "volume-up")
        remote.type(tv, "Tést")
        val link = opened.single()
        assertEquals(listOf<String?>("12345678"), tokens)
        assertTrue(endpoints.all { it == tv.endpoint })
        assertEquals(listOf("KEY_HOME", "KEY_VOLUP"), keys(link).take(2))
        val notice = link.sent[2].getJSONObject("params")
        assertEquals(setOf("event", "to"), notice.keys().asSequence().toSet())
        assertEquals("custom.remote.textReceived", notice.string("event"))
        assertEquals("broadcast", notice.string("to"))
        assertEquals("VMOpc3Q=", link.sent[3].getJSONObject("params").getString("Cmd"))
        assertTrue(savedTokens.isEmpty())
        assertEquals(Guidance(R.string.samsung_no_key), message { remote.press(tv, "dash") })
    }

    @Test
    fun endInputClosesOnlyTheActiveFieldWithoutConnectingAndEachNewFieldGetsANotice() {
        remote.endInput(tv)
        assertTrue(opened.isEmpty())
        remote.type(tv, "a")
        remote.type(tv, "ab")
        remote.endInput(tv.copy(endpoint = tv.endpoint.copy(pin = "new")))
        remote.endInput(tv)
        remote.endInput(tv)
        remote.type(tv, "c")
        remote.release(tv.id)
        remote.endInput(tv)
        val events = opened.single().sent.map {
            val params = it.getJSONObject("params")
            params.string("event").ifEmpty { params.string("TypeOfRemote") }
        }
        val first = "custom.remote.textReceived"
        val text = "SendInputString"
        assertEquals(listOf(first, text, text, "SendInputEnd", first, text), events)
    }

    @Test
    fun aChannelTheTvClosedIsReplacedAndAFailedKeyIsNotSentAgain() {
        remote.press(tv, "home")
        val first = opened.single()
        first.events.offer(Unit)
        repeat(200) { if (opened.size == 1) { Thread.sleep(10); runCatching { remote.press(tv, "ok") } } }
        assertEquals(2, opened.size)
        assertTrue(first.closed)
        val second = opened[1]
        second.failNext = true
        val before = second.sent.size
        assertThrows(IOException::class.java) { remote.press(tv, "up") }
        assertEquals(before, second.sent.size)
        assertTrue(second.closed)
        remote.press(tv, "down")
        assertEquals(listOf("KEY_DOWN"), keys(opened[2]))
    }

    @Test
    fun aNewTokenIsSavedAndReleasingOrRePairingClosesTheChannel() {
        handsOut = "87654321"
        remote.press(tv, "home")
        assertEquals(listOf("tv" to "87654321"), savedTokens)
        val renewed = tv.copy(endpoint = tv.endpoint.copy(auth = "87654321"))
        remote.press(renewed, "ok")
        assertEquals(1, opened.size)
        remote.retain(mapOf("tv" to renewed.endpoint))
        assertTrue(!opened[0].closed)
        remote.retain(mapOf("tv" to renewed.endpoint.copy(pin = "other")))
        assertTrue(opened[0].closed)
        remote.press(renewed, "ok")
        remote.release("tv")
        assertTrue(opened[1].closed)
        awaitClosed(opened[1])
    }

    @Test
    fun theTvsAppListIsReturnedAndAnAppStartsOnTheSameChannel() {
        val video = SamsungApp("111299001912", "Video", deepLink = true)
        listed = SamsungEvent.Apps(listOf(video))
        assertEquals(listOf(video), remote.apps(tv))
        remote.launch(tv, video)
        val events = opened.single().sent.map { it.getJSONObject("params").getString("event") }
        assertEquals(listOf("ed.installedApp.get", "ed.apps.launch"), events)
    }

    @Test
    fun powerComesFromTheTvsDescriptionAndPowerOnIsAWakePacket() {
        assertNull(remote.power(tv))
        info = { SamsungInfo("Den TV", "QN00TEST", null, DevicePower.ON) }
        assertEquals(DevicePower.ON, remote.power(tv))
        info = { SamsungInfo("Den TV", "QN00TEST", null, DevicePower.OFF) }
        assertEquals(DevicePower.OFF, remote.power(tv))
        info = { throw IOException() }
        assertEquals(DevicePower.UNKNOWN, remote.power(tv))
        remote.wake(tv, "02:00:5e:10:00:ff")
        assertEquals(listOf("02:00:5e:10:00:ff"), woken)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun holdsUseOnePressAndOneReleaseEvenIfASecondFingerOrALateLiftArrives() {
        val first = SamsungHold("up")
        val second = SamsungHold("up")
        remote.hold(tv, first)
        remote.hold(tv, second)
        remote.lift(tv.id, first)
        val channel = opened.single()
        fun actions() = channel.sent.map { it.getJSONObject("params").string("Cmd") }
        assertEquals(listOf("Press", "Release", "Press"), actions())
        remote.lift(tv.id, second)
        remote.lift(tv.id, second)
        assertEquals(listOf("Press", "Release", "Press", "Release"), actions())
        assertEquals(List(4) { "KEY_UP" }, keys(channel))
        remote.hold(tv, SamsungHold("volume-down"))
        remote.press(tv, "ok")
        assertEquals(listOf("Press", "Release", "Click"), actions().takeLast(3))
        remote.hold(tv, first)
        remote.release(tv.id)
        assertEquals("Release", actions().last())
        assertTrue(channel.closed)
        remote.lift(tv.id, first)
        assertEquals(1, opened.size)
        for (invalid in listOf("power-off", "power-on", "dash", "KEY_HOME"))
            assertEquals(Guidance(R.string.samsung_no_key), message { SamsungHold(invalid) })
    }

    @Test
    fun releasingAFailedOrReplacedChannelNeverPressesOrReconnects() {
        val hold = SamsungHold("left")
        remote.hold(tv, hold)
        val channel = opened.single()
        channel.failNext = true
        assertThrows(IOException::class.java) { remote.lift(tv.id, hold) }
        assertTrue(channel.closed)
        remote.lift(tv.id, hold)
        assertEquals(1, opened.size)
        remote.press(tv.copy(endpoint = tv.endpoint.copy(pin = "new")), "home")
        remote.lift(tv.id, hold)
        assertEquals(listOf("KEY_HOME"), keys(opened.last()))
        remote.release(tv.id)
    }

    @Test
    fun groupsOnlyToggleAnExplicitlyOnTvAndWakeAnOffOrUnreachableTv() {
        val address = "02:00:5E:10:00:FF"
        fun send(key: String, current: Boolean = true) = remote.group(tv, key, address) { current }
        assertEquals(Guidance(R.string.issue_tv_power), message { send("power-off") })
        assertTrue(send("power-on"))
        info = { SamsungInfo("", "TV", null, DevicePower.OFF) }
        assertFalse(send("power-off"))
        assertTrue(send("power-on"))
        info = { throw IOException() }
        assertEquals(Guidance(R.string.issue_tv_power), message { send("power-off") })
        assertTrue(send("power-on"))
        assertEquals(List(3) { address.lowercase() }, woken)
        assertEquals(Guidance(R.string.samsung_no_wake), message { remote.group(tv, "power-on", "") { true } })
        info = { SamsungInfo("", "TV", null, DevicePower.ON) }
        assertFalse(send("power-on"))
        assertEquals(Guidance(R.string.issue_group_action), message { send("source") })
        assertEquals(Guidance(R.string.issue_remote_changed), message { send("power-off", false) })
        assertTrue(opened.isEmpty())
        assertTrue(send("power-off"))
        assertTrue(send("volume-up"))
        assertEquals(listOf("KEY_POWER", "KEY_VOLUP"), keys(opened.single()))
        remote.release(tv.id)
    }

    @Test
    fun aSmartCastDeviceIsRefused() {
        val vizio = PairedDevice("v", "tv", "", Endpoint("10.0.2.8", 7345, "p", "a"))
        val refused = Guidance(R.string.issue_unknown_device)
        assertEquals(refused, message { remote.press(vizio, "home") })
        assertEquals(refused, message { remote.hold(vizio, SamsungHold("home")) })
        assertEquals(refused, message { remote.press(tv.copy(endpoint = tv.endpoint.copy(port = 8001)), "home") })
        assertEquals(refused, message { remote.press(tv.copy(endpoint = tv.endpoint.copy(host = "192.0.2.1")), "ok") })
        assertEquals(
            Guidance(R.string.issue_pair_tv),
            message { remote.press(tv.copy(endpoint = tv.endpoint.copy(auth = null)), "home") },
        )
        assertEquals(refused, message { remote.type(vizio, "a") })
        assertEquals(refused, message { remote.wake(vizio, "02:00:5e:10:00:ff") })
        assertEquals(DevicePower.UNKNOWN, remote.power(vizio))
        assertTrue(opened.isEmpty() && woken.isEmpty())
    }
}
