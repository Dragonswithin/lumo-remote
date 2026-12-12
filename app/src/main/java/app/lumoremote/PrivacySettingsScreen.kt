/**
 * Displays live privacy choices for one selected TV. The ViewModel sends only advertised choices on
 * a worker and reads each change back. UI state is transient. Per-control errors remain visible.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal class PrivacySettingsModel(app: Application) : ScreenWorkerModel(app) {
    var readings by mutableStateOf(emptyList<PrivacyReading>())
        private set

    var results by mutableStateOf(emptyMap<String, String>())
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
            menu.privacy() to messages
        }) { (updated, messages) ->
            readings = updated
            results = messages
        }
    }

    override fun clearDraft() {
        readings = emptyList()
        results = emptyMap()
    }
}

@Composable
internal fun PrivacySettingsScreen(model: PrivacySettingsModel, navigate: (String) -> Unit) {
    NativeSettingsPage("Privacy", true, navigate, card = true) {
        val fixable = model.readings.filter { it.canMakePrivate }
        SettingsButton(
            "Make all private",
            { model.change(fixable.associate { it.control to it.control.privateValue }) },
            Modifier.fillMaxWidth(),
            !model.busy && fixable.isNotEmpty(),
        )
        if (model.busy) Text("Reading privacy settings…")
        if (model.status.isNotEmpty()) Text(model.status)
        for (reading in model.readings) {
            val control = reading.control
            HorizontalDivider()
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    control.label,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    when (reading.state) {
                        "private" -> "Private"
                        "shared" -> "Not private"
                        "unavailable" -> "Unavailable"
                        else -> "Unconfirmed"
                    },
                    color =
                        when (reading.state) {
                            "private" -> Color(0xFF9EE0AE)
                            "shared" -> Color(0xFFFFA398)
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            SettingsNote(
                when (control.name) {
                    "smart_interactivity" ->
                        "Off stops the TV from reporting what is on its screen to Vizio."
                    "limit_ad_tracking" ->
                        "On stops the TV’s advertising ID from being used for personalized ads."
                    else -> "Off stops Vizio from swapping ads on live TV for targeted ones."
                }
            )
            SettingsChoices(reading.choices, reading.value, !model.busy && reading.enabled) {
                model.change(mapOf(control to it))
            }
            model.results[control.name]?.let {
                Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        SettingsButton("Refresh", model::refresh, enabled = !model.busy)
    }
}
