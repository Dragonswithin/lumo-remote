/**
 * Owns the active TV's optional foreground route. Workers read the original pairing from
 * DeviceStore, discover the endpoint over Wi-Fi and check Android access before radio use.
 * A changed selection, pairing or lifetime invalidates the stream. A lost link never removes
 * the opt-in. DeviceStore saves only explicit choices and confirmed LAN changes.
 */
package app.lumoremote

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

internal const val BLUETOOTH_CONTROL = "bluetooth_control"
// Android 13 loses the random address type at BluetoothGatt.clientConnect. Keep old
// phones on Wi-Fi even if a preference was restored from a newer phone.
internal const val BLUETOOTH_MIN_API = 34

internal class BluetoothPairing(val tv: PairedDevice, val epoch: String, val saved: BluetoothAddress?)

internal class BluetoothVisit(val id: String) {
    @Volatile var ended = false
    @Volatile var settings: BluetoothDiscovery.Opening? = null
        private set

    /** Navigation on main keeps the transport alive but gives each Settings page its own checks. */
    fun showSettings(visible: Boolean) {
        if (!visible) settings = null
        else if (settings == null) settings = BluetoothDiscovery.Opening()
    }
}

internal class BluetoothControl(
    private val context: Context,
    private val store: DeviceStore,
    private val net: DeviceNetwork,
) {
    private class Selection(
        val visit: BluetoothVisit,
        val pair: BluetoothPairing,
        @Volatile var route: BluetoothRoute?,
    )

    private val discovery = BluetoothDiscovery()
    private val direct = DeviceTransport { peer, method, path, body -> net.lan(peer, method, path, body, null) }
    private val current = AtomicReference<Selection?>()
    /** Outlives a route, because leaving and reopening the app must not disturb the TV either. */
    private val pauses = ConcurrentHashMap<Endpoint, BluetoothPause>()

    fun route(peer: Endpoint): BluetoothRoute? {
        val selected = current.get() ?: return null
        return selected.route?.takeIf { !selected.visit.ended && it.enabled && selected.pair.tv.endpoint == peer }
    }

    fun networkChanged() {
        current.get()?.route?.networkChanged()
    }

    fun retainPairing() {
        val selected = current.get() ?: return
        if (!store.currentBluetooth(selected.pair)) close(selected.visit)
    }

    fun close(visit: BluetoothVisit) {
        val selected = current.get() ?: return
        if (selected.visit === visit && current.compareAndSet(selected, null)) selected.route?.close()
    }

    /** Runs in order with disable and close, without doing network or radio work. */
    fun select(visit: BluetoothVisit, enable: Boolean) {
        if (Build.VERSION.SDK_INT < BLUETOOTH_MIN_API || visit.ended) return
        val previous = current.get()
        if (previous?.visit === visit) {
            if (enable && visit.settings?.status == BluetoothStatus.READY && previous.route == null)
                previous.route = newRoute(visit, previous.pair)
            return
        }
        previous?.let { close(it.visit) }
        val pair = store.bluetooth(visit.id) ?: return
        if (!store.currentBluetooth(pair)) return
        val route = if (pair.saved == null) null else newRoute(visit, pair)
        current.set(Selection(visit, pair, route))
        if (visit.ended || !store.currentBluetooth(pair)) close(visit)
    }

    private fun newRoute(visit: BluetoothVisit, pair: BluetoothPairing): BluetoothRoute {
        val peer = pair.tv.endpoint
        return BluetoothRoute(
            pair.saved,
            { method, path, body, attempt -> net.lan(peer, method, path, body, attempt) },
            ::blocked,
            { address -> BluetoothChannel(context, peer, address) { !visit.ended } },
            { address ->
                synchronized(store) {
                    if (visit.ended || current.get()?.visit !== visit) throw CancellationException()
                    try {
                        store.saveBluetooth(pair, address)
                    } catch (_: IOException) {
                        unavailable(Guidance(R.string.bluetooth_save_failed))
                    }
                }
            },
            SystemClock::elapsedRealtime,
            { !visit.ended },
            RemoteMonitor::volumeChanged,
            pauses.getOrPut(peer) { BluetoothPause() },
        )
    }

    fun refresh(visit: BluetoothVisit, settings: Boolean, enable: Boolean): BluetoothState {
        if (Build.VERSION.SDK_INT < BLUETOOTH_MIN_API) {
            // One LAN check per Settings opening. No route, radio access or saved preference change.
            val opening = visit.settings
            val pair = if (settings && !visit.ended) store.bluetooth(visit.id) else null
            return if (opening != null && pair != null) discovery.check(pair, direct, opening)
            else BluetoothState(visit.id, false, false, BluetoothStatus.UNSUPPORTED)
        }
        val selected = current.get()?.takeIf { it.visit === visit && !visit.ended }
            ?: return BluetoothState(visit.id, false, false, BluetoothStatus.UNSUPPORTED)
        val route = selected.route ?: run {
            val opening = visit.settings
            if (!settings || opening == null) return BluetoothState(visit.id, false, false, BluetoothStatus.CHECKING)
            return discovery.check(selected.pair, direct, opening)
        }
        try {
            if (enable && permitted()) route.enable()
            route.refresh(settings)
            route.refreshVolume { publicDevices(store.snapshot()).current?.volume ?: VolumeRoute() }
        } catch (_: IOException) {
            // A timeout or an unavailable stream is represented by the route's current state.
        } catch (_: SecurityException) {
            // Permission can change after the check and before the socket opens.
        } catch (_: RemoteException) {
            // A denied Bluetooth keep-alive provides no authority to change saved settings.
        }
        return BluetoothState(visit.id, true, route.enabled, route.status, volume = route.volume)
    }

    fun disable(visit: BluetoothVisit) {
        val selected = current.get()?.takeIf { it.visit === visit } ?: return
        close(visit)
        try {
            store.saveBluetooth(selected.pair, null)
        } catch (_: IOException) {
            unavailable(Guidance(R.string.bluetooth_save_failed))
        }
    }

    private fun permitted() = Build.VERSION.SDK_INT >= BLUETOOTH_MIN_API &&
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun blocked(): BluetoothStatus? {
        if (!permitted()) return BluetoothStatus.PERMISSION
        return try {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter?.isEnabled == true) null else BluetoothStatus.RADIO_OFF
        } catch (_: SecurityException) {
            BluetoothStatus.PERMISSION
        }
    }
}
