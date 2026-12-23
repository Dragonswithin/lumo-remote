/**
 * Checks what a Samsung TV's remote sends and how it keeps its channel, against in-memory fakes:
 * one channel per TV, a reconnect after the TV closes it, no resend after a failure, the saved
 * token, the TV's app list, power readings and the wake-up packet. JVM tests with one short-lived
 * reader thread per fake channel and no network.
 */
package app.lumoremote

import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
    private val remote =
        SamsungRemote({ television.also { _ -> endpoints += it } }, { "Test phone" }) { id, token ->
            savedTokens += id to token
        }
    private val tv =
        PairedDevice("tv", "tv", "QN00TEST", Endpoint("10.0.2.9", 8002, "cert", "12345678", DeviceMaker.SAMSUNG))

    private fun message(action: () -> Unit) = assertThrows(Exception::class.java) { action() }.userMessage()

    private fun keys(link: Link) = link.sent.map { it.getJSONObject("params").getString("DataOfCmd") }

    private fun awaitClosed(link: Link) {
        link.events.offer(Unit)
        repeat(100) { if (!link.closed) Thread.sleep(10) }
    }

    @Test
    fun keysShareOneChannelOpenedWithTheSavedTokenAndCertificate() {
        remote.press(tv, "home")
        remote.press(tv, "volume-up")
        remote.type(tv, "Tést")
        val link = opened.single()
        assertEquals(listOf<String?>("12345678"), tokens)
        assertTrue(endpoints.all { it == tv.endpoint })
        assertEquals(listOf("KEY_HOME", "KEY_VOLUP", "base64"), keys(link))
        assertEquals("VMOpc3Q=", link.sent[2].getJSONObject("params").getString("Cmd"))
        assertTrue(savedTokens.isEmpty())
        assertEquals(Guidance(R.string.samsung_no_key), message { remote.press(tv, "dash") })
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
        assertEquals(DevicePower.ON, remote.power(tv))
        info = { SamsungInfo("Den TV", "QN00TEST", null, standby = true) }
        assertEquals(DevicePower.OFF, remote.power(tv))
        info = { throw IOException() }
        assertEquals(DevicePower.UNKNOWN, remote.power(tv))
        remote.wake(tv, "02:00:5e:10:00:ff")
        assertEquals(listOf("02:00:5e:10:00:ff"), woken)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun aSmartCastDeviceIsRefused() {
        val vizio = PairedDevice("v", "tv", "", Endpoint("10.0.2.8", 7345, "p", "a"))
        val refused = Guidance(R.string.issue_unknown_device)
        assertEquals(refused, message { remote.press(vizio, "home") })
        assertEquals(refused, message { remote.type(vizio, "a") })
        assertEquals(refused, message { remote.wake(vizio, "02:00:5e:10:00:ff") })
        assertEquals(DevicePower.UNKNOWN, remote.power(vizio))
        assertTrue(opened.isEmpty() && woken.isEmpty())
    }
}
