/**
 * Shows one switch in Settings for a paired Lumo TV that offers Bluetooth. Compose and Android
 * permission callbacks run on main. BluetoothModel handles I/O and persistence. A pending tap
 * survives recreation for this TV. After denial a deliberate tap opens app settings.
 * The visibility watcher lets a touchpad release its buttons before the radio route closes.
 */
package app.lumoremote

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleStartEffect

/** On older phones show the requirement only when the selected TV offers the feature. */
@Composable
internal fun BluetoothVersionNote(model: BluetoothModel, id: String) {
    LifecycleStartEffect(id) {
        model.enter(id, "settings")
        onStopOrDispose { model.leave() }
    }
    if (model.state?.let { it.id == id && it.lumo } == true)
        SettingsNote(stringResource(R.string.bluetooth_version))
}

/** Ordinary navigation keeps the same session. Only Settings needs to check for an offer. */
@RequiresApi(BLUETOOTH_MIN_API)
@Composable
internal fun WatchBluetooth(model: BluetoothModel, id: String, page: String, pointer: PointerModel) {
    val mode = page.takeIf { it == "settings" }.orEmpty()
    val detail by rememberUpdatedState(mode)
    var activeMode by remember(id) { mutableStateOf<String?>(null) }
    BluetoothVisibility(
        id,
        start = {
            activeMode = detail
            model.enter(id, detail)
        },
        stop = {
            activeMode = null
            model.leaveAfter(pointer::release)
        },
    )
    LaunchedEffect(id, mode) {
        if (activeMode != null && activeMode != mode) {
            activeMode = mode
            model.enter(id, mode)
        }
    }
}

private enum class BluetoothRequest { IDLE, ASKING, DENIED, APPROVED }

@RequiresApi(BLUETOOTH_MIN_API)
@Composable
internal fun BluetoothControlRow(
    state: BluetoothState?,
    id: String,
    change: (String, Boolean) -> Unit,
    granted: Boolean,
    refreshPermission: () -> Unit,
    /** False while Bluetooth is the only known way to this TV. */
    optional: Boolean = true,
) {
    val current = state?.takeIf { it.id == id && it.lumo }
    val context = LocalContext.current
    val activity = LocalActivity.current
    var settingsUnavailable by remember(id, current?.status, granted) { mutableStateOf(false) }
    var request by rememberSaveable(id) {
        val denied = !granted && activity?.shouldShowRequestPermissionRationale(BLUETOOTH_CONNECT) == true
        mutableStateOf(if (denied) BluetoothRequest.DENIED else BluetoothRequest.IDLE)
    }
    // Register while the TV is still loading so a permission result survives a rotation.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        refreshPermission()
        if (request == BluetoothRequest.ASKING)
            request = if (allowed) BluetoothRequest.APPROVED else BluetoothRequest.DENIED
    }
    LaunchedEffect(request, current, granted) {
        if (request == BluetoothRequest.DENIED && granted) request = BluetoothRequest.IDLE
        if (request != BluetoothRequest.APPROVED || current == null || current.busy ||
            current.status == BluetoothStatus.CHECKING
        ) return@LaunchedEffect
        request = if (granted) BluetoothRequest.IDLE else BluetoothRequest.DENIED
        if (granted && current.status == BluetoothStatus.READY && !current.enabled) change(id, true)
    }
    if (current == null || current.status == BluetoothStatus.UNSUPPORTED) return
    val ready = current.status == BluetoothStatus.READY
    if (!current.enabled && current.status == BluetoothStatus.CHECKING) return
    val tvOff = current.status == BluetoothStatus.TV_OFF
    val waiting = request == BluetoothRequest.ASKING || request == BluetoothRequest.APPROVED
    val denied = !granted && (request == BluetoothRequest.DENIED || current.enabled) ||
        current.status == BluetoothStatus.PERMISSION
    val radioOff = current.status == BluetoothStatus.RADIO_OFF
    val notice = when {
        tvOff -> R.string.bluetooth_tv_setup
        settingsUnavailable -> R.string.bluetooth_settings_missing
        denied -> R.string.bluetooth_permission
        radioOff -> R.string.bluetooth_radio_off
        current.message == stringResource(R.string.bluetooth_save_failed) -> R.string.bluetooth_save_failed
        current.status == BluetoothStatus.CHECKING -> R.string.tv_terms_checking
        current.status == BluetoothStatus.CONNECTING -> R.string.bluetooth_connecting
        !optional -> R.string.code_only_way
        current.status == BluetoothStatus.CONNECTED -> R.string.bluetooth_in_use
        current.status == BluetoothStatus.UNAVAILABLE -> R.string.bluetooth_unavailable
        current.status == BluetoothStatus.WIFI -> R.string.bluetooth_wifi
        else -> R.string.bluetooth_ready
    }
    PreferenceSwitch(
        stringResource(R.string.bluetooth_control),
        detail = {
            if (!tvOff && (radioOff || denied && current.enabled)) {
                TextButton(
                    onClick = { settingsUnavailable = !openBluetoothSettings(context, permission = denied) },
                    contentPadding = PaddingValues(0.dp),
                ) { Text(stringResource(notice)) }
            } else SettingsNote(stringResource(notice))
        },
        checked = current.enabled && !tvOff,
        enabled = !tvOff && !current.busy && !waiting && (current.enabled && optional || !current.enabled && ready),
    ) { enabled ->
        when {
            !enabled || granted -> {
                request = BluetoothRequest.IDLE
                change(id, enabled)
            }
            denied -> settingsUnavailable = !openBluetoothSettings(context, permission = true)
            else -> {
                request = BluetoothRequest.ASKING
                try {
                    permission.launch(BLUETOOTH_CONNECT)
                } catch (_: RuntimeException) {
                    request = BluetoothRequest.DENIED
                }
            }
        }
    }
}

internal fun openBluetoothSettings(context: Context, permission: Boolean) = try {
    val intent = if (permission) {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
    } else Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
    context.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

@Composable
internal fun BluetoothHelp(status: BluetoothStatus) {
    val context = LocalContext.current
    val permission = status == BluetoothStatus.PERMISSION
    var failed by remember(permission) { mutableStateOf(false) }
    StatusMessage(stringResource(if (permission) R.string.bluetooth_permission else R.string.bluetooth_radio_off))
    SettingsButton(
        stringResource(if (permission) R.string.label_open_app_settings else R.string.bluetooth_settings),
        { failed = !openBluetoothSettings(context, permission) },
        Modifier.fillMaxWidth(),
    )
    if (failed) StatusMessage(stringResource(R.string.bluetooth_settings_missing))
}
