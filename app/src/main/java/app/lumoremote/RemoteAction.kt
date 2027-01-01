/**
 * Handles taps, settings shortcuts and continuous key holds on the main thread. Finger lift, key up,
 * cancellation or disposal ends a hold. No device I/O or persistence. Models handle failures.
 */
package app.lumoremote

import androidx.annotation.StringRes
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role

internal val LocalRemoteNavigation =
    staticCompositionLocalOf<(String) -> Unit> { error("Missing remote navigation") }

internal sealed interface HoldAction

/** A long click from accessibility has no physical release. The action supplies its own end in that case. */
internal class WhileHeld(@get:StringRes val label: Int, val begin: (continuous: Boolean) -> () -> Unit) : HoldAction

internal enum class RemoteAction(val route: String, @get:StringRes val title: Int) : HoldAction {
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
internal fun Modifier.keyPress(enabled: Boolean, click: () -> Unit, hold: HoldAction?): Modifier =
    when (hold) {
        null -> clickable(enabled = enabled, role = Role.Button, onClick = click)
        is WhileHeld -> heldPress(enabled, click, hold)
        is RemoteAction -> {
            val navigate = LocalRemoteNavigation.current
            combinedClickable(
                enabled = enabled,
                role = Role.Button,
                onClick = click,
                onLongClickLabel = stringResource(R.string.open_setting, stringResource(hold.title)),
                onLongClick = { navigate(hold.route) },
            )
        }
    }

@Composable
private fun Modifier.heldPress(enabled: Boolean, click: () -> Unit, action: WhileHeld): Modifier {
    val source = remember { MutableInteractionSource() }
    var pressed by remember { mutableStateOf(false) }
    var touching by remember { mutableStateOf(false) }
    var release by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun finish() {
        release?.invoke()
        release = null
    }
    // Keyboard activation has no pointer. Touch can cancel its own press interaction
    // when keyboard focus clears, so follow the physical release while a finger is down.
    LaunchedEffect(source) {
        source.interactions.collect { event ->
            when (event) {
                is PressInteraction.Press -> pressed = true
                is PressInteraction.Release,
                is PressInteraction.Cancel -> {
                    pressed = false
                    if (!touching) finish()
                }
            }
        }
    }
    DisposableEffect(enabled) { onDispose { finish() } }
    return this
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down =
                    awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial,
                    )
                touching = true
                try {
                    while (true) {
                        val change =
                            awaitPointerEvent(PointerEventPass.Initial)
                                .changes
                                .singleOrNull { it.id == down.id } ?: break
                        val pos = change.position
                        if (
                            pos.x < 0 ||
                                pos.x >= size.width ||
                                pos.y < 0 ||
                                pos.y >= size.height
                        )
                            break
                        if (!change.pressed) break
                    }
                } finally {
                    touching = false
                    finish()
                }
            }
        }
        .combinedClickable(
            interactionSource = source,
            indication = LocalIndication.current,
            enabled = enabled,
            role = Role.Button,
            onLongClickLabel = stringResource(action.label),
            onLongClick = {
                finish()
                release = action.begin(touching || pressed)
            },
            onClick = click,
        )
}
