/**
 * Schedules one foreground desktop's availability reads and ordered writes. Main captures the
 * selected TV before each dispatch. Only workers resolve the pairing or block on the pinned link.
 * Results contain no text. A closed visit invalidates queued work and releases its payload. No I/O
 * outside the paired transport and no persistence.
 */
package app.lumoremote

import android.os.Handler
import android.os.SystemClock
import java.io.IOException
import javax.net.ssl.SSLException

internal enum class DesktopReply { ACCEPTED, REFUSED, LOST, EXPIRED, FAILED }

internal class DesktopWrite(batch: DesktopBatch, val deadline: Long) {
    @Volatile var payload: DesktopBatch? = batch
        private set

    fun discard() {
        payload = null
    }
}

internal interface DesktopLink {
    fun now(): Long
    fun after(delay: Long, action: Runnable)
    fun cancel(action: Runnable)
    fun checkScreen(active: () -> Boolean, result: (DesktopStatus?, Boolean) -> Unit)
    fun write(request: DesktopWrite, result: (DesktopReply) -> Unit)
}

internal class RemoteDesktopLink(
    private val main: Handler,
    private val selected: () -> String,
    private val backend: () -> RemoteBackend,
) : DesktopLink {
    override fun now() = SystemClock.elapsedRealtime()

    override fun after(delay: Long, action: Runnable) {
        main.postDelayed(action, delay)
    }

    override fun cancel(action: Runnable) {
        main.removeCallbacks(action)
    }

    override fun checkScreen(active: () -> Boolean, result: (DesktopStatus?, Boolean) -> Unit) {
        val id = selected()
        RemoteWorker.READ.executor.execute {
            if (!active()) return@execute
            var radio = false
            val status = try {
                val api = backend()
                val tv = api.device(id, "tv")
                val status = tv.whileActive(active).desktopStatus()
                radio = api.bluetooth.route(tv.peer)?.viaBluetooth == true
                status
            } catch (_: Exception) {
                null
            }
            main.post { if (active()) result(status, radio) }
        }
    }

    override fun write(request: DesktopWrite, result: (DesktopReply) -> Unit) {
        val id = selected()
        RemoteWorker.KEY.executor.execute {
            if (request.payload == null) return@execute
            val reply = try {
                val tv = backend().device(id, "tv")
                val batch = request.payload ?: return@execute
                if (now() >= request.deadline) DesktopReply.EXPIRED
                else {
                    tv.desktopSend(batch)
                    DesktopReply.ACCEPTED
                }
            } catch (_: RemoteException) {
                DesktopReply.REFUSED
            } catch (_: SSLException) {
                DesktopReply.FAILED
            } catch (_: IOException) {
                DesktopReply.LOST
            } catch (_: Exception) {
                DesktopReply.FAILED
            }
            main.post { if (request.payload != null) result(reply) }
        }
    }
}
