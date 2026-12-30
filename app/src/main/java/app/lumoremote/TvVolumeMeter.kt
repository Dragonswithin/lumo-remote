/**
 * Shows the handset's instant number and bar together. On Wi-Fi a hold opens Volume controls
 * on the UI thread without sending a device command. Missing readings keep the shortcut usable.
 * No blocking work or persistence. The settings screen handles device errors.
 */
package app.lumoremote

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@get:DrawableRes
internal val VolumeOutput.meterIcon: Int
    get() =
        when (this) {
            VolumeOutput.TV -> R.drawable.remote_screen
            VolumeOutput.SOUNDBAR -> R.drawable.remote_soundbar
            VolumeOutput.BOTH -> R.drawable.remote_link
        }

@Composable
internal fun volumeText(display: VolumeDisplay) =
    stringResource(
        when {
            display.change != 0 -> R.string.volume_change
            display.reading?.muted == true -> R.string.muted_level_description
            else -> R.string.level_reading
        },
        display.number ?: "—",
    )

@Composable
internal fun VolumeMeter(
    route: VolumeRoute,
    display: VolumeDisplay,
    modifier: Modifier,
    horizontal: Boolean = false,
    showNumber: Boolean = true,
) {
    val output = stringResource(route.output.label)
    val destination =
        stringResource(R.string.volume_route, output) +
            if (route.sync) stringResource(R.string.sync_active) else ""
    val reading = display.reading
    val level = if (reading != null || display.change != 0) volumeText(display) else null
    val action = RemoteAction.VOLUME
    val label = stringResource(R.string.open_setting, stringResource(action.title))
    val navigate = LocalRemoteNavigation.current
    val haptics = LocalHapticFeedback.current
    val target = if (LocalTvBluetooth.current) {
        val reason = stringResource(R.string.bluetooth_needs_wifi)
        modifier.clearAndSetSemantics {
            role = Role.Button
            contentDescription = destination
            stateDescription = listOfNotNull(level, reason).joinToString(", ")
            disabled()
        }
    } else {
        modifier
            .focusRing()
            .onKeyEvent {
                when (it.key) {
                    Key.Enter, Key.DirectionCenter, Key.Spacebar -> {
                        if (it.type == KeyEventType.KeyUp) navigate(action.route)
                        true
                    }
                    else -> false
                }
            }
            .focusable()
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = destination
                if (level != null) stateDescription = level
                onLongClick(label) {
                    navigate(action.route)
                    true
                }
            }
            .pointerInput(navigate, haptics) {
                detectTapGestures(
                    onLongPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        navigate(action.route)
                    }
                )
            }
    }
    if (horizontal) {
        Row(
            target.heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RemoteIcon(route.output.meterIcon, litInk, 22.dp)
            Text(level ?: output)
        }
        return
    }
    Column(
        target.fillMaxHeight().padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RemoteIcon(route.output.meterIcon, litInk, 22.dp)
        Box(
            Modifier.weight(1f).width(6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outlineVariant),
            contentAlignment = Alignment.BottomCenter,
        ) {
            if (reading?.level != null) {
                Spacer(
                    Modifier.fillMaxWidth()
                        .fillMaxHeight((reading.level.toFloat() / reading.maximum).coerceIn(0f, 1f))
                        .background(
                            if (reading.muted) MaterialTheme.colorScheme.onSurfaceVariant else litInk,
                            CircleShape,
                        )
                )
            }
        }
        if (showNumber)
            Text(
                display.number ?: "—",
                Modifier.wrapContentWidth(unbounded = true),
                fontSize = 10.sp,
                lineHeight = 12.sp,
                color = litInk,
                fontFamily = FontFamily.Monospace,
            )
    }
}
