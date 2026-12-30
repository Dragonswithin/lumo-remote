/**
 * Shows one bank of desktop shortcuts above the phone keyboard. The UI thread tracks the
 * visible bank and touch feedback only. The model owns modifiers, repeats and delivery errors.
 * Lifting or cancelling a held key stops its repeats. No I/O, text capture or persistence.
 */
package app.lumoremote

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

private enum class DesktopBank { MAIN, FUNCTION, NAVIGATION }

@Composable
internal fun DesktopKeyRow(model: DesktopKeyboard, modifier: Modifier = Modifier) {
    var bank by remember(model) { mutableStateOf(DesktopBank.MAIN) }
    Row(modifier.fillMaxWidth().height(48.dp)) {
        when (bank) {
            DesktopBank.MAIN -> {
                SpecialKey(model, "ESC", stringResource(R.string.desktop_row_escape), "Esc")
                SpecialKey(model, "TAB", stringResource(R.string.desktop_row_tab))
                for (mod in DesktopModifier.entries) {
                    val label = stringResource(
                        when (mod) {
                            DesktopModifier.CTRL -> R.string.desktop_row_ctrl
                            DesktopModifier.ALT -> R.string.desktop_row_alt
                            DesktopModifier.SHIFT -> R.string.desktop_row_shift
                            DesktopModifier.SUPER -> R.string.desktop_row_super
                        },
                    )
                    val width = when (mod) {
                        DesktopModifier.SUPER -> 1.4f
                        DesktopModifier.SHIFT -> 1.25f
                        else -> 1f
                    }
                    val description = if (mod == DesktopModifier.SUPER) {
                        stringResource(R.string.desktop_row_super_key)
                    } else label
                    DesktopButton(model, description, label, width, mod = mod) { model.modifier(mod) }
                }
                SpecialKey(model, "LEFT", stringResource(R.string.desktop_row_left), "←", repeats = true)
                SpecialKey(model, "UP", stringResource(R.string.desktop_row_up), "↑", repeats = true)
                SpecialKey(model, "DOWN", stringResource(R.string.desktop_row_down), "↓", repeats = true)
                SpecialKey(model, "RIGHT", stringResource(R.string.desktop_row_right), "→", repeats = true)
                BankButton(model, stringResource(R.string.desktop_row_function_keys), "Fn", bank) {
                    bank = DesktopBank.FUNCTION
                }
            }
            DesktopBank.FUNCTION -> {
                for (number in 1..12) SpecialKey(model, "F$number")
                BankButton(model, stringResource(R.string.desktop_row_navigation_keys), "Nav", bank) {
                    bank = DesktopBank.NAVIGATION
                }
            }
            DesktopBank.NAVIGATION -> {
                SpecialKey(model, "HOME", stringResource(R.string.desktop_row_home), width = 1.4f)
                SpecialKey(model, "END", stringResource(R.string.desktop_row_end))
                SpecialKey(model, "PAGE_UP", stringResource(R.string.desktop_row_page_up), "Pg↑")
                SpecialKey(model, "PAGE_DOWN", stringResource(R.string.desktop_row_page_down), "Pg↓")
                SpecialKey(model, "INSERT", stringResource(R.string.desktop_row_insert), "Ins")
                SpecialKey(model, "DELETE", stringResource(R.string.desktop_row_delete), "Del", repeats = true)
                SpecialKey(model, "BACKSPACE", stringResource(R.string.desktop_row_backspace), "⌫", repeats = true)
                SpecialKey(model, "SPACE", stringResource(R.string.desktop_row_space), width = 1.35f)
                SpecialKey(model, "ENTER", stringResource(R.string.desktop_row_enter), "↵")
                SpecialKey(
                    model, "SUPER", stringResource(R.string.desktop_row_super_key),
                    stringResource(R.string.desktop_row_super), width = 1.4f,
                )
                BankButton(model, stringResource(R.string.desktop_row_main_keys), "ABC", bank) {
                    bank = DesktopBank.MAIN
                }
            }
        }
    }
}

@Composable
private fun RowScope.BankButton(
    model: DesktopKeyboard,
    title: String,
    legend: String,
    bank: DesktopBank,
    swap: () -> Unit,
) {
    DesktopButton(model, title, legend, width = 1.15f, alternate = bank != DesktopBank.MAIN, activate = swap)
}

@Composable
private fun RowScope.SpecialKey(
    model: DesktopKeyboard,
    name: String,
    title: String = name,
    legend: String = title,
    width: Float = 1f,
    repeats: Boolean = false,
) {
    DesktopButton(model, title, legend, width, heldKey = name.takeIf { repeats }) { model.key(name) }
}

@Composable
private fun RowScope.DesktopButton(
    model: DesktopKeyboard,
    title: String,
    legend: String,
    width: Float,
    mod: DesktopModifier? = null,
    heldKey: String? = null,
    alternate: Boolean = false,
    activate: () -> Unit,
) {
    val enabled = model.ready
    val latch = mod?.let { model.modifierState(it) }
    val state = when (latch) {
        DesktopLatch.OFF -> stringResource(R.string.desktop_row_off)
        DesktopLatch.ONCE -> stringResource(R.string.desktop_row_once)
        DesktopLatch.LOCKED -> stringResource(R.string.desktop_row_locked)
        null -> null
    }
    val lock = if (enabled && mod != null && latch != DesktopLatch.LOCKED) {
        val action = stringResource(R.string.desktop_row_lock, title)
        CustomAccessibilityAction(action) {
            model.lock(mod)
            true
        }
    } else null
    var pressed by remember(model, heldKey) { mutableStateOf(false) }
    val activation = when {
        heldKey == null -> Modifier.focusProperties { canFocus = false }
            .clickable(enabled = enabled, role = Role.Button, onClick = activate)
        !enabled -> Modifier.semantics {
            role = Role.Button
            disabled()
        }
        else -> Modifier
            .semantics {
                role = Role.Button
                // An accessibility activation sends one key without starting a hold.
                onClick {
                    activate()
                    true
                }
            }
            .pointerInput(model, heldKey) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    pressed = true
                    try {
                        model.press(heldKey)
                        waitForUpOrCancellation()?.consume()
                    } finally {
                        pressed = false
                        model.lift()
                    }
                }
            }
    }
    val locked = latch == DesktopLatch.LOCKED
    val highlighted = pressed || latch == DesktopLatch.ONCE
    val colors = MaterialTheme.colorScheme
    val (fill, ink) = when {
        alternate -> colors.tertiary to colors.onTertiary
        locked -> colors.primary to colors.onPrimary
        highlighted -> litFill to colors.onPrimaryContainer
        else -> keyFill to keyInk
    }
    Box(
        Modifier.weight(width).fillMaxHeight()
            .semantics {
                contentDescription = title
                if (state != null) stateDescription = state
                if (lock != null) customActions = listOf(lock)
            }
            .then(activation)
            .padding(horizontal = 1.dp, vertical = 2.dp)
            .alpha(if (enabled) 1f else .35f)
            .keyFace(fill, RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            legend,
            Modifier.clearAndSetSemantics {}.padding(horizontal = 1.dp, vertical = if (mod == null) 0.dp else 6.dp),
            color = ink,
            fontWeight = FontWeight.SemiBold,
            autoSize = TextAutoSize.StepBased(6.sp, if (legend.length == 1) 21.sp else 14.sp, .5.sp),
            lineHeight = 1.1.em,
            maxLines = 1,
        )
        if (locked || latch == DesktopLatch.ONCE) {
            Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp), Arrangement.spacedBy(2.dp)) {
                repeat(if (locked) 2 else 1) {
                    Spacer(Modifier.fillMaxWidth(.45f).height(2.dp).background(ink))
                }
            }
        }
    }
}
