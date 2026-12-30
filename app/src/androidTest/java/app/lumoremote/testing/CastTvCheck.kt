/**
 * Drives the 40 second numbered Cast clip from a disposable emulator. A dedicated instrumentation
 * worker uses production authentication, negotiation and media. A second worker sends the page.
 * UI calls run on main. Only a temporary ownership record survives process death for Stop recovery.
 * Failure or cancellation ends this session only. Results contain no identifiers or addresses.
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
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
        if (!cleanup) check(!cancel.exists() && !owner.exists())
        val launch = Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = startActivitySync(launch)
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
        if (rehearsal) {
            check(!args.containsKey("host") && !cleanup)
            CastAudioCheck().use { audio ->
                audio.start()
                val fixture = CastReceiverCheck(targetContext, audio, CastVideo.FULL_60)
                val result = fixture.rehearse { host, identity -> connect(host, identity, false) }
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
        val relay = checkNotNull(feedback)
        stage = "cue timing"
        metrics.append(" ").append(relay.cues())
        check(relay.verified)
        stage = "done"
    }

    private fun connect(host: InetAddress, trust: CastTrust, cleanup: Boolean) {
        address = host
        stage = "authentication"
        val channel = CastChannel(trust, network, host)
        channel.authenticated({ true }, Guidance(R.string.cast_declined)) { socket, input, output ->
            channel.limit(16_000)
            val control = Control(input, output)
            if (cleanup) {
                stage = "recover Stop"
                control.recover()
            } else try {
                stage = "launch"
                val destination = control.session.start(true, CastVideo.FULL_60) {
                    check(!cancel.exists() && control.idle)
                    launching = true
                }
                stage = "offer"
                check(destination.video == CastVideo.FULL_60 && owner.exists())
                val audio = checkNotNull(destination.soundReceiver)
                channel.limit(48_000)
                val relay = CastTvFeedback(
                    network, address, destination.port, destination.receiver, audio,
                    control.session.stream, control.session.sound,
                )
                feedback = relay
                relay.use {
                    val route = CastDestination(relay.port, destination.receiver, audio, destination.video)
                    val media = CastMedia(
                        network, relay.address, control.session.stream, control.session.sound, route, null,
                    )
                    stage = "stream"
                    play(media, control.session, socket, input)
                }
            } finally {
                channel.limit(4500)
                socket.soTimeout = 3500
                if (owner.exists()) {
                    val lastStage = stage
                    stage = "Stop"
                    control.stop()
                    stage = lastStage
                }
                feedback?.let { metrics.append(it.report()) }
            }
        }
    }

    private inner class Control(private val input: DataInputStream, private val output: DataOutputStream) {
        private var sender = ""
        private var mirror: String? = null
        private var directedStatus = false
        var idle = false
            private set
        val session = CastSession(::write, ::read)

        private fun write(message: CastMessage) {
            sender = message.source
            if (message.namespace != "webrtc") return message.write(output)
            // Request optional receiver timing reports on the diagnostic offer only.
            val body = JSONObject(message.payload.decodeToString())
            for (track in body.getJSONObject("offer").rows("supportedStreams")) {
                track.put("receiverRtcpEventLog", true)
            }
            CastMessage(message.source, message.destination, message.namespace, body.toString().toByteArray())
                .write(output)
        }

        private fun read(): CastMessage {
            val message = CastMessage.read(input)
            if (message.source != PLATFORM_RECEIVER || message.namespace != "receiver" || message.binary) return message
            val data = JSONObject(message.payload.decodeToString())
            if (data.optString("type") == "LAUNCH_ERROR" && message.destination == sender &&
                data.optInt("requestId") == 2) launching = false
            if (data.optString("type") != "RECEIVER_STATUS") return message
            val apps = data.getJSONObject("status").rows("applications")
            val id = apps.singleOrNull { it.string("appId") == CAST_MIRROR }?.string("sessionId")
            if (message.destination == sender) {
                when (data.optInt("requestId")) {
                    1 -> {
                        directedStatus = true
                        idle = apps.all { it.string("appId") in setOf(CAST_BACKDROP, "EurekaIdleScreen") }
                        mirror = id
                    }
                    2 -> if (launching && !id.isNullOrBlank()) {
                        check(id.length <= 256 && id.none(Char::isISOControl))
                        val host = checkNotNull(address.hostAddress)
                        owner.writeText("$host\n$id")
                        launching = false
                    }
                    4 -> if (owner.exists() && id != owned()) check(owner.delete())
                }
            }
            return message
        }

        private fun owned(): String {
            val lines = owner.readLines()
            check(lines.size == 2 && lines[0] == address.hostAddress)
            return lines[1]
        }

        fun stop() {
            session.stop()
            awaitStop()
        }

        fun recover() {
            val id = owned()
            session.mirrorRunning()
            check(directedStatus)
            if (mirror != id) {
                check(owner.delete())
                return
            }
            val stop = json("type" to "STOP", "requestId" to 4, "sessionId" to id)
            CastMessage(sender, PLATFORM_RECEIVER, "receiver", stop.toString().toByteArray()).write(output)
            awaitStop()
        }

        private fun awaitStop() {
            repeat(32) {
                if (!owner.exists()) return
                session.handle(read())
            }
            check(!owner.exists())
        }
    }

    private fun play(media: CastMedia, session: CastSession, socket: SSLSocket, input: DataInputStream) {
        val worker = Executors.newSingleThreadExecutor()
        val active = AtomicBoolean(true)
        val connected = AtomicBoolean()
        val start = SystemClock.elapsedRealtime()
        val task = worker.submit {
            try {
                media.play(targetContext, active::get, { display ->
                    runOnMainSync {
                        tv = TvPageDisplay(activity, display) { castTvClip() }
                        tv.show()
                    }
                }) {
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
                if (now - start >= 40_000) break
                check(now - reply < 14_000)
                if (now >= ping) {
                    session.ping()
                    ping += 5000
                }
                socket.soTimeout = minOf(125L, 40_000 - (now - start)).toInt()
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
            metrics.append("durationMs=${SystemClock.elapsedRealtime() - start} ")
            check(connected.get() || cancel.exists())
        } finally {
            active.set(false)
            worker.shutdownNow()
        }
    }
}
