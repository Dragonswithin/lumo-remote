/**
 * Fits the directional disc or touchpad, side keys and volume meter to the space in the TV remote.
 * Flip controls swaps the sides around the disc, never its arrows or pointer movement.
 * Drawing uses live control availability on the UI thread without blocking or persisting. The
 * model handles actions and errors. A refresh can remove an open picker and its shortcut.
 */
package app.lumoremote

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*

private val sideKeySize = 48.dp
private val discRim = 3.dp
private val maxDisc = 208.dp
private val auxiliaryInset = 36.dp

internal class NavigationPadLayout(maxWidth: Dp, heightLimit: Dp?, density: Density, hasAux: Boolean = true) {
    // The three targets and both sides of the rim round to pixels independently.
    private val minimumDisc =
        with(density) { (sideKeySize.roundToPx() * 3 + discRim.roundToPx() * 2).toDp() }
    // Reserve the same space on both sides, even when the timer and screen keys move below.
    private val keyWidth = with(density) { sideKeySize.roundToPx().toDp() }
    private val available = (maxWidth - minimumDisc) / 2 - keyWidth
    val narrow = available < 12.dp
    // Only reserve a row for the timer and screen keys if they cannot fit beside the disc.
    val separateAux = available < auxiliaryInset
    val headerAux = heightLimit != null && separateAux && hasAux
    private val discLimit = heightLimit?.let { if (headerAux) it - keyWidth else it } ?: maxDisc
    val inset = if (separateAux) available.coerceIn(0.dp, 20.dp) else auxiliaryInset
    val diameter =
        if (narrow) minOf(maxWidth, 182.dp)
        else
            minOf(maxWidth - (keyWidth + inset) * 2, maxDisc, discLimit)
                .coerceAtLeast(minimumDisc)
    // Keep the timer and screen targets clear of the disc's curved edge.
    val rowHeight = maxOf(if (headerAux || !hasAux) minimumDisc else if (separateAux) 158.dp else 180.dp, diameter)
}

@Composable
internal fun TvNavigationPad(
    model: DeviceRemoteModel,
    enabled: Boolean,
    route: VolumeRoute,
    heightLimit: Dp?,
    website: TvPageDisplay?,
    touchpad: PointerModel?,
    home: () -> Unit,
) {
    val volumeEnabled = route.volumeKeysEnabled(enabled)
    // The handset column supplies the same gap above and below the pad.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val features = model.tvFeatures
        val hasAux = features.showSleep || features.showScreen
        var picker by remember(model.target, enabled, model.tv?.selected?.id) { mutableStateOf("") }
        fun open(name: String) { picker = name }
        val density = LocalDensity.current
        val pad = NavigationPadLayout(maxWidth, heightLimit, density, hasAux)
        val volume = model.volumeDisplayFor(route)
        val output = stringResource(route.meterNotice ?: route.keyOutput.label)
        val muted = route.adjustable && volume.reading?.muted == true
        val largeText = density.fontScale > 1.35f
        val navigating = website?.ready ?: enabled
        val flipped = LocalControlsFlipped.current
        val press: (String) -> Unit = if (website != null) website::key else model::key
        val center = @Composable {
            val note = if (touchpad?.unavailable == true) stringResource(R.string.touchpad_unavailable) else ""
            Box {
                if (touchpad == null) DirectionDisc(pad.diameter, navigating, press)
                else Touchpad(touchpad, note, Modifier.size(pad.diameter), desktop = model.tv?.showsDesktop == true)
                // Keep a nonempty node across both modes. Changing its live region or
                // enabled state along with the label can give TalkBack a second event.
                Spacer(
                    Modifier.size(if (note.isEmpty()) 1.dp else pad.diameter).semantics {
                        liveRegion = LiveRegionMode.Polite
                        disabled()
                        if (note.isNotEmpty()) contentDescription = note
                    }
                )
            }
        }
        // D-pad left and right must stay physical even under a right-to-left system locale.
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(
                    Modifier.widthIn(max = maxDisc + (sideKeySize + auxiliaryInset) * 2)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (pad.headerAux)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AuxiliaryKeys(model, enabled) { open("sleep") }
                        }
                    if (pad.narrow) {
                        center()
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            VolumeKeys(model, volumeEnabled, output, muted)
                        }
                        SidesRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            SideKeys(model, enabled, website, home) { open("picture") }
                        }
                    } else {
                        SidesRow(
                            Modifier.fillMaxWidth().height(pad.rowHeight),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                Modifier.fillMaxHeight(),
                                verticalArrangement = Arrangement.SpaceBetween,
                            ) {
                                VolumeKeys(model, volumeEnabled, output, muted)
                            }
                            Box(
                                Modifier.weight(1f).fillMaxHeight(),
                                contentAlignment = Alignment.Center,
                            ) {
                                VolumeMeter(
                                    route,
                                    volume,
                                    Modifier.align(if (flipped) Alignment.CenterEnd else Alignment.CenterStart)
                                        .width(pad.inset),
                                    showNumber = !largeText,
                                )
                                center()
                                if (hasAux && !pad.separateAux)
                                    Column(
                                        Modifier.align(if (flipped) Alignment.CenterStart else Alignment.CenterEnd)
                                            .fillMaxHeight(),
                                        verticalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        AuxiliaryKeys(model, enabled) { open("sleep") }
                                    }
                            }
                            Column(
                                Modifier.fillMaxHeight(),
                                verticalArrangement = Arrangement.SpaceBetween,
                            ) {
                                SideKeys(model, enabled, website, home) { open("picture") }
                            }
                        }
                    }
                    if (hasAux && pad.separateAux && !pad.headerAux)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AuxiliaryKeys(model, enabled) { open("sleep") }
                        }
                }
            }
            if (pad.narrow) VolumeMeter(route, volume, Modifier, horizontal = true)
            // Keep the large-text readout in place while changing links or waiting for a level.
            else if (largeText) Text(volumeText(volume))
            val timer = model.sleep.entry?.value
            if (enabled && features.sleep && timer != null && !timer.equals("Off", true))
                Text(stringResource(R.string.sleep_timer_status, sleepLabel(timer)))
        }
        val picture = picker == "picture"
        val offered = if (picture) features.picture else features.sleep
        val option = if (picture) model.mode else model.sleep
        val menu = option.entry?.takeIf { it.enabled }
        if (picker.isNotEmpty() && !offered) SideEffect { picker = "" }
        else if (picker.isNotEmpty() && enabled)
            HandsetPicker(
                if (picture) stringResource(R.string.label_picture_modes)
                else stringResource(R.string.label_sleep_timer),
                if (option.loading) null else menu?.choices.orEmpty(),
                menu?.value,
                maxWidth,
                true,
                { picker = "" },
                {
                    if (picture) model.selectMode(it)
                    else model.changeSetting("timers", "sleep_timer", it)
                },
                { model.openPicker(picture) },
            ) {
                when {
                    !picture -> sleepLabel(it)
                    it.endsWith("*") -> stringResource(R.string.modified_preset, it.dropLast(1))
                    else -> it
                }
            }
    }
}

@Composable
private fun sleepLabel(value: String) =
    if (value.toIntOrNull() in 1..240) stringResource(R.string.minutes_short, value) else value

@Composable
private fun SideKeys(
    model: DeviceRemoteModel,
    enabled: Boolean,
    website: TvPageDisplay?,
    home: () -> Unit,
    showPicture: () -> Unit,
) {
    RoundKey(
        stringResource(if (website == null) R.string.label_back_on_tv else R.string.cast_back),
        website?.ready ?: enabled,
        { if (website != null) website.key("back") else model.key("back") },
        sideKeySize,
    ) {
        RemoteIcon(R.drawable.remote_back)
    }
    RoundKey(
        stringResource(R.string.label_tv_home),
        enabled,
        home,
        sideKeySize,
        hold = RemoteAction.HOME,
    ) {
        RemoteIcon(R.drawable.remote_home)
    }
    val features = model.tvFeatures
    if (!features.showPicture) return
    val mode = model.mode.entry
    RoundKey(
        stringResource(R.string.label_picture_mode) + (mode?.value?.let { " · $it" } ?: ""),
        enabled && features.picture,
        showPicture,
        sideKeySize,
        hold = RemoteAction.PICTURE,
    ) {
        Text(
            stringResource(R.string.printed_pic),
            Modifier.clearAndSetSemantics {},
            color = keyInk,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun VolumeKeys(model: DeviceRemoteModel, enabled: Boolean, output: String, muted: Boolean) {
    val keys = if (model.tvControlsLocked) Modifier.shortTapOnly() else Modifier
    for ((action, name, icon) in
        listOf(
            Triple("up", stringResource(R.string.label_volume_up), R.drawable.remote_louder),
            Triple("mute", stringResource(R.string.label_mute), R.drawable.remote_mute),
            Triple("down", stringResource(R.string.label_volume_down), R.drawable.remote_quieter),
        )) {
        val active = action == "mute" && muted
        RoundKey(
            name,
            enabled,
            { model.volume(action) },
            sideKeySize,
            modifier = keys.semantics { stateDescription = output },
            fill = if (active) offFill else MaterialTheme.colorScheme.secondaryContainer,
            hold = if (model.tvControlsLocked) null else RemoteAction.AUDIO,
        ) {
            RemoteIcon(icon, if (active) Color.White else MaterialTheme.colorScheme.onSecondaryContainer)
            if (active) KeyCheck(Modifier.align(Alignment.BottomEnd).padding(6.dp).size(10.dp))
        }
    }
}

@Composable
private fun KeyCheck(modifier: Modifier) {
    Canvas(modifier) {
        val stroke = 2.dp.toPx()
        val center = Offset(size.width * .32f, size.height * .8f)
        drawLine(Color.White, Offset(0f, size.height * .5f), center, stroke)
        drawLine(Color.White, center, Offset(size.width, 0f), stroke)
    }
}

@Composable
private fun AuxiliaryKeys(model: DeviceRemoteModel, enabled: Boolean, openTimer: () -> Unit) {
    val features = model.tvFeatures
    if (features.showSleep) {
        val value = model.sleep.entry?.value
        RoundKey(
            stringResource(R.string.label_sleep_timer) + (value?.let { " · ${sleepLabel(it)}" } ?: ""),
            enabled && features.sleep,
            openTimer,
            30.dp,
            modifier = Modifier.shortTapOnly(),
            fill = if (value?.equals("Off", true) == false) litFill else keyFill,
        ) {
            RemoteIcon(R.drawable.remote_sleep, size = 18.dp)
        }
    }
    if (!features.showScreen) return
    val screen = model.screenButton
    val fill =
        when {
            screen.failed -> warningFill
            screen.off -> offFill
            else -> keyFill
        }
    RoundKey(
        stringResource(
            when {
                screen.failed -> R.string.screen_unconfirmed
                screen.off -> R.string.label_screen_on
                else -> R.string.label_screen_off
            }
        ),
        enabled && features.screen && !screen.busy,
        model::screen,
        30.dp,
        fill = fill,
        checked = !screen.off,
    ) {
        RemoteIcon(R.drawable.remote_screen, if (screen.off || screen.failed) Color.White else keyInk, 20.dp)
        if (screen.off) KeyCheck(Modifier.offset(y = (-1.5).dp).size(7.dp, 5.dp))
    }
}

@Composable
internal fun Modifier.discFace(): Modifier {
    val colors = MaterialTheme.colorScheme
    val face = keyFill
    val rim = this.shadow(if (face == Color.Black) 0.dp else 3.dp, CircleShape)
        .background(colors.surface, CircleShape)
        .padding(discRim)
        .clip(CircleShape)
        .border(1.dp, colors.outline, CircleShape)
    if (face == Color.Black) return rim.background(Color.Black)
    return rim.background(
        Brush.linearGradient(listOf(lerp(face, colors.outline, .22f), face, colors.surfaceContainerHigh))
    )
}

@Composable
internal fun DirectionDisc(
    diameter: Dp,
    enabled: Boolean,
    press: (String) -> Unit,
    hold: ((String) -> WhileHeld)? = null,
) {
    Column(
        Modifier.size(diameter)
            .alpha(if (enabled) 1f else .35f)
            .discFace(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Arrow(
            stringResource(R.string.label_up),
            0f,
            enabled,
            Modifier.fillMaxWidth().weight(1f),
            hold?.invoke("up"),
        ) {
            press("up")
        }
        Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Arrow(
                stringResource(R.string.label_left),
                -90f,
                enabled,
                Modifier.weight(1f).fillMaxHeight(),
                hold?.invoke("left"),
            ) {
                press("left")
            }
            OkKey(Modifier.fillMaxHeight().aspectRatio(1f), enabled, CircleShape, hold?.invoke("ok")) {
                press("ok")
            }
            Arrow(
                stringResource(R.string.label_right),
                90f,
                enabled,
                Modifier.weight(1f).fillMaxHeight(),
                hold?.invoke("right"),
            ) {
                press("right")
            }
        }
        Arrow(
            stringResource(R.string.label_down),
            180f,
            enabled,
            Modifier.fillMaxWidth().weight(1f),
            hold?.invoke("down"),
        ) {
            press("down")
        }
    }
}

@Composable
private fun Arrow(
    name: String,
    rotation: Float,
    enabled: Boolean,
    modifier: Modifier,
    hold: WhileHeld?,
    click: () -> Unit,
) {
    Box(
        modifier
            .focusRing()
            .keyPress(enabled, click, hold)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        RemoteIcon(R.drawable.remote_chevron, keyInk, 23.dp, rotation)
    }
}
