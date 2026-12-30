/**
 * Presents Home app, input and background controls on the main thread. Holding Home on the TV remote
 * opens the Home choice; other entries open background controls, including the opt-ins for the
 * phone's volume buttons and for the selected TV's return to its last input, which RemoteBackend
 * saves with that TV. Workers check TV app access and save preferences. An allowed TV offers
 * its inputs beside the apps. A restricted TV offers inputs only. On Lumo TV, saved web pages
 * stay visible but cannot be selected. The picker keeps unsaved state in memory on failure.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal class MonitorSettingsModel(app: Application) :
    ScreenWorkerModel(app, MonitorPreferences.worker) {
    private val settings
        get() = MonitorPreferences.get(getApplication())
    private val backend
        get() = RemoteBackend.get(getApplication())

    var choices by mutableStateOf<HomeChoices?>(null)
        private set

    var notifications by mutableStateOf(false)
        private set

    var volumeKeys by mutableStateOf(false)
        private set

    var picking by mutableStateOf(false)
        private set

    var selected by mutableStateOf<HomeTarget?>(null)
        private set

    var search by mutableStateOf("")
        private set

    private var editorTarget: String? = null

    fun enter(id: String, editHome: Boolean) {
        val target = id.takeIf { editHome }
        if (attached && editorTarget == target) {
            notificationsChanged()
            return
        }
        enterPage("monitor/$id/$editHome") {
            editorTarget = target
            refresh()
        }
    }

    private fun readChoices(target: String?): HomeChoices {
        if (target == null || !getApplication<Application>().localAccess()) return backend.homeChoices()
        val tv = backend.roster().current
        requireInput(tv != null && tv.kind == "tv" && tv.id == target) { Guidance(R.string.issue_remote_changed) }
        backend.tvApps.check(tv.id)
        val inputs = runCatching { backend.tvHome.inputs(tv.id) }.getOrDefault(emptyList())
        return backend.homeChoices().copy(inputs = inputs)
    }

    fun refresh() {
        val target = editorTarget
        work({
            Triple(
                readChoices(target),
                MonitorService.notificationsAvailable(getApplication()),
                settings.volumeKeysEnabled(),
            )
        }) {
            choices = it.first
            notifications = it.second
            volumeKeys = it.third
        }
    }

    fun notificationsChanged() {
        if (attached) refresh()
    }

    fun pick(value: Boolean) {
        if (busy) return
        selected = choices?.choice
        picking = value
        search = ""
        status = ""
    }

    fun select(target: HomeTarget) {
        if (!busy && choices?.canChoose(target) == true) selected = target
    }

    fun query(text: String) {
        search = text.take(128)
    }

    fun apply() {
        val choice = selected ?: return
        val data = choices ?: return
        if (!data.canChoose(choice)) return
        val target = editorTarget ?: return
        if (target != data.roster.current?.id) return
        work({
            if (choice.input) backend.tvHome.choose(target, choice.id)
            else backend.chooseHome(target, choice.id)
            readChoices(target)
        }) {
            choices = it
            pick(false)
        }
    }

    fun background(enable: Boolean, configured: () -> Unit) {
        work({
            if (enable)
                requireInput(
                    backend
                        .monitorSession(
                            getApplication<Application>().localAccess(),
                            settings.volumeKeysEnabled(),
                        )
                        .plan.active
                ) {
                    Guidance(R.string.issue_background_task)
                }
            settings.background(enable)
        }) {
            if (enable && !notifications) configured()
        }
    }

    fun volumeKeys(enable: Boolean) {
        work({
            settings.volumeKeys(enable)
            enable
        }) {
            volumeKeys = it
        }
    }

    /** Only an individually selected TV can change its own opt-in. */
    fun lastInput(enable: Boolean) {
        val tv = choices?.roster?.current?.takeIf { it.kind == "tv" } ?: return
        if (tv.returnLastInput == enable) return
        val target = editorTarget
        work({
            backend.returnLastInput(tv.id, enable)
            readChoices(target)
        }) {
            choices = it
        }
    }

    fun retrySave() = work({ settings.retry() }) {}

    override fun clearDraft() {
        editorTarget = null
        choices = null
        picking = false
        search = ""
    }
}

@Composable
internal fun MonitorSettingsScreen(
    model: MonitorSettingsModel,
    localAccess: Boolean,
    requestNotifications: () -> Unit,
    notificationSettings: () -> Unit,
    navigate: (String) -> Unit,
    origin: String,
    editHome: Boolean,
) {
    val title = when {
        !editHome -> R.string.label_background_controls
        model.choices?.useInput == true -> R.string.home_input
        else -> R.string.label_home_app
    }
    NativeSettingsPage(
        stringResource(title),
        back = { navigate(origin) },
        backLabel =
            stringResource(
                if (origin == "settings") R.string.label_settings else R.string.label_remote
            ),
    ) {
        val data = model.choices
        if (data == null) {
            if (model.busy) StatusMessage(stringResource(R.string.label_reading_controls))
            else {
                StatusMessage(model.status)
                SettingsButton(stringResource(R.string.label_reload), model::refresh)
            }
            return@NativeSettingsPage
        }
        val app = data.apps.find { it.id == data.selected }
        val blocked = LocalLumoTv.current && !app?.host.isNullOrEmpty()
        val plan = data.roster.monitorPlan(app != null && !blocked, localAccess, model.volumeKeys)
        if (editHome && data.useInput) HomeInputPanel(model, data, plan)
        else if (editHome)
            SettingsPanel {
                if (plan.target.isEmpty()) {
                    SettingsNote(stringResource(R.string.select_home_tv))
                    SettingsButton(
                        stringResource(R.string.label_go_to_remote),
                        { navigate("remote") },
                    )
                } else SettingsNote(stringResource(R.string.selected_tv, plan.target))
                val input = data.choice?.takeIf { it.input }
                SettingsButton(
                    when {
                        input != null ->
                            data.inputs.firstOrNull { it.id == input.id }?.label
                                ?: stringResource(R.string.home_input_unavailable)
                        data.selected.isEmpty() -> stringResource(R.string.label_use_smartcast_home)
                        else -> app?.displayName ?: stringResource(R.string.app_missing)
                    },
                    { model.pick(true) },
                    Modifier.fillMaxWidth().alpha(if (input == null && blocked) .6f else 1f),
                    enabled =
                        !model.busy && (plan.target.isNotEmpty() || data.selected.isNotEmpty()),
                )
                if (input != null) {
                    SettingsNote(stringResource(R.string.home_input_active, plan.target))
                    if (data.inputs.isEmpty())
                        SettingsNote(stringResource(R.string.home_input_retry))
                } else if (blocked)
                    SettingsNote(stringResource(R.string.website_not_on_lumo))
                else if (app != null && plan.target.isNotEmpty())
                    SettingsNote(stringResource(R.string.home_app_active, plan.target, app.label))
                else if (data.selected.isNotEmpty() && app == null)
                    SettingsNote(stringResource(R.string.home_app_missing))
                SettingsNote(stringResource(R.string.home_app_follows_tv))
            }
        if (!editHome) SettingsPanel {
            val preferred = RemoteMonitor.preferred
            val running = RemoteMonitor.running
            val tasks =
                when {
                    plan.input && plan.sync -> stringResource(R.string.input_and_volume_sync)
                    plan.input -> stringResource(R.string.home_input)
                    plan.home && plan.sync ->
                        stringResource(R.string.label_home_app_and_volume_sync)
                    plan.home -> stringResource(R.string.label_home_app)
                    plan.sync -> stringResource(R.string.label_volume_sync)
                    else -> ""
                }
            val volumeKeys = stringResource(R.string.label_volume_keys).takeIf { plan.volumeKeys }
            val lastInput = stringResource(R.string.label_last_input).takeIf { plan.lastInput }
            val summary = listOfNotNull(tasks.ifEmpty { null }, lastInput, volumeKeys, plan.target)
            if (plan.active) Text(summary.joinToString(" · "))
            else if (!localAccess)
                SettingsNote(stringResource(R.string.background_needs_permission))
            else if (data.useInput) SettingsNote(stringResource(R.string.home_input_needed))
            else SettingsNote(stringResource(R.string.background_needs_task))
            Row(
                Modifier.fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = model.volumeKeys,
                        enabled = !model.busy && (model.volumeKeys || localAccess),
                        role = Role.Switch,
                        onValueChange = model::volumeKeys,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.volume_keys_switch), Modifier.weight(1f))
                Switch(
                    model.volumeKeys,
                    onCheckedChange = null,
                    enabled = model.volumeKeys || localAccess,
                )
            }
            SettingsNote(stringResource(R.string.volume_keys_note))
            val tv = data.roster.activeTv
            if (tv != null) {
                val individual = data.roster.current?.id == tv.id
                PreferenceSwitch(
                    stringResource(R.string.return_last_input),
                    stringResource(R.string.return_last_input_detail),
                    tv.returnLastInput,
                    !model.busy && individual && (tv.returnLastInput || localAccess),
                    model::lastInput,
                )
                if (!individual) SettingsNote(stringResource(R.string.issue_single_tv))
            }
            Row(
                Modifier.fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = preferred,
                        enabled = !model.busy && (preferred || plan.active),
                        role = Role.Switch,
                        onValueChange = { model.background(it, requestNotifications) },
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.background_switch), Modifier.weight(1f))
                Switch(preferred, onCheckedChange = null, enabled = preferred || plan.active)
            }
            SettingsNote(stringResource(R.string.background_network))
            if (RemoteMonitor.saveFailed) {
                StatusMessage(stringResource(R.string.monitor_save_failed))
                SettingsButton(
                    stringResource(R.string.label_retry),
                    model::retrySave,
                    enabled = !model.busy,
                )
            }
            if (RemoteMonitor.startFailed) {
                StatusMessage(stringResource(R.string.background_start_failed))
            } else if (preferred && !running && !plan.active) {
                SettingsNote(stringResource(R.string.background_paused))
            } else if (preferred && running) {
                StatusMessage(stringResource(R.string.label_background_enabled))
            }
            if (preferred && !model.notifications) {
                SettingsNote(stringResource(R.string.background_notifications_denied))
                SettingsButton(
                    stringResource(R.string.label_notification_settings),
                    notificationSettings,
                )
            }
        }
        if (!model.picking) StatusMessage(model.status)
    }
    if (editHome && model.picking) HomePicker(model)
}

@Composable
private fun HomeInputPanel(model: MonitorSettingsModel, data: HomeChoices, plan: MonitorPlan) {
    SettingsPanel {
        SettingsNote(stringResource(R.string.selected_tv, plan.target))
        SettingsNote(stringResource(R.string.restricted_home_explained))
        val label = data.inputs.firstOrNull { it.id == data.choice?.id }?.label
        SettingsButton(
            label
                ?: stringResource(
                    when (data.roster.activeTv?.homeInput) {
                        null -> R.string.choose_home_input
                        "" -> R.string.home_input_none
                        else -> R.string.home_input_unavailable
                    }
                ),
            { model.pick(true) },
            Modifier.fillMaxWidth(),
            enabled = !model.busy && (data.inputs.isNotEmpty() || !data.choice?.id.isNullOrEmpty()),
        )
        SettingsNote(stringResource(R.string.home_input_detail))
        if (data.inputs.isEmpty()) {
            SettingsNote(stringResource(R.string.home_input_retry))
            SettingsButton(
                stringResource(R.string.label_retry),
                model::refresh,
                enabled = !model.busy,
            )
        }
    }
}

private val HomeApp.displayName
    get() = if (host.isEmpty()) label else "$label · $host"

@Composable
private fun HomePicker(model: MonitorSettingsModel) {
    val choices = model.choices ?: return
    val lumo = LocalLumoTv.current
    val selected = model.selected
    val blockedSelection = lumo && selected != null && !selected.input &&
        choices.apps.any { it.id == selected.id && it.host.isNotEmpty() }
    val query = model.search.trim()
    val results = choices.apps.filter { it.displayName.contains(query, true) }
    val inputs = choices.inputs.filter { it.label.contains(query, true) }
    AlertDialog(
        onDismissRequest = { model.pick(false) },
        title = {
            Text(
                stringResource(
                    if (choices.useInput) R.string.choose_home_input
                    else R.string.choose_home_app_or_input
                )
            )
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                if (model.status.isNotEmpty()) StatusMessage(model.status)
                LazyColumn(Modifier.selectableGroup()) {
                    if (choices.useInput) {
                        item("off") {
                            val off = HomeTarget("", input = true)
                            SingleChoice(
                                stringResource(R.string.home_input_none),
                                model.selected == off,
                                !model.busy,
                            ) {
                                model.select(off)
                            }
                        }
                    } else {
                        item("search") {
                            OutlinedTextField(
                                model.search,
                                model::query,
                                singleLine = true,
                                label = { Text(stringResource(R.string.label_search)) },
                            )
                            if (model.search.isNotEmpty())
                                TextButton(onClick = { model.query("") }) {
                                    Text(stringResource(R.string.label_clear_search))
                                }
                        }
                        item("stock") {
                            val stock = HomeTarget("")
                            SingleChoice(
                                stringResource(R.string.label_use_smartcast_home),
                                model.selected == stock,
                                !model.busy,
                            ) {
                                model.select(stock)
                            }
                        }
                    }
                    items(inputs, key = { "input:" + it.id }) { input ->
                        val target = HomeTarget(input.id, input = true)
                        SingleChoice(
                            if (choices.useInput) input.label
                            else stringResource(R.string.home_input_choice, input.label),
                            model.selected == target,
                            !model.busy,
                        ) {
                            model.select(target)
                        }
                    }
                    if (!choices.useInput) {
                        if (results.isEmpty())
                            item("none") {
                                SettingsNote(stringResource(R.string.label_no_tv_apps_match))
                            }
                        items(results, key = { "home:" + it.id }) { app ->
                            val target = HomeTarget(app.id)
                            val blocked = lumo && app.host.isNotEmpty()
                            Box(Modifier.alpha(if (blocked) .6f else 1f)) {
                                SingleChoice(
                                    if (blocked) app.displayName + "\n" + stringResource(R.string.website_not_on_lumo)
                                    else app.displayName,
                                    selected == target,
                                    !model.busy && !blocked && choices.roster.activeTv?.appsAllowed == true,
                                ) {
                                    model.select(target)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = model::apply,
                enabled = !model.busy && selected != null && selected != choices.choice && !blockedSelection,
            ) {
                Text(stringResource(R.string.label_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = { model.pick(false) }, enabled = !model.busy) {
                Text(stringResource(R.string.label_cancel))
            }
        },
    )
}
