/**
 * Runs one scheduled worker only while a resumed activity or opted-in service owns a Home app, a
 * Home input, volume sync or the phone's volume buttons. Main-thread owner changes never wait for
 * storage or a device. Workers read private preferences and report service start failures without
 * logging identifiers. The worker checks at most every five seconds whether the TV shows an app and
 * hands the answer to TvVolumeKeys on the main thread. The visible TV remote can attach its meter
 * without activating a media session. Stopping the worker releases those buttons.
 */
package app.lumoremote

import android.annotation.SuppressLint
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
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.*
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

internal object RemoteMonitor {
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val owners = mutableSetOf<Context>()
    private var poll: ScheduledFuture<*>? = null
    private var request = 0
    private var starting = false
    @Volatile private var task = 0
    @Volatile private var volumeTarget: PhoneVolumeTarget? = null
    @Volatile private var nextVolumeCheck = 0L
    // TvVolumeKeys keeps only the application context, which outlives this process-wide monitor.
    @SuppressLint("StaticFieldLeak")
    private var volumeKeys: TvVolumeKeys? = null
    var plan by mutableStateOf(MonitorPlan())
        private set

    var running by mutableStateOf(false)
        private set

    var preferred by mutableStateOf(false)
        private set

    var startFailed by mutableStateOf(false)
        private set

    var saveFailed by mutableStateOf(false)
        private set

    fun preferenceSaved(app: Context, success: Boolean) {
        main.post {
            saveFailed = !success
            if (!success) {
                Toast.makeText(app, R.string.monitor_save_failed, Toast.LENGTH_LONG).show()
            }
            resolve()
        }
    }

    fun changed() {
        main.post { resolve() }
    }

    fun attach(owner: Context) {
        if (owner is MonitorService) {
            running = true
            starting = false
        }
        owners.add(owner)
        resolve()
    }

    fun detach(owner: Context) {
        owners.remove(owner)
        if (owner is MonitorService) {
            running = false
            starting = false
        }
        resolve()
    }

    private fun stopPolling() {
        task++
        poll?.cancel(false)
        poll = null
        volumeTarget = null
        volumeKeys?.show(null)
    }

    private fun resolve() {
        val ticket = ++request
        val app = owners.firstOrNull()?.applicationContext
        if (app == null) {
            stopPolling()
            plan = MonitorPlan()
            return
        }
        MonitorPreferences.worker.execute {
            val settings = MonitorPreferences.get(app)
            val desired = settings.backgroundEnabled()
            val keys = settings.volumeKeysEnabled()
            val work =
                runCatching { RemoteBackend.get(app).monitorPlan(app.localAccess(), keys) }
                    .getOrDefault(MonitorPlan())
            val target = if (work.volumeKeys)
                runCatching { RemoteBackend.get(app).phoneVolume.target() }.getOrNull()
            else null
            main.post {
                if (ticket != request) return@post
                preferred = desired
                startFailed = false
                val changed = work != plan
                plan = work
                if (volumeTarget != target) {
                    volumeKeys?.show(null)
                    volumeTarget = target
                    nextVolumeCheck = 0L
                }
                val service = owners.filterIsInstance<MonitorService>().firstOrNull()
                val visible = owners.any { it !is MonitorService }
                if (!desired || !work.active) {
                    if (service != null) service.stopSelf()
                } else if (service != null) {
                    if (changed) service.describe(work)
                } else if (visible && !starting) {
                    try {
                        starting = true
                        app.startForegroundService(Intent(app, MonitorService::class.java))
                    } catch (_: RuntimeException) {
                        starting = false
                        startFailed = true
                    }
                }
                if (!work.active || !visible && !desired) {
                    stopPolling()
                } else if (poll == null) {
                    val current = ++task
                    poll =
                        executor.scheduleWithFixedDelay(
                            {
                                if (current != task) return@scheduleWithFixedDelay
                                if (!app.localAccess()) {
                                    changed()
                                    return@scheduleWithFixedDelay
                                }
                                checkVolumeKeys(app, current)
                                // A missed read is retried on the next scheduled pass.
                                runCatching {
                                    RemoteBackend.get(app).monitor {
                                        task == current && app.localAccess()
                                    }
                                }
                            },
                            0,
                            1500,
                            TimeUnit.MILLISECONDS,
                        )
                }
            }
        }
    }

    private fun keys(app: Context) = volumeKeys ?: TvVolumeKeys(app).also { volumeKeys = it }

    fun volumePanel(app: Context) = keys(app).panel

    /** Monitor worker only. Device reads stay off the main thread; the session changes on it. */
    private fun checkVolumeKeys(app: Context, current: Int) {
        val target = volumeTarget ?: return
        if (SystemClock.elapsedRealtime() < nextVolumeCheck) return
        nextVolumeCheck = SystemClock.elapsedRealtime() + 5000
        val eligible = runCatching { RemoteBackend.get(app).phoneVolume.showingApp(target) }.getOrDefault(false)
        main.post {
            if (current != task || target !== volumeTarget) return@post
            keys(app).show(target.takeIf { eligible })
        }
    }
}

class MonitorService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            val app = applicationContext
            MonitorPreferences.worker.execute { MonitorPreferences.get(app).background(false) }
            RemoteMonitor.detach(this)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                getString(R.string.label_background_controls),
                NotificationManager.IMPORTANCE_LOW,
            )
        )
        describe(RemoteMonitor.plan)
        RemoteMonitor.attach(this)
        return START_NOT_STICKY
    }

    internal fun describe(work: MonitorPlan) {
        val open =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).setAction(CONTROLS),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val stop =
            PendingIntent.getService(
                this,
                0,
                Intent(this, MonitorService::class.java).setAction(STOP),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val task =
            when {
                work.input && work.sync -> getString(R.string.notify_input_and_sync)
                work.input -> getString(R.string.notify_input)
                work.home && work.sync -> getString(R.string.notify_home_and_sync)
                work.home -> getString(R.string.notify_home)
                work.sync -> getString(R.string.notify_sync)
                work.volumeKeys -> ""
                else -> getString(R.string.notify_checking)
            }
        val text =
            if (!work.volumeKeys) task
            else listOf(task, getString(R.string.notify_volume_keys)).filter { it.isNotEmpty() }
                .joinToString(" · ")
        val notification =
            Notification.Builder(this, CHANNEL)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_monitor)
                .setContentIntent(open)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .addAction(
                    Notification.Action.Builder(null, getString(R.string.label_stop), stop).build()
                )
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .build()
        startForeground(1, notification)
    }

    override fun onDestroy() {
        RemoteMonitor.detach(this)
        super.onDestroy()
    }

    companion object {
        const val CONTROLS = "app.lumoremote.shortcut.controls"
        private const val CHANNEL = "remote_controls"
        private const val STOP = "stop_monitor"

        internal fun notificationsAvailable(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java)
            return manager.areNotificationsEnabled() &&
                manager.getNotificationChannel(CHANNEL)?.importance !=
                    NotificationManager.IMPORTANCE_NONE
        }
    }
}
