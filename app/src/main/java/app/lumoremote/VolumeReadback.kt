/**
 * Schedules meter and soundbar status reads on the main thread. The caller owns all worker I/O.
 * Presses never wait for reads. A burst gets one fresh reading after its last completion, and a
 * brief transport error or lagging level gets one read-only recheck. No writes are retried
 * or state persisted.
 */
package app.lumoremote

import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException

internal class VolumeReadback(
    private val schedule: (Runnable, Long) -> Unit,
    private val read: (Read) -> Unit,
) {
    private var writing = 0
    private var waiting: Runnable? = null
    private var reading: Read? = null

    fun beginWrite() {
        writing++
        invalidate()
    }

    fun endWrite() {
        if (--writing == 0) defer(250, retry = false)
    }

    fun refresh(fresh: Boolean = false) {
        if (fresh) invalidate()
        start(retry = false)
    }

    fun clear() {
        writing = 0
        invalidate()
        reading = null
    }

    private fun invalidate() {
        waiting = null
        reading?.obsolete = true
    }

    private fun defer(delay: Long, retry: Boolean) {
        val task = object : Runnable {
            override fun run() {
                if (waiting !== this) return
                waiting = null
                start(retry)
            }
        }
        waiting = task
        schedule(task, delay)
    }

    private fun start(retry: Boolean) {
        if (writing != 0 || waiting != null || reading != null) return
        val next = Read(retry)
        reading = next
        read(next)
    }

    inner class Read(private val retry: Boolean) {
        @Volatile var obsolete = false
            internal set

        /** Only an accepted result may replace the displayed level or start rediscovery. */
        fun accept(error: Throwable? = null, lagging: Boolean = false): Boolean {
            if (reading !== this) return false
            reading = null
            if (obsolete) {
                refresh()
                return false
            }
            // A socket timeout already exhausted the device timeout. Don't double it.
            val brief = error is IOException && error !is SSLException &&
                error !is SocketTimeoutException && error !is ConnectionProblem &&
                (error.cause == null || error.cause is java.io.EOFException)
            if (!retry && (lagging || brief || error is RemoteException && error.result == "BUSY")) {
                defer(750, retry = true)
                return false
            }
            return true
        }
    }
}
