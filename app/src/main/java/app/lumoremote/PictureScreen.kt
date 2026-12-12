/**
 * Displays picture presets, a phone-side custom-mode draft, calibration and input adjustments. The
 * ViewModel reads and writes on a worker and submits the original context with each change. Only
 * Save applies a draft. Failed writes keep the draft and surface the firmware error.
 */
package app.lumoremote

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun PictureScreen(model: PictureScreenModel, navigate: (String) -> Unit) {
    BackHandler { model.back(navigate) }
    NativeSettingsPage(
        model.page,
        true,
        navigate,
        back = { model.back(navigate) },
        backLabel = if (model.page == "Picture") "Settings" else "Back",
        card = model.page != "Picture",
    ) {
        val enabled = !model.busy
        if (!enabled) Text("Reading picture settings…")
        if (model.status.isNotEmpty()) {
            Text(model.status)
            TextButton(onClick = model::load) { Text("Try again") }
        }
        val data = model.overview
        val mode = data?.items?.find { it.name == "picture_mode" }
        val form = model.draft
        when (model.page) {
            "Picture" -> {
                SettingsPanel {
                    ChoiceButton(
                        "Picture mode",
                        mode?.choices.orEmpty(),
                        mode?.value,
                        enabled && mode?.enabled == true,
                        select = model::selectMode,
                    )
                    if (
                        data?.tools?.any { it.name == "save_picture_mode" } == true &&
                            data.presets.isNotEmpty()
                    )
                        SettingsButton(
                            if (form == null) "+ New custom mode" else "Continue custom mode",
                            click = {
                                model.go(
                                    if (form?.name.isNullOrEmpty()) "New custom mode"
                                    else "Adjust custom mode"
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = enabled,
                            active = true,
                        )
                    for (tool in
                        data?.tools.orEmpty().filter {
                            it.name in listOf("delete_picture_mode", "reset_picture_mode")
                        }) SettingControl(
                        "tv",
                        EDIT_MODES,
                        tool,
                        enabled,
                        {},
                        { _, _ -> model.modeAction(tool.name) },
                        {},
                    )
                }
                for (pair in (pictureGroups.keys + basePages).chunked(2)) {
                    Row(
                        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        for (name in pair) SettingsLink(
                            name,
                            { model.go(name) },
                            enabled = enabled,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            "New custom mode" ->
                if (form != null) {
                    OutlinedTextField(
                        form.name,
                        { model.edit(form.copy(name = it)) },
                        label = { Text("Mode name") },
                        singleLine = true,
                    )
                    val bases =
                        mode
                            ?.choices
                            .orEmpty()
                            .map { it.toString().removeSuffix("*") }
                            .filter { label ->
                                data?.presets?.any { it.equals(label, true) } == true
                            }
                    ChoiceButton("Starting preset", bases, form.base, enabled) {
                        model.edit(form.copy(base = it))
                    }
                    Text("The TV applies your settings when you tap Save mode.")
                    Button(
                        onClick = model::startEditing,
                        enabled = enabled && form.base.isNotEmpty(),
                    ) {
                        Text("Adjust settings")
                    }
                    TextButton(onClick = model::discard) { Text("Cancel") }
                }
            else -> {
                val editing = model.page == "Adjust custom mode" && form != null
                if (editing) {
                    Text("${form?.name} · Based on ${form?.base}")
                    ChoiceButton(
                        "Adjust",
                        pictureGroups.keys.toList(),
                        model.draftGroup,
                        enabled,
                        select = model::group,
                    )
                } else
                    model.context?.let {
                        Text(
                            "Changes apply directly to " +
                                listOfNotNull(it.inputName, it.mode?.removeSuffix("*"))
                                    .joinToString(" · ")
                        )
                    }
                for ((options, value, geometry) in
                    listOf(
                        Triple(model.choices, model.selected, false),
                        Triple(model.geometry, model.adjustment, true),
                    )) {
                    if (options.isNotEmpty())
                        ChoiceButton(
                            if (geometry) "Adjust" else "Select",
                            options.filter { it.enabled },
                            options.find { it.name == value }?.label,
                            enabled,
                            optionLabel = { it.label },
                        ) {
                            model.pick(it.name, geometry)
                        }
                }
                for (label in model.links) SettingsLink(label, { model.go(label) })
                for (row in model.rows) {
                    val entry = row.entry
                    if (editing && entry.kind !in listOf(ControlKind.CHOICE, ControlKind.RANGE))
                        continue
                    val key = row.folder + "/" + entry.name
                    val value = form?.changes?.get(key)
                    val control = if (editing) entry.copy(enabled = true, value = value) else entry
                    SettingControl(
                        "tv",
                        row.folder,
                        control,
                        enabled,
                        { model.set(row, it) },
                        { _, _ -> },
                        {},
                    )
                    if (editing)
                        TextButton(onClick = { model.set(row, "") }, enabled = value != null) {
                            Text("Use preset")
                        }
                }
                if (editing) {
                    Button(onClick = model::save, enabled = enabled) { Text("Save mode") }
                    TextButton(onClick = model::discard) { Text("Cancel") }
                }
            }
        }
    }
}
