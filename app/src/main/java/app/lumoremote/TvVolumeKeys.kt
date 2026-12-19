/**
 * Lets the phone's volume buttons adjust the active TV while it shows a SmartCast app or cast,
 * including when the phone is locked with the screen off. RemoteMonitor owns the only instance and
 * calls [show] on the main thread after each playback check; the session exists only while a target
 * is shown. Android routes volume keys to an active remote-playback MediaSession, so the session
 * reports PLAYING whenever it is shown; SmartCast cannot report real app playback. The session needs
 * a registered callback, or Android drops its volume adjustments. Presses run on the volume worker
 * through RemoteBackend.volume, which follows the TV's saved volume route. Failures are dropped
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
    // Written on the main thread; read by the volume worker to drop presses for a replaced TV.
    @Volatile private var target: String? = null

    private val provider =
        object : VolumeProvider(VOLUME_CONTROL_RELATIVE, 100, 0) {
            override fun onAdjustVolume(direction: Int) = send(volumeKeyAction(direction))

            // Dragging the slider in Android's volume panel sets a level; move one step toward it.
            override fun onSetVolumeTo(volume: Int) = send(volumeStepAction(currentVolume, volume))
        }

    private fun send(action: String?) {
        val id = target ?: return
        if (action == null) return
        RemoteWorker.VOLUME.executor.execute { press(id, action) }
    }

    /** Main thread only. A null [id] releases the session and returns the buttons to the phone. */
    fun show(id: String?) {
        if (id == null) {
            target = null
            session?.release()
            session = null
            return
        }
        if (id == target && session != null) return
        target = id
        val active =
            session
                ?: MediaSession(app, "tv-volume").also {
                    // MediaSession drops volume adjustments unless a callback is registered.
                    it.setCallback(object : MediaSession.Callback() {}, main)
                    session = it
                }
        active.setPlaybackToRemote(provider)
        active.setPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build()
        )
        active.isActive = true
        RemoteWorker.VOLUME.executor.execute { refresh(id) }
    }

    private fun press(id: String, action: String) {
        if (target != id) return
        val backend = RemoteBackend.get(app)
        // A refused or failed press is not retried: repeating a volume step could overshoot.
        runCatching { backend.volume(id, action, tvLocked = false) }
        refresh(id)
    }

    private fun refresh(id: String) {
        val level =
            runCatching { RemoteBackend.get(app).tvRemoteVolume(id, tvLocked = false) }
                .getOrNull()
                ?.let { volumePanelLevel(it.reading) } ?: return
        main.post { if (target == id && session != null) provider.currentVolume = level }
    }
}
