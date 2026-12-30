/**
 * Waits on the channel worker for the first LE link. One transient failure can use the time
 * left on the same deadline. A concurrent cancellation wakes the worker. Only a successful
 * link transfers to the channel. No persistence or device operations here.
 */
package app.lumoremote

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal class GattHandshake(private val now: () -> Long = System::nanoTime) {
    private enum class Result { CONNECTED, RETRY, FAILED }

    private val waiting = AtomicReference<CountDownLatch?>()
    @Volatile var cancelled = false
        private set

    fun cancel() {
        cancelled = true
        waiting.get()?.countDown()
    }

    fun connect(
        timeoutMs: Int,
        available: () -> Boolean,
        release: () -> Unit,
        open: ((Int, Boolean) -> Unit) -> Unit,
    ) {
        val deadline = now() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
        fun remaining(): Long {
            if (cancelled || Thread.currentThread().isInterrupted) throw IOException("Bluetooth channel closed.")
            if (!available() || cancelled)
                throw IOException("Bluetooth link unavailable.")
            val left = deadline - now()
            if (left <= 0) throw SocketTimeoutException()
            return left
        }

        repeat(2) { attempt ->
            // Old callbacks must never wake or update a newer attempt.
            val ready = CountDownLatch(1)
            val state = AtomicReference<Result?>()
            waiting.set(ready)
            var keep = false
            try {
                remaining()
                open { status, connected ->
                    if (status == 0 && connected) state.compareAndSet(null, Result.CONNECTED)
                    else {
                        // Early disconnect, peer termination, failed establishment or generic
                        // GATT failure. Timeouts, authentication and local cancellation are terminal.
                        val result = when (status) {
                            0, 0x13, 0x3e, 133, 257 -> Result.RETRY
                            else -> Result.FAILED
                        }
                        if (!state.compareAndSet(null, result))
                            state.compareAndSet(Result.CONNECTED, Result.FAILED)
                    }
                    ready.countDown()
                }
                if (!ready.await(remaining(), TimeUnit.NANOSECONDS)) throw SocketTimeoutException()
                remaining()
                val result = state.get()
                if (result == Result.CONNECTED) {
                    keep = true
                    return
                }
                if (result != Result.RETRY || attempt != 0) throw IOException("Bluetooth link failed.")
            } finally {
                waiting.set(null)
                if (!keep) release()
            }
        }
    }
}
