/**
 * Alternates the virtual phone's Wi-Fi and LE five times, then sleeps and leaves the activity.
 * The paired peer and private storage are synthetic. The worker checks the volume destination
 * on each new channel, sends one relative volume step and times Back and both foreground exits.
 * Main only signals lifecycle events. The peer checks the wire order on the isolated Android 17 AVD.
 */
package app.lumoremote.testing

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.annotation.RequiresApi
import app.lumoremote.*
import java.io.FileNotFoundException
import java.net.Inet4Address
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class BluetoothWalkCheck : Instrumentation() {
    private lateinit var pin: String
    private var stage = "emulator guard"
    private val metrics = Bundle()
    private val visits = LinkedBlockingQueue<BluetoothVisit>()
    private val closes = LinkedBlockingQueue<Long>()
    private val now get() = SystemClock.elapsedRealtime()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        pin = arguments?.getString("pin").orEmpty()
        start()
    }

    override fun onStart() {
        val trial = runCatching {
            check(Build.VERSION.SDK_INT == 37 && Build.HARDWARE in setOf("ranchu", "goldfish"))
            check(targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            check(pin.matches(Regex("[0-9a-f]{64}")) && targetContext.localAccess())
            val launch = Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val activity = startActivitySync(launch) as MainActivity
            try {
                walk(activity)
            } finally {
                shell("input keyevent KEYCODE_WAKEUP")
                shell("svc wifi enable")
                runOnMainSync { if (!activity.isFinishing) activity.finish() }
            }
        }
        metrics.putString("result", if (trial.isSuccess) "PASS" else "FAIL")
        metrics.putString("stage", stage)
        trial.exceptionOrNull()?.let {
            metrics.putString("failure", it.javaClass.simpleName)
            val line = it.stackTrace.firstOrNull { frame -> frame.className == javaClass.name }
            metrics.putInt("line", line?.lineNumber ?: 0)
        }
        finish(if (trial.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, metrics)
    }

    @RequiresApi(37)
    private fun walk(activity: MainActivity) {
        val memory = object : SavedFile {
            private var contents: ByteArray? = null
            override fun read() = contents ?: throw FileNotFoundException()
            override fun replace(bytes: ByteArray) {
                contents = bytes
            }
        }
        val store = DeviceStore(memory, { "fixture" }, { null }, {})
        val details = json("host" to "10.0.2.2", "port" to 17345, "auth" to "synthetic!only", "pin" to pin)
        val id = store.update { remember(it, "tv", details) }
        val pair = checkNotNull(store.bluetooth(id))
        store.saveBluetooth(pair, BluetoothAddress("C1:02:03:04:05:06", 128))
        val saved = checkNotNull(publicDevices(store.snapshot()).current?.volume)
        check(saved.output == VolumeOutput.TV)
        val net = DeviceNetwork(targetContext)
        val control = BluetoothControl(targetContext, store, net)
        net.bluetooth = control
        // Match RemoteBackend. Only registered pairings can reuse a pinned HTTPS client.
        net.retainPairings(store.pooledEndpoints())
        net.watchNetworks()
        val tv = pair.tv.connect(net)
        stage = "visible remote"
        var visible: BluetoothVisit? = null
        runOnMainSync {
            activity.setContent {
                BluetoothVisibility(id, start = {
                    visible = BluetoothVisit(id).also { visits.add(it) }
                }, stop = {
                    val ending = checkNotNull(visible)
                    visible = null
                    ending.ended = true
                    RemoteWorker.BLUETOOTH.executor.execute {
                        control.close(ending)
                        closes.add(now)
                    }
                })
            }
        }
        var visit = checkNotNull(visits.poll(8, TimeUnit.SECONDS))
        control.select(visit, false)
        fun expect(expected: BluetoothStatus, volume: BluetoothVolume = BluetoothVolume.CHECKING) {
            val deadline = now + 4500
            do {
                val state = control.refresh(visit, settings = false, enable = false)
                metrics.putString("last", state.status.name)
                if (state.status == expected) {
                    metrics.putString("lastVolume", state.volume.name)
                    check(state.volume == volume && net.bluetoothVolume(pair.tv.endpoint) == volume)
                    return
                }
                check(!visit.ended && state.enabled)
                SystemClock.sleep(100)
            } while (now < deadline)
            error("Transport did not change")
        }
        fun back(name: String, overRadio: Boolean) {
            check(net.viaBluetooth(pair.tv.endpoint) == overRadio)
            val start = now
            tv.key("back", "tv")
            metrics.putLong(name, now - start)
            check(net.viaBluetooth(pair.tv.endpoint) == overRadio)
        }
        stage = "initial Wi-Fi"
        wifi(true)
        expect(BluetoothStatus.WIFI)
        val destinations = listOf(
            BluetoothVolume.TV, BluetoothVolume.SOUNDBAR, BluetoothVolume.NONE,
            BluetoothVolume.TV, // Older TV with no /lumo/volume and tv_speakers On.
            BluetoothVolume.TV, BluetoothVolume.SOUNDBAR,
        )
        destinations.forEachIndexed { index, target ->
            val n = index + 1
            stage = "Wi-Fi off $n"
            wifi(false)
            val left = now
            stage = "Bluetooth $n"
            expect(BluetoothStatus.CONNECTED, target)
            metrics.putString("volume$n", target.name)
            back("radioKey$n", true)
            metrics.putLong("fromLoss$n", now - left)
            if (n == 2) {
                stage = "Bluetooth relative volume"
                val route = saved.forControl(true, target)
                val receiver = pair.tv.connect(net.volumeTransport(pair.tv.endpoint, route))
                val start = now
                VolumeControls().adjust("up", receiver, null, false, route)
                metrics.putLong("volumeKeyMs", now - start)
            }
            if (n <= 5) {
                stage = "Wi-Fi on $n"
                wifi(true)
                val joined = now
                // Wi-Fi is associated, but the paired TV has not answered its probe yet.
                // A key pressed in this interval still belongs to the working LE stream.
                back("returnKey$n", true)
                stage = "Wi-Fi $n"
                expect(BluetoothStatus.WIFI)
                back("lanKey$n", false)
                metrics.putLong("fromJoin$n", now - joined)
            }
        }
        stage = "screen off"
        val sleep = now
        shell("input keyevent KEYCODE_SLEEP")
        metrics.putLong("screenOffMs", checkNotNull(closes.poll(4, TimeUnit.SECONDS)) - sleep)
        check(visit.ended && control.route(pair.tv.endpoint) == null)
        // Android can retain the underlying LE connection after L2CAP closes. Give the
        // controller time to report an independent disconnect before waking the screen.
        SystemClock.sleep(10_500)
        stage = "screen on"
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        visit = checkNotNull(visits.poll(8, TimeUnit.SECONDS))
        control.select(visit, false)
        expect(BluetoothStatus.CONNECTED, BluetoothVolume.NONE)
        check(publicDevices(store.snapshot()).current?.volume == saved)
        back("afterWake", true)
        stage = "finish activity"
        val leaving = now
        runOnMainSync { activity.finish() }
        metrics.putLong("exitMs", checkNotNull(closes.poll(4, TimeUnit.SECONDS)) - leaving)
        check(visit.ended && control.route(pair.tv.endpoint) == null)
        // Keep the process alive so process death cannot release a leaked GATT client.
        SystemClock.sleep(10_500)
        stage = "closed"
    }

    @Suppress("DEPRECATION")
    private fun wifi(on: Boolean) {
        shell(if (on) "svc wifi enable" else "svc wifi disable")
        val cm = targetContext.getSystemService(ConnectivityManager::class.java)
        val deadline = now + 15_000
        do {
            val networks = cm.allNetworks.filter {
                cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
            if (!on && networks.isEmpty()) return
            if (on && networks.any { network ->
                    cm.getLinkProperties(network)?.linkAddresses?.any { it.address is Inet4Address } == true
                }
            ) return
            SystemClock.sleep(40)
        } while (now < deadline)
        error("Virtual Wi-Fi did not switch")
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }
}
