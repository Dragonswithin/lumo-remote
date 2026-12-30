/**
 * Owns a single user-approved Android media projection while the chosen app is in front.
 * Service callbacks and notifications run on main. Receiver validation, control, video, optional
 * playback capture and Opus encoding run on dedicated workers. Sound starts after video confirmation.
 * An audio failure leaves the picture running. Stop or revocation invalidates all work.
 * Nothing is recorded or persisted. A killed service cannot restart with a previous grant.
 * Only [AppCastPicker] starts it, on Android 17 or newer. An earlier version stops it at once.
 */
package app.lumoremote

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast

class AppCastService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var running: AppCastSession? = null
    private var projection: MediaProjection? = null
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            running?.let { end(it) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val request = state.session
        if (Build.VERSION.SDK_INT < APP_CAST_API) {
            request?.let { state.finish(it) }
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (request == null || intent == null || request.ticket != intent.getIntExtra(TICKET, 0)) {
            if (running == null) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (intent.action == STOP) {
            end(request)
            return START_NOT_STICKY
        }
        if (running != null) return START_NOT_STICKY
        running = request
        try {
            val grant = checkNotNull(intent.getParcelableExtra(GRANT, Intent::class.java))
            intent.removeExtra(GRANT)
            check(localAccess())
            val notifications = getSystemService(NotificationManager::class.java)
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.cast_app), NotificationManager.IMPORTANCE_LOW)
            )
            // Android requires the typed foreground service before the one-use grant is consumed.
            startForeground(NOTIFICATION, notification(request), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val manager = checkNotNull(getSystemService(MediaProjectionManager::class.java))
            val approved = checkNotNull(manager.getMediaProjection(Activity.RESULT_OK, grant))
            projection = approved
            approved.registerCallback(callback, main)
            HomePause.appCast = request.target
            stream(request, approved)
        } catch (_: RuntimeException) {
            end(request, Guidance(R.string.cast_app_unavailable))
        }
        return START_NOT_STICKY
    }

    private fun stream(request: AppCastSession, approved: MediaProjection) {
        val app = applicationContext
        val active = { request.active }
        RemoteWorker.CAST_CONTROL.executor.execute {
            if (!active()) return@execute
            try {
                RemoteBackend.get(app).castApp(request.target, active, request.withSound) { media ->
                    RemoteWorker.CAST_MEDIA.executor.execute { project(request, approved, media) }
                }
                if (active()) main.post { end(request, Guidance(R.string.cast_lost)) }
            } catch (error: Exception) {
                main.post { end(request, error.userMessage()) }
            }
        }
    }

    private fun project(request: AppCastSession, approved: MediaProjection, media: CastMedia) {
        if (!request.active) return
        try {
            media.project(approved, { request.active }) {
                main.post { connected(request) }
                if (request.withSound && request.active) shareSound(request, approved, media.audio)
            }
        } catch (error: Exception) {
            val reason = (error as? GuidedFailure)?.reason ?: Guidance(R.string.cast_encode_failed)
            main.post { end(request, reason) }
        }
    }

    private fun shareSound(request: AppCastSession, approved: MediaProjection, audio: CastAudio?) {
        fun status(available: Boolean) {
            main.post {
                if (!state.sound(request, available)) return@post
                updateNotification(request)
                if (!available) Toast.makeText(this, request.detail, Toast.LENGTH_LONG).show()
            }
        }
        if (audio == null) return status(false)
        val source = audio.begin()
        val active = { request.active && source.active() }
        source.encode { status(false) }
        RemoteWorker.CAST_SOUNDTRACK.executor.execute {
            try {
                if (!active()) return@execute
                AppCastAudio(applicationContext, approved).capture(active, { status(true) }, source::submit)
            } catch (_: Exception) {
                if (source.close()) status(false)
            } finally {
                source.close()
            }
        }
    }

    private fun connected(request: AppCastSession) {
        if (!request.active) return
        state.connected(request)
        updateNotification(request)
    }

    private fun updateNotification(request: AppCastSession) {
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(request))
        }
    }

    private fun notification(request: AppCastSession): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, request.ticket,
            Intent(this, AppCastService::class.java).setAction(STOP).putExtra(TICKET, request.ticket),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_monitor)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(request.detail))
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.label_stop), stop).build())
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return builder.build()
    }

    private fun end(request: AppCastSession, reason: Guidance? = null) {
        if (request !== state.session) return
        state.finish(request, reason)
        if (reason != null) Toast.makeText(this, reason.resolve(resources), Toast.LENGTH_LONG).show()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        running?.let { end(it) }
    }

    override fun onDestroy() {
        running?.let { state.finish(it) }
        running = null
        HomePause.appCast = null
        projection?.let {
            it.unregisterCallback(callback)
            it.stop()
        }
        projection = null
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION = 2
        private const val CHANNEL = "app-cast"
        private const val STOP = "app.lumoremote.cast.STOP"
        private const val GRANT = "grant"
        private const val TICKET = "ticket"
        internal val state = AppCastState()

        internal fun start(context: Context, target: String, grant: Intent, withSound: Boolean) {
            val request = state.begin(target, withSound) ?: return
            try {
                val intent = Intent(context, AppCastService::class.java)
                    .putExtra(TICKET, request.ticket)
                    .putExtra(GRANT, grant)
                checkNotNull(context.startForegroundService(intent))
            } catch (_: RuntimeException) {
                state.finish(request, Guidance(R.string.cast_app_unavailable))
            }
        }

        internal fun stop(context: Context) {
            val request = state.session ?: return
            state.finish(request)
            context.stopService(Intent(context, AppCastService::class.java))
        }
    }
}
