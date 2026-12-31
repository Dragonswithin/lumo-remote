/**
 * Shows a TV touchpad in the directional disc or, in one line, beside the desktop keyboard. In the
 * desktop holding is a right click, elsewhere it is Back. Main owns contact timing and feedback. PointerModel handles availability, delivery and failures. Interrupted touches
 * cancel a held button. No device I/O, blocking work or persistence here.
 */
package app.lumoremote

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

@Composable
internal fun TouchpadToggle(open: Boolean, enabled: Boolean, toggle: () -> Unit) {
    RoundKey(
        stringResource(R.string.touchpad),
        enabled = enabled,
        click = toggle,
        diameter = 48.dp,
        fill = if (open) litFill else keyFill,
        checked = open,
    ) {
        RemoteIcon(R.drawable.remote_touchpad, if (open) litInk else keyInk)
    }
}

@Composable
internal fun Touchpad(
    model: PointerModel,
    note: String,
    modifier: Modifier,
    desktop: Boolean = false,
    oneLine: Boolean = false,
) {
    val input = model.input
    if (input == null) {
        Box(
            modifier
                .keyFace(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(28.dp))
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            if (note.isEmpty()) RemoteIcon(R.drawable.remote_touchpad, keyInk, 24.dp)
            else Text(
                note,
                modifier = Modifier.padding(10.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                autoSize = TextAutoSize.StepBased(5.sp, 14.sp, .5.sp),
                maxLines = 6,
                lineHeight = 1.35.em,
            )
        }
        return
    }
    val config = LocalViewConfiguration.current
    val density = LocalDensity.current.density
    val gestures = remember(input, config, density) {
        TouchpadGestures(
            config.touchSlop / density,
            config.longPressTimeoutMillis,
            config.doubleTapTimeoutMillis,
            input,
        )
    }
    val contact = remember(gestures) { mutableStateOf<Offset?>(null) }
    val title = stringResource(R.string.touchpad_area)
    val hint = stringResource(
        when {
            oneLine -> R.string.desktop_touchpad
            desktop -> R.string.desktop_touchpad_hint
            else -> R.string.touchpad_hint
        }
    )
    val click = stringResource(R.string.touchpad_click)
    val rightClick = stringResource(if (desktop) R.string.desktop_right_click else R.string.touchpad_right_click)
    val accent = litInk
    Box(
        modifier
            .keyFace(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(28.dp))
            .trackTouches(gestures, contact)
            .drawWithContent {
                drawContent()
                contact.value?.let { center ->
                    drawCircle(accent.copy(alpha = .18f), 14.dp.toPx(), center)
                    drawCircle(accent, 14.dp.toPx(), center, style = Stroke(1.5.dp.toPx()))
                }
            }
            .clearAndSetSemantics {
                contentDescription = title
                stateDescription = hint
                onClick(click) { gestures.accessibleClick(1) }
                onLongClick(rightClick) { gestures.accessibleClick(2) }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!oneLine) RemoteIcon(R.drawable.remote_touchpad, accent, 24.dp)
            Text(
                hint,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                autoSize = TextAutoSize.StepBased(5.sp, 14.sp, .5.sp),
                maxLines = 5,
                lineHeight = 1.35.em,
            )
        }
    }
}

/** Consume before either the remote's horizontal swipe or the scrolling page sees motion. */
private fun Modifier.trackTouches(gestures: TouchpadGestures, contact: MutableState<Offset?>) =
    pointerInput(gestures) {
        val pass = PointerEventPass.Initial
        awaitEachGesture {
            val down = awaitFirstDown(pass = pass)
            down.consume()
            var released = false
            try {
                contact.value = down.position
                gestures.touch(down.uptimeMillis, 1, down.position.x / density, down.position.y / density)
                while (true) {
                    val deadline = gestures.holdAt
                    val event =
                        if (deadline == null) awaitPointerEvent(pass)
                        else withTimeoutOrNull((deadline - SystemClock.uptimeMillis()).coerceAtLeast(1L)) {
                            awaitPointerEvent(pass)
                        }
                    if (event == null) {
                        gestures.hold(SystemClock.uptimeMillis())
                        continue
                    }
                    val changes = event.changes
                    if (changes.any { it.isConsumed }) break
                    var count = 0
                    var center = Offset.Zero
                    for (change in changes) {
                        change.consume()
                        if (change.pressed) {
                            center += change.position
                            count++
                        }
                    }
                    val last = changes.first()
                    if (count == 0) {
                        if (changes.size == 1 && last.position != last.previousPosition)
                            gestures.touch(last.uptimeMillis, 1, last.position.x / density, last.position.y / density)
                        gestures.lift(last.uptimeMillis)
                        released = true
                        break
                    }
                    center /= count.toFloat()
                    contact.value = center
                    gestures.touch(last.uptimeMillis, count, center.x / density, center.y / density)
                }
            } finally {
                contact.value = null
                if (!released) gestures.cancel()
            }
        }
    }
