/**
 * Shares one monotonic deadline across a foreground discovery and its identity checks. Workers
 * collect the services [NsdSearch] resolves for every type in parallel, in a single window. It is
 * limited to the saved maker when a remote looks for its device again. Setup listens longer because
 * some TVs answer late, and shows devices as they are heard. One unavailable search cannot hide TVs
 * from the other services.
 * Closing the screen stops the wait and discards partial results. Nothing is saved or logged.
 */
package app.lumoremote

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** How long setup listens for devices. A TV can take several seconds to answer. */
internal const val SETUP_SEARCH_MS = 15_000L

/** Left after listening for the identity checks. */
private const val CHECK_MS = 16_700L

internal class DiscoveryBudget(
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    private val searchMs: Long = 3300L,
    val maker: DeviceMaker? = DeviceMaker.VIZIO,
    private val active: () -> Boolean = { true },
) {
    private val deadline = now() + searchMs + CHECK_MS

    private fun remaining() =
        if (Thread.currentThread().isInterrupted || !active()) 0L
        else (deadline - now()).coerceAtLeast(0L)

    fun current() = remaining() > 0L

    fun timeout(): Int {
        val left = remaining()
        requireInput(left > 0L) { Guidance(R.string.issue_discovery_failed) }
        return minOf(left, SmartCastClient.TIMEOUT_MS.toLong()).toInt()
    }

    fun probes(network: SetupNetwork): DeviceTransport {
        val transport = network.timedProbes(this) ?: network
        return DeviceTransport { peer, method, path, body ->
            requireInput(current()) { Guidance(R.string.issue_discovery_failed) }
            transport.exchange(peer, method, path, body)
        }
    }

    /**
     * Discovery and resolution share one window, regardless of count. [heard] runs on this worker about
     * every 50 ms while the search stays open.
     */
    fun listen(
        type: WifiDevice,
        waitFor: (CountDownLatch, Long) -> Boolean = { signal, ms -> signal.await(ms, TimeUnit.MILLISECONDS) },
        heard: () -> Unit = {},
        register: (RemoteService, () -> Unit) -> AutoCloseable,
    ): Boolean {
        val end = now() + searchMs
        val services = RemoteService.forDevice(type, maker)
        val failed = CountDownLatch(services.size)
        val searches = mutableListOf<AutoCloseable>()
        try {
            for (service in services) {
                if (!current()) return false
                val stopped = AtomicBoolean()
                fun stop() {
                    if (stopped.compareAndSet(false, true)) failed.countDown()
                }
                try {
                    searches.add(register(service, ::stop))
                } catch (error: RuntimeException) {
                    if (type != WifiDevice.TV || services.size == 1) throw error
                    // Some Android versions limit the number of simultaneous service searches.
                    stop()
                    if (searches.isEmpty() && service == services.last()) throw error
                }
            }
            while (current()) {
                val wait = minOf(50L, remaining(), end - now())
                if (wait <= 0L) return current()
                if (waitFor(failed, wait)) return false
                heard()
            }
            return false
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return false
        } finally {
            searches.forEach { runCatching { it.close() } }
        }
    }
}
