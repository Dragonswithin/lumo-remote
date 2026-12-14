/**
 * Stores the user's background preference on a serial worker. RemoteMonitor owns the actual service
 * state. Preference failures reach the caller without exposing device data.
 */
package app.lumoremote

import android.content.Context
import androidx.core.content.edit
import java.util.concurrent.Executors

internal class MonitorPreferences(private val context: Context) {
    private val preferences
        get() = context.getSharedPreferences("monitor", Context.MODE_PRIVATE)

    fun backgroundEnabled() = preferences.getBoolean("background", false)

    fun background(enabled: Boolean) {
        preferences.edit { putBoolean("background", enabled) }
        RemoteMonitor.changed()
    }

    companion object {
        val worker = Executors.newSingleThreadExecutor()
    }
}
