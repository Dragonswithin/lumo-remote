/**
 * Presents optional automation and foreground service controls. The ViewModel delegates all
 * preference access to the monitor worker and reports errors on the main thread.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role

internal class MonitorSettingsModel(app: Application) :
    ScreenWorkerModel(app, MonitorPreferences.worker) {
    private val settings = MonitorPreferences(app)
    var backgroundEnabled by mutableStateOf(false)
        private set

    var homeId by mutableStateOf("")
        private set

    var options by mutableStateOf(emptyList<HomeApp>())
        private set

    private val backend
        get() = RemoteBackend.get(getApplication())

    fun enter() =
        enterPage("monitor") {
            work({ settings.backgroundEnabled() to backend.homeChoices() }) { (background, home) ->
                backgroundEnabled = background
                homeId = home.selected
                options = home.apps
            }
        }

    fun home(id: String) = work({ backend.chooseHome(id) }) { homeId = id }

    fun background(enable: Boolean, localAccess: Boolean, configured: () -> Unit) =
        work({
            require(!enable || localAccess) { "Allow Nearby devices in Android settings first." }
            settings.background(enable)
            settings.backgroundEnabled()
        }) {
            backgroundEnabled = it
            if (it) configured()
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
    NativeSettingsPage("Background controls", showApps, navigate, card = true) {
        val stock = HomeApp("", "Use SmartCast Home")
        val choices = listOf(stock) + model.options
        var picking by remember { mutableStateOf(false) }
        Text("When SmartCast Home opens", style = MaterialTheme.typography.titleMedium)
        SettingsButton(
            choices.find { it.id == model.homeId }?.label ?: "App unavailable",
            { picking = true },
            Modifier.fillMaxWidth(),
            enabled = !model.busy,
        )
        SettingsNote(
            "When the selected TV returns to SmartCast Home, open this app. The phone must be on the same network."
        )
        if (picking) {
            var search by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { picking = false },
                title = { Text("Choose a Home app") },
                text = {
                    Column {
                        OutlinedTextField(
                            search,
                            { search = it },
                            singleLine = true,
                            label = { Text("Search TV apps") },
                        )
                        LazyColumn {
                            items(
                                choices.filter { it.label.contains(search.trim(), true) },
                                key = { it.id },
                            ) { app ->
                                SettingsLink(
                                    app.label,
                                    {
                                        picking = false
                                        model.home(app.id)
                                    },
                                    detail = app.playerUrl,
                                )
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
            )
        }
        MonitorSwitch(
            "Keep controls active in the background",
            "Keep linked volume and your SmartCast Home preference active when you leave the app. " +
                "You can stop background controls here or from the notification.",
            model.backgroundEnabled,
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
