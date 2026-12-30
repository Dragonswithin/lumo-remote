/**
 * Limits Bluetooth to a visible remote and a lit, interactive screen. Main-thread lifecycle
 * and screen events share one transition, even with a lock screen or multi-window activity.
 * The caller closes the link on its worker. No disk access or saved state.
 */
package app.lumoremote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleStartEffect

@RequiresApi(BLUETOOTH_MIN_API)
@Composable
internal fun BluetoothVisibility(id: String, start: () -> Unit, stop: () -> Unit) {
    val context = LocalContext.current
    LifecycleStartEffect(id) {
        val power = context.getSystemService(PowerManager::class.java)
        var active = false
        fun visible(value: Boolean) {
            if (active == value) return
            active = value
            if (value) start() else stop()
        }
        val screen = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                visible(intent.action == Intent.ACTION_SCREEN_ON && power.isInteractive)
            }
        }
        val changes = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) }
        context.registerReceiver(screen, changes, Context.RECEIVER_NOT_EXPORTED)
        visible(power.isInteractive)
        onStopOrDispose {
            visible(false)
            context.unregisterReceiver(screen)
        }
    }
}
