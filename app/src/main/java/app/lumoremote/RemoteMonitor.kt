/**
 * Polls paired devices on a scheduled worker while an owner is active. Uses private monitor
 * preferences and retries reads.
 */
package app.lumoremote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** A single polling loop shared by the foreground Activity and the optional service. */
object RemoteMonitor {
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val owners = mutableSetOf<Context>()
    private var poll: ScheduledFuture<*>? = null

    // All owner changes run on the main thread.
    fun attach(owner: Context) {
        owners.add(owner)
        if (poll != null) return
        val app = owner.applicationContext
        val preferences = MonitorPreferences(app)
        poll =
            executor.scheduleWithFixedDelay(
                {
                    try {
                        RemoteBackend.get(app).monitor(preferences.read().home)
                    } catch (e: Exception) {
                        Log.w("LumoRemote", "Device monitor paused")
                    }
                },
                0,
                1500,
                TimeUnit.MILLISECONDS,
            )
    }

    fun detach(owner: Context) {
        owners.remove(owner)
        if (owners.isEmpty()) {
            poll?.cancel(false)
            poll = null
        }
    }
}

class MonitorService : Service() {
    private var latestStart = 0
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStart = startId
        val preferences = MonitorPreferences(applicationContext)
        if (intent?.action == STOP) {
            MonitorPreferences.worker.execute {
                preferences.background(false, controlService = false)
            }
            RemoteMonitor.detach(this)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Background controls", NotificationManager.IMPORTANCE_LOW)
        )
        val open =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val stop =
            PendingIntent.getService(
                this,
                0,
                Intent(this, MonitorService::class.java).setAction(STOP),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val notification =
            Notification.Builder(this, CHANNEL)
                .setContentTitle(getString(R.string.app_name))
                .setContentText("Background controls are active")
                .setSmallIcon(R.drawable.ic_monitor)
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, "Stop", stop).build())
                .setOngoing(true)
                .build()
        startForeground(1, notification)
        MonitorPreferences.worker.execute {
            val enabled = preferences.read().background
            main.post {
                if (latestStart == startId) {
                    if (enabled) RemoteMonitor.attach(this) else stopSelfResult(startId)
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        latestStart = 0
        RemoteMonitor.detach(this)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "remote_controls"
        private const val STOP = "stop_monitor"
    }
}
