/**
 * Runs one scheduled worker only while a resumed activity or opted-in service owns a Home app, a
 * Home input, volume sync, the return to the last input or the phone's volume buttons. Main-thread owner changes never wait for
 * storage or a device. Workers read private preferences and report service start failures without
 * logging identifiers. MonitorSession schedules only the next required check. The visible TV remote
 * can attach its meter without activating a media session. A worker can invalidate an output
 * independently of the saved settings. Main releases its provider before attaching the next one.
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
import android.widget.Toast
import androidx.compose.runtime.*
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal object RemoteMonitor {
    private val main = Handler(Looper.getMainLooper())
    private val executor = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private val owners = mutableSetOf<Context>()
    val lifetime = PollingLifetime()
    private var poll: ScheduledFuture<*>? = null
    private var request = 0
    private var starting = false
    @Volatile private var session: MonitorSession? = null
    @Volatile private var volumeEpoch = Any()
    // TvVolumeKeys keeps only the application context, which outlives this process-wide monitor.
    @SuppressLint("StaticFieldLeak")
    @Volatile private var volumeKeys: TvVolumeKeys? = null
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

    /** A rapid round trip can restore an identical route before the next poll or even the next frame. */
    fun volumeChanged() {
        volumeKeys?.panel?.retire()
        val epoch = Any()
        volumeEpoch = epoch
        main.post {
            if (volumeEpoch !== epoch) return@post
            stopPolling()
            resolve()
        }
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
        session = null
        poll?.cancel(false)
        poll = null
        volumeKeys?.show(null)
    }

    private fun resolve() {
        val ticket = ++request
        val epoch = volumeEpoch
        val app = owners.firstOrNull()?.applicationContext
        val visible = owners.any { it !is MonitorService }
        val background = running && preferred && plan.active
        lifetime.update(visible, background)
        if (!visible && !background) stopPolling()
        if (app == null) {
            plan = MonitorPlan()
            return
        }
        MonitorPreferences.worker.execute {
            val settings = MonitorPreferences.get(app)
            val desired = settings.backgroundEnabled()
            val keys = settings.volumeKeysEnabled()
            val candidate = runCatching {
                RemoteBackend.get(app).monitorSession(app.localAccess(), keys)
            }.getOrNull()
            val work = candidate?.plan ?: MonitorPlan()
            main.post {
                if (ticket != request || epoch !== volumeEpoch) return@post
                preferred = desired
                startFailed = false
                val changed = work != plan
                plan = work
                val service = owners.filterIsInstance<MonitorService>().firstOrNull()
                lifetime.update(visible, service != null && desired && work.active)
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
                if (candidate == null || !work.active || !visible && !desired) {
                    stopPolling()
                } else if (changed || session?.revision != candidate.revision) {
                    stopPolling()
                    session = candidate
                    schedule(app, candidate, 0, epoch)
                }
            }
        }
    }

    private fun keys(app: Context) = volumeKeys ?: TvVolumeKeys(app).also { volumeKeys = it }

    fun volumePanel(app: Context) = keys(app).panel

    /** Only main can rearm a task. Detach wins even if the last exchange is still in flight. */
    private fun schedule(app: Context, current: MonitorSession, delay: Long, epoch: Any) {
        fun owned() = session === current && volumeEpoch === epoch
        poll = executor.schedule({
            val next = runCatching {
                current.poll({ owned() && app.localAccess() }) { target ->
                    main.post { if (owned()) keys(app).show(target) }
                }
            }.getOrDefault(30_000L)
            main.post {
                if (!owned()) return@post
                if (next == null) {
                    stopPolling()
                    resolve()
                } else schedule(app, current, next, epoch)
            }
        }, delay, TimeUnit.MILLISECONDS)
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
                work.volumeKeys || work.lastInput -> ""
                else -> getString(R.string.notify_checking)
            }
        val text =
            listOfNotNull(
                task.ifEmpty { null },
                getString(R.string.notify_last_input).takeIf { work.lastInput },
                getString(R.string.notify_volume_keys).takeIf { work.volumeKeys },
            ).joinToString(" · ")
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
