/**
 * Presents named TV copies, soundbar settings and restore choices, including mode creation. Compose runs
 * on main. BackupModel owns all persistence, validation and background work. Failed and
 * unavailable settings stay visible without issuing commands from the UI. Android's document picker
 * chooses where a settings file is saved or loaded; the screen only passes the picked document on.
 */
package app.lumoremote

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal val WifiDevice.backupTitle
    get() = if (this == WifiDevice.TV) R.string.backup_title else R.string.bar_backup_title

@Composable
private fun settingCount(count: Int) = pluralStringResource(R.plurals.backup_count, count, count)

@Composable
internal fun BackupOffer(model: BackupModel, target: String, navigate: (String) -> Unit) {
    val suggestion = model.offer ?: return
    val copy = suggestion.copy
    ConfirmAction(
        stringResource(if (model.soundbar) R.string.bar_backup_found else R.string.backup_found),
        if (suggestion.recovery)
            stringResource(R.string.backup_picture_interrupted, target, copy.pictureMode.orEmpty(), copy.input)
        else stringResource(R.string.backup_found_detail, target, settingCount(copy.settings.size), copy.description()),
        stringResource(R.string.backup_review),
        { model.answer(suggestion, false, navigate) },
        { model.answer(suggestion, true, navigate) },
        stringResource(R.string.backup_later),
    )
}

@Composable
internal fun BackupScreen(
    model: BackupModel,
    target: String,
    save: (String) -> Unit,
    load: () -> Unit,
    back: () -> Unit,
) {
    val plan = model.plan
    val report = model.report
    val list = plan == null && report == null
    val up = { if (list) back() else model.list() }
    BackHandler(enabled = !list || model.restoring) { if (!model.restoring) up() }
    val title = when {
        plan != null -> R.string.backup_preview
        report != null -> R.string.backup_report
        else -> model.type.backupTitle
    }
    NativeSettingsPage(
        stringResource(title),
        back = if (model.restoring) null else up,
        backLabel = stringResource(if (list) R.string.label_settings else model.type.backupTitle),
        scroll = false,
    ) {
        SettingsNote(stringResource(R.string.backup_target, target))
        if (model.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            StatusMessage(if (model.documents.busy) stringResource(R.string.backup_file_working) else model.progress)
        }
        StatusMessage(model.documents.message)
        StatusMessage(model.message)
        when {
            plan != null -> RestoreChoices(model, plan, target)
            report != null -> RestoreSummary(report, model::list)
            else -> BackupList(model, save, load)
        }
    }
}

@Composable
private fun BackupFilePanel(model: BackupModel, save: (String) -> Unit, load: () -> Unit) {
    val inventory = model.documents.inventory
    SettingsPanel {
        SettingsNote(stringResource(R.string.backup_file_hint))
        SettingsNote(
            stringResource(
                R.string.backup_file_counts, inventory.tv.size, inventory.bar.size, inventory.shortcuts.links.size,
            )
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsButton(
                stringResource(R.string.backup_file_save),
                {
                    val day = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
                    save("lumo-remote-settings-$day.json")
                },
                Modifier.weight(1f),
                enabled = !model.busy && !inventory.empty,
            )
            SettingsButton(
                stringResource(R.string.backup_file_load),
                load,
                Modifier.weight(1f),
                enabled = !model.busy,
            )
        }
    }
}

@Composable
private fun BackupList(model: BackupModel, save: (String) -> Unit, load: () -> Unit) {
    var deleting by remember { mutableStateOf<SettingsCopy?>(null) }
    val destination = model.destination
    val bar = model.soundbar
    val original = if (bar) R.string.bar_backup_this else R.string.backup_this
    val sameModel = if (bar) R.string.bar_backup_identical else R.string.backup_identical
    val copies = remember(model.copies, destination) {
        model.copies.groupBy {
            when {
                destination?.accepts(it.owner) != true -> R.string.backup_other
                destination.identity == it.owner.identity -> original
                else -> sameModel
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SettingsPanel {
                SettingsButton(
                    stringResource(R.string.backup_new),
                    model::save,
                    Modifier.fillMaxWidth(),
                    enabled = !model.busy && destination != null,
                )
                if (destination == null && !model.busy)
                    SettingsNote(stringResource(if (bar) R.string.bar_backup_no_target else R.string.backup_no_target))
                model.automatic?.let {
                    PreferenceSwitch(
                        stringResource(R.string.backup_auto),
                        stringResource(if (bar) R.string.bar_backup_auto_hint else R.string.backup_auto_hint),
                        it,
                        !model.busy,
                        model::automatic,
                    )
                }
                SettingsNote(stringResource(if (bar) R.string.bar_backup_scope else R.string.backup_scope))
                SettingsNote(stringResource(if (bar) R.string.bar_backup_apply_hint else R.string.backup_apply_hint))
            }
        }
        item { BackupFilePanel(model, save, load) }
        if (model.copies.isEmpty() && !model.busy) item { SettingsNote(stringResource(R.string.backup_no_copies)) }
        for (section in listOf(original, sameModel, R.string.backup_other)) {
            val group = copies[section] ?: continue
            item { Text(stringResource(section), style = MaterialTheme.typography.titleMedium) }
            items(group, key = { it.id }) { copy ->
                SettingsPanel {
                    CopyLabel(copy, model)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (section != R.string.backup_other) {
                            SettingsButton(
                                stringResource(R.string.backup_review),
                                { model.review(copy.id) },
                                Modifier.weight(1f),
                                enabled = !model.busy,
                            )
                        }
                        TextButton(onClick = { deleting = copy }, enabled = !model.busy) {
                            Text(stringResource(R.string.backup_delete))
                        }
                    }
                }
            }
        }
    }
    deleting?.let { copy ->
        ConfirmAction(
            stringResource(R.string.backup_delete_title),
            stringResource(R.string.backup_delete_detail, copy.description()),
            stringResource(R.string.backup_delete),
            { deleting = null },
            {
                deleting = null
                model.delete(copy.id)
            },
        )
    }
}

private fun SettingsCopy.date(): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(created))

@Composable
private fun SettingsCopy.description() =
    listOfNotNull(date(), pictureMode, if (owner.type == WifiDevice.TV) inputName(input) else null).joinToString(" · ")

@Composable
private fun inputName(id: String) = when {
    id.isEmpty() -> stringResource(R.string.backup_missing_input)
    id.matches(Regex("hdmi[0-9]+")) -> "HDMI-" + id.removePrefix("hdmi")
    else -> settingLabel(id, "")
}

@Composable
private fun CopyLabel(copy: SettingsCopy, model: BackupModel) {
    val address = model.addresses[copy.owner.identity]
    val kind = when (copy.kind) {
        CopyKind.SAVED -> R.string.backup_manual_kind
        CopyKind.AUTOMATIC -> if (model.previousAutomatic(copy)) R.string.bar_backup_previous
            else R.string.backup_auto_kind
        CopyKind.BEFORE_RESET -> R.string.backup_reset_kind
        CopyKind.BEFORE_RESTORE -> R.string.backup_recovery_kind
    }
    val tv = copy.owner.type == WifiDevice.TV
    val stamp = stringResource(kind) + " · " + copy.date()
    if (tv) {
        val label = listOfNotNull(copy.pictureMode, inputName(copy.input)).joinToString(" · ")
        Text(label, fontWeight = FontWeight.SemiBold)
        SettingsNote(stamp)
    } else Text(stamp, fontWeight = FontWeight.SemiBold)
    val name = copy.owner.model.ifEmpty { stringResource(R.string.backup_missing_model) }
    val from = if (tv) R.string.backup_saved_from else R.string.bar_backup_saved_from
    val source = address ?: stringResource(from, copy.owner.identity.take(5).uppercase())
    SettingsNote("$name · $source")
    SettingsNote(settingCount(copy.settings.size))
    if (copy.missed > 0) SettingsNote(stringResource(R.string.backup_partial))
}

@Composable
private fun ColumnScope.RestoreChoices(model: BackupModel, plan: RestorePlan, target: String) {
    var confirm by remember(plan) { mutableStateOf(false) }
    var expanded by remember(plan.source.id) { mutableStateOf(emptySet<String>()) }
    val selection = model.checked
    val creating = plan.newMode?.takeIf { BACKUP_MODE in selection }
    val all = selection == plan.selectable
    val groups = remember(plan) {
        plan.fields.groupBy {
            if (it.saved.folder.startsWith("picture/color_calibration")) "calibration" else it.saved.group
        }.toSortedMap()
    }
    val skipped = plan.fields.size - plan.selectable.size
    val disabled = model.busy
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        item {
            SettingsPanel {
                CopyLabel(plan.source, model)
                if (!model.soundbar) SettingsNote(stringResource(R.string.backup_picture_scope, inputName(plan.input)))
                val mode = plan.source.pictureMode
                if (creating != null) {
                    SettingsNote(stringResource(R.string.backup_create_mode, creating))
                    ChoiceButton(
                        stringResource(R.string.label_starting_preset),
                        plan.bases,
                        plan.base,
                        !disabled,
                        select = model::startingPreset,
                    )
                } else if (mode != null && !mode.equals(plan.preset, true)) {
                    val note = if (BACKUP_MODE in plan.selectable) R.string.backup_use_mode
                        else R.string.backup_missing_mode
                    SettingsNote(stringResource(note, mode))
                }
                if (skipped > 0) SettingsNote(stringResource(R.string.backup_skips, skipped))
                SettingsNote(stringResource(R.string.backup_choose_hint))
            }
        }
        item {
            TextButton(
                onClick = { model.select(plan.selectable, !all) },
                enabled = !disabled && plan.selectable.isNotEmpty(),
            ) {
                Text(stringResource(if (all) R.string.backup_select_none else R.string.backup_select_all))
            }
        }
        for ((name, fields) in groups) {
            val open = name in expanded
            item("group/$name") {
                val paths = fields.filter { it.available }.map { it.saved.path }.toSet()
                val count = paths.count(selection::contains)
                RestoreGroup(name, count, paths.size, open, disabled, {
                    model.select(paths, count != paths.size)
                }) {
                    expanded = if (open) expanded - name else expanded + name
                }
            }
            if (open) items(fields, key = { it.saved.path }) { field ->
                val path = field.saved.path
                RestoreOption(field, path in selection, !disabled && field.available) {
                    model.select(setOf(path), it)
                }
            }
        }
    }
    val label = if (all) stringResource(R.string.backup_apply_all)
        else stringResource(R.string.backup_apply_selected, selection.size)
    SettingsButton(label, { confirm = true }, Modifier.fillMaxWidth(), !disabled && selection.isNotEmpty(), true)
    if (confirm) {
        val chosen = plan.fields.filter { it.saved.path in selection }
        val detail = listOfNotNull(
            stringResource(if (model.soundbar) R.string.bar_backup_restore_help else R.string.backup_restore_help),
            if (creating != null) stringResource(R.string.backup_confirm_create, creating, plan.base.orEmpty())
            else if (BACKUP_MODE in selection && !plan.preset.equals(plan.source.pictureMode, true))
                stringResource(R.string.backup_confirm_mode, plan.source.pictureMode.orEmpty()) else null,
            if (chosen.any { it.saved.privacy }) stringResource(R.string.backup_restore_privacy) else null,
            if (chosen.any { it.saved.group == "devices" }) stringResource(R.string.backup_restore_input) else null,
            if (chosen.any { it.saved.folder.startsWith("picture/color_calibration") } &&
                plan.source.owner.identity != plan.destination.identity
            ) stringResource(R.string.backup_calibration_warning) else null,
        ).joinToString("\n\n")
        ConfirmAction(
            stringResource(R.string.backup_restore_question, settingCount(selection.size), target),
            detail,
            label,
            { confirm = false },
            {
                confirm = false
                model.apply()
            },
        )
    }
}

@Composable
private fun RestoreGroup(
    group: String,
    count: Int,
    total: Int,
    expanded: Boolean,
    disabled: Boolean,
    select: () -> Unit,
    expand: () -> Unit,
) {
    val label = when (group) {
        "calibration" -> stringResource(R.string.label_calibration)
        "privacy" -> stringResource(R.string.label_tv_privacy)
        "devices" -> stringResource(R.string.label_tv_inputs)
        "input" -> stringResource(R.string.bar_backup_inputs)
        else -> settingLabel(group, "")
    }
    val state = when (count) {
        0 -> ToggleableState.Off
        total -> ToggleableState.On
        else -> ToggleableState.Indeterminate
    }
    Surface(shape = keyShape, color = panelFill) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val description = stringResource(R.string.backup_group_check, label)
            TriStateCheckbox(
                state, select, Modifier.semantics { contentDescription = description },
                enabled = !disabled && total > 0,
            )
            Row(
                Modifier.weight(1f).heightIn(min = 54.dp).clickable(onClick = expand).padding(end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.backup_group_total, label, count, total),
                    Modifier.weight(1f),
                    fontWeight = FontWeight.SemiBold,
                )
                Icon(
                    painterResource(R.drawable.remote_chevron),
                    stringResource(if (expanded) R.string.backup_collapse else R.string.backup_expand, label),
                    Modifier.rotate(if (expanded) 0f else 180f),
                )
            }
        }
    }
}

private fun valueName(value: SavedSetting): String {
    val prefix = value.folder.split('/').drop(1).joinToString(" · ") { settingLabel(it, "") }
    return if (prefix.isBlank()) value.label else "$prefix · ${value.label}"
}

@Composable
private fun RestoreOption(field: RestoreField, checked: Boolean, enabled: Boolean, toggle: (Boolean) -> Unit) {
    val saved = field.saved
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .toggleable(checked, enabled, Role.Checkbox, onValueChange = toggle)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Column {
            Text(valueName(saved))
            val original = stringResource(R.string.bar_backup_original)
            val wanted = saved.value.ifEmpty { original }
            val current = field.current?.value.orEmpty().ifEmpty { original }
            SettingsNote(
                when {
                    !field.available -> stringResource(R.string.backup_cannot, wanted)
                    field.checkAfterSwitch -> stringResource(R.string.backup_check_after_switch, wanted)
                    field.matches -> stringResource(R.string.backup_equal, wanted)
                    else -> stringResource(R.string.backup_current, current, wanted)
                }
            )
        }
    }
}

@Composable
private fun RestoreSummary(report: RestoreReport, done: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SettingsPanel {
                Text(stringResource(R.string.backup_totals, report.updated, report.matched, report.problems.size))
                report.createdMode?.let { SettingsNote(stringResource(R.string.backup_mode_created, it)) }
                report.modeProblem?.let { SettingsNote(it.text()) }
                if (report.recoverySaved) SettingsNote(stringResource(R.string.backup_undo))
                SettingsButton(stringResource(R.string.label_done), done, Modifier.fillMaxWidth())
            }
        }
        if (report.problems.isNotEmpty()) {
            item { Text(stringResource(R.string.backup_failures)) }
            items(report.problems) { SettingsNote(valueName(it)) }
            if (report.problems.any { it.path == "$MORE_PICTURE/$LOW_LATENCY" && it.value.equals("Off", true) })
                item { SettingsNote(stringResource(R.string.locked_low_latency)) }
        }
    }
}
