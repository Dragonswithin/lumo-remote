/**
 * Owns the two private monitor switches on one serial worker. A failed commit leaves the user's
 * current choices in force for this process, including Stop, and reports a retryable save failure.
 * The worker never copies a device identifier into preferences or logs.
 */
package app.lumoremote

import android.annotation.SuppressLint
import android.content.Context
import java.util.concurrent.Executors

internal class MonitorPreferences(
    private val read: (String) -> Boolean,
    private val commit: (Map<String, Boolean>) -> Boolean,
    private val saved: (Boolean) -> Unit,
) {
    private val pending = mutableMapOf<String, Boolean>()

    fun backgroundEnabled() = pending[BACKGROUND] ?: read(BACKGROUND)

    fun background(enabled: Boolean) {
        pending[BACKGROUND] = enabled
        retry()
    }

    fun volumeKeysEnabled() = pending[VOLUME_KEYS] ?: read(VOLUME_KEYS)

    fun volumeKeys(enabled: Boolean) {
        pending[VOLUME_KEYS] = enabled
        retry()
    }

    fun retry() {
        if (pending.isEmpty()) return
        val complete = runCatching { commit(pending.toMap()) }.getOrDefault(false)
        if (complete) pending.clear()
        saved(complete)
    }

    companion object {
        private const val BACKGROUND = "background"
        private const val VOLUME_KEYS = "volume_keys"
        val worker = Executors.newSingleThreadExecutor()
        private var process: MonitorPreferences? = null

        // Worker only. The KTX edit extension discards commit's success flag, which drives retry.
        @SuppressLint("UseKtx", "ApplySharedPref")
        fun get(context: Context): MonitorPreferences {
            process?.let { return it }
            val app = context.applicationContext
            fun file() = app.getSharedPreferences("monitor", Context.MODE_PRIVATE)
            return MonitorPreferences(
                { key -> file().getBoolean(key, false) },
                { changes ->
                    val editor = file().edit()
                    changes.forEach { (key, value) -> editor.putBoolean(key, value) }
                    editor.commit()
                },
                { success -> RemoteMonitor.preferenceSaved(app, success) },
            ).also { process = it }
        }
    }
}
