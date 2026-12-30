/**
 * Asks about playback sound before Android's single-app picker and shows the active share in Lumo.
 * Main-thread callbacks resume the pending TV ID and consent step after recreation. A worker stores
 * the sound preference only. A denied permission leaves picture sharing available. A cancelled
 * picker or changed remote starts no service. No grant, app list or capture data is stored.
 */
package app.lumoremote

import android.Manifest.permission.RECORD_AUDIO
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import java.util.concurrent.Executor

internal class AppCastPicker(
    private val activity: ComponentActivity,
    private val worker: Executor,
    private val rosterLoaded: () -> Boolean,
    private val allowed: (String) -> RemoteDevice?,
) {
    private enum class Step { IDLE, LOADING, NOTICE, PERMISSION, SETTINGS, PICTURE, SOUND }

    private var step by mutableStateOf(Step.IDLE)
    private var choice by mutableStateOf<AppCastSoundChoice?>(null)
    private var target: String? = null

    private val result = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (step != Step.PICTURE && step != Step.SOUND) return@registerForActivityResult
        val tv = target?.let(allowed)
        val sound = step == Step.SOUND && granted()
        clear()
        val grant = it.data
        if (it.resultCode == Activity.RESULT_OK && grant != null) {
            if (tv != null && AppCastService.state.session == null) AppCastService.start(activity, tv.id, grant, sound)
            else unavailable()
        }
    }
    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (step == Step.PERMISSION) soundResult(it && granted())
    }
    private val settings = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (step == Step.SETTINGS) soundResult(granted())
    }

    fun restore(saved: Bundle?) {
        if (!appCastAvailable(Build.VERSION.SDK_INT)) return
        val pending = saved?.getString("appCastStep")
        step = Step.entries.find { it.name == pending } ?: Step.IDLE
        target = saved?.getString("appCastTarget")
        val restored = saved?.getString("appCastSound")
        if (restored != null) {
            choice = AppCastSoundChoice.read(restored)
            return
        }
        worker.execute {
            val savedChoice = activity.getSharedPreferences("setup", Context.MODE_PRIVATE)
                .getString("appCastSound", null)
            activity.runOnUiThread {
                if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                choice = AppCastSoundChoice.read(savedChoice)
                if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) resume()
            }
        }
    }

    fun save(out: Bundle) {
        if (!appCastAvailable(Build.VERSION.SDK_INT)) return
        out.putString("appCastStep", step.name)
        out.putString("appCastTarget", target)
        out.putString("appCastSound", choice?.name)
    }

    private fun rememberChoice(value: AppCastSoundChoice) {
        if (choice == value) return
        choice = value
        worker.execute {
            activity.getSharedPreferences("setup", Context.MODE_PRIVATE).edit { putString("appCastSound", value.name) }
        }
    }

    private fun granted() = activity.checkSelfPermission(RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun clear() {
        step = Step.IDLE
        target = null
    }

    // Never retain a projection grant while the roster reloads after process death.
    // Ask for a fresh share without claiming the user selected another remote.
    private fun unavailable() {
        val message = if (rosterLoaded()) R.string.issue_remote_changed else R.string.cast_app_unavailable
        AppCastService.state.problem = Guidance(message)
    }

    fun open(tv: RemoteDevice) {
        if (Build.VERSION.SDK_INT < APP_CAST_API) return
        if (step != Step.IDLE || AppCastService.state.session != null || allowed(tv.id) == null) return
        AppCastService.state.problem = null
        target = tv.id
        step = Step.LOADING
        resume()
    }

    fun resume() {
        if (step != Step.IDLE && step != Step.LOADING) return
        val current = choice?.reviewed(granted()) ?: return
        rememberChoice(current)
        if (step == Step.LOADING) {
            if (current.offerSound) step = Step.NOTICE else pick(false)
        }
    }

    private fun askForSound(openSettings: Boolean) {
        if (step != Step.NOTICE) return
        if (granted()) return soundResult(true)
        try {
            if (openSettings) {
                step = Step.SETTINGS
                val uri = "package:${activity.packageName}".toUri()
                settings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
            } else {
                step = Step.PERMISSION
                rememberChoice(AppCastSoundChoice.DENIED)
                permission.launch(RECORD_AUDIO)
            }
        } catch (_: RuntimeException) {
            soundResult(false)
        }
    }

    private fun soundResult(approved: Boolean) {
        rememberChoice(if (approved) AppCastSoundChoice.ENABLED else AppCastSoundChoice.DENIED)
        if (target == null) clear() else pick(approved)
    }

    private fun pick(soundConsent: Boolean) {
        if (Build.VERSION.SDK_INT < APP_CAST_API) return
        val tv = target?.let(allowed)
        if (tv == null || AppCastService.state.session != null) {
            clear()
            unavailable()
            return
        }
        step = if (soundConsent) Step.SOUND else Step.PICTURE
        val hint = if (soundConsent) R.string.cast_app_sound_request else R.string.cast_app_request
        try {
            val config = MediaProjectionConfig.Builder()
                .setSourceEnabled(MediaProjectionConfig.PROJECTION_SOURCE_APP, true)
                .setInitiallySelectedSource(MediaProjectionConfig.PROJECTION_SOURCE_APP)
                .setSourceEnabled(MediaProjectionConfig.PROJECTION_SOURCE_DISPLAY, false)
                .setSourceEnabled(MediaProjectionConfig.PROJECTION_SOURCE_APP_CONTENT, false)
                .setAudioRequested(soundConsent)
                .setRequesterHint(activity.getString(hint, tv.model))
                .build()
            val manager = checkNotNull(activity.getSystemService(MediaProjectionManager::class.java))
            result.launch(manager.createScreenCaptureIntent(config))
        } catch (_: RuntimeException) {
            clear()
            AppCastService.state.problem = Guidance(R.string.cast_app_unavailable)
        }
    }

    @Composable
    fun SoundPreference() {
        if (!appCastAvailable(Build.VERSION.SDK_INT)) return
        val current = choice ?: return
        val sharing = AppCastService.state.session != null
        PreferenceSwitch(
            stringResource(R.string.cast_app_sound_setting),
            stringResource(if (sharing) R.string.cast_app_sound_busy else R.string.cast_app_sound_detail),
            current.offerSound,
            enabled = !sharing && step == Step.IDLE,
        ) { enabled ->
            if (enabled) step = Step.NOTICE else rememberChoice(AppCastSoundChoice.DISABLED)
        }
    }

    @Composable
    fun SoundNotice() {
        if (step != Step.NOTICE) return
        val current = choice ?: return
        val openSettings = remember(current) {
            current.needsSettings(granted(), activity.shouldShowRequestPermissionRationale(RECORD_AUDIO))
        }
        AlertDialog(
            onDismissRequest = ::clear,
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text(stringResource(R.string.cast_app_sound_title)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(stringResource(R.string.cast_app_sound_notice))
                    Text(stringResource(R.string.cast_app_sound_privacy))
                    Text(stringResource(R.string.cast_app_sound_permission))
                    if (target != null) Text(stringResource(R.string.cast_app_sound_opt_out))
                    if (openSettings) Text(stringResource(R.string.cast_app_sound_settings_help))
                }
            },
            confirmButton = {
                TextButton(onClick = { askForSound(openSettings) }) {
                    val label = if (openSettings) R.string.label_open_app_settings else R.string.cast_app_sound_yes
                    Text(stringResource(label))
                }
            },
            dismissButton = {
                TextButton(onClick = ::clear) { Text(stringResource(R.string.label_cancel)) }
                if (target != null) {
                    TextButton(onClick = {
                        if (step != Step.NOTICE) return@TextButton
                        rememberChoice(AppCastSoundChoice.DISABLED)
                        pick(false)
                    }) { Text(stringResource(R.string.cast_app_picture_only)) }
                }
            },
        )
    }
}

@Composable
internal fun AppCastPanel() {
    val state = AppCastService.state
    val request = state.session
    val reason = state.problem
    if (request == null && reason == null) return
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().background(panelFill).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ShortcutBadge(ShortcutKind.CAST)
        if (request != null) {
            Text(stringResource(request.detail), Modifier.weight(1f), color = keyInk)
            SettingsButton(stringResource(R.string.cast_app_stop), { AppCastService.stop(context) })
        } else if (reason != null) {
            StatusMessage(reason.text(), Modifier.weight(1f))
            SettingsButton(stringResource(R.string.label_dismiss), { state.problem = null })
        }
    }
}
