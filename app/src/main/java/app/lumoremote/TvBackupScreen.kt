/**
 * Presents local TV copies, the returning-TV prompt and grouped restore choices. Compose runs
 * on main. TvBackupModel owns all persistence, validation and background work. Failed and
 * unavailable settings stay visible without issuing commands from the UI.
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
import java.util.Date

@Composable
private fun settingCount(count: Int) = pluralStringResource(R.plurals.backup_count, count, count)

@Composable
internal fun BackupOffer(model: TvBackupModel, target: String, navigate: (String) -> Unit) {
    val suggestion = model.offer ?: return
    val copy = suggestion.copy
    ConfirmAction(
        stringResource(R.string.backup_found),
        stringResource(R.string.backup_found_detail, target, settingCount(copy.settings.size), copy.date()),
        stringResource(R.string.backup_review),
        { model.answer(suggestion, false, navigate) },
        { model.answer(suggestion, true, navigate) },
        stringResource(R.string.backup_later),
    )
}

@Composable
internal fun TvBackupScreen(model: TvBackupModel, target: String?, back: () -> Unit) {
    val plan = model.plan
    val report = model.report
    val list = plan == null && report == null
    val up = { if (list) back() else model.list() }
    BackHandler(enabled = !list || model.restoring) { if (!model.restoring) up() }
    val title = when {
        plan != null -> R.string.backup_preview
        report != null -> R.string.backup_report
        else -> R.string.backup_title
    }
    NativeSettingsPage(
        stringResource(title),
        back = if (model.restoring) null else up,
        backLabel = stringResource(if (list) R.string.label_settings else R.string.backup_title),
        scroll = false,
    ) {
        if (target != null) SettingsNote(stringResource(R.string.backup_target, target))
        if (model.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            StatusMessage(model.progress)
        }
        StatusMessage(model.message)
        when {
            plan != null && target != null -> RestoreChoices(model, plan, target)
            report != null -> RestoreSummary(report, model::list)
            else -> BackupList(model, target)
        }
    }
}

@Composable
private fun BackupList(model: TvBackupModel, target: String?) {
    var deleting by remember { mutableStateOf<TvSettingsCopy?>(null) }
    val destination = model.destination
    val copies = remember(model.copies, destination) {
        model.copies.groupBy {
            when {
                destination?.accepts(it.owner) != true -> R.string.backup_other
                destination.identity == it.owner.identity -> R.string.backup_this
                else -> R.string.backup_identical
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SettingsPanel {
                model.automatic?.let {
                    PreferenceSwitch(
                        stringResource(R.string.backup_auto),
                        stringResource(R.string.backup_auto_hint),
                        it,
                        !model.busy,
                        model::automatic,
                    )
                }
                if (target == null) SettingsNote(stringResource(R.string.backup_no_target))
                else SettingsButton(
                    stringResource(R.string.backup_new),
                    model::save,
                    Modifier.fillMaxWidth(),
                    enabled = !model.busy && destination != null,
                )
                SettingsNote(stringResource(R.string.backup_scope))
                SettingsNote(stringResource(R.string.backup_apply_hint))
            }
        }
        if (model.copies.isEmpty() && !model.busy) item { SettingsNote(stringResource(R.string.backup_no_copies)) }
        for (section in listOf(R.string.backup_this, R.string.backup_identical, R.string.backup_other)) {
            val group = copies[section] ?: continue
            item { Text(stringResource(section), style = MaterialTheme.typography.titleMedium) }
            items(group, key = { it.id }) { copy ->
                SettingsPanel {
                    CopyLabel(copy, model.addresses[copy.owner.identity])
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
            stringResource(R.string.backup_delete_detail, copy.date()),
            stringResource(R.string.backup_delete),
            { deleting = null },
            {
                deleting = null
                model.delete(copy.id)
            },
        )
    }
}

private fun TvSettingsCopy.date(): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(created))

@Composable
private fun inputName(id: String) = when {
    id.isEmpty() -> stringResource(R.string.backup_missing_input)
    id.matches(Regex("hdmi[0-9]+")) -> "HDMI-" + id.removePrefix("hdmi")
    else -> settingLabel(id, "")
}

@Composable
private fun CopyLabel(copy: TvSettingsCopy, address: String?) {
    val kind = when (copy.kind) {
        TvCopyKind.SAVED -> R.string.backup_manual_kind
        TvCopyKind.AUTOMATIC -> R.string.backup_auto_kind
        TvCopyKind.BEFORE_RESET -> R.string.backup_reset_kind
        TvCopyKind.BEFORE_RESTORE -> R.string.backup_recovery_kind
    }
    Text(stringResource(kind) + " · " + copy.date(), fontWeight = FontWeight.SemiBold)
    val name = copy.owner.model.ifEmpty { stringResource(R.string.backup_missing_model) }
    val source = address ?: stringResource(R.string.backup_saved_from, copy.owner.identity.take(5).uppercase())
    val mode = copy.settings.firstOrNull { it.path == BACKUP_MODE }?.value
    SettingsNote(listOfNotNull(name, source, inputName(copy.input), mode).joinToString(" · "))
    SettingsNote(settingCount(copy.settings.size))
    if (copy.missed > 0) SettingsNote(stringResource(R.string.backup_partial))
}

@Composable
private fun ColumnScope.RestoreChoices(model: TvBackupModel, plan: TvRestorePlan, target: String) {
    var confirm by remember(plan) { mutableStateOf(false) }
    var expanded by remember(plan) { mutableStateOf(emptySet<String>()) }
    val selection = model.checked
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
                CopyLabel(plan.source, model.addresses[plan.source.owner.identity])
                SettingsNote(stringResource(R.string.backup_picture_scope, inputName(plan.input)))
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
            stringResource(R.string.backup_restore_help),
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

private fun valueName(value: TvSettingValue): String {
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
            SettingsNote(
                when {
                    !field.available -> stringResource(R.string.backup_cannot, saved.value)
                    field.matches -> stringResource(R.string.backup_equal, saved.value)
                    else -> stringResource(R.string.backup_current, field.current?.value.orEmpty(), saved.value)
                }
            )
        }
    }
}

@Composable
private fun RestoreSummary(report: TvRestoreReport, done: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SettingsPanel {
                Text(stringResource(R.string.backup_totals, report.updated, report.matched, report.problems.size))
                if (report.recoverySaved) SettingsNote(stringResource(R.string.backup_undo))
                SettingsButton(stringResource(R.string.label_done), done, Modifier.fillMaxWidth())
            }
        }
        if (report.problems.isNotEmpty()) {
            item { Text(stringResource(R.string.backup_failures)) }
            items(report.problems) { SettingsNote(valueName(it)) }
        }
    }
}
