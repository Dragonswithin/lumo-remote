/**
 * Measures touchpad movement or checks availability changes and handover on Android 17.
 * Main owns real pad state. A test-only transport times paired writes on the pointer worker.
 * Only aggregate timings and counts leave the process. No saved data, physical radio or TV.
 */
package app.lumoremote.testing

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import app.lumoremote.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class PointerCheck : Instrumentation() {
    private val metrics = Bundle()
    private var stage = "emulator guard"
    private var link = "bluetooth"

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        link = arguments?.getString("link") ?: "bluetooth"
        start()
    }

    override fun onStart() {
        val trial = runCatching {
            check(Build.VERSION.SDK_INT == 37 && Build.HARDWARE in setOf("ranchu", "goldfish"))
            check(link in setOf("wifi", "bluetooth", "handover", "switch"))
            check(targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            val backend = RemoteBackend.get(targetContext)
            val tv = backend.device(checkNotNull(backend.roster().selected), "tv")
            check(tv.peer.host == "10.0.2.2" && tv.peer.port == 17345 && !tv.peer.pin.isNullOrEmpty())
            val launch = Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val activity = startActivitySync(launch) as MainActivity
            try {
                if (link == "handover" || link == "switch") {
                    val progress: (String) -> Unit = {
                        stage = it
                        sendStatus(1, Bundle().apply { putString("stage", stage) })
                    }
                    if (link == "switch") pointerSwitch(activity, tv, metrics, progress)
                    else handover(activity, backend, tv, metrics, progress)
                    stage = "complete"
                } else measure(activity, backend, tv)
            } finally {
                runOnMainSync { if (!activity.isFinishing) activity.finish() }
            }
        }
        metrics.putString("stage", stage)
        metrics.putString("result", if (trial.isSuccess) "PASS" else "FAIL")
        trial.exceptionOrNull()?.let { error ->
            metrics.putString("failure", error.javaClass.simpleName)
            val frame = error.stackTrace.firstOrNull {
                it.fileName == "Handover.kt" || it.fileName == "PointerSwitch.kt" || it.className == javaClass.name
            }
            metrics.putInt("line", frame?.lineNumber ?: 0)
        }
        finish(if (trial.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, metrics)
    }

    private fun measure(activity: MainActivity, backend: RemoteBackend, tv: Device) {
        stage = "virtual TV offered pad"
        val expected = if (link == "wifi") BluetoothStatus.WIFI else BluetoothStatus.CONNECTED
        fun onLink() = backend.bluetooth.route(tv.peer)?.status == expected
        lateinit var pad: PointerModel
        runOnMainSync { pad = ViewModelProvider(activity)[DeviceRemoteModel::class.java].pointer }
        val deadline = SystemClock.elapsedRealtime() + 20_000L
        while (true) {
            var offered = false
            runOnMainSync { offered = pad.supported && !pad.open }
            if (offered && onLink()) break
            check(SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(100)
        }

        val released = CountDownLatch(1)
        val failed = AtomicBoolean()
        val elapsed = mutableListOf<Long>()
        var first = 0L
        var last = 0L
        var distance = 0
        var empty = 0
        val timed = DeviceTransport { peer, method, path, payload ->
            try {
                check(peer == tv.peer && onLink())
                if (method == "GET" && path == POINTER_PATH && payload == null)
                    return@DeviceTransport DeviceReply(tv.get(path), checkNotNull(peer.pin))
                check(method == "PUT" && path == POINTER_PATH && payload != null)
                val events = payload.rows("EVENTS")
                val start = SystemClock.elapsedRealtimeNanos()
                val reply = tv.put(path, payload)
                val end = SystemClock.elapsedRealtimeNanos()
                check(onLink())
                if (events.isEmpty()) empty++
                if (events.any { it.string("T") == "M" }) {
                    if (elapsed.isEmpty()) first = start
                    last = end
                    elapsed.add(end - start)
                    distance += events.sumOf { it.optInt("DX") }
                }
                if (events.lastOrNull()?.string("T") == "X") released.countDown()
                DeviceReply(reply, checkNotNull(peer.pin))
            } catch (error: Exception) {
                failed.set(true)
                throw error
            }
        }
        stage = "open pad"
        runOnMainSync {
            pad.offer(PointerTarget(Device(timed, tv.peer), backend.bluetooth))
            pad.toggle()
        }
        val opened = SystemClock.elapsedRealtime() + 10_000
        while (true) {
            var ready = false
            runOnMainSync { ready = pad.open && pad.available }
            if (ready) break
            check(!failed.get() && SystemClock.elapsedRealtime() < opened)
            SystemClock.sleep(50)
        }
        stage = "movement"
        // Feed faster than a frame. The sender alone decides when a packet can leave.
        var sent = 0
        val until = SystemClock.elapsedRealtime() + 5_000L
        while (SystemClock.elapsedRealtime() < until && !failed.get()) {
            runOnMainSync { pad.input?.invoke(PointerEvent.Move(1, 0)) }
            sent++
            SystemClock.sleep(4)
        }
        check(!failed.get())
        stage = "stationary drag"
        runOnMainSync { pad.input?.invoke(PointerEvent.Down(1)) }
        SystemClock.sleep(1450)
        stage = "background release"
        runOnMainSync { activity.moveTaskToBack(true) }
        check(released.await(3, TimeUnit.SECONDS))
        runOnMainSync { check(!pad.open) }
        check(!failed.get() && sent == distance && empty >= 3 && elapsed.size > 1)
        elapsed.sort()
        metrics.putString("link", link)
        metrics.putInt("samples", sent)
        metrics.putInt("updates", elapsed.size)
        val rate = elapsed.size * 1e9 / (last - first)
        metrics.putDouble("updatesPerSec", rate)
        check(rate <= 62.0)
        metrics.putDouble("medianRttMs", elapsed[(elapsed.size - 1) / 2] / 1e6)
        metrics.putDouble("p95RttMs", elapsed[(95 * elapsed.size - 1) / 100] / 1e6)
        metrics.putInt("heartbeats", empty)
        stage = "complete"
    }
}
