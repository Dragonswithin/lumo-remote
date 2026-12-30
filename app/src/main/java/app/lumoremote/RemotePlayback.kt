/**
 * Renders the compact playback summary, seek bar and transport keys on the main thread. Timers
 * update progress independently of TV replies and repeat held seek keys without blocking.
 * A single-column remote reserves the seek row while Lumo Player determines the length.
 * Releasing or leaving a key ends repetition. No persistence. The model handles failures.
 */
package app.lumoremote

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToLong

internal object PlaybackLayout {
    val columnGap = 8.dp
    val titleHeight = 20.sp
    val detailHeight = 18.sp
    val seekHeight = 32.dp

    // Leave at least half the row for the title. Stack if an hour-long clock would crowd it.
    fun statusWidth(width: Dp, fontScale: Float): Dp? =
        ((width - columnGap) / 2).takeIf { it >= 136.dp * fontScale }
}

internal fun playbackTime(value: Double): String {
    val sec = value.coerceAtLeast(0.0).roundToLong()
    return if (sec >= 3600)
        String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
    else String.format(Locale.ROOT, "%d:%02d", sec / 60, sec % 60)
}

@Composable
internal fun PlaybackControls(model: DeviceRemoteModel, split: Boolean) {
    // A drag or press that began on the last track cannot end on its replacement.
    key(model.lumo?.session?.id) {
        // The first report can include a title before the duration. Leave room for the slider
        // from that first frame so the bottom-aligned remote moves up only once.
        val pendingLength = !split && model.lumo?.session?.duration == 0.0
        Column(
            Modifier.padding(bottom = if (pendingLength) PlaybackLayout.seekHeight else 0.dp),
            verticalArrangement = Arrangement.spacedBy(if (!split && model.playing != null) 2.dp else 6.dp),
        ) { PlaybackPanel(model) }
    }
}

@Composable
private fun PlaybackPanel(model: DeviceRemoteModel) {
    val playing = model.playing
    val available = model.transportAvailable
    val transport = remember { BringIntoViewRequester() }
    var revealAfterRetry by remember { mutableStateOf(false) }
    val retry = {
        model.retryPlayer()
        revealAfterRetry = model.checkingPlayer
    }
    // Keep the transport keys visible after a manual retry. Never scroll for a background poll.
    LaunchedEffect(revealAfterRetry, model.checkingPlayer) {
        if (revealAfterRetry && !model.checkingPlayer) {
            if (available) {
                withFrameNanos {}
                transport.bringIntoView()
            }
            revealAfterRetry = false
        }
    }
    if (model.checkingPlayer) StatusMessage(stringResource(R.string.label_checking_playback))
    model.playbackIssue?.let {
        StatusMessage(it)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsButton(stringResource(R.string.label_check_player), retry)
            SettingsButton(stringResource(R.string.label_use_tv_keys), model::useTvKeys)
        }
    }
    if (!model.checkingPlayer && model.playbackIssue == null && model.playbackNote.isNotBlank()) {
        SettingsNote(model.playbackNote)
        if (available) TextButton(onClick = retry) { Text(stringResource(R.string.label_check_jellyfin)) }
        else SettingsButton(stringResource(R.string.label_use_tv_keys), model::useTvKeys)
    }
    // The controls keep their position when the first report arrives or Stop clears the timeline.
    // Transport glyphs describe physical playback directions in every locale.
    CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides
            androidx.compose.ui.unit.LayoutDirection.Ltr
    ) {
        val item = model.lumo
        val tracks = item?.previous == true || item?.next == true
        BoxWithConstraints(Modifier.fillMaxWidth().bringIntoViewRequester(transport)) {
            // Six 48 dp buttons and five 6 dp gaps. Narrow remotes keep full touch targets.
            val inline = tracks && maxWidth >= 318.dp
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (inline) TrackKey(model, forward = false)
                    TransportKeys(model, available)
                    if (inline) TrackKey(model, forward = true)
                }
                if (tracks && !inline) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TrackKey(model, forward = false)
                        TrackKey(model, forward = true)
                    }
                }
            }
        }
    }
    if (playing != null && (available || model.lumo != null)) PlaybackTimeline(model, playing)
}

@Composable
private fun RowScope.TrackKey(model: DeviceRemoteModel, forward: Boolean) {
    val item = model.lumo ?: return
    ConsoleButton(
        { model.changeTrack(forward) },
        Modifier.weight(1f).height(48.dp),
        model.transportAvailable && (if (forward) item.next else item.previous),
        stringResource(if (forward) R.string.next_track else R.string.previous_track),
    ) {
        RemoteIcon(R.drawable.remote_next, rotate = if (forward) 0f else 180f)
    }
}

@Composable
private fun RowScope.TransportKeys(model: DeviceRemoteModel, available: Boolean) {
    val playing = model.playing
    val weight = Modifier.weight(1f)
    val button = weight.height(48.dp)
    val seekable = available && playing?.canSeek != false
    SeekKey(model, forward = false, enabled = seekable, modifier = weight)
    val pause = model.showPause
    ConsoleButton(
        model::togglePlayback,
        button,
        available && model.lumo?.waiting != true,
        stringResource(if (pause) R.string.label_pause else R.string.label_play),
    ) {
        RemoteIcon(if (pause) R.drawable.remote_pause else R.drawable.remote_play)
    }
    ConsoleButton(
        model::stopVideo,
        button,
        available,
        stringResource(if (available && playing == null) R.string.stop_tv_back else R.string.label_stop),
    ) {
        RemoteIcon(R.drawable.remote_stop)
    }
    SeekKey(model, forward = true, enabled = seekable, modifier = weight)
}

@Composable
private fun PlaybackTimeline(model: DeviceRemoteModel, playing: PlayingSession) {
    val resources = LocalResources.current
    var tick by remember { mutableLongStateOf(0) }
    val waiting = model.lumo?.waiting == true
    val seekable = playing.canSeek && model.transportAvailable
    val advancing = !playing.paused && !waiting
    val interval = if (model.lumo != null) 250L else 1000L
    DisposableEffect(advancing, interval) {
        val handler = Handler(Looper.getMainLooper())
        val repaint =
            object : Runnable {
                override fun run() {
                    tick++
                    handler.postDelayed(this, interval)
                }
            }
        if (advancing) handler.postDelayed(repaint, interval)
        onDispose { handler.removeCallbacks(repaint) }
    }
    val pos = remember(playing, model.observedAt, tick, waiting) { model.position() }
    var dragging by remember(playing.id, playing.itemId) { mutableStateOf(false) }
    val slider =
        if (playing.duration > 0) {
            remember(playing.id, playing.itemId, playing.duration) {
                SliderState(pos.toFloat(), 0, 0f..playing.duration.toFloat())
            }
        } else null
    Column(Modifier.fillMaxWidth()) {
        val time =
            slider?.let {
                val shown = if (dragging) it.value.toDouble() else pos
                playbackTime(shown) + " / " + playbackTime(playing.duration)
            }
        PlaybackDetails(playing, time ?: if (model.lumo != null) playbackTime(pos) else null, waiting)
        if (slider != null) {
            val interactions = remember { MutableInteractionSource() }
            SideEffect { if (!dragging) slider.value = pos.toFloat() }
            Slider(
                slider,
                {
                    dragging = true
                    slider.value = it
                },
                modifier =
                    // Compose expands the touch area into the surrounding non-interactive space.
                    Modifier.fillMaxWidth().height(PlaybackLayout.seekHeight).semantics {
                        contentDescription = resources.getString(R.string.label_playback_position)
                        stateDescription =
                            resources.getString(
                                R.string.elapsed_of_total,
                                playbackTime(slider.value.toDouble()),
                                playbackTime(playing.duration),
                            )
                    },
                enabled = seekable,
                onValueChangeFinished = {
                    model.seek(slider.value.toDouble())
                    dragging = false
                },
                interactionSource = interactions,
                thumb = {
                    SliderDefaults.Thumb(
                        interactions,
                        enabled = seekable,
                        thumbSize = DpSize(14.dp, 14.dp),
                    )
                },
                track = {
                    SliderDefaults.Track(
                        it,
                        Modifier.height(4.dp),
                        enabled = seekable,
                        drawStopIndicator = null,
                        thumbTrackGapSize = 0.dp,
                    )
                },
            )
        }
    }
}

@Composable
private fun PlaybackDetails(playing: PlayingSession, time: String?, waiting: Boolean) {
    val status = stringResource(
        when {
            waiting -> R.string.waiting_on
            playing.paused -> R.string.paused_on
            else -> R.string.playing_on
        },
        playing.serverName,
    )
    val clock = MaterialTheme.typography.labelLarge
    val state = MaterialTheme.typography.labelMedium
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = PlaybackLayout.statusWidth(maxWidth, LocalDensity.current.fontScale)
        if (width == null) {
            Column {
                PlaybackTitle(playing, Modifier, maxLines = Int.MAX_VALUE)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(status, Modifier.padding(end = PlaybackLayout.columnGap), style = state)
                    if (time != null) Text(time, style = clock)
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(PlaybackLayout.columnGap)) {
                PlaybackTitle(playing, Modifier.weight(1f), maxLines = 1)
                Column(Modifier.widthIn(max = width), horizontalAlignment = Alignment.End) {
                    if (time != null) Text(time, style = clock)
                    Text(status, style = state, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun PlaybackTitle(playing: PlayingSession, modifier: Modifier, maxLines: Int) {
    Column(modifier) {
        Text(
            playing.title,
            style = MaterialTheme.typography.titleMedium,
            lineHeight = PlaybackLayout.titleHeight,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
        if (playing.subtitle.isNotEmpty()) {
            Text(
                playing.subtitle,
                style = MaterialTheme.typography.bodyMedium,
                lineHeight = PlaybackLayout.detailHeight,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SeekKey(
    model: DeviceRemoteModel,
    forward: Boolean,
    enabled: Boolean,
    modifier: Modifier,
) {
    val player = model.playing
    val label =
        stringResource(
            when {
                player != null -> if (forward) R.string.skip_forward else R.string.skip_back
                forward -> R.string.label_fast_forward
                else -> R.string.label_rewind
            }
        )
    val tv = model.tv
    key(
        model.target,
        tv?.app,
        tv?.foregroundApp,
        forward,
        player?.profileId,
        player?.id,
        player?.itemId,
        enabled,
    ) {
        val source = remember { MutableInteractionSource() }
        var pressed by remember { mutableStateOf(false) }
        var touching by remember { mutableStateOf(false) }
        var hold by remember { mutableStateOf<SeekHold?>(null) }
        fun finish() {
            hold?.cancel()
            hold = null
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
        hold?.let { current ->
            DisposableEffect(current) {
                val handler = Handler(Looper.getMainLooper())
                val repeat =
                    object : Runnable {
                        override fun run() {
                            if (!current.active) return
                            model.skip(forward, current)
                            handler.postDelayed(this, 450)
                        }
                    }
                handler.postDelayed(repeat, 450)
                onDispose {
                    current.cancel()
                    handler.removeCallbacks(repeat)
                }
            }
        }
        Box(
            modifier
                .height(48.dp)
                .alpha(if (enabled) 1f else .5f)
                .keyFace()
                .focusRing()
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
                    onLongClickLabel = stringResource(R.string.label_hold_to_repeat),
                    onLongClick = {
                        hold = if (touching || pressed) SeekHold() else null
                        model.skip(forward, hold)
                    },
                    onClick = { model.skip(forward) },
                )
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            RemoteIcon(if (forward) R.drawable.remote_forward else R.drawable.remote_rewind)
        }
    }
}
