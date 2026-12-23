/**
 * Shares one monotonic deadline across a foreground discovery and its identity checks. Workers
 * collect the services [NsdSearch] resolves for every type in parallel, in a single short window.
 * Closing the screen stops the wait and discards partial results. Nothing is saved or logged.
 */
package app.lumoremote

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class DiscoveryBudget(
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    private val active: () -> Boolean = { true },
) {
    private val deadline = now() + 20_000L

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

    /** Discovery and resolution share the old search plus one resolution interval, regardless of count. */
    fun listen(
        type: WifiDevice,
        waitFor: (CountDownLatch, Long) -> Boolean = { signal, ms -> signal.await(ms, TimeUnit.MILLISECONDS) },
        register: (RemoteService, () -> Unit) -> AutoCloseable,
    ): Boolean {
        val end = now() + 3300L
        val services = RemoteService.forDevice(type)
        val failed = CountDownLatch(services.size)
        val searches = mutableListOf<AutoCloseable>()
        try {
            for (service in services) {
                if (!current()) return false
                searches.add(register(service, failed::countDown))
            }
            while (current()) {
                val wait = minOf(50L, remaining(), end - now())
                if (wait <= 0L) return current()
                if (waitFor(failed, wait)) return false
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
