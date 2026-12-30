/**
 * One pinned SmartCast connection over a known LE channel. Workers serialize requests under
 * individual deadlines. Closing from another thread aborts even a blocked Bluetooth connect.
 * A transport failure is terminal. A parsed device refusal is returned to the caller as usual.
 * No discovery, bonding, network fallback, retries or persistent state.
 */
package app.lumoremote

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import org.json.JSONObject

internal interface BluetoothLink : AutoCloseable {
    fun connect()
    val input: InputStream
    val output: OutputStream
    val transmitSize: Int
}

internal class BluetoothChannel(
    private val peer: Endpoint,
    private val active: () -> Boolean = { true },
    private val create: () -> BluetoothLink,
) : BluetoothConnection {
    constructor(context: Context, peer: Endpoint, address: BluetoothAddress, active: () -> Boolean = { true }) :
        this(peer, active, { bluetoothLink(context, address) })

    private val pin = requireNotNull(peer.pin)
    private val serial = ReentrantLock(true)
    @Volatile override var closed = false
        private set
    private val raw = AtomicReference<BluetoothLink?>()
    private var stream: PinnedStream? = null

    init {
        require(peer.maker == DeviceMaker.VIZIO && isLanIpv4(peer.host) && peer.port in 1..65535)
        val auth = requireNotNull(peer.auth)
        require(auth.isNotBlank() && auth.all { it in ' '..'~' })
    }

    /** Establish TLS without sending an HTTP request or exposing the token. */
    override fun open(timeoutMs: Int) = withStream(timeoutMs) { }

    override fun exchange(method: String, path: String, body: JSONObject?, timeoutMs: Int): DeviceReply {
        val request = BluetoothHttp.request(peer, method, path, body)
        return withStream(timeoutMs) { tls ->
            tls.send(request)
            val response = BluetoothHttp.response(tls)
            ensureOpen()
            if (response.close) close()
            DeviceReply(SmartCastClient.readReply(response.status, response.body.inputStream()), pin)
        }
    }

    private fun connect(): PinnedStream {
        val engine = PinnedTls(pin).streamEngine()
        ensureOpen()
        val link = create()
        raw.set(link)
        // A close racing with creation must see this link or be observed before connect.
        ensureOpen()
        link.connect()
        ensureOpen()
        return PinnedStream(engine, link.input, link.output, link.transmitSize)
    }

    private fun <T> withStream(timeoutMs: Int, operation: (PinnedStream) -> T): T {
        require(timeoutMs > 0)
        ensureOpen()
        val budget = TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
        val start = System.nanoTime()
        if (!serial.tryLock(budget, TimeUnit.NANOSECONDS)) throw ChannelBusy()
        try {
            ensureOpen()
            val left = budget - (System.nanoTime() - start)
            if (left <= 0) throw ChannelBusy()
            // Disarm before releasing the lock. A delayed alarm must never abort the next key.
            val armed = AtomicBoolean(true)
            val alarm = deadlines.schedule({
                if (armed.getAndSet(false)) close()
            }, left, TimeUnit.NANOSECONDS)
            try {
                val tls = stream ?: connect().also { stream = it }
                ensureOpen()
                val result = operation(tls)
                if (!armed.getAndSet(false) || System.nanoTime() - start >= budget) throw SocketTimeoutException()
                return result
            } catch (error: Exception) {
                val expired = !armed.getAndSet(false)
                if (expired || error !is RemoteException) close()
                if (expired) throw SocketTimeoutException()
                throw error
            } finally {
                alarm.cancel(false)
            }
        } finally {
            serial.unlock()
        }
    }

    private fun ensureOpen() {
        if (closed || !active()) throw IOException("Bluetooth channel closed.")
    }

    override fun close() {
        closed = true
        try {
            raw.getAndSet(null)?.close()
        } catch (_: IOException) {
            // The channel is already unusable. Preserve the original failure.
        }
    }

    private companion object {
        val deadlines = ScheduledThreadPoolExecutor(1) { job ->
            Thread(job, "Bluetooth deadline").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
}

private fun bluetoothLink(context: Context, address: BluetoothAddress): BluetoothLink {
    if (Build.VERSION.SDK_INT < 33) throw IOException("Bluetooth channel unavailable.")
    if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
        throw SecurityException()
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        ?: throw IOException("Bluetooth unavailable.")
    require(address.psm in 128..255)
    val device = adapter.getRemoteLeDevice(address.address, BluetoothDevice.ADDRESS_TYPE_RANDOM)
    val socket = device.createInsecureL2capChannel(address.psm)
    return object : BluetoothLink {
        override fun connect() {
            if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                throw SecurityException()
            socket.connect()
        }

        override val input: InputStream get() = socket.inputStream
        override val output: OutputStream get() = socket.outputStream
        override val transmitSize: Int get() = socket.maxTransmitPacketSize
        override fun close() = socket.close()
    }
}
