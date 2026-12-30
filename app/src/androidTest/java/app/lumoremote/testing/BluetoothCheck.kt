/**
 * Exercises the production LE channel and pinned stream on a disposable Android 17 emulator.
 * A worker contacts only the fixture's fixed virtual address. A scripted Wi-Fi path counts handovers.
 * No discovery, pairing, saved state
 * or radio changes. A timeout, bad pin, changed endpoint or missing reply fails the check.
 */
package app.lumoremote.testing

import android.app.Activity
import android.app.Instrumentation
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import app.lumoremote.*
import java.io.IOException
import org.json.JSONObject

class BluetoothCheck : Instrumentation() {
    private var pin = ""
    private var stage = "emulator guard"
    private var openMs = -1L
    private var keyMs = -1L
    private var firstKeyMs = -1L
    private var wifiKeys = 0
    private var wifiReads = 0

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        pin = arguments?.getString("pin").orEmpty()
        start()
    }

    override fun onStart() {
        val trial = runCatching { checkPeer() }
        val report = Bundle().apply {
            putString("result", if (trial.isSuccess) "PASS" else "FAIL")
            putString("stage", stage)
            putLong("openMs", openMs)
            putLong("keyMs", keyMs)
            putLong("firstKeyMs", firstKeyMs)
            putInt("wifiReads", wifiReads)
            putInt("wifiKeys", wifiKeys)
            trial.exceptionOrNull()?.let { putString("failure", it.javaClass.simpleName) }
        }
        finish(if (trial.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, report)
    }

    private fun checkPeer() {
        check(Build.VERSION.SDK_INT == 37 && Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        check(pin.matches(Regex("[0-9a-f]{64}")))
        stage = "Bluetooth permission"
        check(targetContext.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED)
        val address = BluetoothAddress("C1:02:03:04:05:06", 128)
        val peer = Endpoint("192.168.66.1", SmartCastProtocol.TV_PORT, pin, "synthetic!only")
        var wifi = false
        var announced: BluetoothAddress? = address
        val opened = mutableListOf<BluetoothAddress>()
        val saved = mutableListOf<BluetoothAddress?>()
        stage = "LE connection and pinned TLS"
        val route = BluetoothRoute(
            address,
            { method, path, _, attempt ->
                if (!wifi) throw IOException()
                attempt?.connected()
                if (method == "PUT") wifiKeys++
                val data = if (path == BLUETOOTH_PATH) {
                    json("ITEM" to (announced?.item() ?: json("ENABLED" to false)))
                } else {
                    check(path == "/state/device/power_mode")
                    wifiReads++
                    JSONObject("""{"ITEMS":[{"CNAME":"power_mode","VALUE":1}]}""")
                }
                DeviceReply(data, pin)
            },
            { null },
            { target ->
                check(target == announced)
                opened.add(target)
                BluetoothChannel(targetContext, peer, target)
            },
            { saved.add(it) },
            SystemClock::elapsedRealtime,
        )
        route.use {
            val transport = DeviceTransport { endpoint, method, path, body ->
                check(endpoint == peer)
                route.exchange(method, path, body)
            }
            val tv = Device(transport, peer)
            val start = SystemClock.elapsedRealtime()
            route.refresh(false)
            openMs = SystemClock.elapsedRealtime() - start
            check(route.status == BluetoothStatus.CONNECTED)
            stage = "power"
            check(tv.power() == DevicePower.ON)
            stage = "one Back"
            val keyStart = SystemClock.elapsedRealtime()
            tv.key("back", "tv")
            keyMs = SystemClock.elapsedRealtime() - keyStart
            firstKeyMs = SystemClock.elapsedRealtime() - start
            check(tv.power() == DevicePower.ON)

            stage = "partial read"
            wifi = true
            check(tv.power() == DevicePower.ON && wifiReads == 1 && !route.viaBluetooth)
            stage = "TV switch off"
            announced = null
            route.networkChanged()
            route.refresh(true)
            check(!route.enabled && saved.single() == null)
            stage = "TV switch on"
            val changed = address.copy(psm = 191)
            announced = changed
            route.networkChanged()
            route.refresh(true)
            check(!route.enabled && route.status == BluetoothStatus.READY)
            route.enable()
            check(saved.last() == changed)
            wifi = false
            route.networkChanged()
            route.refresh(false)
            check(opened == listOf(address, changed))
            check(tv.power() == DevicePower.ON)
            stage = "partial key"
            wifi = true
            val error = runCatching { tv.key("back", "tv") }.exceptionOrNull()
            check(error is IOException && wifiKeys == 0)
        }
        stage = "closed"
    }
}
