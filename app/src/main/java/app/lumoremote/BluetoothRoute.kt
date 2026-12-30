/**
 * Chooses a transport for one foreground, already paired TV. A write can cross only if the
 * LAN worker never acquired permission to send it. Workers perform probes
 * and requests outside the channel bookkeeping lock. The caller owns saving the address and
 * closing the route on exit. Touchpad priority follows the route across reconnects in memory.
 * A wide library page can only finish on LAN. A handover is reported before any radio send.
 * Other errors propagate to the same callers as ordinary LAN errors. [BluetoothPause] keeps the
 * radio free while the TV sets up another phone and after it has removed this one.
 */
package app.lumoremote

import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLException
import org.json.JSONObject

internal interface BluetoothConnection : AutoCloseable {
    val closed: Boolean
    /** Before the first open or exchange, only record the requested state. */
    fun pointer(open: Boolean)
    fun open(timeoutMs: Int)
    fun exchange(method: String, path: String, body: JSONObject?, timeoutMs: Int): DeviceReply
}

internal enum class BluetoothStatus {
    CHECKING, UNSUPPORTED, TV_OFF, READY, PERMISSION, RADIO_OFF, CONNECTING, CONNECTED, WIFI, UNAVAILABLE,
}

/**
 * Two answers with which the TV ends the link make the phone stay away for a while, so that another
 * phone can use the TV's only link: BUSY while the TV shows a setup code, and the refusal of a key
 * that the TV has removed. A key press may still try. BUSY on a link that stays up means something
 * else. One pairing shares this across routes. Pairing again brings a new key and a new pause.
 */
internal class BluetoothPause {
    private class Refusal(val error: RemoteException, val at: Long)

    @Volatile private var last: Refusal? = null
    @Volatile private var ended: Refusal? = null

    /** Null stands for a successful answer. */
    fun answered(error: RemoteException?, now: Long) {
        last = error?.takeIf { it.result == "BUSY" || it.needsPairing }?.let { Refusal(it, now) }
    }

    fun linkEnded() {
        last?.let { ended = it }
        last = null
    }

    /** Fails a request that has to wait. After a removed key it repeats the TV's own refusal. */
    fun check(method: String, path: String, now: Long) {
        val refusal = ended ?: return
        if (now >= refusal.at + ControlTime.SETUP_PAUSE || method != "GET" && !path.isLibraryPath()) return
        if (refusal.error.needsPairing) throw RemoteException(refusal.error.message.orEmpty(), refusal.error.result)
        throw IOException("The TV is setting up another phone.")
    }
}

internal class BluetoothRoute(
    saved: BluetoothAddress?,
    private val lan: (String, String, JSONObject?, LanAttempt?) -> DeviceReply,
    private val blocked: () -> BluetoothStatus?,
    private val create: (BluetoothAddress) -> BluetoothConnection,
    private val remember: (BluetoothAddress?) -> Unit,
    private val now: () -> Long,
    private val active: () -> Boolean = { true },
    private val volumeChanged: () -> Unit = {},
    private val pause: BluetoothPause = BluetoothPause(),
) : AutoCloseable {
    private enum class Way { NEW, WIFI, BLUETOOTH }

    private val probe = Any()
    private val guard = Any()
    private var pointerOpen = false
    private val generation = AtomicLong()
    @Volatile private var stopped = false
    @Volatile private var way = Way.NEW
    @Volatile private var address = saved
    @Volatile private var offer: BluetoothOffer? = null
    @Volatile private var information = BluetoothStatus.CHECKING
    @Volatile private var radio = BluetoothStatus.CONNECTING
    @Volatile private var nextProbe = 0L
    @Volatile private var lastReply: Long? = null
    @Volatile private var trustFailure: SSLException? = null
    private class Stream(val connection: BluetoothConnection) {
        var users = 0
        @Volatile var volume = BluetoothVolume.CHECKING
        @Volatile var nextVolume = 0L
    }

    @Volatile private var channel: Stream? = null

    val enabled get() = address != null && !stopped && active()
    val viaBluetooth get() = enabled && way == Way.BLUETOOTH
    val volumePending get() = enabled && way == Way.NEW && blocked() == null
    val volume get() = channel?.volume ?: BluetoothVolume.CHECKING
    val status: BluetoothStatus
        get() = when {
            !enabled || way == Way.WIFI && information != BluetoothStatus.READY -> information
            way == Way.NEW -> BluetoothStatus.CHECKING
            viaBluetooth -> radio
            else -> BluetoothStatus.WIFI
        }

    /** A network callback invalidates old probes without interrupting a Bluetooth key. */
    fun networkChanged() {
        generation.incrementAndGet()
        if (way == Way.WIFI) way = Way.NEW
        nextProbe = 0L
    }

    /** Ordered worker calls. Keep the preference on Wi-Fi without opening a Bluetooth link. */
    @Synchronized
    fun pointer(open: Boolean) {
        val connection = synchronized(guard) {
            if (stopped || !active() || pointerOpen == open) return
            pointerOpen = open
            channel?.connection
        }
        connection?.pointer(open)
    }

    /** The route's single status worker reads the target at the normal meter cadence. A
     * retiring stream cannot supply a reading to its successor, even for the same TV. */
    fun refreshVolume(saved: () -> VolumeRoute) {
        val stream = channel ?: return
        if (!viaBluetooth || radio != BluetoothStatus.CONNECTED || now() < stream.nextVolume) return
        val next = BluetoothVolume.read({ path ->
            bluetooth("GET", path, null)?.data ?: throw IOException("Volume route changed.")
        }, saved)
        stream.nextVolume = now() + ControlTime.VOLUME
        if (stream !== channel || !viaBluetooth || stream.volume == next) return
        stream.volume = next
        volumeChanged()
    }

    /** A volume or sync operation owns one transport. An old bar step must never acquire
     * a second leg on Bluetooth, and a stale target must never send an absolute level. */
    fun volumeExchange(method: String, path: String, body: JSONObject?): DeviceReply {
        checkRunning()
        return bluetooth(method, path, body, volumeOnly = true) ?: throw CancellationException()
    }

    /** Only this explicit request can save the first address. It always requires a fresh LAN read. */
    fun enable() = synchronized(probe) {
        checkRunning()
        if (enabled) return@synchronized
        inspect()
        val offered = offer?.address ?: return@synchronized
        checkRunning()
        remember(offered)
        address = offered
    }

    /** Called periodically while visible. A recovering LAN never makes a Bluetooth key wait. */
    fun refresh(settings: Boolean) {
        if (stopped) return
        if (way == Way.NEW || (settings || viaBluetooth) && now() >= nextProbe) {
            synchronized(probe) {
                if (!stopped && (way == Way.NEW || now() >= nextProbe)) inspect()
            }
        }
        if (!enabled) return
        val reason = blocked()
        if (reason != null) {
            disconnect(reason)
            return
        }
        if (way == Way.WIFI) {
            if (information == BluetoothStatus.PERMISSION || information == BluetoothStatus.RADIO_OFF)
                information = BluetoothStatus.READY
            return
        }
        if (viaBluetooth && now() - (lastReply ?: -ControlTime.KEEP_ALIVE) >= ControlTime.KEEP_ALIVE) {
            // Authenticates even a pre-warmed channel. A standby TV need not be playing or awake.
            bluetooth("GET", BLUETOOTH_PATH, null)
        }
    }

    private fun inspect() {
        val ticket = generation.get()
        offer = null
        try {
            val reply = if (!enabled || blocked() != null) {
                lan("GET", BLUETOOTH_PATH, null, null)
            } else {
                val attempt = LanAttempt(ControlTime.CONNECT) { !stopped && active() }
                attempt.run({ false }) { lan("GET", BLUETOOTH_PATH, null, attempt) }
            }
            if (ticket != generation.get() || stopped) return
            val value = BluetoothOffer.read(reply.data.optJSONObject("ITEM"))
            offer = value
            wifi(when {
                value == null -> BluetoothStatus.UNSUPPORTED
                value.address == null -> BluetoothStatus.TV_OFF
                else -> BluetoothStatus.READY
            })
            if (value != null && enabled && value.address != address) {
                address = value.address
                remember(value.address)
            }
        } catch (error: RemoteException) {
            if (ticket != generation.get() || stopped) return
            wifi(if (error.notOffered) BluetoothStatus.UNSUPPORTED else BluetoothStatus.UNAVAILABLE)
        } catch (error: IOException) {
            if (ticket == generation.get() && !stopped) lostWifi(error)
        } finally {
            if (ticket == generation.get())
                nextProbe = now() + if (viaBluetooth) ControlTime.RETRY_WIFI else ControlTime.CHECK_SWITCH
        }
    }

    private fun wifi(result: BluetoothStatus) {
        val changed = viaBluetooth
        trustFailure = null
        information = result
        way = Way.WIFI
        // Let an in-flight request finish on its own stream. No future request will join it.
        synchronized(guard) {
            val idle = channel?.users == 0
            detach()?.takeIf { idle }
        }?.close()
        if (changed) volumeChanged()
    }

    private fun lostWifi(error: IOException) {
        val changed = !viaBluetooth
        if (error is SSLException) trustFailure = error
        information = BluetoothStatus.UNAVAILABLE
        way = Way.BLUETOOTH
        if (changed) volumeChanged()
    }

    /** One lost reply does not prove that Wi-Fi is down. Poll that same operation if the TV
     * still answers the pinned LAN probe. Never forward a wide page or its poll to the radio. */
    private fun checkPageRoute() {
        synchronized(probe) {
            if (enabled && !viaBluetooth && blocked() == null) inspect()
        }
        checkRunning()
        if (viaBluetooth) throw LibraryHandover()
    }

    fun exchange(
        method: String,
        path: String,
        body: JSONObject?,
        // A PUT carries its own limit. The model also marks the matching bodyless GET polls.
        wide: Boolean = path == LIBRARY_PATH && (body?.optInt("LIMIT") ?: 0) > 8,
    ): DeviceReply {
        checkRunning()
        if (!enabled) return lan(method, path, body, null)
        blocked()?.let {
            disconnect(it)
            return lan(method, path, body, null)
        }
        if (enabled && way == Way.NEW) synchronized(probe) {
            if (enabled && way == Way.NEW) inspect()
        }
        checkRunning()
        if (!enabled || blocked() != null) return lan(method, path, body, null)
        val startedOnRadio = viaBluetooth
        if (wide && startedOnRadio) throw LibraryHandover()
        if (!startedOnRadio) {
            val ticket = generation.get()
            val attempt = LanAttempt { !stopped && active() }
            try {
                val result = attempt.run({
                    synchronized(probe) {
                        if (ticket == generation.get() && !stopped && !viaBluetooth) inspect()
                        !viaBluetooth
                    }
                }) { lan(method, path, body, attempt) }
                if (wide && (ticket != generation.get() || viaBluetooth)) checkPageRoute()
                return result
            } catch (error: IOException) {
                if (stopped || !enabled) throw error
                if (wide) {
                    checkPageRoute()
                    throw error
                }
                if (ticket == generation.get()) lostWifi(error)
                if (method != "GET" && !attempt.notConnected()) throw error
                if (ticket != generation.get() && !viaBluetooth) {
                    synchronized(probe) {
                        if (way == Way.NEW && enabled) inspect()
                    }
                    checkRunning()
                    // The network changed while establishing the request. A newly confirmed LAN
                    // may take it once. If the probe also failed, use the saved radio channel.
                    if (way == Way.WIFI) return lan(method, path, body, null)
                }
            }
        }
        val reply = try {
            bluetooth(method, path, body)
        } catch (error: IOException) {
            // A cut-off read can use a recovered LAN. A failed write or a read already
            // handed over from Wi-Fi must never bounce back.
            if (startedOnRadio && method == "GET" && error !is ChannelBusy && enabled) {
                synchronized(probe) { if (enabled && way != Way.WIFI) inspect() }
                checkRunning()
                if (way == Way.WIFI) return lan(method, path, body, null)
            }
            throw trustFailure ?: error
        }
        // A returning Wi-Fi probe can win just before the worker claims the channel.
        // No request was handed to Bluetooth in that case, including for a key.
        if (reply != null) return reply
        checkRunning()
        return lan(method, path, body, null)
    }

    private fun bluetooth(
        method: String, path: String, body: JSONObject?, volumeOnly: Boolean = false,
    ): DeviceReply? {
        blocked()?.let {
            disconnect(it)
            throw IOException("Bluetooth is unavailable.")
        }
        val stream = synchronized(guard) {
            if (way == Way.WIFI) return null
            if (!viaBluetooth) throw IOException("Bluetooth route ended.")
            if (volumeOnly && (channel?.connection?.closed != false || !volume.adjustable))
                throw CancellationException()
            val target = address ?: throw IOException("Bluetooth is disabled.")
            if (channel?.connection?.closed != false) {
                try {
                    pause.check(method, path, now())
                } catch (error: Exception) {
                    radio = BluetoothStatus.UNAVAILABLE
                    throw error
                }
            }
            val link = channel?.takeUnless { it.connection.closed } ?: Stream(create(target)).also {
                if (pointerOpen) it.connection.pointer(true)
                lastReply = null
                channel = it
                radio = BluetoothStatus.CONNECTING
            }
            link.users++
            link
        }
        val connection = stream.connection
        try {
            val pointing = method == "PUT" && path == POINTER_PATH
            // The first TLS handshake may need several advertising intervals. No pointer
            // bytes have been sent yet. Give the write itself a short reply deadline.
            if (pointing && lastReply == null) connection.open(ControlTime.CHANNEL)
            // An isolated X has no heartbeat to meet. Let it wait behind a slow status
            // read instead of losing the final release without ever writing a byte.
            val timeout = if (pointing && !body.isPointerRelease()) POINTER_INTERVAL_MS else ControlTime.CHANNEL
            val reply = connection.exchange(method, path, body, timeout)
            pause.answered(null, now())
            synchronized(guard) {
                if (stream === channel) {
                    lastReply = now()
                    radio = BluetoothStatus.CONNECTED
                }
            }
            return reply
        } catch (error: Exception) {
            val drop = error !is ChannelBusy && (error !is RemoteException || error.needsPairing)
            if (error is RemoteException) pause.answered(error, now())
            if (drop || connection.closed) pause.linkEnded()
            if (drop) {
                synchronized(guard) {
                    if (stream === channel) {
                        radio = if (error is SecurityException) BluetoothStatus.PERMISSION
                        else BluetoothStatus.UNAVAILABLE
                        detach()
                    }
                }
                connection.close()
            }
            throw error
        } finally {
            synchronized(guard) {
                stream.users--
                when {
                    stream.users != 0 -> null
                    stream !== channel -> connection
                    !viaBluetooth || connection.closed -> detach()
                    else -> null
                }
            }?.close()
        }
    }

    private fun detach(): BluetoothConnection? {
        lastReply = null
        val old = channel
        channel = null
        if (way == Way.BLUETOOTH && old != null) volumeChanged()
        return old?.connection
    }

    private fun disconnect(reason: BluetoothStatus) {
        radio = reason
        if (way == Way.WIFI && information == BluetoothStatus.READY) information = reason
        synchronized(guard) { detach() }?.close()
    }

    private fun checkRunning() {
        if (stopped || !active()) throw IOException("Remote closed.")
    }

    override fun close() {
        stopped = true
        generation.incrementAndGet()
        disconnect(BluetoothStatus.UNAVAILABLE)
    }
}

/** A queue deadline expires before the caller owns the stream. The active request may finish. */
internal class ChannelBusy : java.net.SocketTimeoutException()
