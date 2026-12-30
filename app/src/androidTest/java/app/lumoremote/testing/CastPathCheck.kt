/**
 * Checks Cast RTP and feedback across the disposable emulator's isolated Wi-Fi route. A fixed
 * fixture in a separate network namespace answers seven synthetic frames. Only the instrumentation
 * worker and relay touch sockets. Missing or unexpected replies fail within bounded waits.
 * No discovery, device control, saved state, addresses or identifiers in the results.
 */
package app.lumoremote.testing

import android.app.Activity
import android.app.Instrumentation
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import app.lumoremote.CastPackets
import app.lumoremote.CastStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PortUnreachableException
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel

internal val pathReceiver: InetAddress
    get() = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 57, 1))
internal const val PATH_PORT = 41000

class CastPathCheck : Instrumentation() {
    private var stage = "emulator guard"
    private var metrics = ""
    private var confirmations = 0

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val trial = runCatching { runCheck() }
        val result = Bundle()
        result.putString("result", if (trial.isSuccess) "PASS" else "FAIL")
        result.putString("stage", stage)
        result.putString("metrics", metrics)
        trial.exceptionOrNull()?.let { result.putString("failure", it.javaClass.simpleName) }
        finish(if (trial.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }

    private fun runCheck() {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        stage = "local network"
        val cm = checkNotNull(targetContext.getSystemService(ConnectivityManager::class.java))
        val network = checkNotNull((0..100).firstNotNullOfOrNull {
            @Suppress("DEPRECATION")
            cm.allNetworks.firstOrNull { candidate ->
                cm.getNetworkCapabilities(candidate)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                    cm.getLinkProperties(candidate)?.routes?.any { it.isDefaultRoute } == true
            }.also { if (it == null) SystemClock.sleep(150) }
        })
        stage = "media relay"
        val host = pathReceiver
        val picture = CastStream()
        val relay = CastTvFeedback(network, host, PATH_PORT, RECEIVER, 518, picture, CastStream(audio = true))
        try {
            relay.use { exchange(network, it, picture) }
        } finally {
            metrics = "confirmations=$confirmations " + relay.report()
        }
        stage = "relay counters"
        val counts = relay.traffic
        check(counts.sent == 7 && counts.media == 7 && counts.sentBytes == 8400L)
        check(counts.received == 4 && counts.receivedBytes == 2440L)
        check("rtcpUnknown=2[pt204f0b1180=2]" in metrics)
        // The host firewall may discard the changed-port replies before they reach the relay.
        check(counts.wrongPort in 0..3 && counts.recognized == 4 && confirmations == 4)
        // A separate socket sends one datagram to a deliberately closed endpoint on the same
        // offline fixture. A refusal at the peer may not propagate through both translations.
        stage = "refusal control"
        val refused = DatagramChannel.open().use { probe ->
            network.bindSocket(probe.socket())
            probe.configureBlocking(false)
            probe.connect(InetSocketAddress(host, PATH_PORT + 2))
            check(probe.write(ByteBuffer.allocate(1200)) == 1200)
            val until = SystemClock.elapsedRealtime() + 500
            val reply = ByteBuffer.allocate(64)
            try {
                while (SystemClock.elapsedRealtime() < until) {
                    check(probe.read(reply) == 0)
                    SystemClock.sleep(10)
                }
                false
            } catch (_: PortUnreachableException) {
                true
            }
        }
        metrics += " closedPortRefused=$refused"
        stage = "done"
    }

    private fun exchange(network: Network, relay: CastTvFeedback, picture: CastStream) {
        DatagramChannel.open().use { channel ->
            network.bindSocket(channel.socket())
            channel.configureBlocking(false)
            channel.connect(InetSocketAddress(relay.address, relay.port))
            val packets = CastPackets(picture, RECEIVER) { data ->
                check(data.remaining() == 1200 && channel.write(data) == 1200)
            }
            val reply = ByteBuffer.allocate(2048)
            // Finish before the relay's intentional three-second feedback interruption.
            val limit = SystemClock.elapsedRealtime() + 2800
            for (id in 0..6) {
                val wrongPort = id in 3..5
                stage = when {
                    wrongPort -> "changed port"
                    id == 6 -> "final confirmation"
                    else -> "initial confirmations"
                }
                packets.frame(ByteArray(1181) { (it + id).toByte() }, keyFrame = true, timestamp = id * 3000L)
                val until = minOf(limit, SystemClock.elapsedRealtime() + if (wrongPort) 120L else 550L)
                reply.clear()
                while (channel.read(reply) == 0 && SystemClock.elapsedRealtime() < until) SystemClock.sleep(5)
                check(SystemClock.elapsedRealtime() < limit)
                if (wrongPort) {
                    check(reply.position() == 0)
                } else {
                    reply.flip()
                    val expected = if (id == 2 || id == 6) 1200 else 20
                    check(reply.remaining() == expected && reply[16].toInt() == id)
                    check(packets.feedback(reply))
                    confirmations++
                }
            }
            check(packets.receiving && packets.oldest == null)
        }
    }

    private companion object {
        const val RECEIVER = 517
    }
}
