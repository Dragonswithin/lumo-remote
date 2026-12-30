/**
 * Checks the platform HTTPS client against an emulator-only TLS server that takes one Back key
 * and closes before replying. The instrumentation worker uses the real client. A second worker
 * counts complete requests across reconnects. No saved state, discovery or device addresses.
 * A replay, unexpected success, missing warm connection or timeout fails the check.
 */
package app.lumoremote.testing

import android.app.Activity
import android.app.Instrumentation
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import app.lumoremote.*
import java.io.DataInputStream
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import org.json.JSONObject

class LanKeyCheck : Instrumentation() {
    private enum class Case { COLD, REUSED, STALE }

    private val local = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private var stage = "emulator guard"
    private val metrics = StringBuilder()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val trial = runCatching { verify() }
        val report = Bundle().apply {
            putString("result", if (trial.isSuccess) "PASS" else "FAIL")
            putString("stage", stage)
            putString("metrics", metrics.toString())
            trial.exceptionOrNull()?.let { putString("failure", it.javaClass.simpleName) }
        }
        finish(if (trial.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, report)
    }

    private fun verify() {
        check(Build.VERSION.SDK_INT == 37 && Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        stage = "virtual network"
        val manager = targetContext.getSystemService(ConnectivityManager::class.java)
        // A deliberately offline AVD has Wi-Fi but no validated default network.
        @Suppress("DEPRECATION")
        val network = manager.allNetworks.first { network ->
            manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
        stage = "synthetic certificate"
        val identity = TestCastIdentity()
        val pin = SmartCastProtocol.sha256Hex(identity.peer.encoded)
        val store = KeyStore.getInstance(KeyStore.getDefaultType())
        store.load(null)
        val password = charArrayOf()
        store.setKeyEntry("fixture", identity.tls.private, password, arrayOf(identity.peer, identity.root))
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keys.init(store, password)
        val tls = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        for (routed in listOf(false, true)) for (test in Case.entries) {
            stage = (if (routed) "routed-" else "") + test.name.lowercase()
            tls.serverSocketFactory.createServerSocket(0, 4, local).use { listener ->
                exercise(test, listener, tv(network, listener.localPort, pin, routed))
            }
        }
        stage = "refused"
        // Reserve the port without listening, so it cannot be taken by another emulator service.
        Socket().use { reserved ->
            reserved.bind(InetSocketAddress(local, 0))
            val client = tv(network, reserved.localPort, pin, true)
            val error = runCatching { client.key("back", "tv") }.exceptionOrNull()
            check(generateSequence(error) { it.cause }.any { it is ConnectException })
        }
        metrics.append("refused=yes")
        stage = "complete"
    }

    private fun tv(network: Network, port: Int, pin: String, routed: Boolean): Device {
        val endpoint = Endpoint("127.0.0.1", port, pin, "fixture")
        val client = SmartCastClient(endpoint.host, port, pin, network)
        return Device(DeviceTransport { peer, method, path, body ->
            check(peer == endpoint)
            val attempt = if (routed) LanAttempt() else null
            DeviceReply(client.call(method, path, peer.auth, body, 3000, attempt), pin)
        }, endpoint)
    }

    private fun exercise(test: Case, listener: ServerSocket, tv: Device) {
        val peer = Receiver(test)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val server = worker.submit { peer.listen(listener) }
            val error = try {
                if (test != Case.COLD) check(tv.power() == DevicePower.ON)
                if (test == Case.STALE) check(peer.closed.await(2, TimeUnit.SECONDS))
                runCatching { tv.key("back", "tv") }.exceptionOrNull()
            } finally {
                peer.finished = true
            }
            server.get(4, TimeUnit.SECONDS)
            metrics.append("$stage=${peer.presses} connections=${peer.connections} ")
            check(error is IOException || error is RemoteException)
            check(peer.reads == if (test == Case.COLD) 0 else 1)
            // A socket already known to be dead may fail before any request leaves the phone.
            check(peer.presses == 1 || test == Case.STALE && peer.presses == 0)
            if (test == Case.REUSED) check(peer.reused)
        } finally {
            worker.shutdownNow()
        }
    }

    private class Receiver(private val test: Case) {
        val closed = CountDownLatch(1)
        @Volatile var finished = false
        var connections = 0
        var reads = 0
        var presses = 0
        var reused = false

        fun listen(listener: ServerSocket) {
            listener.soTimeout = 500
            val deadline = SystemClock.elapsedRealtime() + 10_000
            while (SystemClock.elapsedRealtime() < deadline) {
                val done = finished
                val peer = try {
                    listener.accept()
                } catch (_: SocketTimeoutException) {
                    // A whole quiet interval after the call returned also covers reconnects.
                    if (done) return
                    continue
                }
                peer.use {
                    check(peer.inetAddress.isLoopbackAddress && ++connections <= 5)
                    peer.soTimeout = 2500
                    val input = DataInputStream(peer.getInputStream().buffered())
                    if (request(input)) {
                        reads++
                        val body = """{"STATUS":{"RESULT":"SUCCESS"},"ITEMS":[{"CNAME":"power_mode","VALUE":1}]}"""
                        val reply = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: keep-alive\r\n" +
                            "Content-Length: ${body.length}\r\n\r\n$body"
                        peer.getOutputStream().apply { write(reply.toByteArray()); flush() }
                        if (test == Case.STALE) return@use
                        check(!request(input))
                        reused = true
                    }
                    // The TV has acted. Close the TLS socket with no HTTP response to the PUT.
                    presses++
                }
                closed.countDown()
            }
            error("Receiver deadline")
        }

        /** Return true for the warm-up read, false after consuming one complete, validated key. */
        private fun request(input: DataInputStream): Boolean {
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                check(head.length < 8192)
                head.append(input.readUnsignedByte().toChar())
            }
            val lines = head.toString().split("\r\n")
            fun field(name: String) = lines.single { it.startsWith("$name:", ignoreCase = true) }
                .substringAfter(':').trim()
            check(field("AUTH") == "fixture")
            if (lines.first() == "GET /state/device/power_mode HTTP/1.1") return true
            check(lines.first() == "PUT $KEY_COMMAND HTTP/1.1")
            val length = field("Content-Length").toInt()
            check(length in 1..4096)
            val bytes = ByteArray(length)
            input.readFully(bytes)
            val key = JSONObject(bytes.decodeToString()).rows("KEYLIST").single()
            check(key.getInt("CODESET") == 4 && key.getInt("CODE") == 0 && key.string("ACTION") == "KEYPRESS")
            return false
        }
    }
}
