/**
 * Lays out the TV remote, pins and input picker on the UI thread. In one column the whole playback
 * section follows the keyboard. While casting a page, the arrows, Back and keyboard drive it. The source
 * shows its name and opens its options. The display includes the HDMI signal or presented Hub app. While the user
 * edits shortcut buttons, the other keys are off and the edit bar covers the input display.
 * Only a supporting TV can offer the touchpad. A desktop takes over typing only on confirmation.
 * Focus and popovers are transient. The model sends commands and reports errors. No I/O or persistence.
 */
package app.lumoremote

import android.os.Build
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LifecycleResumeEffect

@get:Composable
internal val DevicePower.tvControlsNotice: String?
    get() =
        when (this) {
            DevicePower.ON -> null
            DevicePower.OFF -> stringResource(R.string.tv_off)
            DevicePower.UNKNOWN -> stringResource(R.string.tv_unavailable)
        }

@Composable
internal fun TvRemoteControls(
    model: DeviceRemoteModel,
    pins: RemotePinsModel,
    tv: RemoteDevice,
    shell: RemoteShellModel,
    route: VolumeRoute,
    showChannels: Boolean,
    layout: HandsetLayout,
    web: WebsiteActions,
    website: TvPageControls?,
) {
    val answering = !model.tvControlsLocked
    val enabled = answering && !pins.editing
    val appsAvailable = shell.appsAvailable(tv)
    val watch = answering && appsAvailable && LocalLumoTv.current && pins.buttons.pins.any { isLumoAppId(it.app) }
    LifecycleStartEffect(pins, tv.id, watch) {
        if (watch) pins.watchButtons(tv.id)
        onStopOrDispose { if (watch) pins.stopReadingApps(keepReport = true) }
    }
    val state = model.tv.takeIf { answering }
    val keyboard = website?.display?.keyboard ?: model.keyboard
    val typing = !pins.editing && (website?.display?.ready ?: enabled)
    val pointer = model.pointer.takeIf { it.supported && enabled && website == null }
    val desktop = model.desktop.takeIf { website == null && (LocalLumoTv.current || pointer != null) }
    val pad = pointer?.takeIf { it.open }
    if (pointer == null && model.pointer.open) SideEffect { model.pointer.close() }
    BackHandler(enabled = pad != null) { model.pointer.close() }
    val navigationPad =
        @Composable {
            TvNavigationPad(
                model,
                enabled,
                route,
                layout.padHeight,
                website?.display,
                pad,
                home = { model.home(tv) },
            )
        }
    val apps =
        @Composable {
            PinnedKeys(
                pins,
                model,
                tv,
                state,
                answering && appsAvailable,
                web,
                website,
            )
        }
    val source =
        @Composable {
            Box {
                Box(if (pins.editing) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier) {
                    TvSource(model, state, enabled, website, appsAvailable)
                }
                if (pins.editing) PinEditBar(pins, Modifier.matchParentSize())
            }
        }
    val playback =
        @Composable {
            Box(if (pins.editing) Modifier.switchedOff() else Modifier) { PlaybackControls(model, layout.split) }
        }
    val columnSpacing = Arrangement.spacedBy(layout.gap)
    if (layout.split) {
        SidesRow(horizontalArrangement = Arrangement.spacedBy(layout.columnGap)) {
            Column(Modifier.weight(1f), verticalArrangement = columnSpacing) {
                source()
                if (website != null) PageFocusKeys(website.display)
                if (model.showPlayback) playback()
                KeyboardRow(keyboard, typing, pointer, desktop)
                apps()
            }
            Column(Modifier.width(layout.navigationWidth), verticalArrangement = columnSpacing) {
                navigationPad()
                MenuKeys(model, enabled)
                if (showChannels) ChannelControls(model, enabled)
            }
        }
    } else {
        Column(Modifier.fillMaxWidth(), verticalArrangement = columnSpacing) {
            source()
            if (website != null) PageFocusKeys(website.display)
            apps()
            MenuKeys(model, enabled)
            navigationPad()
            if (showChannels) ChannelControls(model, enabled)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            KeyboardRow(keyboard, typing, pointer, desktop)
            if (model.showPlayback) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                playback()
            }
        }
    }
}

/** Dims a section and keeps every touch from its controls. */
private fun Modifier.switchedOff() =
    alpha(.35f).clearAndSetSemantics {}.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }

@Composable
private fun PageFocusKeys(display: TvPageDisplay) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        RemoteKey(stringResource(R.string.cast_previous), Modifier.weight(1f), enabled = display.ready) {
            display.key("shift-tab")
        }
        RemoteKey(stringResource(R.string.cast_next), Modifier.weight(1f), enabled = display.ready) {
            display.key("tab")
        }
    }
}

@Composable
private fun TvSource(
    model: DeviceRemoteModel,
    state: TvState?,
    enabled: Boolean,
    website: TvPageControls?,
    appsAvailable: Boolean,
) {
    val hasInputs = state?.hasInputs == true
    val source =
        when {
            website == null -> state?.sourceLabel
            website.display.ready -> website.title
            else -> stringResource(R.string.cast_loading)
        }
    var showInputs by remember(model.target, enabled) { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        SidesRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                InputDisplay(
                    source,
                    website != null || enabled && !model.changingInput && hasInputs,
                    RemoteAction.TV_INPUT,
                    signal = if (website == null && enabled) model.inputSignal else null,
                ) {
                    // A cast page may have no pin, so its name always opens the page options.
                    if (website != null) website.options()
                    else showInputs = true
                }
            }
            PowerKey(model, tv = true)
        }
        if (showInputs && enabled && state != null && hasInputs) {
            val options = state.handsetOptions(appsAvailable)
            val notice = if (LocalTvBluetooth.current) stringResource(R.string.bluetooth_needs_wifi) else null
            HandsetPicker(
                stringResource(R.string.label_tv_inputs),
                options,
                options.find { it.selected },
                maxWidth,
                false,
                { showInputs = false },
                { model.selectInput(it.id, it.wallpaper) },
                model::loadInputOptions,
                group = { it.id },
                disabledReason = { if (it.wallpaper) notice else null },
                label = { it.label },
            )
        }
    }
    StatusMessage(model.inputResult)
    if (model.eco.shown && model.power == DevicePower.ON) EcoModeWarning(model)
    if (model.failedPower != null)
        AlertDialog(
            onDismissRequest = model::dismissPowerNotice,
            title = { Text(stringResource(R.string.label_tv_unreachable)) },
            text = {
                Text(
                    if (model.failedPower == DevicePower.ON)
                        stringResource(R.string.power_on_manually)
                    else stringResource(R.string.power_off_uncertain)
                )
            },
            confirmButton = {
                TextButton(onClick = model::dismissPowerNotice) {
                    Text(stringResource(R.string.label_ok))
                }
            },
        )
}

@Composable
private fun EcoModeWarning(model: DeviceRemoteModel) {
    val eco = model.eco
    AlertDialog(
        onDismissRequest = eco::dismiss,
        title = { Text(stringResource(if (eco.on) R.string.eco_warning_title else R.string.eco_off_title)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(if (eco.on) R.string.eco_warning else R.string.eco_off))
                if (eco.changeable)
                    PreferenceSwitch(
                        stringResource(R.string.eco_mode),
                        stringResource(R.string.eco_mode_detail),
                        eco.on,
                        !eco.changing,
                        model::changeEcoMode,
                    )
                if (eco.failed) StatusMessage(stringResource(R.string.eco_change_failed))
            }
        },
        confirmButton = {
            TextButton(onClick = eco::confirm, enabled = !eco.changing) {
                Text(stringResource(R.string.eco_turn_off_tv))
            }
        },
        dismissButton = { TextButton(onClick = eco::dismiss) { Text(stringResource(R.string.label_cancel)) } },
    )
}

@Composable
private fun MenuKeys(model: DeviceRemoteModel, enabled: Boolean) {
    SidesRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((key, label, hold) in
            listOf(
                Triple("menu", R.string.key_menu, RemoteAction.TV_MENU),
                Triple("exit", R.string.key_exit, null),
                Triple("info", R.string.key_info, null),
            )) {
            RemoteKey(
                stringResource(label),
                Modifier.weight(1f).then(if (key == "info") Modifier.shortTapOnly() else Modifier),
                enabled = enabled,
                hold = hold,
                largeLabel = true,
            ) {
                model.key(key)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KeyboardRow(
    keyboard: RemoteTyping,
    enabled: Boolean,
    pointer: PointerModel? = null,
    desktop: DesktopKeyboard? = null,
    onClosed: (() -> Unit)? = null,
) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(requester) { if (onClosed != null) requester.requestFocus() }
    val resources = LocalResources.current
    var focused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val imeVisible = WindowInsets.isImeVisible
    val controller = LocalSoftwareKeyboardController.current
    val waiting = desktop != null && !desktop.ordinary
    if (desktop != null) LifecycleResumeEffect(desktop) {
        if (focused && !desktop.showing) desktop.focus(true)
        onPauseOrDispose {
            if (focused && !desktop.showing) {
                desktop.focus(false)
                focus.clearFocus()
            }
        }
    }
    LaunchedEffect(focused, desktop, waiting) {
        if (focused && desktop != null && !waiting) controller?.show()
    }
    var sawKeyboard by remember { mutableStateOf(false) }
    // Android can cancel a pending IME show without ever reporting visible insets. Intercept Back
    // only during that gap. Once visible, the keyboard handles Back and its own predictive
    // animation. Android before 13 has no back dispatcher, so the activity's handler does it.
    if (focused && !imeVisible) {
        if (Build.VERSION.SDK_INT >= 33) {
            val view = LocalView.current
            DisposableEffect(view, focus) {
                val dispatcher = view.findOnBackInvokedDispatcher()
                val callback = OnBackInvokedCallback { focus.clearFocus() }
                dispatcher?.registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                    callback,
                )
                onDispose { dispatcher?.unregisterOnBackInvokedCallback(callback) }
            }
        } else BackHandler { focus.clearFocus() }
    }
    SideEffect {
        if (focused && (!enabled || sawKeyboard && !imeVisible)) focus.clearFocus()
        sawKeyboard = focused && imeVisible
    }
    if (focused && !keyboard.needsSend) {
        val hint = if (keyboard.replacesField) R.string.keyboard_field_hint else R.string.keyboard_hint
        SettingsNote(stringResource(hint))
    }
    StatusMessage(keyboard.problem?.text().orEmpty())
    SidesRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            keyboard.text,
            keyboard::edit,
            Modifier.weight(1f)
                .alpha(if (enabled) 1f else .35f)
                .keyFace(if (focused) litFill else keyFill)
                .heightIn(min = 48.dp)
                .semantics {
                    if (focused)
                        contentDescription = resources.getString(R.string.label_type_on_the_tv)
                }
                .focusRequester(requester)
                .onFocusChanged {
                    if (!focused && it.isFocused) desktop?.focus(true)
                    if (focused && !it.isFocused) {
                        keyboard.finish()
                        if (desktop?.showing == false) desktop.focus(false)
                        onClosed?.invoke()
                    }
                    focused = it.isFocused
                }
                .onPreviewKeyEvent {
                    if (
                        it.key == Key.Backspace &&
                            it.type == KeyEventType.KeyDown &&
                            keyboard.text.isEmpty() && !waiting
                    ) {
                        keyboard.erase()
                        true
                    } else false
                },
            enabled = enabled,
            readOnly = waiting,
            singleLine = true,
            textStyle = TextStyle(color = keyInk, fontSize = 16.sp),
            keyboardOptions =
                KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onDone = {
                keyboard.done()
                focus.clearFocus()
            }),
            trailingIcon = if (keyboard.needsSend) {
                {
                    TextButton(
                        onClick = keyboard::sendRemaining,
                        enabled = enabled && !waiting && keyboard.text.isNotEmpty(),
                    ) {
                        Text(stringResource(R.string.typing_send))
                    }
                }
            } else null,
            colors =
                OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = litInk,
                    unfocusedBorderColor = Color.Transparent,
                    disabledBorderColor = Color.Transparent,
                ),
            placeholder = {
                if (!focused)
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement =
                            Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                    ) {
                        RemoteIcon(R.drawable.remote_keyboard, size = 17.dp)
                        val label = stringResource(R.string.label_keyboard)
                        if (pointer == null) LargeKeyLabel(label)
                        else Text(
                            label,
                            Modifier.heightIn(max = 24.dp),
                            color = keyInk,
                            autoSize = TextAutoSize.StepBased(6.sp, 20.sp, 1.sp),
                            maxLines = 1,
                            style = keyLabelStyle().copy(lineHeight = 1.15.em),
                        )
                    }
            },
        )
        if (pointer != null)
            TouchpadToggle(pointer.open, enabled = !pointer.closing) {
                focus.clearFocus()
                pointer.toggle()
            }
        ConsoleButton(
            keyboard::erase,
            Modifier.size(52.dp, 48.dp),
            enabled && keyboard.canErase && !(focused && waiting),
            stringResource(R.string.label_backspace_on_the_tv),
        ) {
            RemoteIcon(R.drawable.remote_erase)
        }
    }
}
