/**
 * Lays out the remote of a Samsung TV on the UI thread: power, menu keys, the direction disc,
 * volume, Back and Home, playback keys, optional channel keys and the keyboard. It shows only
 * what the TV's home-network channel can do, so there is no input picker, picture mode, sleep
 * timer or volume level. The model sends the keys and reports errors. No I/O or persistence.
 */
package app.lumoremote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

private val sideKey = 48.dp

@Composable
internal fun SamsungRemoteControls(model: SamsungRemoteModel, showChannels: Boolean, layout: HandsetLayout) {
    val enabled = model.power == DevicePower.ON
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(layout.gap)) {
        SidesRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            PowerKey(model.power, model.changingPower, checking = false, tv = true, model::togglePower)
        }
        SidesRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val menu = listOf("menu" to R.string.key_menu, "exit" to R.string.key_exit, "info" to R.string.key_info)
            for ((key, label) in menu) {
                RemoteKey(stringResource(label), Modifier.weight(1f), enabled = enabled, largeLabel = true) {
                    model.key(key)
                }
            }
        }
        // D-pad left and right must stay physical even under a right-to-left system locale.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            SidesRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    IconKey(R.string.label_volume_up, R.drawable.remote_louder, enabled) { model.key("volume-up") }
                    IconKey(R.string.label_mute, R.drawable.remote_mute, enabled) { model.key("mute") }
                    IconKey(R.string.label_volume_down, R.drawable.remote_quieter, enabled) { model.key("volume-down") }
                }
                DirectionDisc(minOf(layout.navigationWidth - sideKey * 2 - 24.dp, 220.dp), enabled, model::key)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    IconKey(R.string.label_back_on_tv, R.drawable.remote_back, enabled) { model.key("back") }
                    IconKey(R.string.label_tv_home, R.drawable.remote_home, enabled) { model.key("home") }
                }
            }
        }
        if (showChannels) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val key = Modifier.weight(1f)
                val down = stringResource(R.string.channel_down)
                RemoteKey(stringResource(R.string.channel_down_short), key, down, enabled) { model.key("channel-down") }
                RemoteKey(stringResource(R.string.channel_previous), key, enabled = enabled) { model.key("prev") }
                val up = stringResource(R.string.channel_up)
                RemoteKey(stringResource(R.string.channel_up_short), key, up, enabled) { model.key("channel-up") }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            IconKey(R.string.label_rewind, R.drawable.remote_rewind, enabled) { model.key("seek-back") }
            IconKey(R.string.label_play, R.drawable.remote_play, enabled) { model.key("play") }
            IconKey(R.string.label_pause, R.drawable.remote_pause, enabled) { model.key("pause") }
            IconKey(R.string.label_fast_forward, R.drawable.remote_forward, enabled) { model.key("seek-forward") }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        KeyboardRow(model.keyboard, enabled)
    }
}

@Composable
private fun IconKey(label: Int, icon: Int, enabled: Boolean, click: () -> Unit) {
    RoundKey(stringResource(label), enabled, click, sideKey) { RemoteIcon(icon) }
}
