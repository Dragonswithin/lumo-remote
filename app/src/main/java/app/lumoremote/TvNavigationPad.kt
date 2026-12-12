/**
 * Draws the handset's directional disc, volume meter and side keys on the UI thread. Values come
 * from device readback. Button actions and errors belong to the model. Nothing is persisted here.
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*

@Composable
internal fun TvNavigationPad(model: DeviceRemoteModel, enabled: Boolean, volumeEnabled: Boolean) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        var picker by remember(model.target, enabled) { mutableStateOf("") }
        val separateAux = maxWidth < 284.dp
        val reading = model.audio
        val muted = reading?.muted == true
        val side = 50.dp
        val diameter =
            minOf(196.dp, maxWidth * .52f, (maxWidth - 2 * side - 22.dp).coerceAtLeast(96.dp))
        val panelHeight = maxOf(174.dp, diameter)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().height(panelHeight + 7.dp)) {
                Column(
                    Modifier.align(Alignment.CenterStart).height(panelHeight),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    for ((action, name, icon) in
                        listOf(
                            Triple("up", "Volume up", R.drawable.remote_louder),
                            Triple("mute", "Mute", R.drawable.remote_mute),
                            Triple("down", "Volume down", R.drawable.remote_quieter),
                        )) {
                        RoundKey(
                            name,
                            volumeEnabled,
                            { model.volume(action) },
                            side,
                            if (action == "mute" && muted) litFill else Color(0xFF34463C),
                        ) {
                            RemoteIcon(icon, Color(0xFFE0F5E4))
                        }
                    }
                }
                reading?.level?.let { level ->
                    Column(
                        Modifier.align(Alignment.CenterStart)
                            .offset(x = side + 1.dp)
                            .width(18.dp)
                            .height(panelHeight),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.weight(1f)
                                .padding(top = 5.dp)
                                .width(6.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF14251D)),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            Spacer(
                                Modifier.fillMaxWidth()
                                    .fillMaxHeight(
                                        (level.toFloat() / reading.maximum).coerceIn(0f, 1f)
                                    )
                                    .background(
                                        if (muted) Color(0xFF66756B) else Color(0xFF5FD68A),
                                        CircleShape,
                                    )
                            )
                        }
                        Text(
                            level.toString(),
                            Modifier.semantics {
                                contentDescription =
                                    if (muted) "Volume $level, muted" else "Volume $level"
                            },
                            fontSize = 10.sp,
                            lineHeight = 12.sp,
                            color = litInk,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
                Box(Modifier.align(Alignment.Center)) {
                    DirectionDisc(diameter, enabled, model::key)
                }
                Column(
                    Modifier.align(Alignment.CenterEnd).height(panelHeight),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    RoundKey("Back", enabled, { model.key("back") }) {
                        RemoteIcon(R.drawable.remote_back)
                    }
                    RoundKey("Home", enabled, { model.key("home") }) {
                        RemoteIcon(R.drawable.remote_home)
                    }
                    val mode = model.mode
                    RoundKey(
                        "Picture mode" + (mode?.value?.let { " · $it" } ?: ""),
                        enabled && mode?.enabled == true && mode.choices.isNotEmpty(),
                        { picker = "picture" },
                    ) {
                        KeyLabel("PIC")
                    }
                }
                if (!separateAux) {
                    Column(
                        Modifier.align(Alignment.CenterEnd).padding(end = side).height(panelHeight),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        AuxiliaryKeys(model, enabled) { picker = "sleep" }
                    }
                }
            }
            if (separateAux)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AuxiliaryKeys(model, enabled) { picker = "sleep" }
                }
        }
        val picture = picker == "picture"
        val menu = if (picture) model.mode else model.sleep
        if (picker.isNotEmpty() && enabled && menu?.enabled == true)
            HandsetPicker(
                if (picture) "Picture modes" else "Sleep timer",
                menu.choices,
                menu.value,
                maxWidth,
                true,
                { picker = "" },
                {
                    if (picture) model.selectMode(it)
                    else model.changeSetting("timers", "sleep_timer", it)
                },
            ) {
                if (picture && it.endsWith("*")) it.dropLast(1) + " (modified)" else it
            }
    }
}

@Composable
private fun AuxiliaryKeys(model: DeviceRemoteModel, enabled: Boolean, openTimer: () -> Unit) {
    val timer = model.sleep
    RoundKey(
        "Sleep timer" + (timer?.value?.let { " · $it" } ?: ""),
        enabled && timer?.enabled == true && timer.choices.isNotEmpty(),
        openTimer,
        30.dp,
        if (timer?.value?.equals("Off", true) == false) litFill else keyFill,
    ) {
        RemoteIcon(R.drawable.remote_sleep, size = 18.dp)
    }
    RoundKey(
        if (model.blank) "Screen on" else "Screen off",
        enabled,
        model::screen,
        30.dp,
        if (model.blank) litFill else keyFill,
    ) {
        RemoteIcon(R.drawable.remote_screen, size = 18.dp)
    }
}

@Composable
private fun DirectionDisc(diameter: Dp, enabled: Boolean, press: (String) -> Unit) {
    val bevel =
        Brush.linearGradient(listOf(Color(0xFF7A847C), Color(0xFF404A43), Color(0xFF303932)))
    Column(
        Modifier.size(diameter)
            .alpha(if (enabled) 1f else .35f)
            .shadow(3.dp, CircleShape)
            .background(Color(0xFF232A25), CircleShape)
            .padding(3.dp)
            .clip(CircleShape)
            .background(Brush.linearGradient(listOf(Color(0xFF515B54), Color(0xFF39423C))))
            .border(1.dp, bevel, CircleShape),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Arrow("Up", 0f, enabled, Modifier.fillMaxWidth().weight(1f)) { press("up") }
        Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Arrow("Left", -90f, enabled, Modifier.weight(1f).fillMaxHeight()) { press("left") }
            ConsoleButton(
                { press("ok") },
                Modifier.fillMaxHeight().aspectRatio(1f),
                enabled,
                "OK",
                CircleShape,
                Color(0xFFFFB366),
            ) {
                KeyLabel("OK", color = Color(0xFF392616))
            }
            Arrow("Right", 90f, enabled, Modifier.weight(1f).fillMaxHeight()) { press("right") }
        }
        Arrow("Down", 180f, enabled, Modifier.fillMaxWidth().weight(1f)) { press("down") }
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
        modifier.clickable(enabled = enabled, role = Role.Button, onClick = click).semantics {
            contentDescription = name
        },
        contentAlignment = Alignment.Center,
    ) {
        RemoteIcon(R.drawable.remote_chevron, Color(0xFFE0E5DB), 23.dp, rotation)
    }
}
