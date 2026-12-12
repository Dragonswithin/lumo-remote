/**
 * Exercises production worker selection and launch polling against in-memory devices. Latches and
 * futures bound test waits. No persisted data, emulator or network connection is required.
 */
package app.lumoremote

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class RemoteQueueTest {
    private val payload = json("NAME_SPACE" to 2, "APP_ID" to "1")
    private val apps = mapOf("1" to CatalogApp("Sample", AppPayload(2, "1", null)))

    @Test
    fun launchScanAndCatalogLeaveKeysTypingAndSettingsResponsive() {
        val started = CountDownLatch(3)
        val allowConfirmation = CountDownLatch(1)
        val typed = mutableListOf<Int>()
        val tv =
            Device(
                DeviceTransport { _, _, path, body ->
                    val data =
                        when (path) {
                            "/app/current" -> {
                                started.countDown()
                                check(allowConfirmation.await(3, TimeUnit.SECONDS))
                                json("ITEM" to json("VALUE" to payload))
                            }
                            "/key_command/" -> {
                                typed.addAll(body!!.rows("KEYLIST").map { it.getInt("CODE") })
                                json()
                            }
                            else -> json()
                        }
                    DeviceReply(data, "pin")
                },
                Endpoint("fixture", 7345),
            )
        val bar =
            Device(
                DeviceTransport { _, method, path, _ ->
                    val name = path.substringAfterLast('/')
                    if (method == "PUT" && name == "start_ap_search") started.countDown()
                    val value: Any =
                        if (name == "wireless_access_points") org.json.JSONArray() else 1
                    DeviceReply(
                        json(
                            "ITEMS" to
                                org.json
                                    .JSONArray()
                                    .put(
                                        json(
                                            "CNAME" to name,
                                            "TYPE" to "T_ACTION_V1",
                                            "HASHVAL" to 1,
                                            "VALUE" to value,
                                        )
                                    )
                        ),
                        "pin",
                    )
                },
                Endpoint("fixture", 9000),
            )
        fun submit(worker: RemoteWorker, action: () -> Unit) =
            CompletableFuture.runAsync(action, worker.executor)
        val launch = submit(RemoteWorker.LAUNCH) { assertTrue(tv.launch("1", apps).confirmed) }
        val scan = submit(RemoteWorker.SETUP) { DeviceWifi(bar, WifiDevice.SOUNDBAR).scan() }
        val catalog =
            submit(RemoteWorker.CATALOG) {
                started.countDown()
                check(allowConfirmation.await(3, TimeUnit.SECONDS))
            }
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS))
            val key = submit(RemoteWorker.KEY) { tv.key("up", "tv") }
            val type = submit(RemoteWorker.KEY) { tv.type("ab") }
            val others =
                listOf(
                        RemoteWorker.KEY,
                        RemoteWorker.VOLUME,
                        RemoteWorker.MUTATION,
                        RemoteWorker.READ,
                    )
                    .map { submit(it) {} }
            CompletableFuture.allOf(key, type, *others.toTypedArray()).get(1, TimeUnit.SECONDS)
            assertEquals(listOf(8, 97, 98), typed)
            assertFalse(scan.isDone)
        } finally {
            allowConfirmation.countDown()
        }
        launch.get(1, TimeUnit.SECONDS)
        catalog.get(1, TimeUnit.SECONDS)
        scan.get(5, TimeUnit.SECONDS)
    }

    @Test
    fun launchReturnsAsSoonAsTheAppIsObserved() {
        val reads = AtomicInteger()
        val device =
            Device(
                DeviceTransport { _, _, path, _ ->
                    val observed =
                        if (path == "/app/current" && reads.incrementAndGet() == 2) payload
                        else json()
                    DeviceReply(json("ITEM" to json("VALUE" to observed)), "pin")
                },
                Endpoint("fixture", 7345),
            )
        val launch = CompletableFuture.supplyAsync { device.launch("1", apps) }
        val result = launch.get(2, TimeUnit.SECONDS)
        assertTrue(result.confirmed)
        assertEquals(2, reads.get())
    }

    @Test(timeout = 7000)
    fun anUnconfirmedLaunchReturnsTheLastObservationAfterFourSeconds() {
        val reads = AtomicInteger()
        val observed = json("NAME_SPACE" to 2, "APP_ID" to "other")
        val device =
            Device(
                DeviceTransport { _, _, path, _ ->
                    if (path == "/app/current" && reads.incrementAndGet() == 1)
                        throw RemoteException("Foreground app is changing.")
                    DeviceReply(json("ITEM" to json("VALUE" to observed)), "pin")
                },
                Endpoint("fixture", 7345),
            )
        val start = System.nanoTime()
        val result = device.launch("1", apps)
        assertTrue(System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(4))
        assertTrue(reads.get() > 2)
        assertFalse(result.confirmed)
        assertEquals("other", result.observedId)
    }
}
