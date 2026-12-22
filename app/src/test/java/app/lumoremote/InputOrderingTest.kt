/**
 * Exercises Home, input return, serial matching and app recognition with simulated phone state.
 * A manual scheduler drives wake follow-ups deterministically on a JVM worker. Only in-memory
 * pairing records and synthetic device responses are used. Late or misdirected commands fail.
 */
package app.lumoremote

import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class InputOrderingTest {
    private val file = MemoryFile()
    private fun reopen() = DeviceStore(file, { "local" }, { null }, {})
    private val store = reopen()
    private val inputs = mapOf("hdmi1" to "HDMI-1", "hdmi2" to "HDMI-2", "cast" to "SmartCast")
    @Volatile private var selected = "cast"
    private val writes = CopyOnWriteArrayList<String>()
    private val jobs = ArrayDeque<Pair<Runnable, Long>>()
    private fun next() = jobs.removeFirst().first.run()
    private var launches = 0
    private var confirm = true
    private var onConfirmation: () -> Unit = {}
    private var onExchange: (String) -> Unit = {}
    private val native = json("NAME_SPACE" to 4, "APP_ID" to "sample")
    private val net = DeviceTransport { _, method, path, body ->
        onExchange(path)
        if (path == "/app/current")
            return@DeviceTransport DeviceReply(json("ITEM" to json("VALUE" to native)), "fake")
        val item = when (path) {
            "/state/device/power_mode" -> json("CNAME" to "power_mode", "VALUE" to 1)
            "/app/launch" -> {
                assertEquals("PUT", method)
                launches++
                json()
            }
            INPUT + "s" -> {
                if (writes.isNotEmpty()) onConfirmation()
                json("VALUE" to JSONArray(inputs.map { (id, label) ->
                    json("CNAME" to id, "NAME" to label, "SELECTED" to (selected == id), "ENABLED" to true)
                }))
            }
            INPUT -> {
                if (method == "PUT") {
                    val choice = inputs.entries.single { it.value == body!!.string("VALUE") }.key
                    if (confirm) selected = choice
                    writes.add(choice)
                }
                json("HASHVAL" to 7, "VALUE" to inputs.getValue(selected))
            }
            else -> error("Unexpected device operation")
        }
        DeviceReply(json("ITEMS" to JSONArray().put(item)), "fake")
    }
    private val access = TvAppAccess(store, net)
    private val home = TvHome(store, access)
    private val lifetime = PollingLifetime().apply { update(visible = true, background = false) }
    private val auto = LastInput(store, access, lifetime) { task, delay -> jobs.addLast(task to delay) }
    private fun tv(host: String = "a", number: String = ""): String = store.update {
        remember(it, "tv", json("host" to host, "pin" to host, "serial" to number, "auth" to "test"))
    }
    private fun current() = checkNotNull(publicDevices(store.snapshot()).activeTv)

    @Test
    fun aCallThatEndsBeforeTheSwitchLeavesTheInputAlone() {
        val id = tv()
        store.update { returnToLastInput(it, id, true) }
        var ended = false
        onExchange = { if (it == INPUT + "s") ended = true }
        assertThrows(CancellationException::class.java) { auto.select(id, "hdmi2", Any()) { !ended } }
        assertTrue(writes.isEmpty())
        assertNull(store.lastInput(id))
        assertTrue(auto.select(id, "hdmi2", Any()))
        assertEquals("hdmi2", store.lastInput(id))
    }

    @Test
    fun pausingWithoutAServiceEndsBothFollowUpsEvenAfterResume() {
        val id = tv()
        store.update { returnToLastInput(it, id, true) }
        store.saveLastInput(id, "hdmi2")
        onExchange = { fail("Inactive follow-up contacted the TV") }
        for (wait in ReturnWait.entries) {
            val pending = auto.prepareReturn(auto.begin(id), wait)
            lifetime.update(visible = false, background = false)
            lifetime.update(visible = true, background = false)
            pending.run()
            assertTrue(jobs.isEmpty())
            auto.prepareReturn(auto.begin(id), wait).run()
            lifetime.update(visible = false, background = false)
            lifetime.update(visible = true, background = false)
            next()
            lifetime.update(visible = false, background = false)
            auto.prepareReturn(auto.begin(id), wait).run()
            assertTrue(jobs.isEmpty())
            lifetime.update(visible = true, background = false)
        }
    }

    @Test
    fun serviceCanFinishTheSwitchButStoppingItCancelsConfirmation() {
        val id = tv()
        store.update { returnToLastInput(it, id, true) }
        store.saveLastInput(id, "hdmi2")
        auto.prepareReturn(auto.begin(id), ReturnWait.POWER_ON).run()
        lifetime.update(visible = false, background = true)
        next()
        assertEquals(listOf("hdmi2"), writes)
        lifetime.update(visible = false, background = false)
        onExchange = { fail("Confirmation outlived the service") }
        next()
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun stoppingDuringInputLookupSkipsTheHashReadSwitchAndConfirmation() {
        val id = tv()
        store.update { returnToLastInput(it, id, true) }
        store.saveLastInput(id, "hdmi2")
        val paths = mutableListOf<String>()
        onExchange = {
            paths.add(it)
            if (it == INPUT + "s") lifetime.update(visible = false, background = false)
        }
        auto.prepareReturn(auto.begin(id), ReturnWait.POWER_ON).run()
        next()
        assertEquals(listOf("/state/device/power_mode", INPUT + "s"), paths)
        assertTrue(jobs.isEmpty())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun theConfirmationCorrectsOnlyTheStartingInputAndLeavesAnotherPhonesChoice() {
        val id = tv()
        store.update { returnToLastInput(it, id, true) }
        store.saveLastInput(id, "hdmi2")
        for ((later, expected) in listOf("hdmi1" to listOf("hdmi2", "hdmi2"), "cast" to listOf("hdmi2"))) {
            writes.clear()
            selected = "hdmi1"
            auto.prepareReturn(auto.begin(id), ReturnWait.POWER_ON).run()
            next()
            assertEquals(listOf("hdmi2"), writes)
            selected = later
            next()
            assertEquals(expected, writes)
            assertTrue(jobs.isEmpty())
        }
    }

    private fun verifyInputTarget(switchDuringReadback: Boolean) {
        val next = tv("b")
        store.update { returnToLastInput(it, next, true) }
        store.saveLastInput(next, "hdmi2")
        val original = tv("a")
        store.update { returnToLastInput(it, original, true) }
        store.saveLastInput(original, "cast")
        if (switchDuringReadback) onConfirmation = { store.update { selectDevice(it, next) } }
        assertTrue(auto.select(original, "hdmi1", Any()))
        assertEquals(listOf("hdmi1"), writes)
        if (switchDuringReadback) assertEquals(next, current().id)
        assertEquals("hdmi2", store.lastInput(next))
        assertEquals("hdmi1", store.lastInput(original))
    }

    @Test
    fun changingRemotesDuringInputConfirmationMustNotWriteTheNewTvsMemory() = verifyInputTarget(true)

    @Test
    fun holdingTheSameRemoteDuringConfirmationUpdatesOnlyItsOwnMemory() = verifyInputTarget(false)

    @Test
    fun manualHomeShouldWinOverTheScheduledReturn() {
        val id = tv()
        store.update { returnToLastInput(it, id, true) }
        store.saveLastInput(id, "hdmi2")
        home.choose(id, "hdmi1")
        auto.prepareReturn(auto.begin(id), ReturnWait.POWER_ON).run()
        assertTrue(home.go(current(), automatic = false) { true })
        next()
        assertEquals(listOf("hdmi1"), writes)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun anUnconfirmedManualChoiceAlsoCancelsTheFollowUp() {
        val id = tv()
        store.update { returnToLastInput(it, id, true) }
        store.saveLastInput(id, "hdmi2")
        auto.prepareReturn(auto.begin(id), ReturnWait.POWER_ON).run()
        confirm = false
        assertFalse(auto.select(id, "hdmi1", Any()))
        next()
        assertEquals(listOf("hdmi1"), writes)
        assertEquals("hdmi2", store.lastInput(id))
    }

    @Test
    fun aLaunchBeforeTheFirstOrSecondCheckWinsAndNeverReplaysTheOlderChoice() {
        val id = tv()
        store.update { returnToLastInput(it, id, true) }
        store.saveLastInput(id, "hdmi2")
        val apps = mapOf("sample" to CatalogApp("Example", AppPayload(2, "sample", null)))
        val older = auto.begin(id)
        auto.prepareReturn(older, ReturnWait.POWER_ON).run()
        assertTrue(auto.begin(id).device(net).launch("sample", apps))
        assertThrows(IllegalArgumentException::class.java) { older.device(net).launch("sample", apps) }
        next()
        assertTrue(writes.isEmpty())
        auto.prepareReturn(auto.begin(id), ReturnWait.POWER_ON).run()
        next()
        assertEquals(RETURN_CONFIRM_MS, jobs.first().second)
        assertEquals(listOf("hdmi2"), writes)
        selected = "cast"
        assertTrue(auto.begin(id).device(net).launch("sample", apps))
        next()
        assertEquals(2, launches)
        assertEquals(listOf("hdmi2"), writes)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun changedGroupMembershipCannotTransferMemoryOrCancelTheOtherTvsTicket() {
        val first = tv("first")
        val other = tv("other")
        store.update {
            returnToLastInput(it, other, true)
            selectDevice(it, first)
            returnToLastInput(it, first, true)
            setGroupVisible(it, true)
            it.saveGroup(null, "Room", setOf(first))
            selectDevice(it, "all")
            it.chooseGroup(it.groups().single().id)
        }
        store.saveLastInput(other, "hdmi2")
        val otherChoice = auto.begin(other)
        onConfirmation = {
            store.update { it.saveGroup(it.groups().single(), "Room", setOf(other)) }
        }
        assertTrue(auto.select("all", "hdmi1", Any()))
        assertEquals(other, current().id)
        assertTrue(otherChoice.current())
        assertEquals("hdmi1", store.lastInput(first))
        assertEquals("hdmi2", store.lastInput(other))
    }

    @Test
    fun removingThePairedTvDuringConfirmationCannotUpdateTheRemainingTv() {
        val remaining = tv("remaining")
        store.update { returnToLastInput(it, remaining, true) }
        store.saveLastInput(remaining, "hdmi2")
        val first = tv("first")
        store.update { returnToLastInput(it, first, true) }
        val pending = auto.begin(remaining)
        onConfirmation = { store.update { removeDevice(it, first) } }
        assertTrue(auto.select(first, "hdmi1", Any()))
        assertTrue(pending.current())
        assertNull(store.lastInput(first))
        assertEquals("hdmi2", store.lastInput(remaining))
    }

    @Test
    fun aReplacementPairingDoesNotInheritAnOlderSelectionReply() {
        val id = tv()
        store.update { returnToLastInput(it, id, true) }
        onConfirmation = { store.update { selectedDeviceRecord(it, id).put(BACKUP_PAIR, uid()) } }
        assertTrue(auto.select(id, "hdmi1", Any()))
        assertNull(store.lastInput(id))
    }

    @Test
    fun aRestrictedFallbackShouldNotReplaceTheAllowedHomePort() {
        val id = tv()
        home.choose(id, "hdmi1")
        access.setEnabled(id, false)
        home.choose(id, "hdmi2")
        assertEquals("hdmi2", current().returnInput)
        access.setEnabled(id, true)
        assertEquals("hdmi1", current().returnInput)
    }

    @Test
    fun disablingTheFallbackShouldKeepTheAllowedHomePort() {
        val id = tv()
        home.choose(id, "hdmi1")
        access.setEnabled(id, false)
        home.choose(id, "")
        assertNull(current().returnInput)
        access.setEnabled(id, true)
        assertEquals("hdmi1", current().returnInput)
    }

    @Test
    fun aPendingTermsFallbackSurvivesReopeningWithoutChangingANormalAppOrPort() {
        val id = tv()
        home.choose(id, "hdmi1")
        store.update { selectedDeviceRecord(it, id).recordTvTerms(TvTerms.PENDING) }
        assertEquals("hdmi1", current().returnInput)
        home.choose(id, "hdmi2")
        assertEquals("hdmi2", publicDevices(reopen().snapshot()).current?.returnInput)
        store.update { selectedDeviceRecord(it, id).recordTvTerms(TvTerms.ACCEPTED) }
        assertEquals("hdmi1", publicDevices(reopen().snapshot()).current?.returnInput)
        assertEquals("hdmi1", current().returnInput)
        store.update { it.setHomeApp(id, "app") }
        access.setEnabled(id, false)
        assertEquals("hdmi2", current().returnInput)
        home.choose(id, "")
        access.setEnabled(id, true)
        assertNull(current().returnInput)
        assertEquals("app", reopen().snapshot().homeApp())
    }
}
