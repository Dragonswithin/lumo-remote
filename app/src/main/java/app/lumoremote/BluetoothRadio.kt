/**
 * Opens the selected LE link on a worker. GATT only holds the link with the correct address
 * type. No service discovery, reads or writes. A failed initial link may be retried once before
 * opening L2CAP. The channel deadline may cancel any phase from another thread. Socket and GATT
 * ownership end together. The link handles worker priority hints from keys and the touchpad.
 * No persistence or logging.
 */
package app.lumoremote

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Build
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

internal class BluetoothRadio(
    private val context: Context,
    private val target: BluetoothAddress,
    schedule: (Runnable, Long) -> Unit,
) : BluetoothLink {
    private val owner = AtomicReference<BluetoothGatt?>()
    private val transport = AtomicReference<BluetoothSocket?>()
    private val handshake = GattHandshake()
    private val closed get() = handshake.cancelled
    private val priority = BluetoothPriority(::priority, schedule)

    // This overload is available on every supported version of Bluetooth control.
    @Suppress("DEPRECATION")
    override fun connect() {
        if (Build.VERSION.SDK_INT < BLUETOOTH_MIN_API || closed) throw IOException("Bluetooth channel unavailable.")
        if (context.checkSelfPermission(BLUETOOTH_CONNECT) != PERMISSION_GRANTED) throw SecurityException()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: throw IOException("Bluetooth unavailable.")
        require(target.psm in 128..255)
        val device = adapter.getRemoteLeDevice(target.address, BluetoothDevice.ADDRESS_TYPE_RANDOM)
        try {
            val available = {
                if (context.checkSelfPermission(BLUETOOTH_CONNECT) != PERMISSION_GRANTED) throw SecurityException()
                adapter.isEnabled
            }
            handshake.connect(ControlTime.CHANNEL, available, ::releaseGatt) { report ->
                val callback = object : BluetoothGattCallback() {
                    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                        val connected = newState == BluetoothProfile.STATE_CONNECTED
                        if (connected || newState == BluetoothProfile.STATE_DISCONNECTED ||
                            status != BluetoothGatt.GATT_SUCCESS) report(status, connected)
                    }
                }
                val gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                    ?: throw IOException("Bluetooth connection failed.")
                owner.set(gatt)
            }
            if (closed) throw IOException("Bluetooth channel closed.")
            val socket = device.createInsecureL2capChannel(target.psm)
            transport.set(socket)
            if (closed) throw IOException("Bluetooth channel closed.")
            socket.connect()
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    private fun priority(high: Boolean): Boolean {
        if (closed || context.checkSelfPermission(BLUETOOTH_CONNECT) != PERMISSION_GRANTED) return false
        val mode = if (high) BluetoothGatt.CONNECTION_PRIORITY_HIGH else BluetoothGatt.CONNECTION_PRIORITY_BALANCED
        return try {
            owner.get()?.requestConnectionPriority(mode) == true
        } catch (_: SecurityException) {
            false
        }
    }

    override fun key() = priority.key()
    override fun pointer(open: Boolean) = priority.pointer(open)
    private val socket get() = transport.get() ?: throw IOException("Bluetooth channel closed.")
    override val input get() = socket.inputStream
    override val output get() = socket.outputStream
    override val transmitSize get() = socket.maxTransmitPacketSize

    private fun releaseGatt() {
        val gatt = owner.getAndSet(null) ?: return
        if (context.checkSelfPermission(BLUETOOTH_CONNECT) == PERMISSION_GRANTED) {
            try {
                gatt.close()
            } catch (_: SecurityException) {
                // Revocation can race the permission check. No Bluetooth resource is reused.
            }
        }
    }

    override fun close() {
        handshake.cancel()
        priority.close()
        try {
            transport.getAndSet(null)?.close()
        } finally {
            releaseGatt()
        }
    }
}
