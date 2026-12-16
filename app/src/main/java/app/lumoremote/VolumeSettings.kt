/**
 * Lets a user choose the active TV’s volume destination and preview optional proportional sync. The
 * ViewModel reads levels and saves accepted choices on the volume worker. Drafts and errors remain
 * in memory across rotation. A stale device, level or pairing blocks confirmation.
 */
package app.lumoremote

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal val VolumeOutput.label
    get() =
        when (this) {
            VolumeOutput.TV -> R.string.device_tv
            VolumeOutput.SOUNDBAR -> R.string.device_soundbar
            VolumeOutput.BOTH -> R.string.label_both
        }

internal class VolumeSettingsModel(app: Application) :
    ScreenWorkerModel(app, RemoteWorker.VOLUME.executor) {
    private val backend
        get() = RemoteBackend.get(getApplication())

    private var id = ""
    private var bars = emptySet<String>()
    var route by mutableStateOf(VolumeRoute())
        private set

    var preview by mutableStateOf<SyncPreview?>(null)
        private set

    var saved by mutableStateOf<DeviceRoster?>(null)
        private set

    fun enter(tv: RemoteDevice, devices: List<RemoteDevice>) =
        enterPage(tv.id) {
            id = tv.id
            bars = devices.filter { it.kind == "soundbar" }.map { it.id }.toSet()
            route = checkNotNull(tv.volume)
            if (route.output == VolumeOutput.BOTH) refresh()
        }

    fun choose(output: VolumeOutput) {
        if (busy || route.output == output) return
        route =
            route.copy(output = output, sync = false, barId = route.barId ?: bars.singleOrNull())
        preview = null
        status = ""
        if (output == VolumeOutput.BOTH) refresh()
    }

    fun chooseBar(value: String) {
        if (busy || value !in bars || value == route.barId) return
        route = route.copy(barId = value, sync = false)
        preview = null
        status = ""
        if (route.output == VolumeOutput.BOTH) refresh()
    }

    fun sync(value: Boolean) {
        if (busy || value && preview?.target(route.share) == null) return
        route = route.copy(sync = value)
    }

    fun share(value: Int) {
        if (!busy && value in 0..100 && route.sync) route = route.copy(share = value)
    }

    fun refresh() {
        val bar = route.barId ?: return
        val target = id
        preview = null
        work({ backend.previewVolume(target, bar) }) { preview = it }
    }

    val canSave
        get() =
            !busy &&
                (route.output == VolumeOutput.TV || route.barId in bars) &&
                (!route.sync || preview?.target(route.share) != null)

    fun save() {
        if (!canSave) return
        val target = id
        val draft = route
        val confirmed = preview
        work(
            { backend.chooseVolume(target, draft, confirmed) },
            {
                status = display(it.userMessage())
                preview = null
            },
        ) {
            saved = it
        }
    }

    override fun clearDraft() {
        preview = null
        saved = null
    }
}

@Composable
internal fun VolumeSettings(
    model: VolumeSettingsModel,
    roster: DeviceRoster,
    tv: RemoteDevice,
    back: () -> Unit,
) {
    BackHandler(onBack = back)
    val bars = roster.devices.filter { it.kind == "soundbar" }
    val draft = model.route
    val preview = model.preview
    val target = preview?.target(draft.share)
    var confirm by rememberSaveable { mutableStateOf(false) }
    NativeSettingsPage(
        stringResource(R.string.label_volume_controls),
        back = back,
        backLabel = stringResource(R.string.back),
        card = true,
    ) {
        Text(roster.label(tv), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.volume_route_question))
        Column(Modifier.selectableGroup()) {
            for (output in VolumeOutput.entries) {
                SingleChoice(
                    stringResource(output.label),
                    draft.output == output,
                    !model.busy && (output == VolumeOutput.TV || bars.isNotEmpty()),
                ) {
                    model.choose(output)
                }
            }
        }
        if (bars.isEmpty()) SettingsNote(stringResource(R.string.volume_pair_help))
        if (draft.output != VolumeOutput.TV && bars.isNotEmpty()) {
            SettingsNote(stringResource(R.string.tv_power_link))
            if (bars.size > 1) {
                Text(stringResource(R.string.label_choose_a_soundbar))
                Column(Modifier.selectableGroup()) {
                    for (bar in bars) SingleChoice(
                        roster.label(bar),
                        bar.id == draft.barId,
                        !model.busy,
                    ) {
                        model.chooseBar(bar.id)
                    }
                }
            } else
                SettingsNote(stringResource(R.string.bar_destination, roster.label(bars.single())))
        }
        if (draft.output == VolumeOutput.BOTH && draft.barId != null) {
            SettingsNote(stringResource(R.string.both_explanation))
            val canToggle = !model.busy && (target != null || draft.sync)
            Row(
                Modifier.fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(draft.sync, canToggle, Role.Checkbox, onValueChange = model::sync),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(draft.sync, onCheckedChange = null, enabled = canToggle)
                Text(stringResource(R.string.sync_toggle))
            }
            SettingsNote(stringResource(R.string.sync_explanation))
            when {
                model.busy -> StatusMessage(stringResource(R.string.label_checking_both_devices))
                preview?.speakersOn == false ->
                    SettingsNote(stringResource(R.string.sync_speakers_off))
                target == null -> SettingsNote(stringResource(R.string.sync_wait))
                draft.sync -> {
                    Text(stringResource(R.string.sync_percentage, draft.share))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SettingsButton(
                            stringResource(R.string.share_decrease),
                            { model.share((draft.share - 10).coerceAtLeast(0)) },
                            Modifier.weight(1f),
                            draft.share > 0,
                        )
                        SettingsButton(
                            stringResource(R.string.share_increase),
                            { model.share((draft.share + 10).coerceAtMost(100)) },
                            Modifier.weight(1f),
                            draft.share < 100,
                        )
                    }
                    Text(
                        stringResource(
                            R.string.sync_preview,
                            preview.bar.level ?: "—",
                            preview.bar.maximum,
                            preview.television.level ?: "—",
                            target,
                            preview.television.maximum,
                        )
                    )
                }
            }
            SettingsButton(
                stringResource(R.string.label_refresh_levels),
                model::refresh,
                enabled = !model.busy,
            )
        }
        if (tv.volume?.sync == true && !draft.sync)
            SettingsNote(stringResource(R.string.sync_turn_off))
        StatusMessage(model.status)
        SettingsButton(
            stringResource(R.string.label_save_volume_controls),
            { if (draft.sync) confirm = true else model.save() },
            Modifier.fillMaxWidth(),
            model.canSave,
        )
        if (confirm && target != null)
            ConfirmAction(
                stringResource(R.string.label_start_volume_sync),
                stringResource(
                    R.string.sync_confirm,
                    preview.television.level ?: "—",
                    target,
                    preview.television.maximum,
                ),
                stringResource(R.string.label_start_sync),
                { confirm = false },
                {
                    confirm = false
                    model.save()
                },
            )
    }
}
