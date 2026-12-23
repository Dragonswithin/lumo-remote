/**
 * Runs a synthetic Cast receiver on an isolated Android emulator. The instrumentation worker
 * verifies control messages and decrypts both RTP tracks while workers run the production sender.
 * Keys and sockets last only for the test. Timeouts, mismatched sessions and bad frames fail it.
 */
package app.lumoremote.testing

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.SystemClock
import android.view.Display
import app.lumoremote.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import org.json.JSONArray
import org.json.JSONObject

internal class CastReceiverCheck(private val context: Context, private val audio: CastAudioCheck?) {
    private val identity = TestCastIdentity()
    private val id = "1234567890abcdef1234567890abcdef"
    private val connection = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
    private val network = checkNotNull(connection.activeNetwork)
    private val address = checkNotNull(connection.getLinkProperties(network)).linkAddresses
        .map { it.address }.filterIsInstance<Inet4Address>().first()
    private val running = AtomicBoolean(true)
    private val executor = Executors.newFixedThreadPool(2)

    fun run(
        screen: (Display) -> Unit,
        ready: (CastAudio?) -> Unit,
        consume: (ByteArray, Boolean, Long) -> Boolean,
    ) {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        try {
            server().use { server ->
                server.soTimeout = 8000
                server.bind(InetSocketAddress(address, CAST_PORT))
                discover(network)
                val opened = AtomicBoolean()
                val client = executor.submit {
                    CastChannel(identity.trust(), network, address).run(running::get, { opened.set(true) }) { media ->
                        val worker = executor.submit {
                            media.play(context, running::get, screen) { ready(media.audio) }
                        }
                        video = worker
                    }
                }
                try {
                    server.accept().use { peer ->
                        check(peer.inetAddress == address)
                        peer.soTimeout = 7000
                        exchange(peer, consume)
                    }
                } finally {
                    running.set(false)
                    client.get(8, TimeUnit.SECONDS)
                    checkNotNull(video).get(8, TimeUnit.SECONDS)
                }
                check(opened.get())
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Volatile private var video: java.util.concurrent.Future<*>? = null

    private fun discover(network: Network) {
        val name = checkNotNull(context.getSystemService(NsdManager::class.java))
        val registered = CountDownLatch(1)
        val callback = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = registered.countDown()
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
        }
        val info = NsdServiceInfo().apply {
            // Android before 13 advertises on every network and reports back on its own thread.
            if (Build.VERSION.SDK_INT >= 33) setNetwork(network)
            serviceName = "Lumo test display"
            serviceType = "_googlecast._tcp"
            port = CAST_PORT
            setAttribute("id", id)
            setAttribute("ca", "5")
        }
        if (Build.VERSION.SDK_INT >= 33) {
            name.registerService(info, NsdManager.PROTOCOL_DNS_SD, context.mainExecutor, callback)
        } else name.registerService(info, NsdManager.PROTOCOL_DNS_SD, callback)
        try {
            check(registered.await(6, TimeUnit.SECONDS)) { "Test receiver registration" }
            CastReceiver(checkNotNull(address.hostAddress), id).find(NsdSearch(context), network)
        } finally {
            name.unregisterService(callback)
        }
    }

    private fun server(): ServerSocket {
        val store = KeyStore.getInstance(KeyStore.getDefaultType())
        store.load(null)
        val password = charArrayOf()
        store.setKeyEntry("fixture", identity.tls.private, password, arrayOf(identity.peer, identity.root))
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        managers.init(store, password)
        val context = SSLContext.getInstance("TLS")
        context.init(managers.keyManagers, null, null)
        return context.serverSocketFactory.createServerSocket()
    }

    private fun exchange(peer: Socket, consume: (ByteArray, Boolean, Long) -> Boolean) {
        val input = DataInputStream(peer.inputStream)
        val output = DataOutputStream(peer.outputStream)
        identity.reply(CastMessage.read(input)).write(output)
        val first = CastMessage.read(input)
        val sender = first.source
        fun body(event: CastMessage) = JSONObject(event.payload.decodeToString())
        fun expect(type: String): JSONObject {
            val event = CastMessage.read(input)
            val data = body(event)
            check(event.source == sender && data.string("type") == type) { "Expected $type" }
            return data
        }
        fun reply(namespace: String, data: JSONObject, source: String = PLATFORM_RECEIVER) {
            CastMessage(source, sender, namespace, data.toString().toByteArray()).write(output)
        }
        val apps = JSONArray()
        fun status(command: JSONObject) = reply(
            "receiver",
            json(
                "type" to "RECEIVER_STATUS",
                "requestId" to command.getInt("requestId"),
                "status" to json("applications" to apps),
            ),
        )
        check(body(first).string("type") == "CONNECT")
        status(expect("GET_STATUS"))
        val launch = expect("LAUNCH")
        check(launch.string("appId") == CAST_MIRROR)
        apps.put(json("appId" to CAST_MIRROR, "sessionId" to "fixture", "transportId" to "fixture"))
        status(launch)
        expect("CONNECT")
        val offer = expect("OFFER")
        val streams = offer.getJSONObject("offer").rows("supportedStreams")
        val video = streams.single { it.string("type") == "video_source" }
        val sound = streams.single { it.string("type") == "audio_source" }
        check(sound.string("codecName") == "opus" && sound.getInt("channels") == 2)
        check(sound.string("timeBase") == "1/48000" && sound.getInt("rtpPayloadType") == 96)
        val receivers = JSONArray().put(517)
        val indexes = JSONArray().put(video.getInt("index"))
        if (audio != null) {
            receivers.put(518)
            indexes.put(sound.getInt("index"))
        }
        DatagramSocket(0, address).use { socket ->
            socket.soTimeout = 5000
            val answer = json(
                "udpPort" to socket.localPort,
                "ssrcs" to receivers,
                "sendIndexes" to indexes,
            )
            reply(
                "webrtc",
                json("type" to "ANSWER", "seqNum" to offer.getInt("seqNum"), "result" to "ok", "answer" to answer),
                "fixture",
            )
            expect("PING")
            reply("tp.heartbeat", json("type" to "PONG"))
            var heartbeat = SystemClock.elapsedRealtime() + 5200L
            receive(socket, video, sound, consume) {
                if (SystemClock.elapsedRealtime() >= heartbeat) {
                    expect("PING")
                    reply("tp.heartbeat", json("type" to "PONG"))
                    heartbeat += 5000L
                }
            }
        }
        running.set(false)
        var command = body(CastMessage.read(input))
        while (command.string("type") == "PING") command = body(CastMessage.read(input))
        check(command.string("type") == "STOP" && command.string("sessionId") == "fixture")
    }

    private fun receive(
        socket: DatagramSocket,
        stream: JSONObject,
        sound: JSONObject,
        consume: (ByteArray, Boolean, Long) -> Boolean,
        heartbeat: () -> Unit,
    ) {
        val picture = Track(stream, 517)
        val music = audio?.let { Track(sound, 518) }
        val bytes = ByteArray(1500)
        val end = SystemClock.elapsedRealtime() + 24000
        repeat(10000) {
            check(SystemClock.elapsedRealtime() < end) { "Timed out waiting for the page to change" }
            val packet = DatagramPacket(bytes, bytes.size)
            socket.receive(packet)
            check(packet.address == address)
            heartbeat()
            val data = ByteBuffer.wrap(bytes, 0, packet.length)
            if (data[1].toInt() and 255 == 200) {
                // A receiver continues acknowledging the last image when the page sits still.
                if (data.getInt(4) == picture.streamId) picture.acknowledge(socket, packet)
                else check(data.getInt(4) == music?.streamId)
                return@repeat
            }
            if (data[1].toInt() and 127 == 96) {
                val opus = checkNotNull(music).read(socket, packet, data) ?: return@repeat
                checkNotNull(audio).accept(opus, data.getInt(4) * 1000L / 48)
            } else {
                check(data[1].toInt() and 127 == 101)
                val video = picture.read(socket, packet, data) ?: return@repeat
                if (consume(video, data[12].toInt() and 128 != 0, data.getInt(4) * 1000L / 90)) return
            }
        }
        error("No decodable Cast picture")
    }

    private class Track(private val stream: JSONObject, private val receiver: Int) {
        val streamId = stream.getInt("ssrc")
        private val key = SecretKeySpec(stream.string("aesKey").hexToByteArray(), "AES")
        private val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        private val frame = ByteBuffer.allocate(1_048_576)
        private var id = 0

        fun acknowledge(socket: DatagramSocket, packet: DatagramPacket) {
            if (id == 0) return
            val response = ByteBuffer.allocate(20).putInt(0x8fce0004.toInt()).putInt(receiver)
                .putInt(streamId).putInt(0x43415354).put((id - 1).toByte()).put(0).putShort(250).array()
            socket.send(DatagramPacket(response, response.size, packet.socketAddress))
        }

        fun read(socket: DatagramSocket, packet: DatagramPacket, data: ByteBuffer): ByteArray? {
            check(data.getInt(8) == streamId && (data[13].toInt() and 255) == id % 256)
            frame.put(packet.data, 19, packet.length - 19)
            if (data[1].toInt() and 128 == 0) return null
            val iv = ByteBuffer.wrap(stream.string("aesIvMask").hexToByteArray())
            iv.putInt(8, iv.getInt(8) xor id)
            cipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(iv.array()))
            val payload = cipher.doFinal(frame.array(), 0, frame.position())
            frame.clear()
            id++
            acknowledge(socket, packet)
            return payload
        }
    }
}
