/**
 * Owns the two private background-control preferences. Commands use a shared worker so a
 * notification stop, an activity restart and a switch change take effect in order. Start failures
 * restore the previous preference and propagate to the settings screen.
 */
package app.lumoremote

import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import java.util.concurrent.Executors

internal data class MonitorConfiguration(val home: Boolean, val background: Boolean)

internal class MonitorPreferences(private val context: Context) {
    private val preferences
        get() = context.getSharedPreferences("monitor", Context.MODE_PRIVATE)

    fun read() =
        MonitorConfiguration(
            preferences.getBoolean("home", false),
            preferences.getBoolean("background", false),
        )

    fun home(enabled: Boolean) = preferences.edit { putBoolean("home", enabled) }

    fun background(enabled: Boolean, controlService: Boolean = true) {
        val previous = preferences.getBoolean("background", false)
        preferences.edit { putBoolean("background", enabled) }
        if (!controlService) return
        val service = Intent(context, MonitorService::class.java)
        try {
            if (enabled) context.startForegroundService(service) else context.stopService(service)
        } catch (e: RuntimeException) {
            preferences.edit { putBoolean("background", previous) }
            throw e
        }
    }

    companion object {
        val worker = Executors.newSingleThreadExecutor()
    }
}
