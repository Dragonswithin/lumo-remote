/**
 * Stores the user's background and phone volume button preferences on a serial worker. RemoteMonitor
 * owns the actual service state. Preference failures reach the caller without exposing device data.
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

    /** Off by default: the phone's own volume buttons stay with the phone until the user opts in. */
    fun volumeKeysEnabled() = preferences.getBoolean("volume_keys", false)

    fun volumeKeys(enabled: Boolean) {
        preferences.edit { putBoolean("volume_keys", enabled) }
        RemoteMonitor.changed()
    }

    companion object {
        val worker = Executors.newSingleThreadExecutor()
    }
}
