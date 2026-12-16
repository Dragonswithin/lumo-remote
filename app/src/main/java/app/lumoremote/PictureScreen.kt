/**
 * Displays picture presets, disabled controls, custom drafts, calibration and input adjustments.
 * The ViewModel reads and writes on a worker and submits the original context with each change.
 * Only Save applies a draft. Unconfirmed writes keep the draft. Confirmed saves report readback
 * issues.
 */
package app.lumoremote

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun PictureScreen(model: PictureScreenModel, target: String, navigate: (String) -> Unit) {
    BackHandler { model.back(navigate) }
    NativeSettingsPage(
        stringResource(model.page),
        back = { model.back(navigate) },
        backLabel =
            if (model.page == R.string.label_picture) stringResource(R.string.label_remote)
            else stringResource(R.string.back),
        card = model.page != R.string.label_picture,
    ) {
        val enabled = !model.busy
        SettingsNote(target)
        if (!enabled) StatusMessage(model.progress)
        StatusMessage(model.savedNotice)
        if (model.status.isNotEmpty()) {
            StatusMessage(model.status)
            TextButton(onClick = model::load) {
                Text(
                    if (model.checkingWrite) stringResource(R.string.label_check_result)
                    else stringResource(R.string.label_reload)
                )
            }
        }
        val data = model.overview
        val mode = data?.items?.find { it.name == "picture_mode" }
        val form = model.draft
        when (model.page) {
            R.string.label_picture -> {
                SettingsPanel {
                    if (mode != null)
                        ChoiceButton(
                            stringResource(R.string.label_picture_mode),
                            mode.choices,
                            mode.value,
                            enabled && mode.enabled,
                            select = model::selectMode,
                        )
                    else if (enabled) SettingsNote(stringResource(R.string.no_picture_settings))
                    if (
                        data?.tools?.any { it.name == "save_picture_mode" } == true &&
                            data.presets.isNotEmpty()
                    )
                        SettingsButton(
                            if (form == null) stringResource(R.string.create_mode)
                            else stringResource(R.string.label_continue_custom_mode),
                            click = model::continueMode,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = enabled,
                            active = true,
                        )
                    data?.tools?.find { it.name == "lock_unlock_picture_mode" && it.kind == ControlKind.CHOICE }
                        ?.let { lock ->
                            SettingControl(
                                "tv",
                                EDIT_MODES,
                                lock,
                                enabled && !data.selection.inputName.isNullOrBlank() && !mode?.value.isNullOrBlank(),
                                { model.set(LocatedControl(EDIT_MODES, lock), it) },
                                { _, _ -> },
                                {},
                                model.editor,
                            )
                        }
                    for (tool in
                        data?.tools.orEmpty().filter {
                            it.name in listOf("delete_picture_mode", "reset_picture_mode")
                        }) SettingControl(
                        "tv",
                        EDIT_MODES,
                        tool,
                        enabled && !mode?.value.isNullOrBlank() && !data?.selection?.inputName.isNullOrBlank(),
                        {},
                        { _, _ -> model.modeAction(tool.name) },
                        {},
                        model.editor,
                        target = mode?.value.orEmpty(),
                    )
                }
                val columns =
                    if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f) 1 else 2
                for (pair in (pictureGroups.keys + basePages).chunked(columns)) {
                    Row(
                        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        for (name in pair) SettingsLink(
                            stringResource(name),
                            { model.go(name) },
                            enabled = enabled,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                        if (pair.size < columns) Spacer(Modifier.weight(1f))
                    }
                }
            }
            R.string.label_new_custom_mode ->
                if (form != null) {
                    OutlinedTextField(
                        form.name,
                        { model.edit(form.copy(name = it)) },
                        label = { Text(stringResource(R.string.label_mode_name)) },
                        modifier = Modifier.fillMaxWidth(),
                        isError = model.draftIssue != null,
                        enabled = enabled,
                        singleLine = true,
                    )
                    model.draftIssue?.let { StatusMessage(it.text()) }
                    val bases =
                        mode
                            ?.choices
                            .orEmpty()
                            .map { it.toString().removeSuffix("*") }
                            .filter { label ->
                                data?.presets?.any { it.equals(label, true) } == true
                            }
                    ChoiceButton(
                        stringResource(R.string.label_starting_preset),
                        bases,
                        form.base,
                        enabled,
                    ) {
                        model.edit(form.copy(base = it))
                    }
                    SettingsNote(stringResource(R.string.mode_name_help))
                    Button(
                        onClick = model::startEditing,
                        enabled = enabled && form.base.isNotEmpty(),
                    ) {
                        Text(stringResource(R.string.label_adjust_settings))
                    }
                    TextButton(onClick = model::discard, enabled = enabled) {
                        Text(stringResource(R.string.label_discard_draft))
                    }
                }
            else -> {
                val editing = model.page == R.string.label_adjust_custom_mode && form != null
                val ports = model.page == R.string.label_screen_and_inputs
                val stale =
                    editing && model.context != null && form?.context != model.context?.context
                if (editing) {
                    Text(
                        stringResource(
                            R.string.mode_based_on,
                            form?.name.orEmpty(),
                            form?.base.orEmpty(),
                        )
                    )
                    if (stale) StatusMessage(stringResource(R.string.draft_input_changed))
                    ChoiceButton(
                        stringResource(R.string.label_adjust),
                        pictureGroups.keys.toList(),
                        stringResource(model.draftGroup),
                        enabled,
                        optionLabel = { stringResource(it) },
                        select = model::group,
                    )
                } else if (ports) {
                    model.context?.inputName?.let {
                        SettingsNote(stringResource(R.string.picture_watching, it))
                    }
                } else if (model.rows.isNotEmpty())
                    model.context?.let {
                        Text(
                            stringResource(
                                R.string.apply_picture_changes,
                                listOfNotNull(it.inputName, it.mode?.removeSuffix("*"))
                                    .joinToString(" · "),
                            )
                        )
                    }
                for ((options, value, geometry) in
                    listOf(
                        Triple(model.choices, model.selected, false),
                        Triple(model.geometry, model.adjustment, true),
                    )) {
                    if (options.isNotEmpty())
                        ChoiceButton(
                            when {
                                geometry -> stringResource(R.string.label_adjust)
                                ports -> stringResource(R.string.label_edit_input)
                                else -> stringResource(R.string.label_select)
                            },
                            options.filter { it.canOpen },
                            options.find { it.name == value }?.label,
                            enabled,
                            optionLabel = { it.label },
                        ) {
                            model.pick(it.name, geometry)
                        }
                }
                for (label in model.links) SettingsLink(
                    stringResource(label),
                    { model.go(label) },
                    enabled = enabled,
                )
                val displayed =
                    model.rows.filter {
                        !editing ||
                            it.entry.kind == ControlKind.CHOICE ||
                            it.entry.kind == ControlKind.RANGE
                    }
                if (ports) {
                    model.choices
                        .find { it.name == model.selected }
                        ?.let { port ->
                            Text(stringResource(R.string.editing_port, port.label))
                            SettingsNote(stringResource(R.string.editing_port_hint))
                        }
                    model.geometry.find { it.name == model.adjustment }?.availabilityHint()?.let {
                        SettingsNote(stringResource(it))
                    }
                }
                if (
                    enabled &&
                        model.status.isEmpty() &&
                        model.links.isEmpty() &&
                        (displayed.isEmpty() || ports && displayed.all { it.folder == "system" })
                ) {
                    SettingsNote(
                        when {
                            ports -> stringResource(R.string.port_geometry_missing)
                            model.context?.inputName.isNullOrEmpty() ->
                                stringResource(R.string.active_input_missing)
                            else -> stringResource(R.string.picture_controls_missing)
                        }
                    )
                    SettingsButton(stringResource(R.string.label_reload), model::load)
                }
                for (row in displayed) {
                    val entry = row.entry
                    if (ports && row.folder == "system")
                        Text(stringResource(R.string.label_tv_wide_settings))
                    val key = row.folder + "/" + entry.name
                    val value = form?.changes?.get(key)
                    val control = if (editing) entry.copy(value = value) else entry
                    SettingControl(
                        "tv",
                        row.folder,
                        control,
                        enabled && !stale,
                        { model.set(row, it) },
                        { _, _ -> model.resetTuner(row) },
                        {},
                        model.editor,
                        inherited = editing,
                    )
                    if (editing && value != null)
                        TextButton(onClick = { model.set(row, "") }, enabled = enabled) {
                            Text(stringResource(R.string.label_use_preset))
                        }
                }
                if (!editing && displayed.any { it.entry.availabilityHint() != null })
                    SettingsButton(
                        stringResource(R.string.check_availability),
                        model::load,
                        enabled = enabled,
                    )
                if (editing) {
                    if (stale)
                        SettingsButton(
                            stringResource(R.string.label_reload),
                            model::load,
                            enabled = enabled,
                        )
                    Button(
                        onClick = model::save,
                        enabled = enabled && !stale && model.context != null,
                    ) {
                        Text(stringResource(R.string.label_save_mode))
                    }
                    TextButton(onClick = model::discard, enabled = enabled) {
                        Text(stringResource(R.string.label_discard_draft))
                    }
                }
            }
        }
    }
}
