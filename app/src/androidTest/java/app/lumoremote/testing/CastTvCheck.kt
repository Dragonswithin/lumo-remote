/**
 * Drives the numbered Cast clip from a disposable emulator for 40 s or a plain 15 s. An instrumentation
 * worker uses production authentication and negotiation. It can launch twice without a display
 * or media. For a clip a second worker sends the page.
 * UI calls run on main. A temporary ownership record permits Stop recovery. Only the explicit
 * vanish diagnostic kills this emulator process after recording its UTC time, without Stop.
 * Other failures or cancellation end this session only. Results contain no identifiers or addresses.
 */
package app.lumoremote.testing

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import app.lumoremote.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLSocket
import org.json.JSONObject

class CastTvCheck : Instrumentation() {
    private lateinit var args: Bundle
    private lateinit var activity: Activity
    private lateinit var tv: TvPageDisplay
    private lateinit var network: Network
    private lateinit var address: InetAddress
    private var feedback: CastTvFeedback? = null
    private val cancel by lazy { File(targetContext.cacheDir, "cast-tv.cancel") }
    private val owner by lazy { File(targetContext.cacheDir, "cast-tv.owner") }
    private var stage = "setup"
    private var launching = false
    private var mode = CastVideo.FULL_60
    private var variant = "live"
    private val vanish get() = args.getString("vanish") == "yes"
    private val ports get() = args.getString("ports") == "yes"
    private val plain get() = vanish || ports || args.getString("plain") == "yes"
    private var deadline = 0L
    private val offer get() = if (plain) CastVideo.HD else CastVideo.FULL_60
    private val metrics = StringBuilder()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        args = checkNotNull(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val trial = runCatching { runCheck() }
        runOnMainSync {
            if (::tv.isInitialized) tv.dismiss()
            if (::activity.isInitialized) activity.finish()
        }
        val uncertain = launching || owner.exists() || args.getString("cleanup") == "yes" && trial.isFailure
        result.putString("stopped", if (uncertain) "no" else "yes")
        result.putString("stage", stage)
        result.putString("metrics", metrics.toString())
        trial.exceptionOrNull()?.let { error ->
            result.putString("failure", generateSequence(error) { it.cause }.take(4).joinToString { cause ->
                cause.javaClass.simpleName + " " + cause.stackTrace.filter { it.className.startsWith("app.lumoremote") }
                    .take(3).joinToString { it.fileName + "#" + it.lineNumber }
            })
        }
        result.putString("result", if (trial.isSuccess) "PASS" else "FAIL")
        finish(if (trial.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }

    private fun runCheck() {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val cleanup = args.getString("cleanup") == "yes"
        val rehearsal = args.getString("rehearsal") == "yes"
        check(!vanish || !ports && !cleanup)
        if (!cleanup) check(!cancel.exists() && !owner.exists())
        if (ports) deadline = SystemClock.elapsedRealtime() + 18_000
        else if (!cleanup) {
            val launch = Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            activity = startActivitySync(launch)
        }
        stage = "local network"
        val cm = checkNotNull(targetContext.getSystemService(ConnectivityManager::class.java))
        network = checkNotNull((0..100).firstNotNullOfOrNull {
            // The private emulator has a local Wi-Fi route without Internet connectivity.
            @Suppress("DEPRECATION")
            cm.allNetworks.firstOrNull { candidate ->
                cm.getNetworkCapabilities(candidate)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                    cm.getLinkProperties(candidate)?.routes?.any { it.isDefaultRoute } == true
            }.also { if (it == null) SystemClock.sleep(150) }
        })
        if (rehearsal && vanish) {
            check(!args.containsKey("host") && args.getString("variant") == "vanish")
            variant = "vanish"
            // The independent lab receiver must outlive this process. Only its disposable APK
            // exposes this provider. It returns its temporary public root, never a destination.
            network = checkNotNull(cm.activeNetwork)
            val host = checkNotNull(cm.getLinkProperties(network)).linkAddresses
                .map { it.address }.filterIsInstance<Inet4Address>().first()
            val resolver = targetContext.contentResolver
            checkNotNull(resolver.acquireContentProviderClient("app.lumoremote.sink.receiver")).use { provider ->
                val reply = checkNotNull(provider.call("listen", "true", null))
                val root = checkNotNull(reply.getByteArray("root"))
                connect(host, CastTrust(root.inputStream(), root.inputStream()), false)
            }
        } else if (rehearsal) {
            check(!args.containsKey("host") && !cleanup)
            variant = checkNotNull(args.getString("variant"))
            check(when {
                ports -> variant == "port"
                plain -> variant == "plain"
                else -> variant in setOf("directed", "broadcast", "fallback", "load")
            })
            (if (ports) null else CastAudioCheck()).use { audio ->
                audio?.start()
                val fixture = CastReceiverCheck(targetContext, audio, offer)
                val result = fixture.rehearse(variant == "broadcast", variant == "fallback") { host, identity ->
                    connect(host, identity, false)
                }
                metrics.append(" local receiver $result")
            }
        } else {
            val host = checkNotNull(args.getString("host"))
            require(host.matches(Regex("[0-9]{1,3}([.][0-9]{1,3}){3}")))
            val receiver = InetAddress.getByName(host)
            require(receiver.isSiteLocalAddress && receiver.hostAddress == host)
            val raw = targetContext.resources
            val trust = raw.openRawResource(R.raw.cast_roots).use { roots ->
                raw.openRawResource(R.raw.cast_crl_root).use { crl -> CastTrust(roots, crl) }
            }
            connect(receiver, trust, cleanup)
        }
        if (cancel.exists() || cleanup) return
        if (ports) {
            stage = "done"
            return
        }
        if (plain) {
            val relay = checkNotNull(feedback)
            stage = "missing video confirmation"
            check(relay.firstVideoAckMs >= 0)
            stage = "missing audio confirmation"
            check(relay.firstAudioAckMs >= 0)
            stage = "unexpected feedback gap"
            check(relay.uninterrupted)
            stage = "done"
            return
        }
        val relay = checkNotNull(feedback)
        stage = "cue timing"
        metrics.append(" ").append(relay.cues(mode, allowResize = variant == "load"))
        stage = "missing feedback recovery"
        check(relay.resumed)
        stage = "missing calibration or cue"
        check(relay.verified)
        if (variant == "load") {
            stage = "missing or mistimed load cues"
            check(relay.synchronizedUnderLoad)
        } else if (mode == CastVideo.FULL_60) {
            stage = "missing return to full rate"
            check(relay.returnedToFullRate)
        }
        stage = "done"
    }

    private fun connect(host: InetAddress, trust: CastTrust, cleanup: Boolean) {
        address = host
        stage = "authentication"
        val channel = CastChannel(trust, network, host)
        channel.authenticated({ true }, Guidance(R.string.cast_declined)) { socket, input, output ->
            if (cleanup) {
                stage = "recover Stop"
                channel.limit(4500)
                Control(input, output).recover()
                return@authenticated
            }
            val launches = if (ports) 2 else 1
            for (attempt in 1..launches) {
                if (ports) {
                    metrics.append("launch=$attempt ")
                    stage = "control deadline"
                    // Reserve time for Stop and the independent status check after either launch.
                    val left = deadline - SystemClock.elapsedRealtime()
                    check(left > 4500)
                    channel.limit(left - 3500)
                } else channel.limit(16_000)
                exchange(channel, socket, input, Control(input, output))
            }
        }
    }

    private fun exchange(channel: CastChannel, socket: SSLSocket, input: DataInputStream, control: Control) {
        try {
            stage = "launch"
            val destination = control.session.start(true, offer, control::remember) { idle ->
                stage = "receiver busy"
                check(idle)
                stage = "launch"
                check(!cancel.exists())
                launching = true
            }
            mode = destination.video
            metrics.append("negotiated=").append(if (mode == CastVideo.HD) "720p30 " else "1080p60 ")
            metrics.append(if (destination.port in 32768..61000) "port=inside 32768 to 61000 " else "port=outside ")
            if (plain) metrics.append("udpPort=${destination.port} ")
            stage = "missing ownership record"
            check(owner.exists())
            if (variant != "live") {
                stage = "unexpected video format"
                check(mode == if (variant == "fallback") CastVideo.HD else offer)
            }
            stage = "missing audio track"
            val audio = checkNotNull(destination.soundReceiver)
            if (ports) return
            stage = "media relay"
            channel.limit(48_000)
            // Only the isolated plain fixture splits local control from off-emulator UDP.
            val mediaHost = if (variant == "plain") pathReceiver else address
            val relay = CastTvFeedback(
                network, mediaHost, destination.port, destination.receiver, audio,
                control.session.stream, control.session.sound, withhold = !plain,
            )
            feedback = relay
            relay.use {
                val route = CastDestination(
                    relay.port, destination.receiver, audio, destination.video, destination.canScaleDown,
                )
                val media = CastMedia(
                    network, relay.address, control.session.stream, control.session.sound, route, null,
                )
                stage = "stream"
                play(media, control.session, socket, input)
            }
        } finally {
            try {
                if (control.launched) {
                    val lastStage = stage
                    stage = "Stop confirmation"
                    channel.limit(if (ports) minOf(4500L, deadline - SystemClock.elapsedRealtime()) else 4500)
                    runCatching { socket.soTimeout = 3500 }
                    control.stop()
                    if (ports) metrics.append("stopConfirmed=yes ")
                    stage = lastStage
                }
            } finally {
                feedback?.let { metrics.append(it.report()) }
            }
        }
    }

    private inner class Control(private val input: DataInputStream, private val output: DataOutputStream) {
        private var sender = ""
        private var launchRequest = -1
        var launched = false
            private set
        val session = CastSession(::write, ::read)

        // CastSession validated the receiver, destination, request ID and unique mirror before
        // this callback. The live session is stoppable even if the crash-recovery write fails.
        fun remember(id: String) {
            launched = true
            stage = "saving ownership"
            val host = checkNotNull(address.hostAddress)
            owner.writeText("$host\n$id")
            stage = "offer answer"
        }

        private fun write(message: CastMessage) {
            if (message.namespace != "webrtc") {
                if (message.namespace == "receiver" && launching && !launched) {
                    val command = JSONObject(message.payload.decodeToString())
                    if (command.string("type") == "LAUNCH") {
                        sender = message.source
                        launchRequest = command.getInt("requestId")
                    }
                }
                return message.write(output)
            }
            if (plain) return message.write(output)
            // Request optional receiver timing reports on the 40 s diagnostic offer only.
            val body = JSONObject(message.payload.decodeToString())
            for (track in body.getJSONObject("offer").rows("supportedStreams")) {
                track.put("receiverRtcpEventLog", true)
            }
            CastMessage(message.source, message.destination, message.namespace, body.toString().toByteArray())
                .write(output)
        }

        private fun read(): CastMessage {
            val message = CastMessage.read(input)
            if (launching && !launched && message.source == PLATFORM_RECEIVER && message.namespace == "receiver" &&
                !message.binary && (message.destination == sender || message.destination == "*")
            ) {
                val data = JSONObject(message.payload.decodeToString())
                if (data.string("type") == "LAUNCH_ERROR" && data.opt("requestId") == launchRequest) launching = false
            }
            return message
        }

        fun stop() {
            session.stop()
            launching = false
            if (owner.exists()) check(owner.delete())
        }

        fun recover() {
            val lines = owner.readLines()
            check(lines.size == 2 && lines[0] == address.hostAddress)
            session.recoverStop(lines[1])
            check(owner.delete())
        }
    }

    private fun play(media: CastMedia, session: CastSession, socket: SSLSocket, input: DataInputStream) {
        val worker = Executors.newSingleThreadExecutor()
        val active = AtomicBoolean(true)
        val connected = AtomicBoolean()
        val firstAck = AtomicLong(-1)
        val duration = if (plain) 15_000L else 40_000L
        val start = SystemClock.elapsedRealtime()
        val task = worker.submit {
            try {
                media.play(targetContext, active::get, { display ->
                    runOnMainSync {
                        tv = TvPageDisplay(activity, display) { castTvClip() }
                        tv.show()
                    }
                }) {
                    firstAck.set(SystemClock.elapsedRealtime() - start)
                    runOnMainSync {
                        val site = CustomShortcut("site", "Example", "https://fixture.invalid/page", "cast")
                        val page = TvPage.from(ShortcutList(emptyList(), listOf(site)), site.id)
                        tv.open(page, checkNotNull(media.audio))
                        tv.checkMuted(withAudio = true)
                    }
                    connected.set(true)
                }
            } catch (error: Exception) {
                if (active.get()) throw error
            }
        }
        try {
            var ping = start
            var reply = start
            while (!task.isDone && !cancel.exists()) {
                val now = SystemClock.elapsedRealtime()
                if (now - start >= duration) break
                if (vanish && now - start >= duration / 2) {
                    val relay = checkNotNull(feedback)
                    check(connected.get() && relay.firstVideoAckMs >= 0 && relay.firstAudioAckMs >= 0)
                    check(!cancel.exists())
                    // Record the boundary before the kernel closes the sockets. No finally blocks,
                    // Cast closing messages or TLS close_notify can run on this path.
                    File(targetContext.cacheDir, "cast-tv.vanished").writeText(System.currentTimeMillis().toString())
                    android.os.Process.killProcess(android.os.Process.myPid())
                    error("Sender survived termination")
                }
                check(now - reply < 14_000)
                if (now >= ping) {
                    session.ping()
                    ping += 5000
                }
                socket.soTimeout = minOf(125L, duration - (now - start)).toInt()
                input.mark(1)
                try {
                    check(input.read() >= 0)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                input.reset()
                socket.soTimeout = 3000
                if (session.handle(CastMessage.read(input)) != null) reply = SystemClock.elapsedRealtime()
            }
            active.set(false)
            task.get(3, TimeUnit.SECONDS)
            check(connected.get() || cancel.exists())
        } finally {
            active.set(false)
            worker.shutdownNow()
            metrics.append("durationMs=${SystemClock.elapsedRealtime() - start} senderVideoReadyMs=${firstAck.get()} ")
        }
    }
}
