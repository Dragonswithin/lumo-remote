/**
 * Shows the selected TV or soundbar’s Wi-Fi controls on main. The menu model reads the setup
 * network on a worker. Unknown or unsupported actions remain unavailable. No saved UI state.
 */
package app.lumoremote

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleStartEffect

@Composable
internal fun NetworkSettings(model: MenuSettingsModel, target: String, navigate: (String) -> Unit) {
    val tv = model.kind == "tv"
    model.wifi?.let { state ->
        val active = state.hotspot
        val check = model.broadcastCheck
        if (!model.busy && (active != null || check != null)) {
            LifecycleStartEffect(model, target) {
                val watch = model.watchBroadcast()
                onStopOrDispose { watch.close() }
            }
        }
        Text(
            stringResource(
                when {
                    check?.checking == true -> R.string.checking_access_point
                    active == true -> R.string.label_setup_wifi_is_on
                    active == false -> R.string.label_setup_wifi_is_off
                    else -> R.string.label_wifi_unknown
                }
            ),
            style = MaterialTheme.typography.titleMedium,
        )
        check?.message?.let { StatusMessage(stringResource(it)) }
        SettingsNote(stringResource(if (tv) R.string.tv_access_point_detail else R.string.bar_access_point_detail))
        state.connection?.let {
            SettingsNote(listOf(it.link, it.status, it.ssid).filter(String::isNotEmpty).joinToString(" · "))
        }
        if (active != null && !state.canChange && check?.checking != true)
            SettingsNote(stringResource(R.string.access_point_read_only))
        if (active != null && state.canChange && check?.checking != true) {
            val action = stringResource(
                if (active) R.string.label_stop_setup_wifi else R.string.label_start_setup_wifi
            )
            var confirm by remember(target, tv, active) { mutableStateOf(false) }
            SettingsButton(action, { confirm = true }, enabled = !model.busy)
            if (confirm)
                ConfirmAction(
                    stringResource(R.string.confirm_action, action),
                    stringResource(R.string.hotspot_disconnect, target),
                    action,
                    { confirm = false },
                    {
                        confirm = false
                        model.setHotspot(!active)
                    },
                )
        }
    }
    SettingsLink(stringResource(R.string.label_network_details), model::networkDetails, enabled = !model.busy)
    if (model.wifi?.canChangeNetwork == true)
        SettingsLink(
            stringResource(R.string.label_change_wifi_network),
            { navigate(if (tv) CHANGE_TV_WIFI else "setup/change") },
            detail = if (tv) stringResource(R.string.tv_wifi_change)
                else stringResource(R.string.bar_wifi_change, target),
            enabled = !model.busy,
        )
}
