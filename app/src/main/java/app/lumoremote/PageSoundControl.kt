/**
 * Offers playback sharing on explicit request in the page options. Permission flows run on
 * the main thread. No persistence or media capture here. Cancellation leaves video running.
 */
package app.lumoremote

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

@Composable
internal fun PageSoundControl(sound: PageSound?) {
    if (sound == null) {
        SettingsNote(stringResource(R.string.cast_sound_unavailable))
        return
    }
    key(sound) { SoundControls(sound) }
}

@Composable
private fun SoundControls(sound: PageSound) {
    val context = LocalContext.current
    val permission = Manifest.permission.RECORD_AUDIO
    val prompt = stringResource(R.string.cast_audio)
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        sound.permission(if (result.resultCode == Activity.RESULT_OK) result.data else null)
    }

    fun requestPlayback() {
        if (sound.state != SoundState.REQUESTING) return
        try {
            val manager = checkNotNull(context.getSystemService(MediaProjectionManager::class.java))
            val config = MediaProjectionConfig.Builder()
                .setSourceEnabled(MediaProjectionConfig.PROJECTION_SOURCE_APP, true)
                .setSourceEnabled(MediaProjectionConfig.PROJECTION_SOURCE_DISPLAY, false)
                .setSourceEnabled(MediaProjectionConfig.PROJECTION_SOURCE_APP_CONTENT, false)
                .setInitiallySelectedSource(MediaProjectionConfig.PROJECTION_SOURCE_APP)
                .setAudioRequested(true)
                .setRequesterHint(prompt)
                .build()
            consent.launch(manager.createScreenCaptureIntent(config))
        } catch (_: RuntimeException) {
            sound.stop(failed = true)
        }
    }

    val record = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) requestPlayback() else sound.permission(null)
    }
    val sharing = sound.state == SoundState.STARTING || sound.state == SoundState.ON
    if (sharing) {
        SettingsNote(stringResource(R.string.cast_sound_sharing))
        SettingsButton(stringResource(R.string.cast_sound_stop), { sound.stop() }, Modifier.fillMaxWidth())
    } else {
        SettingsNote(stringResource(R.string.cast_sound_hint))
        if (sound.state == SoundState.DECLINED) StatusMessage(stringResource(R.string.cast_sound_denied))
        if (sound.state == SoundState.FAILED) StatusMessage(stringResource(R.string.cast_sound_error))
        SettingsButton(
            stringResource(R.string.cast_sound_start),
            {
                if (sound.ask()) {
                    if (context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) requestPlayback()
                    else record.launch(permission)
                }
            },
            Modifier.fillMaxWidth(),
            enabled = sound.state != SoundState.REQUESTING,
        )
    }
}
