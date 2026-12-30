/**
 * Exercises route selection, handover and command ownership with a simulated clock and
 * in-memory channels. No persistent state, real radio or sleeping. Unexpected requests fail.
 */
package app.lumoremote

import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BluetoothRouteTest {
    private val first = BluetoothAddress("CD:45:67:89:AB:01", 173)
    private var item = first.item()
    private var time = 0L
    private var wifi = true
    private var reachable = true
    private var problem: BluetoothStatus? = null
    private val calls = mutableListOf<String>()
    private val saved = mutableListOf<BluetoothAddress?>()
    private val links = mutableListOf<Link>()
    private var error: Exception? = null
    private var duringKey: (String) -> Unit = {}

    private fun reply() = DeviceReply(json("ITEM" to item), "pin")

    private inner class Link(val remote: BluetoothAddress) : BluetoothConnection {
        override var closed = false

        override fun open(timeoutMs: Int) {
            if (!reachable || closed) throw IOException()
        }

        override fun exchange(method: String, path: String, body: JSONObject?, timeoutMs: Int): DeviceReply {
            open(timeoutMs)
            calls += "bt $method $path"
            if (method == "PUT") duringKey("bt")
            return reply()
        }

        override fun close() { closed = true }
    }

    private fun route(address: BluetoothAddress? = first) = BluetoothRoute(
        address,
        { method, path, _, timeout ->
            calls += "wifi $method $path"
            error?.let { throw it }
            if (!wifi) {
                time += timeout
                throw SocketTimeoutException()
            }
            if (method == "PUT") duringKey("wifi")
            reply()
        },
        { problem },
        { Link(it).also(links::add) },
        { saved.add(it) },
        { time },
    )

    private fun BluetoothRoute.key() = exchange("PUT", KEY_COMMAND, json("CODE" to TvKey.POWER_ON.code))

    @Test
    fun switchOffAndUnknownAnswersDifferAndOnlyVersionedPrivateAddressesAreUsable() {
        assertEquals(BluetoothOffer(null), BluetoothOffer.read(json("ENABLED" to false)))
        assertNull(BluetoothOffer.read(null))
        for (field in item.keys()) assertNull(BluetoothOffer.read(first.item().apply { remove(field) }))
        for (version in listOf(2, "1")) assertNull(BluetoothOffer.read(first.item().put("VERSION", version)))
        for (psm in listOf(127, 256, "129", 129.5)) assertNull(BluetoothOffer.read(first.item().put("PSM", psm)))
        for (psm in listOf(128, 255)) assertEquals(psm, BluetoothOffer.read(first.item().put("PSM", psm))?.address?.psm)
        assertNull(BluetoothOffer.read(first.item().put("ADDRESS_TYPE", "public")))
        for (address in listOf(
            "cD:45:67:89:AB:01", "C0:00:00:00:00:00", "FF:FF:FF:FF:FF:FF", "02:45:67:89:AB:01", "",
        )) assertNull(BluetoothOffer.read(first.item().put("ADDRESS", address)))
        assertFalse(first.toString().contains(first.address))
    }

    @Test
    fun disabledByDefaultEvenWhenTheTvOffersControl() {
        val route = route(null)
        route.refresh(true)
        assertEquals(BluetoothStatus.READY, route.status)
        assertFalse(route.enabled)
        wifi = false
        route.enable()
        assertTrue(saved.isEmpty())
        assertThrows(IOException::class.java) { route.key() }
        assertTrue(links.isEmpty())
        wifi = true
        route.enable()
        assertEquals(listOf(first), saved)
        assertEquals(BluetoothStatus.WIFI, route.status)
    }

    @Test
    fun coldPowerKeyWorksInStandbyAndAWarmKeySkipsAllProbes() {
        wifi = false
        val route = route()
        route.key()
        assertEquals(listOf("wifi GET $BLUETOOTH_PATH", "bt PUT $KEY_COMMAND"), calls)
        assertTrue(time in 1..1000)
        route.key()
        assertEquals(3, calls.size)
        assertEquals(first, links.single().remote)
        assertEquals(BluetoothStatus.CONNECTED, route.status)
    }

    @Test
    fun lostReadCanCrossOverAndWifiReturnsWithoutASecondCommand() {
        val route = route()
        route.refresh(false)
        wifi = false
        route.exchange("GET", "/state", null)
        assertEquals(listOf("wifi GET /state", "bt GET /state"), calls.takeLast(2))
        wifi = true
        time += 2000
        route.refresh(false)
        route.key()
        assertEquals("wifi PUT $KEY_COMMAND", calls.last())
        assertTrue(links.single().closed)
    }

    @Test
    fun noReplayIfAKeyWasAppliedButItsAnswerWasLost() {
        val route = route()
        duringKey = { if (it == "wifi") throw SocketTimeoutException() }
        assertThrows(SocketTimeoutException::class.java) { route.key() }
        assertEquals(1, calls.count { it.contains("PUT") })
        assertTrue(links.isEmpty())
        route.key()
        assertEquals("bt PUT $KEY_COMMAND", calls.last())
        assertEquals(2, calls.count { it.contains("PUT") })
    }

    @Test
    fun aWifiProbeDuringABluetoothKeyRetiresTheLinkAfterTheReply() {
        wifi = false
        val route = route()
        duringKey = {
            if (it == "bt") {
                wifi = true
                route.networkChanged()
                route.refresh(false)
                assertFalse(links.single().closed)
            }
        }
        route.key()
        assertTrue(links.single().closed)
        route.key()
        assertEquals(listOf("bt PUT $KEY_COMMAND", "wifi PUT $KEY_COMMAND"), calls.filter { it.contains("PUT") })
    }

    @Test
    fun noReplayOfBluetoothWriteEvenAfterReconnect() {
        wifi = false
        val route = route()
        duringKey = { throw IOException() }
        assertThrows(IOException::class.java) { route.key() }
        assertTrue(links.single().closed)
        assertEquals(1, calls.count { it.contains("PUT") })
        duringKey = {}
        route.key()
        assertEquals(2, links.size)
    }

    @Test
    fun bothPathsDownThenRadioRecoversAndForegroundEnds() {
        wifi = false
        reachable = false
        val route = route()
        assertThrows(IOException::class.java) { route.refresh(false) }
        assertEquals(BluetoothStatus.UNAVAILABLE, route.status)
        assertTrue(saved.isEmpty())
        reachable = true
        route.refresh(false)
        assertEquals(BluetoothStatus.CONNECTED, route.status)
        route.close()
        assertTrue(links.all { it.closed })
        assertThrows(IOException::class.java) { route.key() }
        assertTrue(saved.isEmpty())
    }

    @Test
    fun permissionAndRadioAreCheckedAtUseAndRevocationClosesTheActiveLink() {
        wifi = false
        val route = route()
        for (reason in listOf(BluetoothStatus.PERMISSION, BluetoothStatus.RADIO_OFF)) {
            problem = reason
            route.refresh(false)
            assertEquals(reason, route.status)
            assertThrows(IOException::class.java) { route.key() }
            assertTrue(links.all { it.closed })
            problem = null
            route.key()
            assertTrue(route.viaBluetooth)
        }
    }

    @Test
    fun freshLanReplyReplacesTheChannelAndOnlyExplicitOffForgetsIt() {
        val route = route()
        val changed = first.copy(psm = 255)
        item = changed.item()
        route.refresh(false)
        assertEquals(changed, saved.single())
        wifi = false
        route.networkChanged()
        route.key()
        assertEquals(changed, links.single().remote)
        wifi = true
        item = json("ENABLED" to false)
        route.networkChanged()
        route.refresh(false)
        assertTrue(links.single().closed)
        assertEquals(BluetoothStatus.TV_OFF, route.status)
        assertFalse(route.enabled)
        assertNull(saved.last())
    }

    @Test
    fun stockTvRefusalAndPinFailureAreNeverTreatedAsATimeout() {
        for (result in listOf("URI_NOT_FOUND", "AUTH_TOKEN_INVALID")) {
            error = RemoteException("Refused", result)
            val route = route(null)
            route.refresh(true)
            val expected = if (result == "URI_NOT_FOUND") BluetoothStatus.UNSUPPORTED else BluetoothStatus.UNAVAILABLE
            assertEquals(expected, route.status)
            assertThrows(RemoteException::class.java) { route.key() }
        }
        error = SSLHandshakeException("Changed pin")
        assertThrows(SSLHandshakeException::class.java) { route().key() }
        assertTrue(links.isEmpty())
    }
}
