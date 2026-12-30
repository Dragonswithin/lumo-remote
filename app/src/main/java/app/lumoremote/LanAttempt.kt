/**
 * Times one opt-in LAN request on a bounded pool. The worker must acquire the right to write
 * after the connection opens. A timeout can withdraw that right exactly until then. A separate
 * liveness read distinguishes a slow TV from a lost route. No persistence or automatic retries.
 */
package app.lumoremote

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

internal object ControlTime {
    // Keep part of the first 1.5 s for the radio. This also bounds TLS setup and LAN-only probes.
    const val CONNECT = 700
    // Let the original request keep the ordinary 6 s answer budget if the TV is still reachable.
    const val CHECK_AFTER = 1_000L
    const val ANSWER = SmartCastClient.TIMEOUT_MS
    const val RETRY_WIFI = 1_000L
    const val CHECK_SWITCH = 2_000L
    // Match the handset's normal status and volume polling interval.
    const val VOLUME = 4_000L
    // Stay within the TV's 30 s idle limit. A missing peer must also release the serial queue.
    const val KEEP_ALIVE = 15_000L
    const val CHANNEL = 3_000
    // Long enough for a new phone to connect and for its question to be answered.
    const val SETUP_PAUSE = 30_000L
}

internal class LanAttempt(
    val readMs: Int = ControlTime.ANSWER,
    private val active: () -> Boolean = { true },
) {
    private enum class Phase { CONNECTING, MAYBE_SENT, CANCELLED }
    private val phase = AtomicReference(Phase.CONNECTING)
    private val disconnect = AtomicReference<(() -> Unit)?>()

    fun onTimeout(abort: () -> Unit) {
        disconnect.set(abort)
        if (phase.get() == Phase.CANCELLED || !active()) throw SocketTimeoutException()
    }

    /** Called once before giving the platform any command body. A late connect cannot send it. */
    fun connected() {
        if (!active() || !phase.compareAndSet(Phase.CONNECTING, Phase.MAYBE_SENT)) throw SocketTimeoutException()
    }

    fun notConnected() = phase.get() != Phase.MAYBE_SENT

    fun run(alive: () -> Boolean, request: () -> DeviceReply): DeviceReply {
        val job = FutureTask(request)
        val start = System.nanoTime()
        fun until(limitMs: Long): DeviceReply {
            val left = TimeUnit.MILLISECONDS.toNanos(limitMs) - (System.nanoTime() - start)
            return job.get(left.coerceAtLeast(0), TimeUnit.NANOSECONDS)
        }
        workers.execute(job)
        try {
            try {
                return until(minOf(ControlTime.CONNECT, readMs).toLong())
            } catch (_: TimeoutException) {
                if (phase.compareAndSet(Phase.CONNECTING, Phase.CANCELLED) || readMs <= ControlTime.CONNECT)
                    throw SocketTimeoutException()
            }
            try {
                return until(ControlTime.CHECK_AFTER)
            } catch (_: TimeoutException) {
                if (!job.isDone && !alive() && !job.isDone) throw SocketTimeoutException()
                return until(readMs.toLong())
            }
        } catch (_: TimeoutException) {
            throw SocketTimeoutException()
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        } finally {
            if (!job.isDone) {
                phase.compareAndSet(Phase.CONNECTING, Phase.CANCELLED)
                job.cancel(true)
                disconnect.getAndSet(null)?.let { abort ->
                    // Platform disconnect can take a socket lock. Never wait on it before handover.
                    runCatching { workers.execute { runCatching(abort) } }
                }
            }
        }
    }

    private companion object {
        // No queued commands behind abandoned reads. Each worker also has socket timeouts.
        val workers = ThreadPoolExecutor(0, 16, 30, TimeUnit.SECONDS, SynchronousQueue(), { task ->
            Thread(task, "TV LAN").apply { isDaemon = true }
        }, { _, _ -> throw IOException("TV is busy.") })
    }
}
