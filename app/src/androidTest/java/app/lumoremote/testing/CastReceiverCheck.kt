/**
 * Runs a synthetic Cast receiver on an isolated Android emulator. The instrumentation worker
 * verifies the offered video form and both RTP clocks, and decrypts the tracks while workers run the sender.
 * A test can delay confirmations, drop video feedback or deliver a late reply after Stop. Two rehearsal
 * workers handle control and media, including broadcast replies and a rejected first offer.
 * Projection runs in a separate test process. It checks the requested tracks and UDP silence
 * after confirmed Stop or a sender disconnect between control messages once video has arrived.
 * The plain path rehearsal leaves media to the isolated UDP fixture. The port check repeats just
 * the control exchange on one authenticated connection, advertising two different ports. Keys and
 * sockets last only for the test. Missing status after Stop, timeouts and bad frames fail it.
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
import java.io.EOFException
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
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

internal class CastReceiverCheck(
    private val context: Context,
    private val audio: CastAudioCheck?,
    private val form: CastVideo = CastVideo.HD,
    private val dropVideoFeedback: () -> Boolean = { false },
    private val onStop: ((deliverLateFeedback: () -> Unit) -> Unit)? = null,
    private val holdBack: () -> Long = { 0 },
) {
    private val identity = TestCastIdentity()
    private val id = "1234567890abcdef1234567890abcdef"
    private val connection = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
    private val network = checkNotNull(connection.activeNetwork)
    private val address = checkNotNull(connection.getLinkProperties(network)).linkAddresses
        .map { it.address }.filterIsInstance<Inet4Address>().first()
    private val running = AtomicBoolean(true)
    private val executor = Executors.newFixedThreadPool(2)
    private var withheld: DatagramPacket? = null

    private class Projection(val withSound: Boolean) {
        // The projection check includes a silent start and a 30-second pause.
        val deadline = SystemClock.elapsedRealtime() + 120_000L
        @Volatile var picture = false
    }

    /** Blocks on the receiver worker. False means the sender disconnected without Stop. */
    fun project(
        withSound: Boolean,
        onListening: (ByteArray) -> Unit,
        consume: (ByteArray, Boolean, Long) -> Unit,
    ): Boolean {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(!withSound || audio != null)
        try {
            return server().use { listener ->
                listener.soTimeout = 45_000
                listener.bind(InetSocketAddress(address, CAST_PORT))
                onListening(identity.root.encoded)
                listener.accept().use { peer ->
                    check(peer.inetAddress == address)
                    peer.soTimeout = 7000
                    val projection = Projection(withSound)
                    exchange(peer, { bytes, key, pts ->
                        consume(bytes, key, pts)
                        projection.picture = true
                        false
                    }, projection = projection)
                }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    // Peek only at the start of a message. A partial Stop or truncated frame must fail.
    private fun disconnected(input: DataInputStream): Boolean {
        input.mark(1)
        try {
            if (input.read() == -1) return true
        } catch (_: EOFException) {
            return true
        } catch (error: IOException) {
            val reset = generateSequence<Throwable>(error) { it.cause }.any {
                it.message.orEmpty().contains("connection reset", ignoreCase = true) ||
                    it.message.orEmpty().contains("ECONNRESET")
            }
            if (!reset) throw error
            return true
        }
        input.reset()
        return false
    }

    private fun quiet(socket: DatagramSocket) {
        val packet = DatagramPacket(ByteArray(1500), 1500)
        val drain = SystemClock.elapsedRealtime() + 150L
        while (true) {
            socket.soTimeout = (drain + 750L - SystemClock.elapsedRealtime()).coerceAtLeast(1L).toInt()
            try {
                socket.receive(packet)
            } catch (_: SocketTimeoutException) {
                return
            }
            check(packet.address == address && SystemClock.elapsedRealtime() < drain) {
                "UDP media continued after the projection ended"
            }
        }
    }

    /** Use the same challenge and offer checks as the decoder tests, with a caller-owned sender. */
    fun rehearse(
        broadcast: Boolean = false,
        fallback: Boolean = false,
        send: (InetAddress, CastTrust) -> Unit,
    ): String {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(form == CastVideo.FULL_60 && audio != null || form == CastVideo.HD && !fallback)
        val rehearsal = Rehearsal(broadcast, fallback, plain = form == CastVideo.HD)
        try {
            return server().use { listener ->
                listener.soTimeout = 8000
                listener.bind(InetSocketAddress(address, CAST_PORT))
                val receiver = executor.submit {
                    listener.accept().use { peer ->
                        check(peer.inetAddress == address)
                        peer.soTimeout = 7000
                        exchange(peer, rehearsal::picture, rehearsal)
                        if (audio == null) exchange(peer, rehearsal::picture, rehearsal, again = true)
                    }
                }
                try {
                    send(address, identity.trust())
                } finally {
                    running.set(false)
                }
                receiver.get(rehearsal.remaining(), TimeUnit.MILLISECONDS)
                rehearsal.report()
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private class Rehearsal(val broadcast: Boolean, val fallback: Boolean, val plain: Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 47_000L
        var audio = 0
        private var pictures = 0
        private var keyFrames = 0
        private var firstPts = 0L
        private var lastPts = 0L

        fun remaining() = (deadline - SystemClock.elapsedRealtime()).also {
            check(it > 0) { "Cast rehearsal exceeded 47 seconds" }
        }

        fun picture(bytes: ByteArray, key: Boolean, pts: Long): Boolean {
            check(bytes.isNotEmpty())
            if (pictures++ == 0) {
                check(key) { "Rehearsal did not start with a key frame" }
                firstPts = pts
            }
            if (key) keyFrames++
            lastPts = pts
            return false
        }

        fun report(): String {
            if (plain) return "720p30 offer accepted, Stop confirmed"
            check(pictures > 0 && audio > 0) { "Missing Cast media, $pictures pictures and $audio audio frames" }
            val offer = if (fallback) "1080p60 declined, 720p30 retry accepted" else "1080p60 offer accepted"
            return "$offer, $pictures H.264 pictures ($keyFrames key frames) in " +
                "${(lastPts - firstPts) / 1000} ms, $audio stereo Opus frames, Stop confirmed"
        }
    }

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
                    val channel = CastChannel(identity.trust(), network, address, form)
                    channel.run(running::get, { opened.set(true) }) { media ->
                        val worker = executor.submit {
                            try {
                                media.play(context, running::get, screen) { ready(media.audio) }
                            } catch (failure: Throwable) {
                                running.set(false)
                                throw failure
                            }
                        }
                        video = worker
                    }
                }
                val exchanged = runCatching {
                    server.accept().use { peer ->
                        check(peer.inetAddress == address)
                        peer.soTimeout = 7000
                        exchange(peer, consume)
                    }
                }
                running.set(false)
                // Preserve the media error even if closing the session also interrupted a control read.
                val control = runCatching { client.get(8, TimeUnit.SECONDS) }
                val media = runCatching { checkNotNull(video).get(8, TimeUnit.SECONDS) }
                val sender = media.exceptionOrNull()
                val failures = listOfNotNull(
                    (sender as? ExecutionException)?.cause ?: sender.takeIf { video != null },
                    exchanged.exceptionOrNull(),
                    control.exceptionOrNull(),
                )
                if (failures.isNotEmpty()) {
                    val first = failures.first()
                    failures.drop(1).forEach(first::addSuppressed)
                    throw first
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

    private class Offer(command: JSONObject, form: CastVideo, withSound: Boolean) {
        val sequence = command.getInt("seqNum")
        private val streams = command.getJSONObject("offer").rows("supportedStreams")
        val video = streams.single { it.string("type") == "video_source" }
        val sound = streams.singleOrNull { it.string("type") == "audio_source" }

        init {
            check(streams.size == if (withSound) 2 else 1)
            check((sound != null) == withSound) { "Cast audio offer did not match consent" }
            if (sound != null) {
                check(sound.string("codecName") == "opus" && sound.getInt("channels") == 2)
                check(sound.string("timeBase") == "1/48000" && sound.getInt("rtpPayloadType") == 96)
            }
            val sizes = video.getJSONArray("resolutions")
            val expected = listOf(form, CastVideo.HD).distinct()
            check(sizes.length() == expected.size && expected.indices.all { index ->
                val size = sizes.getJSONObject(index)
                size.getInt("width") == expected[index].width && size.getInt("height") == expected[index].height
            }) { "Expected Cast resolutions for $expected in order" }
            check(
                video.string("codecName") == "h264" && video.string("timeBase") == "1/90000" &&
                    video.string("maxFrameRate") == form.fps.toString() && video.getInt("maxBitRate") == form.rate
            ) { "Expected a ${form.width}x${form.height} H.264 offer at ${form.fps} fps, ${form.rate} bits/s" }
        }
    }

    private fun exchange(
        peer: Socket,
        consume: (ByteArray, Boolean, Long) -> Boolean,
        rehearsal: Rehearsal? = null,
        again: Boolean = false,
        projection: Projection? = null,
    ): Boolean {
        val input = DataInputStream(if (projection == null) peer.inputStream else peer.inputStream.buffered())
        val output = DataOutputStream(peer.outputStream)
        if (!again) identity.reply(CastMessage.read(input)).write(output)
        val first = CastMessage.read(input)
        val sender = first.source
        val broadcast = rehearsal?.broadcast ?: (form == CastVideo.FULL_60)
        fun body(event: CastMessage) = JSONObject(event.payload.decodeToString())
        fun expect(type: String): JSONObject {
            val event = CastMessage.read(input)
            val data = body(event)
            check(event.source == sender && data.string("type") == type) { "Expected $type" }
            val destination = if (type == "CONNECT" || type == "OFFER") "fixture" else PLATFORM_RECEIVER
            check(event.destination == destination) { "Wrong destination for $type" }
            if (type == "OFFER") check(event.namespace == "webrtc")
            return data
        }
        fun reply(namespace: String, data: JSONObject, source: String = PLATFORM_RECEIVER, target: String = sender) {
            CastMessage(source, target, namespace, data.toString().toByteArray()).write(output)
        }
        val apps = JSONArray()
        fun status(command: JSONObject, wildcard: Boolean = broadcast) = reply(
            "receiver",
            json(
                "type" to "RECEIVER_STATUS",
                "requestId" to command.getInt("requestId"),
                "status" to json("applications" to apps),
            ),
            target = if (wildcard) "*" else sender,
        )
        check(body(first).string("type") == "CONNECT")
        check(first.destination == PLATFORM_RECEIVER)
        val initial = expect("GET_STATUS")
        status(initial, wildcard = false)
        val launch = expect("LAUNCH")
        check(launch.string("appId") == CAST_MIRROR)
        apps.put(json("appId" to CAST_MIRROR, "sessionId" to "fixture", "transportId" to "fixture"))
        status(launch)
        expect("CONNECT")
        val withSound = projection?.withSound ?: true
        val firstOffer = Offer(expect("OFFER"), form, withSound)
        val offer = if (rehearsal?.fallback == true) {
            reply(
                "webrtc",
                json("type" to "ANSWER", "seqNum" to firstOffer.sequence, "result" to "error"),
                "fixture",
            )
            // No new LAUNCH or CONNECT. The next offer must use the same sender and transport.
            Offer(expect("OFFER"), CastVideo.HD, withSound).also { check(it.sequence != firstOffer.sequence) }
        } else firstOffer
        val video = offer.video
        val sound = offer.sound

        fun confirmStop(): Boolean {
            var stopped = false
            var reconnected = false
            repeat(48) {
                if (rehearsal != null) peer.soTimeout = minOf(7000L, rehearsal.remaining()).toInt()
                if (projection != null) {
                    val remaining = projection.deadline - SystemClock.elapsedRealtime()
                    check(remaining > 0) { "Projection exceeded two minutes" }
                    peer.soTimeout = minOf(7000L, remaining).toInt()
                    if (!stopped && disconnected(input)) {
                        check(projection.picture) { "Sender disconnected before providing video" }
                        return false
                    }
                }
                val event = CastMessage.read(input)
                check(event.source == sender && event.destination == PLATFORM_RECEIVER)
                val command = body(event)
                val type = command.string("type")
                when {
                    event.namespace == "tp.heartbeat" && type == "PING" ->
                        reply("tp.heartbeat", json("type" to "PONG"))
                    !stopped -> {
                        check(event.namespace == "receiver" && type == "STOP" &&
                            command.getInt("requestId") == 4 && command.string("sessionId") == "fixture") {
                            "Expected Stop for the test session"
                        }
                        apps.remove(0)
                        status(command)
                        stopped = true
                    }
                    !reconnected && event.namespace == "tp.connection" && type == "CONNECT" -> reconnected = true
                    else -> {
                        check(event.namespace == "receiver" && type == "GET_STATUS") { "Expected status after Stop" }
                        val id = command.getInt("requestId")
                        check(id != 4 && id != initial.getInt("requestId") && id != launch.getInt("requestId")) {
                            "Expected a fresh request after Stop"
                        }
                        status(command)
                        return true
                    }
                }
            }
            error("Missing Stop or follow-up status request")
        }
        val receivers = JSONArray().put(517)
        val indexes = JSONArray().put(video.getInt("index"))
        if (withSound && (audio != null || rehearsal?.plain == true)) {
            receivers.put(518)
            indexes.put(checkNotNull(sound).getInt("index"))
        }
        fun accept(port: Int) {
            val answer = json(
                "udpPort" to port,
                "ssrcs" to receivers,
                "sendIndexes" to indexes,
            )
            reply(
                "webrtc",
                json("type" to "ANSWER", "seqNum" to offer.sequence, "result" to "ok", "answer" to answer),
                "fixture",
            )
        }
        if (rehearsal?.plain == true) {
            check(!video.has("receiverRtcpEventLog") && !checkNotNull(sound).has("receiverRtcpEventLog"))
            check(video.string("profile") == "baseline" && video.string("level") == "3.1")
            accept(if (again) 62001 else PATH_PORT)
            return confirmStop()
        }
        DatagramSocket(0, address).use { socket ->
            socket.soTimeout = 250
            accept(socket.localPort)
            if (rehearsal != null || projection != null) {
                // Stop must be answered even when media has stopped arriving and the sender is still waiting.
                val media = executor.submit { receive(socket, video, sound, consume, rehearsal, projection) {} }
                val confirmed = try {
                    confirmStop()
                } finally {
                    running.set(false)
                    media.get(rehearsal?.remaining() ?: 1500L, TimeUnit.MILLISECONDS)
                }
                if (projection != null) quiet(socket)
                return confirmed
            }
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
            running.set(false)
            check(confirmStop())
            onStop?.invoke {
                val late = checkNotNull(withheld) { "No withheld video feedback" }
                check(!dropVideoFeedback()) { "Feedback is still disabled" }
                socket.send(late)
                socket.soTimeout = 750
                try {
                    socket.receive(DatagramPacket(ByteArray(1500), 1500))
                    error("Media arrived after Stop and a late video confirmation")
                } catch (_: SocketTimeoutException) {
                    // The old media socket stayed quiet for three sender report periods.
                }
            }
            return true
        }
    }

    private fun receive(
        socket: DatagramSocket,
        stream: JSONObject,
        sound: JSONObject?,
        consume: (ByteArray, Boolean, Long) -> Boolean,
        rehearsal: Rehearsal? = null,
        projection: Projection? = null,
        heartbeat: () -> Unit,
    ) {
        val picture = Track(stream, 517, dropVideoFeedback)
        val music = if (audio != null && sound != null) Track(sound, 518) else null
        val bytes = ByteArray(1500)
        val end = rehearsal?.deadline ?: projection?.deadline ?: (SystemClock.elapsedRealtime() + 24000)
        var lastData = SystemClock.elapsedRealtime()
        repeat(if (rehearsal != null || projection != null) 100_000 else 10_000) {
            if (!running.get()) return
            check(SystemClock.elapsedRealtime() < end) { "Timed out waiting for the page to change" }
            val packet = DatagramPacket(bytes, bytes.size)
            try {
                socket.receive(packet)
            } catch (timeout: SocketTimeoutException) {
                if (SystemClock.elapsedRealtime() - lastData >= 5000) throw timeout
                return@repeat
            }
            lastData = SystemClock.elapsedRealtime()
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
                if (rehearsal == null) checkNotNull(audio).accept(opus, data.getInt(4) * 1000L / 48)
                else {
                    check(opus.isNotEmpty())
                    rehearsal.audio++
                }
            } else {
                check(data[1].toInt() and 127 == 101)
                val video = picture.read(socket, packet, data) ?: return@repeat
                if (consume(video, data[12].toInt() and 128 != 0, data.getInt(4) * 1000L / 90)) return
            }
        }
        error("No decodable Cast picture")
    }

    private inner class Track(
        private val stream: JSONObject,
        private val receiver: Int,
        private val drop: () -> Boolean = { false },
    ) {
        val streamId = stream.getInt("ssrc")
        private val key = SecretKeySpec(stream.string("aesKey").hexToByteArray(), "AES")
        private val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        private val frame = ByteBuffer.allocate(1_048_576)
        private val held = ArrayDeque<Pair<Long, Int>>()
        private var id = 0
        private var confirmed = -1
        private var lastTimestamp = -1

        fun acknowledge(socket: DatagramSocket, packet: DatagramPacket) {
            while (held.isNotEmpty() && held.first().first <= SystemClock.elapsedRealtime()) {
                confirmed = held.removeFirst().second
            }
            // Even a sender that paused for missing feedback still sends periodic reports.
            if (confirmed < 0) return
            val response = ByteBuffer.allocate(20).putInt(0x8fce0004.toInt()).putInt(receiver)
                .putInt(streamId).putInt(0x43415354).put(confirmed.toByte()).put(0).putShort(250).array()
            val feedback = DatagramPacket(response, response.size, packet.socketAddress)
            if (drop()) withheld = feedback else socket.send(feedback)
        }

        fun read(socket: DatagramSocket, packet: DatagramPacket, data: ByteBuffer): ByteArray? {
            check(data.getInt(8) == streamId && (data[13].toInt() and 255) == id % 256) {
                "Missing or out-of-order ${stream.string("codecName")} packet at frame $id"
            }
            frame.put(packet.data, 19, packet.length - 19)
            if (data[1].toInt() and 128 == 0) return null
            // The sender starts both clocks near zero. Neither can wrap during this bounded test.
            val timestamp = data.getInt(4)
            check(timestamp > lastTimestamp) {
                "${stream.string("codecName")} clock stalled or restarted at frame $id ($lastTimestamp to $timestamp)"
            }
            lastTimestamp = timestamp
            val iv = ByteBuffer.wrap(stream.string("aesIvMask").hexToByteArray())
            iv.putInt(8, iv.getInt(8) xor id)
            cipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(iv.array()))
            val payload = cipher.doFinal(frame.array(), 0, frame.position())
            frame.clear()
            held.addLast(SystemClock.elapsedRealtime() + holdBack() to id++)
            acknowledge(socket, packet)
            return payload
        }
    }
}
