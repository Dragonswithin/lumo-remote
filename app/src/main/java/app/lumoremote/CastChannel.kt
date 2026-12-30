/**
 * Owns one authenticated Google Cast control channel on a paired TV's Wi-Fi or Ethernet network.
 * A worker runs TLS, the nonce challenge, status, wallpaper, mirroring and heartbeats. A watchdog
 * bounds even a stalled handshake or write. No persistence or device credentials. Errors are
 * mapped to fixed connection, verification, launch or disconnect messages.
 */
package app.lumoremote

import android.annotation.SuppressLint
import android.net.Network
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

internal class CastChannel(
    private val trust: CastTrust,
    private val network: Network,
    private val address: InetAddress,
    private val video: CastVideo = CastVideo.HD,
    private val encoderName: String? = null,
) {
    private val deadline = AtomicLong()

    fun checkReceiver(active: () -> Boolean) =
        withSession(active, Guidance(R.string.cast_status_missing)) { session, _, _ ->
            limit(5000)
            session.mirrorRunning()
        }

    fun wallpaper(authorize: () -> Unit) =
        withSession({ true }, Guidance(R.string.chromecast_unconfirmed)) { session, _, _ ->
            limit(12000)
            authorize()
            session.wallpaper()
        }

    fun run(
        active: () -> Boolean,
        authorize: () -> Unit,
        withSound: Boolean = true,
        ready: (CastMedia) -> Unit,
    ) {
        // Once LAUNCH goes out, cancellation must still allow its reply and the Stop status
        // through. The socket timeout and watchdog bound both waits on this worker.
        var awaitingLaunch = false
        var stopping = false
        val connected = { awaitingLaunch || stopping || active() }
        withSession(connected, Guidance(R.string.cast_declined)) { session, tls, input ->
            try {
                limit(18000)
                val destination = session.start(withSound, video, onLaunched = {
                    awaitingLaunch = false
                    check(active())
                }) {
                    check(active())
                    authorize()
                    check(active())
                    awaitingLaunch = true
                }
                if (!active()) return@withSession
                limit(5000)
                ready(CastMedia(network, address, session.stream, session.sound, destination, encoderName))
                watch(tls, input, session, active)
            } finally {
                stopping = true
                limit(2500)
                runCatching { tls.soTimeout = 2000 }
                runCatching { session.stop() }
            }
        }
    }

    private fun <T> withSession(
        active: () -> Boolean,
        failure: Guidance,
        use: (CastSession, SSLSocket, DataInputStream) -> T,
    ): T = authenticated(active, failure) { tls, input, output ->
        val session = CastSession(
            { it.write(output) },
            {
                check(active())
                CastMessage.read(input)
            },
        )
        use(session, tls, input)
    }

    /** Supply the control streams only after the signed challenge binds the receiver to this TLS connection. */
    fun <T> authenticated(
        active: () -> Boolean,
        failure: Guidance,
        use: (SSLSocket, DataInputStream, DataOutputStream) -> T,
    ): T {
        val guard = Executors.newSingleThreadScheduledExecutor()
        try {
            check(active())
            return network.socketFactory.createSocket().use { tcp ->
                limit(6000)
                guard.scheduleWithFixedDelay(
                    {
                        if (System.nanoTime() >= deadline.get()) runCatching { tcp.close() }
                    },
                    250,
                    250,
                    TimeUnit.MILLISECONDS,
                )
                connect(tcp).use { tls ->
                    val input = DataInputStream(tls.inputStream.buffered())
                    val output = DataOutputStream(tls.outputStream)
                    authenticate(tls, input, output)
                    check(active())
                    use(tls, input, output)
                }
            }
        } catch (error: Exception) {
            if (error is GuidedFailure || error is SecurityException) throw error
            throw ConnectionProblem(failure, error)
        } finally {
            guard.shutdownNow()
        }
    }

    fun limit(milliseconds: Long) {
        deadline.set(System.nanoTime() + milliseconds * 1_000_000)
    }

    private fun connect(tcp: Socket): SSLSocket {
        try {
            tcp.connect(InetSocketAddress(address, CAST_PORT), 3000)
            tcp.tcpNoDelay = true
            val tls = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(CastHandshake), null)
            }
            val socket = tls.socketFactory.createSocket(tcp, address.hostAddress, CAST_PORT, true) as SSLSocket
            socket.soTimeout = 4500
            socket.startHandshake()
            return socket
        } catch (error: Exception) {
            throw ConnectionProblem(Guidance(R.string.cast_offline), error)
        }
    }

    private fun authenticate(tls: SSLSocket, input: DataInputStream, output: DataOutputStream) {
        try {
            limit(5000)
            val peer = tls.session.peerCertificates.first() as X509Certificate
            trust.challenge().write(output)
            trust.verify(CastMessage.read(input), peer)
        } catch (error: Exception) {
            throw ConnectionProblem(Guidance(R.string.cast_auth_failed), error)
        }
    }

    private fun watch(
        socket: Socket,
        input: DataInputStream,
        session: CastSession,
        active: () -> Boolean,
    ) {
        try {
            var nextPing = System.nanoTime()
            var lastReply = nextPing
            while (active()) {
                limit(4500)
                val now = System.nanoTime()
                check(now - lastReply < 14_000_000_000L)
                if (now >= nextPing) {
                    session.ping()
                    nextPing = now + 5_000_000_000L
                }
                socket.soTimeout = 350
                input.mark(1)
                try {
                    if (input.read() < 0) throw EOFException()
                } catch (_: SocketTimeoutException) {
                    continue
                }
                input.reset()
                socket.soTimeout = 3000
                if (session.handle(CastMessage.read(input)) != null) lastReply = System.nanoTime()
            }
        } catch (error: Exception) {
            throw ConnectionProblem(Guidance(R.string.cast_lost), error)
        }
    }

    // Cast uses a short-lived TLS leaf. The only outbound payload permitted before its signature
    // is verified against the embedded Cast roots is a fresh random challenge. SmartCast's HTTPS
    // pinning, trust store and credentials are separate and never used by this socket.
    @SuppressLint("CustomX509TrustManager")
    private object CastHandshake : X509TrustManager {
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            val peer = chain.firstOrNull() ?: throw CertificateException()
            checkCastLifetime(peer, Date())
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
            throw CertificateException()

        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }
}
