/**
 * Draws firmware controls, inline power-mode guidance and dialogs on the main thread. Only the
 * ViewModel owns validation and transient editor state. No settings are persisted here. Readback
 * and validation errors stay visible without resubmitting on recreation.
 */
package app.lumoremote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun <T> ChoiceButton(
    label: String,
    choices: List<T>,
    value: String?,
    enabled: Boolean = true,
    optionLabel: @Composable (T) -> String = { it.toString() },
    select: (T) -> Unit,
) {
    var open by remember(label) { mutableStateOf(false) }
    val displayValue = value?.takeIf { it.isNotEmpty() } ?: stringResource(R.string.choose_value)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        SettingsNote(label, Modifier.clearAndSetSemantics {})
        Box(Modifier.fillMaxWidth()) {
            SettingsButton(
                "$displayValue  ▾",
                { open = true },
                Modifier.fillMaxWidth(),
                enabled && choices.isNotEmpty(),
                description = stringResource(R.string.label_with_detail, label, displayValue),
            )
            DropdownMenu(open && enabled && choices.isNotEmpty(), { open = false }) {
                for (choice in choices) {
                    val display = optionLabel(choice)
                    DropdownMenuItem(
                        modifier = Modifier.semantics { selected = display == value },
                        trailingIcon =
                            if (display == value) {
                                { SelectionCheck() }
                            } else null,
                        text = { Text(display) },
                        onClick = {
                            open = false
                            select(choice)
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun SettingControl(
    kind: String,
    folder: String,
    entry: MenuEntry,
    enabled: Boolean,
    change: (String) -> Unit,
    action: (String, String) -> Unit,
    open: (String) -> Unit,
    editor: SettingEditor,
    target: String = "",
    inherited: Boolean = false,
) {
    val reset = entry.typed != null
    val help = settingHelp(kind, folder, entry.name)
    val inlineHelp = (kind == "tv" && entry.name in setOf("power_mode", "game_low_latency")) ||
        (kind == "soundbar" && entry.name == "eco_power")
    val writable = enabled && entry.enabled && !entry.fixed
    val value = entry.value
    val prompt = { editor.open(folder, entry) }
    val label = entry.titleResource?.let { stringResource(it) } ?: entry.label
    key(folder, entry.name) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                entry.kind == ControlKind.MENU ->
                    SettingsLink(
                        label,
                        { entry.path?.let(open) },
                        detail = if (entry.path == "network")
                            stringResource(R.string.network_hint) else "",
                        enabled = enabled && entry.canOpen,
                        modifier = Modifier.weight(1f),
                    )
                reset ->
                    OutlinedButton(
                        onClick = prompt,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        enabled = writable,
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                    ) {
                        Text(stringResource(R.string.factory_reset_device, target))
                    }
                entry.kind == ControlKind.ACTION ->
                    SettingsButton(label, prompt, Modifier.weight(1f), writable)
                entry.kind != ControlKind.CHOICE || entry.fixed ->
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                else ->
                    Box(Modifier.weight(1f)) {
                        ChoiceButton(
                            label,
                            entry.choices,
                            value
                                ?: if (inherited) stringResource(R.string.label_use_preset)
                                else null,
                            writable,
                            select = { choice ->
                                if (entry.confirm == null) change(choice)
                                else if (choice != value) {
                                    editor.open(folder, entry)
                                    editor.edit(choice)
                                }
                            },
                        )
                    }
            }
            if (entry.fixed || entry.kind == ControlKind.INFO)
                SettingsNote(
                    entry.valueLabel?.let { stringResource(it) }
                        ?: value
                        ?: stringResource(R.string.label_unavailable),
                    Modifier.weight(1f),
                )
            if (help != null && !inlineHelp) SettingHelpButton(label, help)
        }
        if (inlineHelp && help != null) SettingsNote(stringResource(help))
        entry.availabilityHint()?.let { SettingsNote(stringResource(it)) }
        when {
            entry.fixed -> Unit
            entry.kind == ControlKind.TEXT ->
                SettingsButton(
                    stringResource(R.string.rename_value, value?.ifBlank { label } ?: label),
                    prompt,
                    enabled = writable,
                )
            entry.kind == ControlKind.RANGE ->
                RangeControl(entry, inherited, writable, prompt, change)
        }
        if (editor.isOpen(folder, entry)) {
            val bounds = entry.range()
            val title =
                when {
                    reset -> stringResource(R.string.factory_reset_confirmation, target)
                    entry.kind == ControlKind.CHOICE -> stringResource(R.string.label_with_detail, label, editor.input)
                    folder == EDIT_MODES && target.isNotBlank() ->
                        stringResource(R.string.label_with_detail, label, target)
                    bounds != null -> "$label (${bounds.low}–${bounds.high})"
                    else -> label
                }
            val button =
                when {
                    reset && kind == "tv" -> stringResource(R.string.label_reset_tv)
                    reset -> stringResource(R.string.label_reset_soundbar)
                    entry.kind == ControlKind.ACTION -> stringResource(R.string.label_confirm)
                    else -> stringResource(R.string.label_apply)
                }
            AlertDialog(
                onDismissRequest = { if (!editor.submitting) editor.close() },
                title = { Text(title) },
                text = {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        entry.confirm?.let { Text(stringResource(it)) }
                        if (bounds != null)
                            SettingsNote(stringResource(R.string.whole_number_step, bounds.step))
                        val labelText =
                            when {
                                entry.typed != null ->
                                    stringResource(R.string.type_phrase, entry.typed)
                                entry.named != null || entry.kind == ControlKind.TEXT ->
                                    stringResource(R.string.label_name)
                                entry.kind == ControlKind.ACTION || entry.kind == ControlKind.CHOICE -> null
                                else -> label
                            }
                        if (labelText != null)
                            OutlinedTextField(
                                editor.input,
                                editor::edit,
                                label = { Text(labelText) },
                                isError = editor.error != null,
                                enabled = !editor.submitting,
                                singleLine = true,
                                keyboardOptions =
                                    KeyboardOptions(
                                        keyboardType =
                                            when {
                                                bounds == null -> KeyboardType.Text
                                                bounds.low < 0 -> KeyboardType.Ascii
                                                else -> KeyboardType.Number
                                            },
                                        autoCorrectEnabled = false,
                                    ),
                            )
                        if (editor.submitting)
                            StatusMessage(stringResource(R.string.applying_setting, label))
                        editor.error?.let { StatusMessage(it.text()) }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            editor.apply(entry) { input ->
                                if (entry.kind == ControlKind.ACTION)
                                    action(
                                        if (reset) input else "",
                                        if (entry.named != null) input else "",
                                    )
                                else change(input)
                            }
                        },
                        enabled = writable && (!reset || editor.input == entry.typed),
                        colors =
                            ButtonDefaults.textButtonColors(
                                contentColor =
                                    if (reset) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.primary
                            ),
                    ) {
                        Text(button)
                    }
                },
                dismissButton = {
                    TextButton(onClick = editor::close, enabled = !editor.submitting) {
                        Text(stringResource(R.string.label_cancel))
                    }
                },
            )
        }
    }
}

@Composable
private fun RangeControl(
    entry: MenuEntry,
    inherited: Boolean,
    writable: Boolean,
    prompt: () -> Unit,
    change: (String) -> Unit,
) {
    val range = entry.range()
    if (range == null || range.lastIndex == 0L) {
        SettingsNote(entry.value ?: stringResource(R.string.label_no_range))
        return
    }
    val level = entry.value?.toIntOrNull()?.takeIf(range::accepts)
    val label = entry.titleResource?.let { stringResource(it) } ?: entry.label
    if (level == null) {
        SettingsNote(
            if (inherited) stringResource(R.string.label_using_preset)
            else stringResource(R.string.label_unavailable_value)
        )
        SettingsButton(
            stringResource(R.string.set_value, label),
            prompt,
            Modifier.fillMaxWidth(),
            writable,
        )
        return
    }
    val end = range.at(range.lastIndex)
    val info = stringResource(R.string.range_step, range.low, end, range.step)
    // Limit Material's tick rendering for unusually large firmware ranges. Snap every change.
    val slider =
        remember(entry, writable) {
            SliderState(
                level.toFloat(),
                if (range.lastIndex <= 200) range.lastIndex.toInt() - 1 else 0,
                range.low.toFloat()..end.toFloat(),
            )
        }
    val preview = range.nearest(slider.value)
    Slider(
        slider,
        onValueChange = { slider.value = range.nearest(it).toFloat() },
        modifier =
            Modifier.fillMaxWidth().semantics {
                contentDescription = label
                stateDescription = "$preview, $info"
            },
        enabled = writable,
        onValueChangeFinished = {
            val target = range.nearest(slider.value)
            if (target != level) change(target.toString())
        },
    )
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val tick = (level.toLong() - range.low) / range.step
        SettingsButton(
            "−",
            { change(range.at(tick - 1).toString()) },
            Modifier.width(52.dp),
            writable && tick > 0,
            description = stringResource(R.string.decrease_setting, label),
        )
        SettingsButton(
            preview.toString(),
            prompt,
            Modifier.weight(1f).semantics { stateDescription = "$preview, $info" },
            writable,
            description = stringResource(R.string.set_value, label),
        )
        SettingsButton(
            "+",
            { change(range.at(tick + 1).toString()) },
            Modifier.width(52.dp),
            writable && tick < range.lastIndex,
            description = stringResource(R.string.increase_setting, label),
        )
    }
}

@Composable
internal fun SettingHelpButton(label: String, @androidx.annotation.StringRes help: Int) {
    val resources = LocalResources.current
    var open by remember(label) { mutableStateOf(false) }
    TextButton(
        onClick = { open = true },
        modifier = Modifier.size(48.dp),
        contentPadding = PaddingValues(0.dp),
    ) {
        Text(
            "ⓘ",
            Modifier.clearAndSetSemantics {
                contentDescription = resources.getString(R.string.about_setting, label)
            },
            fontSize = 20.sp,
        )
    }
    if (open)
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(label) },
            text = { Text(stringResource(help), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = { open = false }) { Text(stringResource(R.string.close)) }
            },
        )
}
