/**
 * Renders the optional server setup on the UI thread. The ViewModel owns the draft, persistence and
 * worker errors. The password field never reads a stored credential.
 */
package app.lumoremote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun JellyfinSettingsScreen(
    model: JellyfinSettingsModel,
    navigate: (String) -> Unit,
    editingServer: Boolean,
    openHelperGuide: () -> Unit,
) {
    LaunchedEffect(model.saved) { if (model.saved) navigate("apps") }
    NativeSettingsPage(
        "Jellyfin playback",
        true,
        navigate,
        back = { navigate("apps") },
        backLabel = "Apps",
        card = true,
        tab = "apps",
    ) {
        Text("Server shortcut", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(
            model.name,
            { model.name = it },
            Modifier.fillMaxWidth(),
            enabled = !model.busy,
            singleLine = true,
            label = { Text("Shortcut name") },
        )
        OutlinedTextField(
            model.player,
            { model.player = it },
            Modifier.fillMaxWidth(),
            enabled = !model.busy,
            singleLine = true,
            label = { Text("TV player URL") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        SettingsNote(
            "The TV opens this web page. It can have a different host or path from the API server below."
        )
        SettingsNote(
            "If you host the optional smartcast-remote.html beside Jellyfin Web’s index page, enter its URL here. " +
                "It selects TV layout, focuses the player for remote keys, and opens Quick Connect at sign-in."
        )
        TextButton(onClick = openHelperGuide) { Text("TV helper setup guide on GitHub") }
        Text("Playback connection", style = MaterialTheme.typography.titleMedium)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("1. Open the Dashboard on your Jellyfin server.")
            Text("2. Open API Keys and create a key named for this remote.")
            Text(
                "3. Enter the API address your phone can reach. Use HTTPS, or a private IP or .local name for LAN HTTP."
            )
            Text(
                "4. Paste the key, test the connection, then save. You can revoke the key in the Dashboard."
            )
        }
        Text(
            "The key grants server API access. This remote uses it to find the TV’s session and send playback commands."
        )
        OutlinedTextField(
            value = model.url,
            onValueChange = { model.url = it },
            enabled = !model.busy,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("API server address") },
            placeholder = { Text("http://jellyfin.local:8096") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        Text(
            "HTTP sends your API key unencrypted. Use it only on a trusted LAN. Use HTTPS for an internet address."
        )
        OutlinedSecureTextField(
            state = model.key,
            enabled = !model.busy,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("API key") },
            placeholder = {
                Text(if (model.enabled) "Saved key · enter a replacement" else "Server API key")
            },
            supportingText =
                if (model.enabled) {
                    { Text("Leave blank to keep the saved key for this API address.") }
                } else null,
            textObfuscationMode = TextObfuscationMode.Hidden,
        )
        OutlinedTextField(
            value = model.addresses,
            onValueChange = { model.addresses = it },
            enabled = !model.busy,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Additional TV addresses (optional)") },
            supportingText = { Text("Separate IP addresses with commas.") },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = model::save, enabled = !model.busy) { Text("Save") }
            OutlinedButton(onClick = model::test, enabled = !model.busy) { Text("Test connection") }
        }
        if (editingServer)
            OutlinedButton(onClick = { navigate("jellyfin") }, enabled = !model.busy) {
                Text("Add Jellyfin server")
            }
        if (model.enabled)
            TextButton(onClick = model::disconnect, enabled = !model.busy) { Text("Disconnect") }
        val message = if (model.busy) "Working…" else model.status
        if (message.isNotEmpty())
            Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}
