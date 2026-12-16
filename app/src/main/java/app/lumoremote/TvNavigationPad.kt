/**
 * Fits the centered directional disc and side keys to the space in the handset. Drawing uses model
 * state on the UI thread without blocking or persisting. The model handles actions and errors.
 */
package app.lumoremote

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*

private val sideKeySize = 48.dp
private val discRim = 3.dp
private val maxDisc = 208.dp
private val auxiliaryInset = 36.dp

@Composable
internal fun TvNavigationPad(
    model: DeviceRemoteModel,
    enabled: Boolean,
    volumeEnabled: Boolean,
    heightLimit: Dp?,
    website: TvPageDisplay?,
    home: () -> Unit,
    destination: @Composable () -> Unit,
) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(bottom = if (heightLimit == null) 5.dp else 0.dp)
    ) {
        var picker by remember(model.target, enabled) { mutableStateOf("") }
        fun open(name: String) {
            model.openPicker(name == "picture")
            picker = name
        }
        val density = LocalDensity.current
        // The three targets and both sides of the rim round to pixels independently.
        val minimumDisc =
            with(density) { (sideKeySize.roundToPx() * 3 + discRim.roundToPx() * 2).toDp() }
        // Reserve the same space on both sides, even when the timer and screen keys move below.
        val keyWidth = with(density) { sideKeySize.roundToPx().toDp() }
        val available = (maxWidth - minimumDisc) / 2 - keyWidth
        val narrow = available < 12.dp
        // In short windows the timer and screen keys can share the row above the wheel.
        val headerAux = heightLimit != null && (available < auxiliaryInset || heightLimit < 180.dp)
        val separateAux = headerAux || available < auxiliaryInset
        val inset = if (separateAux) minOf(available, 20.dp) else auxiliaryInset
        val diameter =
            if (narrow) minOf(maxWidth, 182.dp)
            else
                minOf(maxWidth - (keyWidth + inset) * 2, maxDisc, heightLimit ?: maxDisc)
                    .coerceAtLeast(minimumDisc)
        val reading = model.audio
        val showLevel = narrow || density.fontScale > 1.35f
        val navigating = website?.ready ?: enabled
        val press: (String) -> Unit = if (website != null) website::key else model::key
        // D-pad left and right must stay physical even under a right-to-left system locale.
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(
                    Modifier.widthIn(max = maxDisc + (sideKeySize + auxiliaryInset) * 2)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (narrow) DirectionDisc(diameter, navigating, press)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { destination() }
                        if (headerAux) AuxiliaryKeys(model, enabled) { open("sleep") }
                        HandsetGuide(tv = true)
                    }
                    if (narrow) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            VolumeKeys(model, volumeEnabled)
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            SideKeys(model, enabled, website, home) { open("picture") }
                        }
                    } else {
                        // Keep the 48 dp timer and screen targets clear of the disc's curved edge.
                        val height =
                            maxOf(
                                if (headerAux) minimumDisc else if (separateAux) 158.dp else 180.dp,
                                diameter,
                            )
                        Row(
                            Modifier.fillMaxWidth().height(height),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                Modifier.fillMaxHeight(),
                                verticalArrangement = Arrangement.SpaceBetween,
                            ) {
                                VolumeKeys(model, volumeEnabled)
                            }
                            Box(
                                Modifier.weight(1f).fillMaxHeight(),
                                contentAlignment = Alignment.Center,
                            ) {
                                VolumeMeter(
                                    reading,
                                    !showLevel,
                                    Modifier.align(Alignment.CenterStart).width(inset),
                                )
                                DirectionDisc(diameter, navigating, press)
                                if (!separateAux)
                                    Column(
                                        Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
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
                    if (separateAux && !headerAux)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AuxiliaryKeys(model, enabled) { open("sleep") }
                        }
                }
            }
            if (showLevel && reading?.level != null) Text(volumeText(reading))
            val timer = model.sleep.entry?.value
            if (enabled && timer != null && !timer.equals("Off", true))
                Text(stringResource(R.string.sleep_timer_status, sleepLabel(timer)))
        }
        val picture = picker == "picture"
        val option = if (picture) model.mode else model.sleep
        val menu = option.entry?.takeIf { it.enabled }
        if (picker.isNotEmpty() && enabled)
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
        modifier = Modifier.shortTapOnly(),
    ) {
        RemoteIcon(R.drawable.remote_home)
    }
    val mode = model.mode.entry
    RoundKey(
        stringResource(R.string.label_picture_mode) + (mode?.value?.let { " · $it" } ?: ""),
        enabled && mode?.enabled == true && mode.choices.isNotEmpty(),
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
private fun VolumeKeys(model: DeviceRemoteModel, enabled: Boolean) {
    for ((action, name, icon) in
        listOf(
            Triple("up", stringResource(R.string.label_volume_up), R.drawable.remote_louder),
            Triple("mute", stringResource(R.string.label_mute), R.drawable.remote_mute),
            Triple("down", stringResource(R.string.label_volume_down), R.drawable.remote_quieter),
        )) {
        val active = action == "mute" && model.audio?.muted == true
        RoundKey(
            name,
            enabled,
            { model.volume(action) },
            sideKeySize,
            modifier = if (model.tvControlsLocked) Modifier.shortTapOnly() else Modifier,
            fill = if (active) litFill else Color(0xFF34463C),
            hold = if (model.tvControlsLocked) null else RemoteAction.AUDIO,
        ) {
            RemoteIcon(icon, Color(0xFFE0F5E4))
            if (active) KeyCheck(Modifier.align(Alignment.BottomEnd).padding(6.dp).size(10.dp), litInk)
        }
    }
}

@Composable
private fun KeyCheck(modifier: Modifier, ink: Color) {
    Canvas(modifier) {
        val stroke = 2.dp.toPx()
        val center = Offset(size.width * .32f, size.height * .8f)
        drawLine(ink, Offset(0f, size.height * .5f), center, stroke)
        drawLine(ink, center, Offset(size.width, 0f), stroke)
    }
}

@Composable
private fun volumeText(reading: VolumeReading) =
    stringResource(
        if (reading.muted) R.string.muted_level_description else R.string.level_reading,
        reading.level ?: "—",
    )

@Composable
private fun VolumeMeter(reading: VolumeReading?, showNumber: Boolean, modifier: Modifier) {
    Column(
        modifier.fillMaxHeight().padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val level = reading?.level ?: return@Column
        Box(
            Modifier.weight(1f).width(6.dp).clip(CircleShape).background(Color(0xFF14251D)),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Spacer(
                Modifier.fillMaxWidth()
                    .fillMaxHeight((level.toFloat() / reading.maximum).coerceIn(0f, 1f))
                    .background(
                        if (reading.muted) Color(0xFF98A59E) else Color(0xFF5FD68A),
                        CircleShape,
                    )
            )
        }
        val description = volumeText(reading)
        if (showNumber)
            Text(
                level.toString(),
                Modifier.wrapContentWidth(unbounded = true).clearAndSetSemantics {
                    contentDescription = description
                },
                fontSize = 10.sp,
                lineHeight = 12.sp,
                color = litInk,
                fontFamily = FontFamily.Monospace,
            )
    }
}

@Composable
private fun AuxiliaryKeys(model: DeviceRemoteModel, enabled: Boolean, openTimer: () -> Unit) {
    val timer = model.sleep.entry
    RoundKey(
        stringResource(R.string.label_sleep_timer) +
            (timer?.value?.let { " · ${sleepLabel(it)}" } ?: ""),
        enabled && timer?.enabled == true && timer.choices.isNotEmpty(),
        openTimer,
        30.dp,
        modifier = Modifier.shortTapOnly(),
        fill = if (timer?.value?.equals("Off", true) == false) litFill else keyFill,
    ) {
        RemoteIcon(R.drawable.remote_sleep, size = 18.dp)
    }
    val screen = model.screenButton
    val fill =
        when {
            screen.failed -> Color(0xFF965000)
            screen.off -> Color(0xFFB32636)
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
        enabled && !screen.busy,
        model::screen,
        30.dp,
        fill = fill,
        checked = !screen.off,
    ) {
        RemoteIcon(R.drawable.remote_screen, size = 20.dp)
        if (screen.off) KeyCheck(Modifier.offset(y = (-1.5).dp).size(7.dp, 5.dp), keyInk)
    }
}

@Composable
internal fun DirectionDisc(diameter: Dp, enabled: Boolean, press: (String) -> Unit) {
    val bevel =
        Brush.linearGradient(listOf(Color(0xFF7A847C), Color(0xFF404A43), Color(0xFF303932)))
    Column(
        Modifier.size(diameter)
            .alpha(if (enabled) 1f else .35f)
            .shadow(3.dp, CircleShape)
            .background(Color(0xFF232A25), CircleShape)
            .padding(discRim)
            .clip(CircleShape)
            .background(Brush.linearGradient(listOf(Color(0xFF515B54), Color(0xFF39423C))))
            .border(1.dp, bevel, CircleShape),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Arrow(stringResource(R.string.label_up), 0f, enabled, Modifier.fillMaxWidth().weight(1f)) {
            press("up")
        }
        Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Arrow(
                stringResource(R.string.label_left),
                -90f,
                enabled,
                Modifier.weight(1f).fillMaxHeight(),
            ) {
                press("left")
            }
            OkKey(Modifier.fillMaxHeight().aspectRatio(1f), enabled, CircleShape) { press("ok") }
            Arrow(
                stringResource(R.string.label_right),
                90f,
                enabled,
                Modifier.weight(1f).fillMaxHeight(),
            ) {
                press("right")
            }
        }
        Arrow(
            stringResource(R.string.label_down),
            180f,
            enabled,
            Modifier.fillMaxWidth().weight(1f),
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
    click: () -> Unit,
) {
    Box(
        modifier
            .focusRing()
            .clickable(enabled = enabled, role = Role.Button, onClick = click)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        RemoteIcon(R.drawable.remote_chevron, Color(0xFFE0E5DB), 23.dp, rotation)
    }
}
