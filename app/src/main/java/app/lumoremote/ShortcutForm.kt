/**
 * Renders the inline TV and phone shortcut form on the UI thread. Drafts survive list recycling.
 * The Apps model validates and persists submissions and presents failures.
 */
package app.lumoremote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun ShortcutForm(
    entry: CustomShortcut,
    enabled: Boolean,
    cancel: () -> Unit,
    save: (CustomShortcut, Boolean) -> Unit,
) {
    val creating = entry.id.isEmpty()
    var name by rememberSaveable { mutableStateOf(entry.name) }
    var url by rememberSaveable { mutableStateOf(entry.url) }
    var opens by rememberSaveable { mutableStateOf(entry.opens) }
    var pinned by rememberSaveable { mutableStateOf(true) }
    Text(
        if (creating) "Add a custom shortcut" else "Edit shortcut",
        fontWeight = FontWeight.SemiBold,
    )
    val tv = "TV web page"
    val phone = "Phone browser"
    Text("Open shortcut with")
    SettingsChoices(
        listOf(tv, phone),
        when (opens) {
            "phone" -> phone
            "tv" -> tv
            else -> null
        },
        enabled,
    ) {
        opens = if (it == phone) "phone" else "tv"
    }
    OutlinedTextField(
        name,
        { name = it },
        Modifier.fillMaxWidth(),
        singleLine = true,
        enabled = enabled,
        label = { Text("Name") },
        shape = keyShape,
    )
    OutlinedTextField(
        url,
        { url = it },
        Modifier.fillMaxWidth(),
        singleLine = true,
        enabled = enabled,
        label = { Text("Web address") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        shape = keyShape,
    )
    if (creating)
        Row(
            Modifier.fillMaxWidth().toggleable(pinned, enabled, Role.Checkbox) { pinned = it },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Checkbox(pinned, null, enabled = enabled)
            Text("Pin to the Remote tab")
        }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!creating) SettingsButton("Cancel", cancel, enabled = enabled)
        SettingsButton(
            if (creating) "Add shortcut" else "Save",
            {
                save(
                    CustomShortcut(
                        entry.id.ifEmpty { "custom-" + uid().take(8) },
                        name.trim(),
                        url.trim(),
                        opens,
                    ),
                    pinned,
                )
            },
            enabled = enabled && opens.isNotEmpty(),
            active = true,
        )
    }
}
