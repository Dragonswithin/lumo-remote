/**
 * Opens a Samsung TV's remote channel on the LAN network selected by DeviceNetwork: a TLS socket
 * through [PinnedTls] to the TV's encrypted port, then a [WebSocket] for [SamsungProtocol]
 * messages. Calls block a worker. The first connection waits while the TV shows its Allow prompt,
 * so the caller chooses the timeout. DeviceStore owns the saved pin and token; nothing is
 * persisted here. Network, certificate and device errors propagate, and a refusal by the TV is a
 * [RemoteException] with the result UNAUTHORIZED.
 */
package app.lumoremote

import android.net.Network
import java.io.Closeable
import java.net.InetSocketAddress
import java.net.Socket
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

internal class SamsungClient(private val host: String, pin: String?, private val network: Network) {
    private val tls = PinnedTls(pin)

    init {
        require(isLanIpv4(host))
    }

    /** The single-use pairing client records the certificate from its own handshake. */
    val seenFingerprint: String?
        get() = tls.seenFingerprint

    /** [name] is what the TV shows in its Allow prompt. A null [token] asks the TV for one. */
    fun open(name: String, token: String?, timeoutMs: Int): SamsungChannel {
        val plain = network.socketFactory.createSocket()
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
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 4000
        const val MAX_EVENTS_BEFORE_ANSWER = 16
    }
}
