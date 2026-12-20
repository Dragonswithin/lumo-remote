/**
 * Lets the phone's volume buttons adjust the active TV while it shows a SmartCast app or cast,
 * including when the phone is locked with the screen off. RemoteMonitor owns the only instance and
 * calls [show] on the main thread after each playback check; the session exists only while a target
 * is shown. Android routes volume keys to an active remote-playback MediaSession, so the session
 * reports PLAYING whenever it is shown; SmartCast cannot report real app playback. The session needs
 * a registered callback, or Android drops its volume adjustments. Presses run on the volume worker
 * through PhoneVolume. Panel reads run independently and coalesce after bursts. Failures are dropped
 * without logging; the next press or check retries. Nothing is persisted.
 */
package app.lumoremote

import android.content.Context
import android.media.AudioManager
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper

/** The phone's buttons follow the TV only while it is on and showing a SmartCast app or cast. */
internal fun volumeKeysApply(power: DevicePower, inputs: List<TvInput>) =
    power == DevicePower.ON && inputs.singleOrNull { it.selected }?.smartCast == true

/** Maps Android's volume direction to a remote volume action, or null to ignore it. */
internal fun volumeKeyAction(direction: Int) =
    when (direction) {
        AudioManager.ADJUST_RAISE -> "up"
        AudioManager.ADJUST_LOWER -> "down"
        AudioManager.ADJUST_TOGGLE_MUTE -> "mute"
        else -> null
    }

/** Turns a requested panel level into one step toward it, or null at the current level. */
internal fun volumeStepAction(current: Int, requested: Int) =
    when {
        requested > current -> "up"
        requested < current -> "down"
        else -> null
    }

/** Scales a device reading to the session's fixed 0–100 range for Android's volume panel. */
internal fun volumePanelLevel(reading: VolumeReading): Int? =
    reading.level?.let { (it.coerceIn(0, reading.maximum) * 100 + reading.maximum / 2) / reading.maximum }

internal class TvVolumeKeys(context: Context) {
    // Only the application context: the monitor keeps this owner for the life of the process.
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var session: MediaSession? = null
    private var target: PhoneVolumeTarget? = null
    private var provider: VolumeProvider? = null
    private val panel = VolumePanel(
        RemoteWorker.VOLUME.executor,
        RemoteWorker.READ.executor,
        app.mainExecutor,
        { RemoteBackend.get(app).phoneVolume },
    ) { level -> provider?.currentVolume = level }

    private fun newProvider() = object : VolumeProvider(VOLUME_CONTROL_RELATIVE, 100, 0) {
        private fun send(action: String?) {
            main.post { if (provider === this) panel.send(action) }
        }

        override fun onAdjustVolume(direction: Int) = send(volumeKeyAction(direction))

        override fun onSetVolumeTo(volume: Int) = send(volumeStepAction(currentVolume, volume))
    }

    /** Main thread only. A missing or changed route retires its provider and every in-flight reply. */
    fun show(selected: PhoneVolumeTarget?) {
        panel.show(selected)
        if (selected == target) return
        target = selected
        provider = null
        session?.release()
        session = null
        if (selected == null) return
        val active = MediaSession(app, "tv-volume")
        active.setCallback(object : MediaSession.Callback() {}, main)
        active.setPlaybackToRemote(newProvider().also { provider = it })
        active.setPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build()
        )
        active.isActive = true
        session = active
    }
}
