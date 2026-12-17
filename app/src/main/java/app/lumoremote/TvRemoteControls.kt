/**
 * Lays out the TV remote, SmartCast playback row, pins and input picker on the UI thread. While a
 * TV page is cast, the arrows, Back and the keyboard drive that page, and the source shows its name
 * and opens the page options. Input buttons distinguish switching alone from changing UHD.
 * Focus and popovers are transient. The model sends commands and reports errors. No I/O or persistence.
 */
package app.lumoremote

import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
    tv: RemoteDevice,
    shell: RemoteShellModel,
    route: VolumeRoute,
    showChannels: Boolean,
    hasSoundbar: Boolean,
    layout: HandsetLayout,
    web: WebsiteActions,
    website: TvPageControls?,
) {
    val enabled = !model.tvControlsLocked
    val appsAvailable = shell.appsAvailable(tv)
    val state = model.tv.takeIf { enabled }
    val keyboard = website?.display?.keyboard ?: model.keyboard
    val typing = website?.display?.ready ?: enabled
    val navigationPad =
        @Composable {
            TvNavigationPad(
                model,
                enabled,
                enabled || route.output != VolumeOutput.TV,
                layout.padHeight,
                website?.display,
                home = { model.home(tv) },
            ) {
                if (hasSoundbar) VolumeDestination(route, enabled)
            }
        }
    val apps =
        @Composable {
            PinnedKeys(
                model,
                state,
                enabled && appsAvailable,
                shell.artworkVersion,
                web,
                website,
            )
        }
    val columnSpacing = Arrangement.spacedBy(layout.gap)
    if (layout.split) {
        Row(horizontalArrangement = Arrangement.spacedBy(layout.columnGap)) {
            Column(Modifier.weight(1f), verticalArrangement = columnSpacing) {
                TvSource(model, state, enabled, website, appsAvailable)
                if (website != null) PageFocusKeys(website.display)
                if (model.showPlayback) PlaybackControls(model)
                KeyboardRow(keyboard, typing)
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
            TvSource(model, state, enabled, website, appsAvailable)
            if (website != null) PageFocusKeys(website.display)
            apps()
            MenuKeys(model, enabled)
            navigationPad()
            if (showChannels) ChannelControls(model, enabled)
            HorizontalDivider(color = Color(0xFF566058))
            KeyboardRow(keyboard, typing)
            if (model.showPlayback) {
                HorizontalDivider(color = Color(0xFF566058))
                PlaybackControls(model)
            }
        }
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
            website == null ->
                if (state?.smartCast == true) state.appName else state?.selected?.label
            website.display.ready -> website.title
            else -> stringResource(R.string.cast_loading)
        }
    var showInputs by remember(model.target, enabled) { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f).padding(end = 10.dp)) {
                InputDisplay(
                    source,
                    website != null || enabled && !model.changingInput && hasInputs,
                    RemoteAction.TV_INPUT,
                ) {
                    // A cast page may have no pin, so its name always opens the page options.
                    if (website != null) website.options()
                    else showInputs = true
                }
            }
            PowerKey(model, tv = true)
        }
        if (showInputs && enabled && state != null && hasInputs) {
            val options = state.handsetOptions(model.inputOptions, appsAvailable)
            HandsetPicker(
                stringResource(R.string.label_tv_inputs),
                options,
                options.find { it.selected },
                maxWidth,
                false,
                { showInputs = false },
                { model.selectInput(it.id, it.uhd, it.wallpaper) },
                model::loadInputOptions,
                group = { it.id },
                guidance =
                    if (options.any { it.uhd != null })
                        stringResource(R.string.uhd_no_signal)
                    else null,
                label = { option ->
                    when {
                        option.readOnlyUhd == UhdColor.ON -> stringResource(R.string.input_keeps_on, option.label)
                        option.readOnlyUhd == UhdColor.OFF -> stringResource(R.string.input_keeps_off, option.label)
                        option.uhd == UhdColor.ON -> stringResource(R.string.input_uhd_on, option.label)
                        option.uhd == UhdColor.OFF -> stringResource(R.string.input_uhd_off, option.label)
                        else -> option.label
                    }
                },
            )
        }
    }
    StatusMessage(model.inputResult)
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
private fun MenuKeys(model: DeviceRemoteModel, enabled: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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

@Composable
private fun VolumeDestination(route: VolumeRoute, enabled: Boolean) {
    val navigate = LocalRemoteNavigation.current
    val output =
        if (!enabled && route.output == VolumeOutput.BOTH) VolumeOutput.SOUNDBAR else route.output
    val label = stringResource(output.label)
    val description =
        stringResource(R.string.volume_route, label) +
            if (route.sync && enabled) stringResource(R.string.sync_active) else ""
    Box(
        Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .focusRing()
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.volume_controls_hint),
                onClick = { navigate(RemoteAction.VOLUME.route) },
            )
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            Modifier.clearAndSetSemantics {}
                .background(litFill, keyShape)
                .padding(horizontal = 8.dp, vertical = 5.dp),
            color = litInk,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KeyboardRow(keyboard: RemoteTyping, enabled: Boolean, onClosed: (() -> Unit)? = null) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(requester) { if (onClosed != null) requester.requestFocus() }
    val resources = LocalResources.current
    var focused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val imeVisible = WindowInsets.isImeVisible
    var sawKeyboard by remember { mutableStateOf(false) }
    // Android can cancel a pending IME show without ever reporting visible insets. Intercept Back
    // only during that gap. Once visible, the keyboard handles Back and its own predictive
    // animation.
    if (focused && !imeVisible) {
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
    }
    SideEffect {
        if (focused && (!enabled || sawKeyboard && !imeVisible)) focus.clearFocus()
        sawKeyboard = focused && imeVisible
    }
    if (focused) SettingsNote(stringResource(R.string.keyboard_hint))
    StatusMessage(keyboard.problem?.text().orEmpty())
    Row(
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
                    if (focused && !it.isFocused) {
                        keyboard.finish()
                        onClosed?.invoke()
                    }
                    focused = it.isFocused
                }
                .onPreviewKeyEvent {
                    if (
                        it.key == Key.Backspace &&
                            it.type == KeyEventType.KeyDown &&
                            keyboard.text.isEmpty()
                    ) {
                        keyboard.erase()
                        true
                    } else false
                },
            enabled = enabled,
            singleLine = true,
            textStyle = TextStyle(color = keyInk, fontSize = 16.sp),
            keyboardOptions =
                KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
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
                        LargeKeyLabel(stringResource(R.string.label_keyboard))
                    }
            },
        )
        ConsoleButton(
            keyboard::erase,
            Modifier.size(52.dp, 48.dp),
            enabled,
            stringResource(R.string.label_backspace_on_the_tv),
        ) {
            RemoteIcon(R.drawable.remote_erase)
        }
    }
}
