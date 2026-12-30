/**
 * Shows the volume target, current reading or reason why a key cannot be used. On Wi-Fi a
 * hold opens Volume controls, including when the reading is missing. Main thread only, no
 * device commands, blocking work or persistence. The settings screen handles device errors.
 */
package app.lumoremote

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

@get:DrawableRes
internal val VolumeOutput.meterIcon: Int
    get() =
        when (this) {
            VolumeOutput.TV -> R.drawable.remote_screen
            VolumeOutput.SOUNDBAR -> R.drawable.remote_soundbar
            VolumeOutput.BOTH -> R.drawable.remote_link
        }

@get:StringRes
internal val VolumeRoute.meterNotice: Int?
    get() = when (bluetooth) {
        BluetoothVolume.CHECKING -> R.string.label_checking
        BluetoothVolume.NONE -> if (barId != null) R.string.bluetooth_needs_wifi else R.string.bluetooth_volume_fixed
        BluetoothVolume.TV, BluetoothVolume.SOUNDBAR, null -> null
    }

/** Only a separately connected soundbar can still receive keys while TV controls are locked. */
internal fun VolumeRoute.volumeKeysEnabled(tvEnabled: Boolean) =
    adjustable && (tvEnabled || bluetooth == null && output != VolumeOutput.TV)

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
    val notice = route.meterNotice
    val output = stringResource(notice ?: route.meterOutput.label)
    val destination =
        stringResource(R.string.volume_route, output) +
            if (route.bluetooth == null && route.sync) stringResource(R.string.sync_active) else ""
    val reading = display.reading
    val level = if (notice == null && (reading != null || display.change != 0)) volumeText(display) else null
    val action = RemoteAction.VOLUME
    val label = stringResource(R.string.open_setting, stringResource(action.title))
    val navigate = LocalRemoteNavigation.current
    val haptics = LocalHapticFeedback.current
    val target = if (route.bluetooth != null || LocalTvBluetooth.current) {
        modifier.clearAndSetSemantics {
            contentDescription = destination
            if (level != null) stateDescription = level
            if (notice != null) disabled()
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
            target.height(48.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (notice == null) RemoteIcon(route.keyOutput.meterIcon, litInk, 22.dp)
            Text(
                if (level == null) output else stringResource(R.string.label_with_detail, output, level),
                color = if (notice == null) litInk else MaterialTheme.colorScheme.onSurfaceVariant,
                autoSize = TextAutoSize.StepBased(8.sp, 16.sp, 1.sp),
                lineHeight = 1.1.em,
                textAlign = TextAlign.Center,
                maxLines = 2,
            )
        }
        return
    }
    if (notice != null) {
        Box(target.fillMaxHeight(), contentAlignment = Alignment.Center) {
            VerticalCaption(output, Modifier.padding(vertical = 2.dp), unavailable = true)
        }
        return
    }
    Column(
        target.fillMaxHeight().padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RemoteIcon(route.keyOutput.meterIcon, litInk, 22.dp)
        VerticalCaption(output, Modifier.heightIn(max = 68.dp))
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

/** The gap beside the disc can be just 12 dp wide. Measure with the axes swapped before rotating. */
@Composable
private fun VerticalCaption(text: String, modifier: Modifier, unavailable: Boolean = false) {
    Text(
        text,
        modifier.layout { child, bounds ->
            val label = child.measure(Constraints(maxWidth = bounds.maxHeight, maxHeight = bounds.maxWidth))
            layout(label.height, label.width) {
                val offset = (label.height - label.width) / 2
                label.placeWithLayer(offset, -offset) { rotationZ = -90f }
            }
        },
        color = if (unavailable) MaterialTheme.colorScheme.onSurfaceVariant else litInk,
        autoSize = TextAutoSize.StepBased(4.sp, 14.sp, .5.sp),
        fontWeight = FontWeight.SemiBold,
        lineHeight = 1.1.em,
        textAlign = TextAlign.Center,
        maxLines = if (unavailable) 2 else 1,
    )
}
