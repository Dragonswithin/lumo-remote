/**
 * Presents optional automation and foreground service controls. The ViewModel delegates all
 * preference access to the monitor worker and reports errors on the main thread.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role

internal class MonitorSettingsModel(app: Application) :
    ScreenWorkerModel(app, MonitorPreferences.worker) {
    private val settings = MonitorPreferences(app)
    var configuration by mutableStateOf(MonitorConfiguration(false, false))
        private set

    fun enter() = enterPage("monitor") { refresh() }

    fun refresh() = work(settings::read) { configuration = it }

    fun home(enable: Boolean) =
        work({
            settings.home(enable)
            settings.read()
        }) {
            configuration = it
        }

    fun background(enable: Boolean, localAccess: Boolean, configured: () -> Unit) =
        work({
            require(!enable || localAccess) { "Allow Nearby devices in Android settings first." }
            settings.background(enable)
            settings.read()
        }) {
            configuration = it
            if (it.background) configured()
        }
}

@Composable
internal fun MonitorSettingsScreen(
    model: MonitorSettingsModel,
    showApps: Boolean,
    localAccess: () -> Boolean,
    requestNotifications: () -> Unit,
    navigate: (String) -> Unit,
) {
    NativeSettingsPage("Background controls", showApps, navigate) {
        MonitorSwitch(
            "Open Jellyfin on SmartCast Home",
            "In Apps, add a TV shortcut named Jellyfin pointing to a TV-compatible page on your server. " +
                "Enable this switch to open it when the TV returns to SmartCast Home.",
            model.configuration.home,
            !model.busy,
            model::home,
        )
        MonitorSwitch(
            "Keep controls active in the background",
            "Keep linked volume and your SmartCast Home preference active when you leave the app. " +
                "You can stop background controls here or from the notification.",
            model.configuration.background,
            !model.busy,
        ) {
            model.background(it, localAccess(), requestNotifications)
        }
        if (model.status.isNotEmpty()) Text(model.status)
    }
}

@Composable
private fun MonitorSwitch(
    label: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    change: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = change,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            Text(description)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
