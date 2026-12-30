/**
 * Chooses a transport for one foreground, already paired TV. Only a read can cross over after
 * a timeout. A write always has one owner, even if the reply is lost. Workers perform probes
 * and requests outside the channel bookkeeping lock. The caller owns saving the address and
 * closing the route on exit. Errors propagate to the same callers as ordinary LAN errors.
 */
package app.lumoremote

import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLException
import org.json.JSONObject

internal interface BluetoothConnection : AutoCloseable {
    val closed: Boolean
    fun open(timeoutMs: Int)
    fun exchange(method: String, path: String, body: JSONObject?, timeoutMs: Int): DeviceReply
}

internal enum class BluetoothStatus {
    CHECKING, UNSUPPORTED, TV_OFF, READY, PERMISSION, RADIO_OFF, CONNECTING, CONNECTED, WIFI, UNAVAILABLE,
}

internal class BluetoothRoute(
    saved: BluetoothAddress?,
    private val lan: (String, String, JSONObject?, Int) -> DeviceReply,
    private val blocked: () -> BluetoothStatus?,
    private val create: (BluetoothAddress) -> BluetoothConnection,
    private val remember: (BluetoothAddress?) -> Unit,
    private val now: () -> Long,
) : AutoCloseable {
    private enum class Way { NEW, WIFI, BLUETOOTH }

    private val probe = Any()
    private val guard = Any()
    private val generation = AtomicLong()
    @Volatile private var stopped = false
    @Volatile private var way = Way.NEW
    @Volatile private var address = saved
    @Volatile private var offer: BluetoothOffer? = null
    @Volatile private var information = BluetoothStatus.CHECKING
    @Volatile private var radio = BluetoothStatus.CONNECTING
    @Volatile private var nextProbe = 0L
    @Volatile private var lastReply: Long? = null
    private var channel: BluetoothConnection? = null
    private var users = 0

    val enabled get() = address != null && !stopped
    val viaBluetooth get() = enabled && way == Way.BLUETOOTH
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
        if (viaBluetooth && now() - (lastReply ?: -KEEP_ALIVE) >= KEEP_ALIVE) {
            // Authenticates even a pre-warmed channel. A standby TV need not be playing or awake.
            bluetooth("GET", BLUETOOTH_PATH, null)
        }
    }

    private fun inspect() {
        val ticket = generation.get()
        offer = null
        try {
            val reply = lan("GET", BLUETOOTH_PATH, null, PROBE_MS)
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
        } catch (error: SSLException) {
            wifi(BluetoothStatus.UNAVAILABLE)
            throw error
        } catch (_: IOException) {
            if (ticket == generation.get() && !stopped) lostWifi()
        } finally {
            if (ticket == generation.get()) nextProbe = now() + if (viaBluetooth) 1_000 else 2_000
        }
    }

    private fun wifi(result: BluetoothStatus) {
        information = result
        way = Way.WIFI
        // Let an in-flight request finish on its own stream. No future request will join it.
        synchronized(guard) { if (users == 0) detach() else null }?.close()
    }

    private fun lostWifi() {
        information = BluetoothStatus.UNAVAILABLE
        way = Way.BLUETOOTH
    }

    fun exchange(method: String, path: String, body: JSONObject?): DeviceReply {
        checkRunning()
        if (enabled && way == Way.NEW) synchronized(probe) {
            if (enabled && way == Way.NEW) inspect()
        }
        checkRunning()
        if (!enabled) return lan(method, path, body, SmartCastClient.TIMEOUT_MS)
        if (!viaBluetooth) {
            val ticket = generation.get()
            try {
                return lan(method, path, body, if (method == "GET") READ_MS else SmartCastClient.TIMEOUT_MS)
            } catch (error: IOException) {
                if (error is SSLException || stopped || ticket != generation.get() || !enabled) throw error
                lostWifi()
                if (method != "GET") throw error
            }
        }
        return bluetooth(method, path, body)
    }

    private fun bluetooth(method: String, path: String, body: JSONObject?): DeviceReply {
        blocked()?.let {
            disconnect(it)
            throw IOException("Bluetooth is unavailable.")
        }
        val connection = synchronized(guard) {
            if (!viaBluetooth) throw IOException("Bluetooth route ended.")
            val target = address ?: throw IOException("Bluetooth is disabled.")
            val link = channel?.takeUnless { it.closed } ?: create(target).also {
                channel = it
                radio = BluetoothStatus.CONNECTING
            }
            users++
            link
        }
        try {
            val reply = connection.exchange(method, path, body, CHANNEL_MS)
            lastReply = now()
            radio = BluetoothStatus.CONNECTED
            return reply
        } catch (error: Exception) {
            if (error !is RemoteException || error.needsPairing) {
                radio = if (error is SecurityException) BluetoothStatus.PERMISSION else BluetoothStatus.UNAVAILABLE
                lastReply = null
                connection.close()
            }
            throw error
        } finally {
            synchronized(guard) {
                users--
                if (users == 0 && (!viaBluetooth || channel?.closed == true)) detach() else null
            }?.close()
        }
    }

    private fun detach(): BluetoothConnection? {
        lastReply = null
        return channel.also { channel = null }
    }

    private fun disconnect(reason: BluetoothStatus) {
        radio = reason
        if (way == Way.WIFI && information == BluetoothStatus.READY) information = reason
        synchronized(guard) { detach() }?.close()
    }

    private fun checkRunning() {
        if (stopped) throw IOException("Remote closed.")
    }

    override fun close() {
        stopped = true
        generation.incrementAndGet()
        disconnect(BluetoothStatus.UNAVAILABLE)
    }

    private companion object {
        const val PROBE_MS = 700
        const val READ_MS = 1_000
        const val CHANNEL_MS = 3_000
        const val KEEP_ALIVE = 15_000L
    }
}
