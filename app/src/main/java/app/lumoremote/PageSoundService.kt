/**
 * Owns a foreground service only during user-approved page audio. Handoff, projection lifecycle
 * and notification actions run on main. An isolated worker processes playback samples. Permission
 * results and session state never go to disk. Stale grants, revocation and capture errors stop audio.
 */
package app.lumoremote

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.Executors

internal enum class SoundState { OFF, REQUESTING, STARTING, ON, DECLINED, FAILED }

internal class PageSound(private val app: Application, private val track: CastAudio) {
    var state by mutableStateOf(SoundState.OFF)
        private set

    private var closed = false

    fun ask(): Boolean {
        if (closed || state in listOf(SoundState.REQUESTING, SoundState.STARTING, SoundState.ON)) return false
        state = SoundState.REQUESTING
        return true
    }

    fun permission(grant: Intent?) {
        if (closed || state != SoundState.REQUESTING) return
        if (grant == null) {
            state = SoundState.DECLINED
            return
        }
        state = SoundState.STARTING
        val source = track.begin()
        try {
            PageSoundService.start(app, this, source, grant)
        } catch (_: RuntimeException) {
            stop(failed = true)
        }
    }

    fun started() {
        if (!closed && state == SoundState.STARTING) state = SoundState.ON
    }

    fun stop(failed: Boolean = false) {
        track.stop()
        PageSoundService.end(app, this)
        state = if (failed) SoundState.FAILED else SoundState.OFF
    }

    fun close() {
        closed = true
        stop()
    }
}

class PageSoundService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var session: Capture? = null
    private var projection: MediaProjection? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val next = requested
        if (intent == null || next == null || next.id != intent.getIntExtra(ID, -1)) {
            if (session == null) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (intent.action == STOP) {
            next.owner.stop()
            return START_NOT_STICKY
        }
        try {
            session = next
            notifyCapture(next.id)
            val grant = checkNotNull(intent.getParcelableExtra(GRANT, Intent::class.java))
            intent.removeExtra(GRANT)
            val manager = checkNotNull(getSystemService(MediaProjectionManager::class.java))
            val current = checkNotNull(manager.getMediaProjection(Activity.RESULT_OK, grant))
            projection = current
            current.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    if (requested === next) next.owner.stop()
                }
            }, main)
            worker.execute {
                val result = runCatching {
                    PageAudioCapture(applicationContext, next.source).run(current) {
                        main.post { if (requested === next) next.owner.started() }
                    }
                }
                main.post { if (requested === next) next.owner.stop(failed = result.isFailure) }
            }
        } catch (_: RuntimeException) {
            next.owner.stop(failed = true)
        }
        return START_NOT_STICKY
    }

    private fun notifyCapture(id: Int) {
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.cast_audio), NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(
            this,
            id,
            Intent(this, PageSoundService::class.java).setAction(STOP).putExtra(ID, id),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.cast_sound_sharing))
            .setSmallIcon(R.drawable.ic_monitor)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(Notification.Action.Builder(null, getString(R.string.cast_sound_stop), stop).build())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
        startForeground(2, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    }

    override fun onDestroy() {
        val active = session
        session = null
        if (active != null && requested === active) active.owner.stop()
        runCatching { projection?.stop() }
        projection = null
        worker.shutdown()
        super.onDestroy()
    }

    private class Capture(val id: Int, val owner: PageSound, val source: CastAudio.Source)

    companion object {
        private const val CHANNEL = "page_sound"
        private const val STOP = "app.lumoremote.STOP_PAGE_AUDIO"
        private const val ID = "session"
        private const val GRANT = "grant"
        // Main-thread only. This handoff contains no Activity, website, pairing or permission data.
        private var requested: Capture? = null
        private var sequence = 0

        internal fun start(context: Context, owner: PageSound, source: CastAudio.Source, grant: Intent) {
            check(requested == null)
            val capture = Capture(++sequence, owner, source)
            requested = capture
            val intent = Intent(context, PageSoundService::class.java)
                .putExtra(ID, capture.id)
                .putExtra(GRANT, grant)
            checkNotNull(context.startForegroundService(intent))
        }

        internal fun end(context: Context, owner: PageSound) {
            if (requested?.owner !== owner) return
            requested = null
            context.stopService(Intent(context, PageSoundService::class.java))
        }
    }
}
