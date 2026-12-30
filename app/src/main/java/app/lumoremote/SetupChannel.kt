/**
 * One TLS 1.3 connection to the TV whose code was scanned, over its Bluetooth channel. The
 * certificate must be the one in the code. Calls block on the setup worker and each has its own
 * deadline. Another thread may close the connection to end any call. A failed call makes it
 * unusable, and [CodePairing] decides whether to open another. No scanning, bonding, saved state
 * or logging.
 */
package app.lumoremote

import android.content.Context
import android.net.ssl.SSLEngines
import androidx.annotation.RequiresApi
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLEngine
import org.json.JSONObject

internal const val SETUP_PATH = "/lumo/setup"

/** The device that answered is not the TV that showed the code. Another attempt cannot help. */
internal class OtherTelevision : IOException()

internal interface SetupConnection : AutoCloseable {
    fun open(timeoutMs: Int)

    /** Bytes that only the two ends of this connection can calculate. */
    fun exported(): ByteArray

    /** Returns the ITEM of a successful reply. A refusal is a [RemoteException] with its result. */
    fun exchange(body: JSONObject, auth: String?, timeoutMs: Int): JSONObject

    /** Reads the TV's Bluetooth offer with the new key, like any paired phone. */
    fun claim(auth: String, timeoutMs: Int)
}

internal class SetupChannel(
    private val pin: String,
    private val export: (SSLEngine) -> ByteArray?,
    private val create: () -> BluetoothLink,
) : SetupConnection {
    private val engine = PinnedTls(pin).streamEngine().apply { enabledProtocols = arrayOf("TLSv1.3") }
    private val raw = AtomicReference<BluetoothLink?>()
    private var stream: PinnedStream? = null
    @Volatile private var closed = false

    override fun open(timeoutMs: Int) = within(timeoutMs) {
        val link = create()
        raw.set(link)
        // A close racing with creation must see this link or be observed before connect.
        ensureOpen()
        link.connect()
        ensureOpen()
        stream = PinnedStream(engine, link.input, link.output, link.transmitSize)
    }

    override fun exported(): ByteArray {
        val bytes = export(engine)
        if (bytes?.size != SETUP_EXPORT_BYTES) throw IOException("No exported key material.")
        return bytes
    }

    override fun exchange(body: JSONObject, auth: String?, timeoutMs: Int): JSONObject = within(timeoutMs) {
        val tls = stream ?: throw IOException("Setup channel closed.")
        val peer = Endpoint(NO_ADDRESS, 443, pin, auth)
        tls.send(BluetoothHttp.request(peer, "PUT", SETUP_PATH, body))
        val response = BluetoothHttp.response(tls, SETUP_PATH)
        val item = SmartCastClient.readReply(response.status, response.body.inputStream(), MAX_REPLY)
            .optJSONObject("ITEM")
        if (item?.opt("VERSION") != 1) throw IOException("Unknown setup reply.")
        item
    }

    override fun claim(auth: String, timeoutMs: Int) {
        within(timeoutMs) {
            val tls = stream ?: throw IOException("Setup channel closed.")
            tls.send(BluetoothHttp.request(Endpoint(NO_ADDRESS, 443, pin, auth), "GET", BLUETOOTH_PATH, null))
            val response = BluetoothHttp.response(tls, BLUETOOTH_PATH)
            SmartCastClient.readReply(response.status, response.body.inputStream(), MAX_REPLY)
        }
    }

    private fun <T> within(timeoutMs: Int, action: () -> T): T {
        ensureOpen()
        val running = AtomicBoolean(true)
        val alarm = BluetoothChannel.deadlines.schedule(
            { if (running.getAndSet(false)) close() }, timeoutMs.toLong(), TimeUnit.MILLISECONDS,
        )
        try {
            val result = action()
            if (!running.getAndSet(false)) throw SocketTimeoutException()
            ensureOpen()
            return result
        } catch (error: Exception) {
            val expired = !running.getAndSet(false)
            if (error !is RemoteException) close()
            if (generateSequence<Throwable>(error) { it.cause }.take(8).any { it is CertificateException })
                throw OtherTelevision()
            if (expired) throw SocketTimeoutException()
            throw error
        } finally {
            alarm.cancel(false)
        }
    }

    private fun ensureOpen() {
        if (closed) throw IOException("Setup channel closed.")
    }

    override fun close() {
        closed = true
        try {
            raw.getAndSet(null)?.close()
        } catch (_: IOException) {
            // The channel is already unusable. Preserve the original failure.
        }
    }

    companion object {
        private const val MAX_REPLY = 4096

        @RequiresApi(BLUETOOTH_MIN_API)
        fun over(context: Context, code: SetupCode) = SetupChannel(
            code.pin,
            // An empty context and a missing one are different inputs. The contract says empty.
            { SSLEngines.exportKeyingMaterial(it, SETUP_EXPORT_LABEL, ByteArray(0), SETUP_EXPORT_BYTES) },
        ) {
            BluetoothRadio(context, code.address) { task, delay ->
                BluetoothChannel.deadlines.schedule(task, delay, TimeUnit.MILLISECONDS)
            }
        }
    }
}
