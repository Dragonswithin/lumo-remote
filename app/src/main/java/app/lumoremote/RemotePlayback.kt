/**
 * Renders the optional playback timeline and transport keys. A main-thread timer animates verified
 * playback progress and held seek keys. The model handles device errors and storage.
 */
package app.lumoremote

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToLong

@Composable
internal fun PlaybackControls(model: DeviceRemoteModel, enabled: Boolean) {
    val playing = model.playing
    if (playing != null && enabled) {
        Text(playing.title)
        Text(playing.subtitle)
        var tick by remember { mutableLongStateOf(0) }
        DisposableEffect(playing, model.observedAt) {
            val handler = Handler(Looper.getMainLooper())
            val repaint =
                object : Runnable {
                    override fun run() {
                        tick++
                        handler.postDelayed(this, 1000)
                    }
                }
            if (!playing.paused) handler.postDelayed(repaint, 1000)
            onDispose { handler.removeCallbacks(repaint) }
        }
        val pos = remember(playing, model.observedAt, tick) { model.position() }
        if (playing.duration > 0) {
            var dragging by remember(playing.id) { mutableStateOf(false) }
            val slider =
                remember(playing.id, playing.duration) {
                    SliderState(pos.toFloat(), 0, 0f..playing.duration.toFloat())
                }
            SideEffect { if (!dragging) slider.value = pos.toFloat() }
            Slider(
                slider,
                {
                    dragging = true
                    slider.value = it
                },
                enabled = enabled && playing.canSeek,
                onValueChangeFinished = {
                    model.play("seek", slider.value.toDouble())
                    dragging = false
                },
            )
            fun time(value: Double): String {
                val sec = value.coerceAtLeast(0.0).roundToLong()
                return if (sec >= 3600)
                    String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
                else String.format(Locale.ROOT, "%d:%02d", sec / 60, sec % 60)
            }
            val shown = if (dragging) slider.value.toDouble() else pos
            Text(time(shown) + " · −" + time(playing.duration - shown))
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((name, label) in
            listOf(
                "back" to "Rewind",
                "play" to "Play",
                "pause" to "Pause",
                "forward" to "Fast forward",
            )) {
            if (name == "back" || name == "forward") {
                val handler = remember { Handler(Looper.getMainLooper()) }
                DisposableEffect(model.target) {
                    onDispose { handler.removeCallbacksAndMessages(null) }
                }
                Box(
                    Modifier.weight(1f)
                        .height(46.dp)
                        .alpha(if (enabled) 1f else .35f)
                        .keyFace()
                        .pointerInput(enabled, model.target) {
                            if (enabled)
                                detectTapGestures(
                                    onPress = {
                                        var held = false
                                        val repeat =
                                            object : Runnable {
                                                override fun run() {
                                                    held = true
                                                    model.play(name)
                                                    handler.postDelayed(this, 450)
                                                }
                                            }
                                        handler.postDelayed(repeat, 450)
                                        try {
                                            if (tryAwaitRelease() && !held) model.play(name)
                                        } finally {
                                            handler.removeCallbacks(repeat)
                                        }
                                    }
                                )
                        }
                        .semantics {
                            role = Role.Button
                            if (!enabled) disabled()
                            contentDescription = label
                            androidx.compose.ui.semantics.SemanticsActions.OnClick.let { action ->
                                this[action] =
                                    androidx.compose.ui.semantics.AccessibilityAction(label) {
                                        if (enabled) model.play(name)
                                        enabled
                                    }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    RemoteIcon(
                        if (name == "back") R.drawable.remote_rewind else R.drawable.remote_forward
                    )
                }
            } else
                ConsoleButton(
                    { model.play(name) },
                    Modifier.weight(1f).height(46.dp),
                    enabled,
                    label,
                ) {
                    RemoteIcon(
                        if (name == "play") R.drawable.remote_play else R.drawable.remote_pause
                    )
                }
        }
    }
}
