/**
 * Displays live privacy choices for one selected TV. The ViewModel sends only advertised choices on
 * a worker and reads each change back. UI state is transient. Per-control errors remain visible.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal class PrivacySettingsModel(app: Application) : ScreenWorkerModel(app) {
    var readings by mutableStateOf(emptyList<PrivacyReading>())
        private set

    var results by mutableStateOf(emptyMap<String, String>())
        private set

    var standby by mutableStateOf(false)
        private set

    private var deviceId = ""

    fun enter(id: String) =
        enterPage(id) {
            deviceId = id
            refresh()
        }

    fun refresh() = change(emptyMap())

    fun change(changes: Map<PrivacyControl, String>) {
        val target = deviceId
        work({
            val menu = RemoteBackend.get(getApplication()).privacyMenu(target)
            val messages =
                changes
                    .mapValues { (control, value) ->
                        try {
                            menu.device.requirePower()
                            menu.change(control.folder, control.name, value)
                            "Set to $value."
                        } catch (e: Exception) {
                            "Not changed: ${e.localizedMessage ?: "Device unavailable."}"
                        }
                    }
                    .mapKeys { it.key.name }
            val off = runCatching { menu.device.power() == "off" }.getOrDefault(false)
            Triple(menu.privacy(), messages, off)
        }) { (updated, messages, off) ->
            readings = updated
            results = messages
            standby = off
        }
    }

    override fun clearDraft() {
        readings = emptyList()
        results = emptyMap()
        standby = false
    }
}

@Composable
internal fun PrivacySettingsScreen(model: PrivacySettingsModel, navigate: (String) -> Unit) {
    NativeSettingsPage("Privacy", true, navigate) {
        val fixable = model.readings.filter { it.canMakePrivate }
        Button(
            onClick = { model.change(fixable.associate { it.control to it.control.privateValue }) },
            enabled = !model.standby && !model.busy && fixable.isNotEmpty(),
        ) {
            Text("Make all private")
        }
        if (model.standby)
            Text("The TV is off. Turn it on with the power button on the Remote tab first.")
        if (model.busy) Text("Reading privacy settings…")
        if (model.status.isNotEmpty()) Text(model.status)
        for (reading in model.readings) {
            val control = reading.control
            HorizontalDivider()
            Text(control.label, style = MaterialTheme.typography.titleMedium)
            Text(
                when (reading.state) {
                    "private" -> "Private"
                    "shared" -> "Not private"
                    "unavailable" -> "Unavailable"
                    else -> "Unconfirmed"
                }
            )
            Text(
                when (control.name) {
                    "smart_interactivity" ->
                        "Off stops the TV from reporting what is on its screen to Vizio."
                    "limit_ad_tracking" ->
                        "On stops the TV’s advertising ID from being used for personalized ads."
                    else -> "Off stops Vizio from swapping ads on live TV for targeted ones."
                }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (choice in reading.choices) FilterChip(
                    selected = choice == reading.value,
                    enabled = !model.busy && !model.standby && reading.enabled,
                    onClick = {
                        if (choice != reading.value) model.change(mapOf(control to choice))
                    },
                    label = { Text(choice) },
                )
            }
            model.results[control.name]?.let {
                Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        Button(onClick = model::refresh, enabled = !model.busy) { Text("Refresh") }
    }
}
