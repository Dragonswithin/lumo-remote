/**
 * Exercises route selection, handover and command ownership with in-memory channels and
 * bounded worker gates for late connections and replies. No persistent state or real radio.
 */
package app.lumoremote

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BluetoothRouteTest {
    private val first = BluetoothAddress("CD:45:67:89:AB:01", 173)
    private var item = first.item()
    private var destination = "TV"
    private var changes = 0
    private var time = 0L
    private var wifi = true
    private var reachable = true
    private var problem: BluetoothStatus? = null
    private var visible = true
    private val calls = mutableListOf<String>()
    private val saved = mutableListOf<BluetoothAddress?>()
    private val links = mutableListOf<Link>()
    private var error: Exception? = null
    private var duringKey: (String) -> Unit = {}
    private var answer: (Link) -> Unit = {}
    private val pause = BluetoothPause()
    private var permissionCheck: () -> Unit = {}
    private var connecting: () -> Unit = {}
    private var reading: (String, LanAttempt) -> Unit = { _, _ -> }

    private fun reply() = DeviceReply(json("ITEM" to item), "pin")

    private inner class Link(val remote: BluetoothAddress) : BluetoothConnection {
        override var closed = false
        val hints = mutableListOf<Boolean>()
        val budgets = mutableListOf<Int>()

        override fun pointer(open: Boolean) {
            assertFalse(closed)
            hints.add(open)
        }

        override fun open(timeoutMs: Int) {
            budgets.add(timeoutMs)
            if (!reachable || closed) throw IOException()
        }

        override fun exchange(method: String, path: String, body: JSONObject?, timeoutMs: Int): DeviceReply {
            open(timeoutMs)
            calls += "bt $method $path"
            if (path == BLUETOOTH_VOLUME_PATH) {
                return DeviceReply(json("ITEM" to json("VERSION" to 1, "TARGET" to destination)), "pin")
            }
            answer(this)
            if (method == "PUT") duringKey("bt")
            return reply()
        }

        override fun close() { closed = true }
    }

    private fun route(address: BluetoothAddress? = first) = BluetoothRoute(
        address,
        { method, path, _, attempt ->
            calls += "wifi $method $path"
            connecting()
            error?.let { throw it }
            if (!wifi) {
                time += ControlTime.CONNECT
                throw SocketTimeoutException()
            }
            attempt?.connected()
            if (method == "PUT") duringKey("wifi") else if (attempt != null) reading(path, attempt)
            reply()
        },
        {
            permissionCheck()
            problem
        },
        { Link(it).also(links::add) },
        { saved.add(it) },
        { time },
        { visible },
        { changes++ },
        pause,
    )

    private fun BluetoothRoute.key() = exchange("PUT", KEY_COMMAND, json("CODE" to TvKey.POWER_ON.code))

    @Test
    fun losingWifiBeforeAListConnectsNeverForwardsTheWidePutOrPoll() {
        val route = route()
        route.refresh(false)
        wifi = false
        val wide = json("OP" to "LIST", "SEQ" to 1, "LIMIT" to 20)
        assertThrows(LibraryHandover::class.java) { route.exchange("PUT", LIBRARY_PATH, wide, wide = true) }
        assertTrue(route.viaBluetooth)
        assertThrows(LibraryHandover::class.java) { route.exchange("PUT", LIBRARY_PATH, wide) }
        val poll = "$LIBRARY_PATH?VISIT=${"b".repeat(32)}&SEQ=1"
        assertThrows(LibraryHandover::class.java) { route.exchange("GET", poll, null, wide = true) }
        assertTrue(links.isEmpty())
        route.exchange("GET", LIBRARY_PATH, null)
        route.exchange("PUT", LIBRARY_PATH, json("OP" to "LIST", "SEQ" to 2, "LIMIT" to 8))
        assertEquals(listOf("bt GET $LIBRARY_PATH", "bt PUT $LIBRARY_PATH"), calls.filter { it.startsWith("bt") })
    }

    @Test
    fun aLateWideReplyCannotRestoreThePageAfterANetworkChange() {
        val route = route()
        route.refresh(false)
        duringKey = {
            wifi = false
            route.networkChanged()
        }
        val body = json("OP" to "LIST", "LIMIT" to 20)
        assertThrows(LibraryHandover::class.java) { route.exchange("PUT", LIBRARY_PATH, body, wide = true) }
        assertTrue(route.viaBluetooth)
        assertTrue(links.isEmpty())
    }

    @Test
    fun lostWideSearchResponseWithALiveLanCanOnlyBePolled() {
        val route = route()
        route.refresh(false)
        val wide = json("OP" to "SEARCH", "SEQ" to 1, "LIMIT" to 20)
        duringKey = { throw SocketTimeoutException() }
        assertThrows(SocketTimeoutException::class.java) { route.exchange("PUT", LIBRARY_PATH, wide, wide = true) }
        assertFalse(route.viaBluetooth)
        val poll = "$LIBRARY_PATH?VISIT=${"b".repeat(32)}&SEQ=1"
        route.exchange("GET", poll, null, wide = true)
        assertEquals(listOf("wifi PUT $LIBRARY_PATH", "wifi GET $poll"), calls.filter { LIBRARY_PATH in it })
        assertTrue(links.isEmpty())
    }

    @Test
    fun aWidePageLosingWifiAfterDispatchSignalsHandoverEvenWhilePolling() {
        val route = route()
        route.refresh(false)
        val wide = json("OP" to "SEARCH", "SEQ" to 1, "LIMIT" to 20)
        val poll = "$LIBRARY_PATH?VISIT=${"b".repeat(32)}&SEQ=1"
        route.exchange("PUT", LIBRARY_PATH, wide, wide = true)
        reading = { path, _ ->
            if (path == poll) {
                wifi = false
                throw IOException()
            }
        }
        assertThrows(LibraryHandover::class.java) { route.exchange("GET", poll, null, wide = true) }
        assertTrue(route.viaBluetooth)
        assertTrue(links.isEmpty())
        wifi = true
        route.networkChanged()
        route.refresh(false)
        duringKey = {
            wifi = false
            route.networkChanged()
            throw IOException()
        }
        assertThrows(LibraryHandover::class.java) {
            route.exchange("PUT", LIBRARY_PATH, wide.put("SEQ", 2), wide = true)
        }
        assertTrue(route.viaBluetooth)
        assertTrue(links.isEmpty())
    }

    @Test
    fun aColdPointerGetsTimeToConnectAndShortRepliesWithoutReplayingAnUncertainClick() {
        val route = route()
        wifi = false
        route.pointer(true)
        val move = PointerBatch(123, 1, listOf(PointerEvent.Move(1, 5)))
        val click = PointerBatch(123, 2, listOf(PointerEvent.Down(1), PointerEvent.Up(1)))
        route.exchange("PUT", POINTER_PATH, move.body())
        val first = links.single()
        assertEquals(listOf(ControlTime.CHANNEL, POINTER_INTERVAL_MS), first.budgets)
        duringKey = { throw SocketTimeoutException() }
        assertThrows(SocketTimeoutException::class.java) { route.exchange("PUT", POINTER_PATH, click.body()) }
        assertTrue(first.closed)
        assertEquals(listOf(ControlTime.CHANNEL, POINTER_INTERVAL_MS, POINTER_INTERVAL_MS), first.budgets)
        assertEquals(listOf("bt PUT /lumo/pointer", "bt PUT /lumo/pointer"), calls.filter { "PUT" in it })
        duringKey = {}
        val release = PointerBatch(124, 1, listOf(PointerEvent.Cancel))
        route.exchange("PUT", POINTER_PATH, release.body())
        assertEquals(listOf(ControlTime.CHANNEL, ControlTime.CHANNEL), links.last().budgets)
        route.close()
    }

    @Test
    fun touchpadPriorityFollowsFallbackAndReconnectWithoutOpeningItsOwnChannel() {
        val route = route()
        route.refresh(false)
        route.pointer(true)
        assertTrue(links.isEmpty())
        wifi = false
        route.networkChanged()
        duringKey = { assertEquals(listOf(true), links.last().hints) }
        route.key()
        problem = BluetoothStatus.RADIO_OFF
        route.refresh(false)
        assertTrue(links.single().closed)
        problem = null
        route.key()
        assertEquals(2, links.size)
        wifi = true
        route.networkChanged()
        route.refresh(false)
        assertTrue(links.last().closed)
        wifi = false
        route.networkChanged()
        route.key()
        route.pointer(false)
        route.pointer(false)
        assertEquals(3, links.size)
        assertEquals(listOf(true, false), links.last().hints)
        route.close()
        route.pointer(true)
        assertTrue(links.all { it.closed })
    }

    @Test
    fun closingTheTouchpadOnWifiLeavesTheNextRadioStreamAtItsDefault() {
        val route = route()
        wifi = false
        route.pointer(true)
        route.refresh(false)
        assertEquals(listOf(true), links.single().hints)
        wifi = true
        route.networkChanged()
        route.refresh(false)
        route.pointer(false)
        wifi = false
        route.networkChanged()
        route.refresh(false)
        assertEquals(2, links.size)
        assertTrue(links.last().hints.isEmpty())
    }

    @Test
    fun aVolumeDestinationBelongsToOneStreamAndIsNeverProbedForEachKey() {
        val route = route()
        fun update() = route.refreshVolume { error("A current TV reports its own output") }
        route.refresh(false)
        update()
        assertEquals(0, changes)
        assertEquals(BluetoothVolume.CHECKING, route.volume)
        wifi = false
        route.networkChanged()
        route.refresh(false)
        val tv = Endpoint("tv", 7345)
        fun transport() = VolumeRoute().forControl(true, route.volume).transport(tv, { route }) { _, _, _, _ ->
            error("A Bluetooth press cannot acquire a Wi-Fi leg")
        }
        assertThrows(CancellationException::class.java) { Device(transport(), tv).key("mute", "tv") }
        update()
        assertEquals(2, changes)
        assertEquals(BluetoothVolume.TV, route.volume)
        val stale = Device(transport(), tv)
        repeat(3) {
            stale.key("volume-up", "tv")
            update()
        }
        destination = "SOUNDBAR"
        time += ControlTime.VOLUME - 1
        update()
        assertEquals(1, calls.count { it.endsWith(BLUETOOTH_VOLUME_PATH) })
        time++
        update()
        assertEquals(3, changes)
        assertEquals(BluetoothVolume.SOUNDBAR, route.volume)
        val bar = Device(transport(), tv)
        bar.key("volume-down", "tv")
        assertThrows(CancellationException::class.java) {
            Device(transport(), Endpoint("bar", 9000)).key("volume-down", "soundbar")
        }
        time += ControlTime.VOLUME
        destination = "NONE"
        update()
        assertThrows(CancellationException::class.java) { bar.key("volume-down", "tv") }
        assertEquals(4, changes)
        assertEquals(4, calls.count { it.startsWith("bt PUT") })
        wifi = true
        route.refresh(false)
        assertEquals(5, changes)
        assertEquals(BluetoothVolume.CHECKING, route.volume)
        assertThrows(CancellationException::class.java) { stale.key("mute", "tv") }
        assertTrue(links.single().closed)
    }

    @Test
    fun handoverBetweenTheLegsOfASyncedAdjustmentCannotMoveTheOtherOutput() {
        val route = route()
        route.refresh(false)
        val tv = Endpoint("tv", 7345)
        val bar = Endpoint("bar", 9000)
        val writes = mutableListOf<Endpoint>()
        val bound = VolumeRoute(VolumeOutput.BOTH, "bar", sync = true).transport(tv, { route }) { peer, _, _, _ ->
            writes.add(peer)
            reply()
        }
        Device(bound, bar).key("volume-up", "soundbar")
        wifi = false
        route.networkChanged()
        assertThrows(CancellationException::class.java) { Device(bound, tv).key("volume-up", "tv") }
        route.refresh(false)
        route.refreshVolume { VolumeRoute() }
        assertThrows(CancellationException::class.java) { Device(bound, tv).key("volume-up", "tv") }
        assertEquals(listOf(bar), writes)
        assertFalse(calls.any { it.contains("PUT") })
    }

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
    fun aSlowWifiWakeRetainsTheOriginalLanClientForReadsAndKeysWithoutAnAlternative() {
        for (reason in listOf(null, BluetoothStatus.PERMISSION, BluetoothStatus.RADIO_OFF)) {
            val route = BluetoothRoute(
                if (reason == null) null else first,
                { method, path, _, attempt ->
                    // No attempt means the original SmartCastClient connection and read limits.
                    assertNull(attempt)
                    assertTrue(SmartCastClient.TIMEOUT_MS > 1500)
                    if (reason == BluetoothStatus.RADIO_OFF) CountDownLatch(1).await(1500, TimeUnit.MILLISECONDS)
                    time += 1500
                    calls += "$method $path"
                    reply()
                },
                { reason },
                { error("No usable radio") },
                { error("No permission change") },
                { time },
            )
            route.exchange("GET", "/slow", null)
            route.networkChanged()
            route.key()
            assertEquals(listOf("GET /slow", "PUT $KEY_COMMAND"), calls.takeLast(2))
        }
        assertEquals(9000L, time)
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
    fun leavingInvalidatesBluetoothBeforeTheCloseWorkerRuns() {
        wifi = false
        val route = route()
        route.key()
        visible = false
        assertThrows(IOException::class.java) { route.key() }
        assertFalse(route.viaBluetooth)
        assertEquals(1, calls.count { it.contains("PUT") })
        route.close()
        assertTrue(links.single().closed)
    }

    @Test
    fun replacingALinkDuringAnOldReplyKeepsTheNewState() {
        wifi = false
        val route = route()
        duringKey = {
            duringKey = {}
            problem = BluetoothStatus.RADIO_OFF
            route.refresh(false)
            problem = null
            route.key()
            throw IOException()
        }
        assertThrows(IOException::class.java) { route.key() }
        assertTrue(links.first().closed)
        assertFalse(links.last().closed)
        assertEquals(BluetoothStatus.CONNECTED, route.status)
    }

    @Test
    fun queueTimeoutLeavesTheStreamWithTheCurrentOwner() {
        wifi = false
        val route = route()
        duringKey = { throw ChannelBusy() }
        assertThrows(ChannelBusy::class.java) { route.key() }
        assertFalse(links.single().closed)
    }

    @Test
    fun aTvThatSetsUpAnotherPhoneIsLeftAloneExceptForAKey() {
        wifi = false
        val route = route()
        fun read(of: BluetoothRoute = route) = of.exchange("GET", "/state", null)
        fun failedRead(of: BluetoothRoute = route) = assertThrows(IOException::class.java) { read(of) }
        read()
        // A busy answer on a link that stays up concerns only that request.
        answer = { throw RemoteException("Busy", "BUSY") }
        assertThrows(RemoteException::class.java) { read() }
        answer = {}
        read()
        assertEquals(1, links.size)
        // The same answer before the TV ends the link means that a code is on its screen.
        answer = { throw RemoteException("Busy", "BUSY") }
        assertThrows(RemoteException::class.java) { read() }
        val busy = time
        answer = { throw IOException("Link ended") }
        failedRead()
        answer = {}
        failedRead()
        route.networkChanged()
        // Opening the app again makes a new route for the same pairing.
        val reopened = route()
        failedRead(reopened)
        assertEquals(1, links.size)
        assertEquals(BluetoothStatus.UNAVAILABLE, reopened.status)
        reopened.key()
        assertEquals(2, links.size)
        reopened.close()
        time = busy + ControlTime.SETUP_PAUSE
        read()
        assertEquals(3, links.size)
    }

    @Test
    fun aTvThatRemovedThisPhoneIsLeftAloneTooAndEveryReadStillSaysWhy() {
        wifi = false
        val route = route()
        answer = { throw RemoteException("Refused", "REQUIRES_PAIRING") }
        fun refused(links: Int, ask: () -> Unit = { route.exchange("GET", "/state", null) }) {
            assertTrue(assertThrows(RemoteException::class.java) { ask() }.needsPairing)
            assertEquals(links, this.links.size)
        }
        refused(1)
        time += ControlTime.SETUP_PAUSE - 1
        refused(1)
        refused(2) { route.key() } // The TV refuses the key as well, so the pause starts again.
        time += ControlTime.SETUP_PAUSE - 1
        refused(2)
        time++
        refused(3)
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
    fun partialBluetoothResponseCanRescueAReadOverWifiButNeverRepeatsAKey() {
        val route = route()
        wifi = false
        route.refresh(false)
        reachable = false
        wifi = true
        route.exchange("GET", "/state", null)
        assertEquals("wifi GET /state", calls.last())
        assertFalse(route.viaBluetooth)
        wifi = false
        reachable = true
        route.networkChanged()
        route.refresh(false)
        duringKey = {
            wifi = true
            throw java.io.EOFException()
        }
        assertThrows(java.io.EOFException::class.java) { route.key() }
        assertEquals(listOf("bt PUT $KEY_COMMAND"), calls.filter { it.contains("PUT") })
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
    fun wifiRecoveryJustBeforeClaimingTheRadioDeliversOneKeyOnWifi() {
        wifi = false
        val route = route()
        route.refresh(false)
        // Return Wi-Fi during the last permission check, after selection but before the
        // radio stream is reserved. The returning probe closes the idle channel.
        var checks = 0
        permissionCheck = {
            if (++checks == 3) {
                permissionCheck = {}
                wifi = true
                route.networkChanged()
                route.refresh(false)
            }
        }
        route.key()
        assertTrue(links.single().closed)
        assertEquals(listOf("wifi PUT $KEY_COMMAND"), calls.filter { it.contains("PUT") })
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
    fun stockTvRefusalDoesNotEnableBluetooth() {
        for (result in listOf("URI_NOT_FOUND", "AUTH_TOKEN_INVALID")) {
            error = RemoteException("Refused", result)
            val route = route(null)
            route.refresh(true)
            val expected = if (result == "URI_NOT_FOUND") BluetoothStatus.UNSUPPORTED else BluetoothStatus.UNAVAILABLE
            assertEquals(expected, route.status)
            assertThrows(RemoteException::class.java) { route.key() }
        }
        assertTrue(links.isEmpty())
    }

    @Test
    fun networkLostCallbackDuringConnectionMovesOnlyAnUnsentCommand() {
        val route = route()
        route.refresh(false)
        connecting = {
            connecting = {}
            wifi = false
            route.networkChanged()
        }
        route.key()
        assertEquals("bt PUT $KEY_COMMAND", calls.last())
        assertEquals(1, calls.count { it.startsWith("bt PUT") })
    }

    @Test
    fun foregroundEndsDuringConnectSoNeitherTransportSendsTheKey() {
        val route = route()
        route.refresh(false)
        connecting = { visible = false }
        duringKey = { fail("Key sent after exit") }
        assertThrows(IOException::class.java) { route.key() }
        assertTrue(links.isEmpty())
    }

    @Test
    fun newAddressCannotReuseARetiringLink() {
        val route = route()
        wifi = false
        val changed = first.copy(psm = 207)
        duringKey = {
            duringKey = {}
            wifi = true
            item = changed.item()
            route.networkChanged()
            route.refresh(false)
            wifi = false
            route.networkChanged()
            route.key()
            assertFalse(links.first().closed)
        }
        route.key()
        assertTrue(links.first().closed)
        assertEquals(listOf(first, changed), links.map { it.remote })
    }

    @Test
    fun absoluteProbeDeadlineClosesAConnectedButUnresponsiveRequest() {
        val attempt = LanAttempt(150)
        val abort = CountDownLatch(1)
        val gate = CountDownLatch(1)
        try {
            assertThrows(SocketTimeoutException::class.java) {
                attempt.run({ true }) {
                    attempt.onTimeout { abort.countDown() }
                    attempt.connected()
                    gate.await(4, TimeUnit.SECONDS)
                    reply()
                }
            }
            assertTrue(abort.await(2, TimeUnit.SECONDS))
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun firstKeyAfterUnannouncedWifiLossCrossesBeforeAnyBodyWasSent() {
        val route = route()
        route.refresh(false)
        val applied = mutableListOf<String>()
        duringKey = { applied.add(it) }
        wifi = false
        route.key()
        assertEquals(listOf("bt"), applied)
        assertTrue(time <= 700)
    }

    @Test
    fun wrongWifiCertificateUsesIndependentPinnedChannelOrReportsOriginalWarning() {
        val route = route()
        route.refresh(false)
        error = SSLHandshakeException("Different device")
        route.key()
        assertEquals("bt PUT $KEY_COMMAND", calls.last())
        reachable = false
        assertSame(error, assertThrows(SSLHandshakeException::class.java) { route().key() })
    }

    @Test
    fun slowReadKeepsTheNormalBudgetWhenTheProbeAnswers() {
        val route = route()
        route.refresh(false)
        val probe = CountDownLatch(1)
        reading = { path, attempt ->
            if (path == BLUETOOTH_PATH) probe.countDown()
            else {
                assertEquals(SmartCastClient.TIMEOUT_MS, attempt.readMs)
                assertTrue(probe.await(4, TimeUnit.SECONDS))
            }
        }
        route.exchange("GET", "/slow", null)
        assertEquals(BluetoothStatus.WIFI, route.status)
        assertTrue(links.isEmpty())
        assertEquals(2, calls.count { it.endsWith(BLUETOOTH_PATH) })
    }

    @Test
    fun failedParallelProbeRescuesALostRead() {
        val route = route()
        route.refresh(false)
        val gate = CountDownLatch(1)
        reading = { path, _ ->
            if (path == BLUETOOTH_PATH) throw SocketTimeoutException()
            gate.await(4, TimeUnit.SECONDS)
        }
        try {
            route.exchange("GET", "/slow", null)
            assertEquals("bt GET /slow", calls.last())
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun lateConnectCannotAcquireTheWriteAfterFailover() {
        val attempt = LanAttempt()
        val gate = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val writes = mutableListOf<String>()
        try {
            assertThrows(SocketTimeoutException::class.java) {
                attempt.run({ error("No parallel probe before connect") }) {
                    try {
                        // A platform connect may ignore interruption and finish after the deadline.
                        runCatching { gate.await(4, TimeUnit.SECONDS) }
                        attempt.connected()
                        writes.add("wifi")
                        reply()
                    } finally {
                        finished.countDown()
                    }
                }
            }
        } finally {
            gate.countDown()
        }
        assertTrue(finished.await(3, TimeUnit.SECONDS))
        assertTrue(attempt.notConnected())
        assertTrue(writes.isEmpty())
    }
}
