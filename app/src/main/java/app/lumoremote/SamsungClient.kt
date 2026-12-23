/**
 * Talks to a Samsung TV on the LAN network selected by DeviceNetwork. It reads the TV's
 * description over HTTPS and opens the remote channel: a TLS socket through [PinnedTls] to the
 * TV's encrypted port, then a [WebSocket] for [SamsungProtocol] messages. It also sends the
 * wake-up packet, a broadcast that needs no connection. Calls block a worker. The first channel
 * waits while the TV shows its Allow prompt, so the caller chooses the timeout. DeviceStore owns
 * the saved pin and token; nothing is persisted here. Network, certificate and device errors
 * propagate, and a refusal by the TV is a [RemoteException] with the result UNAUTHORIZED.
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

/** An accepted connection. One worker reads events while others may send commands. */
internal class SamsungChannel(
    private val socket: Socket,
    private val messages: WebSocket,
    /** The token to save: a new one from the TV, or the one this connection was opened with. */
    val token: String?,
) : Closeable {
    fun send(command: String) = messages.send(command)

    /** The next event, or null once the TV has closed the channel. */
    fun next(): SamsungEvent? = messages.receive()?.let(SamsungProtocol::event)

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
        if (connection.responseCode != 200) throw RemoteException("Device returned an error.")
        val reply = connection.inputStream.use {
            it.limited(MAX_INFO_BYTES) { RemoteException("Device reply exceeded expected size.") }
        }
        return SamsungProtocol.info(reply.toString(Charsets.UTF_8))
    }

    /** [name] is what the TV shows in its Allow prompt. A null [token] asks the TV for one. */
    fun open(name: String, token: String?, timeoutMs: Int): SamsungChannel {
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
            // The TV may report other remotes or its own state before it answers this phone.
            repeat(MAX_EVENTS_BEFORE_ANSWER) {
                val text = messages.receive() ?: throw RemoteException("Device closed the connection.")
                when (val event = SamsungProtocol.event(text)) {
                    is SamsungEvent.Connected -> return SamsungChannel(secure, messages, event.token ?: token)
                    SamsungEvent.Unauthorized -> throw RemoteException("Device refused this phone.", "UNAUTHORIZED")
                    is SamsungEvent.Failed -> throw RemoteException("Device reported an error.")
                    is SamsungEvent.Apps,
                    is SamsungEvent.Other -> Unit
                }
            }
            throw RemoteException("Device did not answer the connection request.")
        } catch (error: Exception) {
            runCatching { plain.close() }
            throw error
        } finally {
            waiting = null
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 4000
        private const val MAX_EVENTS_BEFORE_ANSWER = 16
        private const val MAX_INFO_BYTES = 64 * 1024
        private const val WAKE_PORT = 9

        /** Asks a sleeping TV to turn on. A broadcast gets no answer, so success is unknown. */
        fun wake(network: Network, mac: String) {
            val packet = SamsungProtocol.wakePacket(mac)
            DatagramSocket().use { socket ->
                network.bindSocket(socket)
                socket.broadcast = true
                socket.send(DatagramPacket(packet, packet.size, InetAddress.getByName("255.255.255.255"), WAKE_PORT))
            }
        }
    }
}
