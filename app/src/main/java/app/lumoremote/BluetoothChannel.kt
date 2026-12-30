/**
 * One pinned SmartCast connection over a known LE channel. Workers serialize requests under
 * individual deadlines. App lists and Player library calls yield to queued controls until on the stream.
 * Closing from another thread aborts even a blocked Bluetooth connect.
 * A transport failure is terminal. A parsed device refusal is returned to the caller as usual.
 * Touchpad priority changes wait in memory until the raw link connects. No discovery, bonding,
 * network fallback, retries or persistent state.
 */
package app.lumoremote

import android.content.Context
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.json.JSONObject

internal interface BluetoothLink : AutoCloseable {
    fun connect()
    fun key() = Unit
    fun pointer(open: Boolean) = Unit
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
        this(peer, active, {
            BluetoothRadio(context, address) { task, delay -> deadlines.schedule(task, delay, TimeUnit.MILLISECONDS) }
        })

    private val pin = requireNotNull(peer.pin)
    private val queue = ReentrantLock(true)
    private val available = queue.newCondition()
    private val ordinary = ArrayDeque<Any>()
    private var occupied = false
    @Volatile override var closed = false
        private set
    private val raw = AtomicReference<BluetoothLink?>()
    private var stream: PinnedStream? = null
    private var connected = false
    private var pointerOpen = false

    init {
        require(peer.maker == DeviceMaker.VIZIO && isLanIpv4(peer.host) && peer.port in 1..65535)
        val auth = requireNotNull(peer.auth)
        require(auth.isNotBlank() && auth.all { it in ' '..'~' })
    }

    /** Establish TLS without sending an HTTP request or exposing the token. */
    override fun open(timeoutMs: Int) = withStream(timeoutMs) { }

    @Synchronized
    override fun pointer(open: Boolean) {
        if (closed || pointerOpen == open) return
        pointerOpen = open
        if (connected) raw.get()?.pointer(open)
    }

    override fun exchange(method: String, path: String, body: JSONObject?, timeoutMs: Int): DeviceReply {
        val request = BluetoothHttp.request(peer, method, path, body)
        val deferred = path.isLibraryPath() || (method == "GET" && path == APP_LIST_PATH)
        return withStream(timeoutMs, deferred) { tls ->
            if (path == KEY_COMMAND) raw.get()?.key()
            tls.send(request)
            val response = BluetoothHttp.response(tls, path)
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
        synchronized(this) {
            ensureOpen()
            connected = true
            if (pointerOpen) link.pointer(true)
        }
        return PinnedStream(engine, link.input, link.output, link.transmitSize)
    }

    /** Only ordinary callers take FIFO tickets. Deferred requests need both a free stream and an empty queue. */
    private fun acquire(deferred: Boolean, deadline: Long) {
        if (!queue.tryLock(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) throw ChannelBusy()
        try {
            ensureOpen()
            val ticket = if (deferred) null else Any().also(ordinary::addLast)
            try {
                while (occupied || ordinary.firstOrNull() !== ticket) {
                    val left = deadline - System.nanoTime()
                    if (left <= 0) throw ChannelBusy()
                    available.awaitNanos(left)
                }
                occupied = true
            } finally {
                if (ticket != null) ordinary.remove(ticket)
                // A cancelled head waiter may have been the last thing blocking a deferred request.
                if (!occupied) available.signalAll()
            }
        } finally {
            queue.unlock()
        }
    }

    private fun <T> withStream(timeoutMs: Int, deferred: Boolean = false, operation: (PinnedStream) -> T): T {
        require(timeoutMs > 0)
        val budget = TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
        val start = System.nanoTime()
        acquire(deferred, start + budget)
        try {
            ensureOpen()
            val left = budget - (System.nanoTime() - start)
            if (left <= 0) throw ChannelBusy()
            // Disarm before releasing the stream. A delayed alarm must never abort the next key.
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
            queue.withLock {
                occupied = false
                available.signalAll()
            }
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
