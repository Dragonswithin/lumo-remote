/**
 * Talks to a Samsung TV on the LAN network selected by DeviceNetwork. It reads the TV's
 * description over HTTPS and opens the remote channel: a TLS socket through [PinnedTls] to the
 * TV's encrypted port, then a [WebSocket] for [SamsungProtocol] messages. It also sends the
 * wake-up packet, a broadcast that needs no connection. Calls block a worker. The first channel
 * waits while the TV shows its Allow prompt, so the caller chooses the timeout. DeviceStore owns
 * the saved pin and token; nothing is persisted here. Network, certificate and device errors
 * propagate. A TV that refuses the phone, or lets nobody in, raises the [RemoteException] that
 * [SamsungProtocol.awaitAccepted] describes.
 */
package app.lumoremote

import android.net.Network
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket

/** An accepted connection. One thread reads events while others may send commands. */
internal interface SamsungLink : Closeable {
    /** The token to save: a new one from the TV, or the one this connection was opened with. */
    val token: String?

    fun send(command: String)

    /** The next event, or null once the TV has closed the channel. It waits as long as that takes. */
    fun next(): SamsungEvent?
}

internal class SamsungChannel(
    private val socket: Socket,
    private val messages: WebSocket,
    override val token: String?,
) : SamsungLink {
    override fun send(command: String) = messages.send(command)

    override fun next(): SamsungEvent? = messages.receive()?.let(SamsungProtocol::event)

    override fun close() {
        messages.close()
        runCatching { socket.close() }
    }
}

/** What setup needs from one Samsung TV. [SamsungClient] is the real one. */
internal interface SamsungTv {
    /** The certificate a first-contact connection saw, for the caller to pin from then on. */
    val seenFingerprint: String?

    fun info(timeoutMs: Int): SamsungInfo

    /** Waits for Allow on the TV and returns the token it hands out. */
    fun pair(name: String, timeoutMs: Int): String

    /** Ends a wait in [pair] from another thread. It only closes a socket, so any thread may call it. */
    fun cancel()

    /** [name] is what the TV shows in its Allow prompt. A null [token] asks the TV for one. */
    fun open(name: String, token: String?, timeoutMs: Int): SamsungLink

    /** Asks a sleeping TV to turn on. A broadcast gets no answer, so success is unknown. */
    fun wake(mac: String)
}

internal class SamsungClient(private val host: String, pin: String?, private val network: Network) : SamsungTv {
    private val tls = PinnedTls(pin)

    @Volatile private var waiting: Socket? = null

    init {
        require(isLanIpv4(host))
    }

    /** The single-use pairing client records the certificate from its own handshake. */
    override val seenFingerprint: String?
        get() = tls.seenFingerprint

    override fun pair(name: String, timeoutMs: Int): String =
        open(name, null, timeoutMs).use { it.token ?: throw RemoteException("Device gave no token.") }

    override fun cancel() {
        runCatching { waiting?.close() }
    }

    /** The TV's description, which needs no token. Setup uses it to recognise a Samsung TV. */
    override fun info(timeoutMs: Int): SamsungInfo {
        val url = URL("https", host, SamsungProtocol.PORT, "/api/v2/")
        val connection = network.openConnection(url, Proxy.NO_PROXY) as HttpsURLConnection
        connection.instanceFollowRedirects = false
        connection.sslSocketFactory = tls.socketFactory
        connection.hostnameVerifier = tls.hostnameVerifier
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        // Reading and closing every reply, even an error, lets Android reuse the connection.
        val status = connection.responseCode
        val stream = if (status < 400) connection.inputStream else connection.errorStream
        val reply = stream?.use {
            it.limited(MAX_INFO_BYTES) { RemoteException("Device reply exceeded expected size.") }
        }
        if (status != 200 || reply == null) throw RemoteException("Device returned an error.")
        return SamsungProtocol.info(reply.toString(Charsets.UTF_8))
    }

    override fun wake(mac: String) {
        val packet = SamsungProtocol.wakePacket(mac)
        DatagramSocket().use { socket ->
            network.bindSocket(socket)
            socket.broadcast = true
            socket.send(DatagramPacket(packet, packet.size, InetAddress.getByName("255.255.255.255"), WAKE_PORT))
        }
    }

    override fun open(name: String, token: String?, timeoutMs: Int): SamsungChannel {
        val plain = network.socketFactory.createSocket()
        waiting = plain
        try {
            plain.connect(InetSocketAddress(host, SamsungProtocol.PORT), CONNECT_TIMEOUT_MS)
            val secure = tls.socketFactory.createSocket(plain, host, SamsungProtocol.PORT, true) as SSLSocket
            secure.soTimeout = timeoutMs
            secure.startHandshake()
            val address = host + ":" + SamsungProtocol.PORT
            val path = SamsungProtocol.channelPath(name, token)
            val messages = WebSocket.open(secure.inputStream, secure.outputStream, address, path)
            val accepted = SamsungProtocol.awaitAccepted(messages::receive)
            // From here a reader waits for whatever the TV sends, however long that takes.
            secure.soTimeout = 0
            return SamsungChannel(secure, messages, accepted.token ?: token)
        } catch (error: Exception) {
            runCatching { plain.close() }
            throw error
        } finally {
            waiting = null
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 4000
        const val MAX_INFO_BYTES = 64 * 1024
        const val WAKE_PORT = 9
    }
}
