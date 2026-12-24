/**
 * Places the remote's shortcut buttons in equal columns and owns the gestures that edit them, on
 * the UI thread. Holding a button starts editing and picks it up. While editing, a drag moves a
 * button at once. The grid handles the gesture for all buttons, so one that changes rows keeps
 * following the finger. The order stays in memory until the finger lifts, when RemotePinsModel
 * saves it. A cancelled drag restores the saved order.
 */
package app.lumoremote

import android.animation.ValueAnimator
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.zIndex
import kotlin.math.abs

/**
 * The place a dragged button takes over, or null to stay put. Its [center] must be well inside
 * another button, so a drag along an edge can't flip two buttons back and forth.
 */
internal fun placeUnder(center: Offset, places: List<Rect>, current: Int): Int? =
    places.indices.firstOrNull { i ->
        val place = places[i]
        i != current && abs(center.x - place.center.x) < place.width * .4f &&
            abs(center.y - place.center.y) < place.height * .5f
    }

/** One drag. [order] lists saved pin indices as the grid shows them. */
private class PinDrag {
    var order by mutableStateOf<List<Int>?>(null)
    var held by mutableStateOf<Int?>(null)
    var finger by mutableStateOf(Offset.Zero)
    var grip = Offset.Zero
    var places = emptyList<Rect>()

    fun begin(shown: List<Int>, start: Offset) {
        val index = places.indexOfFirst { it.contains(start) }
        if (index !in shown.indices) return
        order = shown
        held = shown[index]
        grip = start - places[index].topLeft
        finger = start
    }

    fun move(to: Offset) {
        val current = order ?: return
        val from = current.indexOf(held)
        finger = to
        val place = places.getOrNull(from) ?: return
        val target = placeUnder(to - grip + Offset(place.width / 2, place.height / 2), places, from) ?: return
        order = current.toMutableList().apply { add(target, removeAt(from)) }
    }

    fun end(): List<Int>? = order.also {
        order = null
        held = null
    }
}

@Composable
internal fun PinGrid(
    model: RemotePinsModel,
    shown: List<IndexedValue<PinnedShortcut>>,
    columns: Int,
    gap: Dp,
    button: @Composable (PinnedShortcut, Modifier) -> Unit,
) {
    val drag = remember { PinDrag() }
    val latest by rememberUpdatedState(shown.map { it.index })
    val haptics = LocalHapticFeedback.current
    val order = drag.order ?: latest
    val pins = model.buttons.pins
    val keys = remember(pins) { pinKeys(pins) }
    val sway = rememberSway(model.editing)
    Layout(
        content = {
            for ((position, index) in order.withIndex()) {
                val pin = pins.getOrNull(index) ?: continue
                key(keys[index]) {
                    PinTile(model, pin, position, order, drag, index, if (position % 2 == 0) sway else ({ -sway() })) {
                        button(pin, it)
                    }
                }
            }
        },
        modifier =
            Modifier.fillMaxWidth().pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val start =
                        if (model.editing) awaitTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                        else awaitLongPressOrCancellation(down.id)
                    if (start == null) return@awaitEachGesture
                    if (!model.editing) {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        model.startEditing()
                    }
                    drag.begin(latest, down.position)
                    var finished = false
                    try {
                        finished = drag(start.id) {
                            drag.move(it.position)
                            it.consume()
                        }
                    } finally {
                        val result = drag.end()
                        if (finished && result != null && result != latest) model.reorder(result)
                    }
                }
            },
    ) { measurables, constraints ->
        val space = gap.roundToPx()
        val width = ((constraints.maxWidth - space * (columns - 1)) / columns).coerceAtLeast(0)
        var top = 0
        val places = mutableListOf<IntOffset>()
        val tiles =
            measurables.chunked(columns).flatMap { row ->
                val height = row.maxOf { it.minIntrinsicHeight(width) }
                row.mapIndexed { column, tile ->
                    val cell = if (layoutDirection == LayoutDirection.Rtl) columns - 1 - column else column
                    places.add(IntOffset(cell * (width + space), top))
                    tile.measure(Constraints.fixed(width, height))
                }.also { top += height + space }
            }
        drag.places = places.mapIndexed { i, place ->
            Rect(Offset(place.x.toFloat(), place.y.toFloat()), Size(tiles[i].width, tiles[i].height))
        }
        layout(constraints.maxWidth, (top - space).coerceAtLeast(0)) {
            tiles.forEachIndexed { i, tile -> tile.place(places[i]) }
        }
    }
}

private fun Size(width: Int, height: Int) = androidx.compose.ui.geometry.Size(width.toFloat(), height.toFloat())

/** The buttons rock gently while they can be moved, unless animations are off on the phone. */
@Composable
private fun rememberSway(editing: Boolean): () -> Float {
    if (!editing || !ValueAnimator.areAnimatorsEnabled()) return { 0f }
    val angle =
        rememberInfiniteTransition(label = "pins")
            .animateFloat(-1.1f, 1.1f, infiniteRepeatable(tween(130), RepeatMode.Reverse), label = "sway")
    return { angle.value }
}

@Composable
private fun PinTile(
    model: RemotePinsModel,
    pin: PinnedShortcut,
    position: Int,
    order: List<Int>,
    drag: PinDrag,
    index: Int,
    sway: () -> Float,
    button: @Composable (Modifier) -> Unit,
) {
    val held = drag.held == index
    // Every change is also an action for TalkBack, which can't drag.
    val resources = LocalResources.current
    val actions = buildList {
        fun swap(label: Int, to: Int) {
            if (to in order.indices)
                add(CustomAccessibilityAction(resources.getString(label)) {
                    model.reorder(order.toMutableList().apply { add(to, removeAt(position)) })
                    true
                })
        }
        add(CustomAccessibilityAction(resources.getString(R.string.edit_name, pin.label)) {
            model.rename(index)
            true
        })
        add(CustomAccessibilityAction(resources.getString(R.string.unpin_name, pin.label)) {
            model.remove(index)
            true
        })
        swap(R.string.pin_move_earlier, position - 1)
        swap(R.string.pin_move_later, position + 1)
    }
    val lift by animateFloatAsState(if (held) 1.05f else 1f, label = "lift")
    Box(
        Modifier.zIndex(if (held) 1f else 0f)
            .slideIntoPlace { if (held) drag.finger - drag.grip else null }
            .graphicsLayer {
                rotationZ = if (held) 0f else sway()
                scaleX = lift
                scaleY = lift
            }
    ) {
        button(Modifier.fillMaxSize().semantics { customActions = actions })
        if (model.editing) {
            PinCorner(
                R.drawable.remote_close,
                stringResource(R.string.unpin_name, pin.label),
                MaterialTheme.colorScheme.onSurface,
                Modifier.align(Alignment.TopStart),
            ) {
                model.remove(index)
            }
            PinCorner(
                R.drawable.shortcut_edit,
                stringResource(R.string.edit_name, pin.label),
                litInk,
                Modifier.align(Alignment.TopEnd),
            ) {
                model.rename(index)
            }
        }
    }
}

@Composable
private fun PinCorner(icon: Int, label: String, fill: Color, modifier: Modifier, click: () -> Unit) {
    // The touch area is larger than the circle, which stays small enough to leave the name readable.
    Box(
        modifier.size(40.dp, 36.dp)
            .clickable(role = Role.Button, onClick = click)
            .semantics { contentDescription = label }
    ) {
        val edge = if (icon == R.drawable.remote_close) Alignment.TopStart else Alignment.TopEnd
        Box(
            Modifier.align(edge)
                .size(26.dp)
                .background(fill, CircleShape)
                .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            RemoteIcon(icon, MaterialTheme.colorScheme.surface, 13.dp)
        }
    }
}

/** Follows [held] while a finger holds the button. Otherwise it slides to its new place. */
@Composable
private fun Modifier.slideIntoPlace(held: () -> Offset?): Modifier {
    var place by remember { mutableStateOf<IntOffset?>(null) }
    val shown = remember { Animatable(IntOffset.Zero, IntOffset.VectorConverter) }
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(place) {
        val target = place ?: return@LaunchedEffect
        if (settled) shown.animateTo(target, tween(160)) else shown.snapTo(target)
        settled = true
    }
    return onPlaced { place = it.positionInParent().round() }
        .absoluteOffset {
            val target = place ?: return@absoluteOffset IntOffset.Zero
            held()?.let { return@absoluteOffset it.round() - target }
            if (settled) shown.value - target else IntOffset.Zero
        }
}
