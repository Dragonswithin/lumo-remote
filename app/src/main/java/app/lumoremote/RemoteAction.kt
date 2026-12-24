/**
 * Maps remote controls to settings screens and their accessibility labels on the main thread. Routes
 * have no I/O or saved state. The destination handles offline devices and unsupported menus.
 */
package app.lumoremote

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role

internal val LocalRemoteNavigation =
    staticCompositionLocalOf<(String) -> Unit> { error("Missing remote navigation") }

internal enum class RemoteAction(val route: String, @get:StringRes val title: Int) {
    PICTURE("picture", R.string.label_picture),
    HOME("monitor/home", R.string.label_home_app),
    AUDIO("audio", R.string.label_audio),
    VOLUME("volume", R.string.label_volume_controls),
    TV_MENU("tv-menu", R.string.label_more_tv_settings),
    TV_INPUT("tv-menu/devices", R.string.input_settings),
    POWER("power", R.string.power_options),
    BAR_MENU("bar-menu", R.string.label_soundbar_settings),
    BAR_INPUTS("bar-menu/input", R.string.input_settings);

    companion object {
        @StringRes fun titleFor(route: String) = entries.firstOrNull { it.route == route }?.title
    }
}

/** Retired holds must not send a tap on release. Leave scrolling, keyboard and accessibility intact. */
internal fun Modifier.shortTapOnly(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) {
                if (change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis)
                    change.consume()
                break
            }
        }
    }
}

@Composable
internal fun Modifier.keyPress(enabled: Boolean, click: () -> Unit, hold: RemoteAction?): Modifier {
    if (hold == null) return clickable(enabled = enabled, role = Role.Button, onClick = click)
    val navigate = LocalRemoteNavigation.current
    return combinedClickable(
        enabled = enabled,
        role = Role.Button,
        onClick = click,
        onLongClickLabel = stringResource(R.string.open_setting, stringResource(hold.title)),
        onLongClick = { navigate(hold.route) },
    )
}
