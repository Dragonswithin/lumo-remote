/**
 * Checks transitions between a dialog, a worker and an in-memory device. The transport only
 * records simulated intentions in the JVM. It cannot connect to, modify or reset any hardware.
 * Unexpected calls or mismatched assertions fail the test. Nothing survives the test.
 */
package app.lumoremote

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SettingsCommandsTest {
    private val tv = TvBackupFixture()

    private fun commands(network: DeviceTransport, lock: Any = Any()): SettingsCommands {
        val lastInput = LastInput(tv.store, TvAppAccess(tv.store, network), PollingLifetime())
        return SettingsCommands(tv.store, network, lock, VolumeControls(), lastInput) { type ->
            SettingsBackups(tv.store, network, SettingsArchive(tv.file, type), lock)
        }
    }

    @Test
    fun changingTheActiveRemoteDuringAPictureReadShouldCancelThePendingEdit() {
        val first = tv.target
        val transport = DeviceTransport { peer, method, path, body ->
            val result = tv.exchange(peer, method, path, body)
            if (path == PICTURE_MODE_PATH && method == "GET" && tv.writes.isEmpty()) {
                tv.store.update {
                    remember(it, "tv", json("host" to "other", "pin" to "other", "auth" to "fixture"))
                }
            }
            result
        }
        commands(transport).let { backend ->
            runCatching { backend.picture(first, { true }, true) { select("Standard") } }
        }
        assertNotEquals(first, publicDevices(tv.store.snapshot()).selected)
        assertTrue("Old TV received " + tv.writes, tv.writes.isEmpty())
    }

    @Test
    fun losingTheSettingsScreenShouldStopAnUnsentConfirmedResetEvenWhenCopyIsOff() =
        checkClosingTheScreen(false)

    @Test
    fun closingTheScreenAlreadyCancelsWhenCopyIsOn() = checkClosingTheScreen(true)

    @Test
    fun aResetWaitingForTheLockCannotOutliveTheScreen() {
        for (save in listOf(false, true)) {
            val lock = Any()
            val lifetime = RequestLifetime()
            val active = lifetime.capture()
            val workerStarted = CountDownLatch(1)
            val backend = commands(tv, lock)
            var failure: Throwable? = null
            val worker = synchronized(lock) {
                val waiting = thread(isDaemon = true) {
                    workerStarted.countDown()
                    failure = runCatching {
                        backend.action(tv.target, "tv", TV_ADMIN, TV_FACTORY_RESET, "RESET", "", save, active = active)
                    }.exceptionOrNull()
                }
                assertTrue(workerStarted.await(2, TimeUnit.SECONDS))
                val deadline = System.nanoTime() + 2_000_000_000L
                while (waiting.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                    LockSupport.parkNanos(1_000_000L)
                }
                lifetime.end()
                assertEquals(Thread.State.BLOCKED, waiting.state)
                waiting
            }
            worker.join(2000)
            assertFalse(worker.isAlive)
            assertEquals(R.string.issue_active_pairing_changed, (failure as GuidedFailure).reason.id)
            assertTrue(tv.reads.isEmpty())
            assertTrue(tv.writes.isEmpty())
        }
    }

    @Test
    fun selectingAnotherTvDuringStandaloneModeCreationNeverRedirectsTheRollback() {
        val selected = tv.target
        val level = "picture/brightness"
        val other = tv.store.update {
            remember(it, "tv", json("host" to "other", "pin" to "other", "auth" to "fixture"))
        }
        tv.store.update { selectDevice(it, selected) }
        tv.afterWrite = { if (tv.writes.last() == level) tv.store.update { selectDevice(it, other) } }
        val backend = commands(tv)
        val failure = runCatching {
            backend.picture(selected, { true }, writing = true) {
                create(PictureDraft("Evening", "Standard", current().context, mapOf(level to "23")))
            }
        }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(other, publicDevices(tv.store.snapshot()).selected)
        assertEquals(listOf(BACKUP_MODE, level), tv.writes)
        assertTrue(tv.saveNames.isEmpty())
        tv.store.update { selectDevice(it, selected) }
        val reopened = SettingsBackups(tv.store, tv, SettingsArchive(tv.file), Any())
        val offer = checkNotNull(reopened.observe(selected, tv.input) { true })
        assertTrue(offer.recovery)
        assertEquals("Standard", offer.copy.pictureMode)
        assertEquals("50", offer.copy.settings.single { it.path == level }.value)
    }

    @Test
    fun anUnconfirmedActionIsAlreadyBlocked() {
        commands(tv).let { backend ->
            val error = runCatching {
                backend.action(tv.target, "tv", TV_ADMIN, TV_FACTORY_RESET, "", "", false) { true }
            }.exceptionOrNull()
            assertEquals(R.string.issue_confirm_reset, (error as GuidedFailure).reason.id)
            assertTrue(tv.writes.isEmpty())
        }
    }

    private fun checkClosingTheScreen(save: Boolean) {
        var visible = true
        var sent = false
        val simulation = DeviceTransport { peer, method, path, body ->
            if (!path.endsWith("/" + TV_FACTORY_RESET)) {
                return@DeviceTransport tv.exchange(peer, method, path, body)
            }
            if (method == "GET") visible = false else sent = true
            val field = json("CNAME" to TV_FACTORY_RESET, "TYPE" to "T_ACTION_V1", "HASHVAL" to 1, "VALUE" to 1)
            DeviceReply(json("ITEMS" to JSONArray().put(field)), "test")
        }
        commands(simulation).let { backend ->
            runCatching {
                backend.action(tv.target, "tv", TV_ADMIN, TV_FACTORY_RESET, "RESET", "", save) { visible }
            }
        }
        assertFalse("The fixture must close the simulated screen before the action", visible)
        assertFalse("The fixture received the simulated command after the screen closed", sent)
    }

    @Test
    fun replacingOrRemovingThePairingDuringAnEditStopsEvenWhenTheScreenIsStillOpen() {
        for (remove in listOf(true, false)) {
            val display = TvBackupFixture()
            val selected = display.target
            val transport = DeviceTransport { peer, method, path, body ->
                val reply = display.exchange(peer, method, path, body)
                if (path == PICTURE_MODE_PATH) display.store.update {
                    if (remove) removeDevice(it, selected)
                    else selectedDeviceRecord(it, selected).put(BACKUP_PAIR, uid())
                }
                reply
            }
            val apps = TvAppAccess(display.store, transport)
            val client = SettingsCommands(
                display.store, transport, Any(), VolumeControls(), LastInput(display.store, apps, PollingLifetime()),
            ) { display.backups }
            assertThrows(IllegalArgumentException::class.java) {
                client.picture(selected, { true }, true) { select("Standard") }
            }
            assertTrue(display.writes.isEmpty())
        }
    }

    @Test
    fun closedScreenStopsAReadInProgressAndReopeningCannotReviveIt() {
        val lifetime = RequestLifetime()
        val active = lifetime.capture()
        val transport = DeviceTransport { peer, method, path, body ->
            tv.exchange(peer, method, path, body).also { if (path == PICTURE_MODE_PATH) lifetime.end() }
        }
        assertThrows(IllegalArgumentException::class.java) {
            commands(transport).picture(tv.target, active, true) { select("Standard") }
        }
        assertTrue(tv.writes.isEmpty())
        assertFalse(active())
        assertTrue(lifetime.capture()())
    }

    @Test
    fun soundbarResetAlsoRequiresAnActiveScreenWithOrWithoutBackup() {
        val bar = SoundbarFixture()
        val id = tv.store.update {
            remember(it, "soundbar", json("host" to bar.peer.host, "pin" to bar.peer.pin, "serial" to bar.number))
        }
        for (save in listOf(false, true)) {
            var visible = true
            val leaf = BAR_RESET.substringAfterLast('/')
            val network = DeviceTransport { peer, method, path, body ->
                if (!path.endsWith("/$BAR_RESET")) return@DeviceTransport bar.exchange(peer, method, path, body)
                assertEquals("GET", method)
                visible = false
                val field = json("CNAME" to leaf, "TYPE" to "T_ACTION_V1", "HASHVAL" to 1, "VALUE" to 1)
                DeviceReply(json("ITEMS" to JSONArray().put(field)), "test")
            }
            assertThrows(IllegalArgumentException::class.java) {
                commands(network).action(id, "soundbar", "system", leaf, "RESET", "", save) { visible }
            }
            assertFalse(visible)
            assertTrue(bar.writes.isEmpty())
        }
    }

    @Test
    fun leavingAfterDispatchWithALostReplyReturnsUncertainAndNeverRetries() {
        var sends = 0
        var visible = true
        val network = DeviceTransport { peer, method, path, body ->
            if (!path.endsWith("/$TV_FACTORY_RESET")) return@DeviceTransport tv.exchange(peer, method, path, body)
            if (method == "PUT") {
                visible = false
                throw java.io.IOException()
            }
            val field = json("CNAME" to TV_FACTORY_RESET, "TYPE" to "T_ACTION_V1", "HASHVAL" to 1, "VALUE" to 1)
            DeviceReply(json("ITEMS" to JSONArray().put(field)), "test")
        }
        val sent = commands(network).action(
            tv.target, "tv", TV_ADMIN, TV_FACTORY_RESET, "RESET", "", dispatch = { sends++ },
        ) { visible }
        assertFalse(sent)
        assertEquals(1, sends)
    }
}
