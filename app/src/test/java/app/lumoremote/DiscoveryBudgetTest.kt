/**
 * Exercises one worker discovery window and its deadline with a synthetic clock, fake registrations
 * and no Android or LAN. One queue check uses bounded latches. Every leaked search fails a test.
 */
package app.lumoremote

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test

class DiscoveryBudgetTest {
    private var elapsed = 0L
    private val budget = DiscoveryBudget({ elapsed })
    private val open = mutableSetOf<RemoteService>()

    private fun register(service: RemoteService): AutoCloseable {
        assertTrue(open.add(service))
        return AutoCloseable { assertTrue(open.remove(service)) }
    }

    @Test
    fun nativeAndCastUpdatesShareOneWindowEvenWithManyPendingAnnouncements() {
        var announcements = 0
        val complete = budget.listen(WifiDevice.SOUNDBAR, { _, ms ->
            assertEquals(setOf(RemoteService.SOUNDBAR, RemoteService.CAST_AUDIO), open)
            elapsed += ms
            announcements += 100
            false
        }) { service, _ -> register(service) }
        assertTrue(complete)
        assertEquals(3300L, elapsed)
        assertTrue(announcements > 1000)
        assertTrue(open.isEmpty())
        assertEquals(SmartCastClient.TIMEOUT_MS, budget.timeout())
    }

    @Test
    fun missingSamsungServiceDoesNotEndSmartCastSetupOrLeaveAListenerOpen() {
        val setup = DiscoveryBudget({ elapsed }, maker = null)
        val complete = setup.listen(WifiDevice.TV, { failed, ms ->
            assertEquals(1L, failed.count)
            assertTrue(RemoteService.DISPLAY in open)
            elapsed += ms
            false
        }) { service, stopped ->
            when (service) {
                RemoteService.SMART_VIEW -> error("Search limit")
                RemoteService.AIRPLAY -> {
                    stopped()
                    stopped()
                    register(service)
                }
                else -> register(service)
            }
        }
        assertTrue(complete)
        assertEquals(3300L, elapsed)
        assertTrue(open.isEmpty())
        assertThrows(IllegalStateException::class.java) {
            setup.listen(WifiDevice.TV) { _, _ -> error("Unavailable") }
        }
    }

    @Test
    fun setupListensLongerReportsMeanwhileAndStillHasTimeToCheckDevices() {
        val setup = DiscoveryBudget({ elapsed }, searchMs = SETUP_SEARCH_MS)
        var reports = 0
        val complete = setup.listen(WifiDevice.TV, { _, ms ->
            elapsed += ms
            false
        }, { reports++ }) { service, _ -> register(service) }
        assertTrue(complete)
        assertEquals(SETUP_SEARCH_MS, elapsed)
        assertTrue(reports > 100)
        assertTrue(open.isEmpty())
        assertEquals(SmartCastClient.TIMEOUT_MS, setup.timeout())
    }

    @Test
    fun lateDiscoveryCannotExtendTheDeadlineAndEarlyRegistrationFailuresCloseBothServices() {
        elapsed = 19_921L
        assertEquals(79, budget.timeout())
        assertFalse(budget.listen(WifiDevice.TV, { _, ms ->
            assertTrue(ms in 1..50L)
            elapsed += ms
            false
        }) { service, _ -> register(service) })
        assertTrue(open.isEmpty())
        assertEquals(20_000L, elapsed)
        assertFalse(budget.current())
        assertTrue(runCatching { budget.timeout() }.isFailure)
        elapsed = 0L
        assertFalse(budget.listen(WifiDevice.SOUNDBAR) { service, failed ->
            failed()
            register(service)
        })
        assertTrue(open.isEmpty())
        assertTrue(runCatching {
            budget.listen(WifiDevice.SOUNDBAR) { service, _ ->
                check(service != RemoteService.CAST_AUDIO)
                register(service)
            }
        }.isFailure)
        assertTrue(open.isEmpty())
    }

    @Test
    fun cancellingAWorkerSearchLetsTheNextJobRunWithoutWaitingForTheWholeWindow() {
        val active = AtomicBoolean(true)
        val registered = CountDownLatch(2)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val pending = worker.submit<Boolean> {
                DiscoveryBudget(active = active::get).listen(WifiDevice.SOUNDBAR) { service, _ ->
                    register(service).also { registered.countDown() }
                }
            }
            assertTrue(registered.await(2, TimeUnit.SECONDS))
            active.set(false)
            val next = worker.submit<Boolean> { open.isEmpty() }
            assertTrue(next.get(1, TimeUnit.SECONDS))
            assertFalse(pending.get())
        } finally {
            worker.shutdownNow()
        }
    }
}
