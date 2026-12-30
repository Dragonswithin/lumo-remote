/**
 * Reads receiver status, opens the idle wallpaper or negotiates mirroring on an authenticated channel.
 * The channel worker supplies bounded reads. No website, pairing data or saved state. A rejected
 * Full HD offer can retry at 720p in the same session. An accepted one can step down within the
 * receiver's resolution limits. Only a correlated launch grants ownership.
 * Stop checks a fresh receiver status. Unexpected replies or replacement end the session.
 */
package app.lumoremote

import java.security.SecureRandom
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal const val CAST_DELAY = 250
internal const val CAST_VIDEO = 101 // Cast RTP H.264
internal const val CAST_AUDIO = 96 // Cast RTP Opus
internal const val CAST_SAMPLE_RATE = 48_000
internal const val CAST_AUDIO_RATE = 96_000
internal const val CAST_MIRROR = "0F5096E8"
internal const val CAST_BACKDROP = "E8C28D3C"
private const val DEFAULT_RECEIVER = "CC1AD845"

internal class CastStream(private val audio: Boolean = false) {
    private val random = SecureRandom()
    val ssrc = random.nextInt(50_000) + if (audio) 1 else 50_001
    val payload = if (audio) CAST_AUDIO else CAST_VIDEO
    val key = ByteArray(16).also { random.nextBytes(it) }
    val mask = ByteArray(16).also { random.nextBytes(it) }

    fun offer(video: CastVideo = CastVideo.HD): JSONObject {
        val common = json(
            "index" to if (audio) 1 else 0,
            "type" to if (audio) "audio_source" else "video_source",
            "codecName" to if (audio) "opus" else "h264",
            "rtpPayloadType" to payload,
            "rtpProfile" to "cast",
            "ssrc" to ssrc,
            "targetDelay" to CAST_DELAY,
            "timeBase" to if (audio) "1/$CAST_SAMPLE_RATE" else "1/90000",
            "aesKey" to key.toHexString(),
            "aesIvMask" to mask.toHexString(),
        )
        if (audio) return common.put("channels", 2).put("bitRate", CAST_AUDIO_RATE)
        fun resolution(form: CastVideo) = json("width" to form.width, "height" to form.height)
        val resolutions = JSONArray().put(resolution(video))
        if (video != CastVideo.HD) resolutions.put(resolution(CastVideo.HD))
        return common.merge(json(
            "profile" to "baseline",
            "level" to video.level,
            "maxFrameRate" to video.fps.toString(),
            "maxBitRate" to video.rate,
            "resolutions" to resolutions,
        ))
    }
}

internal class CastDestination(
    val port: Int,
    val receiver: Int,
    val soundReceiver: Int?,
    val video: CastVideo,
    val canScaleDown: Boolean = false,
)

internal class CastSession(
    private val write: (CastMessage) -> Unit,
    private val read: () -> CastMessage,
) {
    val stream = CastStream()
    val sound = CastStream(audio = true)
    private val sender = "sender-" + UUID.randomUUID()
    // A receiver may broadcast its replies. Avoid another sender's simultaneous LAUNCH or status.
    private var requestId = SecureRandom().nextInt(Int.MAX_VALUE - 100) + 10
    private var transport = ""
    private var session = ""

    private fun status(request: Int = 1, open: Boolean = true): JSONObject {
        if (open) connect(PLATFORM_RECEIVER)
        send("receiver", json("type" to "GET_STATUS", "requestId" to request))
        return receiverReply(request)
    }

    private fun receiverReply(request: Int): JSONObject {
        val reply = await("receiver", request)
        require(reply.string("type") == "RECEIVER_STATUS")
        return reply
    }

    /** Checking the receiver never launches or takes ownership of an application. */
    fun mirrorRunning() = status().mirror() != null

    // Backdrop is the receiver's idle screen and cannot be launched directly. Open an
    // empty receiver, then release only the session returned by our LAUNCH. Never LOAD.
    fun wallpaper() {
        val state = status().getJSONObject("status")
        if (state.has("applications")) {
            val apps = state.getJSONArray("applications")
            if (apps.length() == 1 && apps.getJSONObject(0).string("appId") == CAST_BACKDROP) return
            if (apps.length() != 0) unavailable(Guidance(R.string.chromecast_busy))
        }
        send("receiver", json("type" to "LAUNCH", "requestId" to 2, "appId" to DEFAULT_RECEIVER))
        val apps = receiverReply(2).getJSONObject("status").getJSONArray("applications")
        require(apps.length() == 1)
        val app = apps.getJSONObject(0)
        require(app.string("appId") == DEFAULT_RECEIVER)
        stopSession(app.route("sessionId"))
        receiverReply(4)
    }

    fun start(
        withSound: Boolean = true,
        video: CastVideo = CastVideo.HD,
        onLaunched: (String) -> Unit = {},
        beforeLaunch: (idle: Boolean) -> Unit,
    ): CastDestination {
        // Never take ownership of someone else's mirror or stop it on our way out.
        val apps = status().applications()
        if (apps.any { it.string("appId") == CAST_MIRROR }) unavailable(Guidance(R.string.issue_device_busy))
        beforeLaunch(apps.all { it.string("appId") in setOf(CAST_BACKDROP, "EurekaIdleScreen") })
        val request = requestId++
        send("receiver", json("type" to "LAUNCH", "requestId" to request, "appId" to CAST_MIRROR))
        val launched = receiverReply(request)
        val app = requireNotNull(launched.mirror())
        session = app.route("sessionId")
        onLaunched(session)
        transport = app.route("transportId")
        connect(transport)
        val first = offer(video, withSound, 3)
        if (video != CastVideo.HD && first.string("result") == "error") {
            // The same receiver explicitly declined the format. Never relaunch, change the
            // sound choice or retry on an invalid, out-of-sequence or missing answer.
            return destination(offer(CastVideo.HD, withSound, 5), CastVideo.HD, withSound)
        }
        return destination(first, video, withSound)
    }

    private fun offer(video: CastVideo, withSound: Boolean, sequence: Int): JSONObject {
        val streams = JSONArray().put(stream.offer(video))
        if (withSound) streams.put(sound.offer())
        val offer = json("castMode" to "mirroring", "supportedStreams" to streams)
        send("webrtc", json("type" to "OFFER", "seqNum" to sequence, "offer" to offer), transport)
        return await("webrtc", sequence).also { require(it.string("type") == "ANSWER") }
    }

    private fun destination(reply: JSONObject, video: CastVideo, withSound: Boolean): CastDestination {
        require(reply.string("result") == "ok")
        val answer = reply.getJSONObject("answer")
        val port = requireNotNull(answer.opt("udpPort") as? Int)
        val indexes = answer.getJSONArray("sendIndexes")
        val ssrcs = answer.getJSONArray("ssrcs")
        require(port in 1024..65535 && indexes.length() in 1..2 && indexes.length() == ssrcs.length())
        val tracks = mutableMapOf<Int, Int>()
        for (i in 0 until indexes.length()) {
            val index = requireNotNull(indexes.opt(i) as? Int)
            val value = ssrcs.opt(i)
            require(value is Int || value is Long)
            val ssrc = (value as Number).toLong()
            require(index == 0 || index == 1 && withSound)
            require(index !in tracks && ssrc in 1..0xffffffffL)
            require(ssrc.toInt() !in tracks.values)
            tracks[index] = ssrc.toInt()
        }
        val canScaleDown = video != CastVideo.HD && answer.permitsHd()
        return CastDestination(port, requireNotNull(tracks[0]), tracks[1], video, canScaleDown)
    }

    /** An omitted minimum permits 720p. A malformed one leaves the accepted picture size fixed. */
    private fun JSONObject.permitsHd(): Boolean {
        var minimum = this
        for (field in listOf("constraints", "video", "minResolution")) {
            if (!minimum.has(field)) return true
            minimum = minimum.optJSONObject(field) ?: return false
        }
        val width = minimum.opt("width") as? Int ?: return false
        val height = minimum.opt("height") as? Int ?: return false
        return width in 1..CastVideo.HD.width && height in 1..CastVideo.HD.height
    }

    fun ping() = send("tp.heartbeat", json("type" to "PING"))

    fun stop() {
        if (session.isEmpty()) return
        val owned = session
        session = ""
        // The old transport may send CLOSE while the platform still owes us a status.
        transport = ""
        stopSession(owned)
        // A reply to STOP (directed or broadcast) can precede teardown. Only a new
        // GET_STATUS about this session proves that it is no longer on the receiver.
        val current = status(requestId++, open = false).mirror()
        check(current?.route("sessionId") != owned)
    }

    /** On a new authenticated connection recover only the exact mirror previously launched here. */
    fun recoverStop(owned: String) {
        if (status(requestId++).mirror()?.route("sessionId") != owned) return
        session = owned
        stop()
    }

    private fun stopSession(owned: String) {
        send("receiver", json("type" to "STOP", "requestId" to 4, "sessionId" to owned))
    }

    private fun connect(destination: String) =
        send(
            "tp.connection",
            json("type" to "CONNECT", "origin" to JSONObject(), "userAgent" to "Lumo Remote", "connType" to 0),
            destination,
        )

    private fun send(namespace: String, data: JSONObject, destination: String = PLATFORM_RECEIVER) {
        write(CastMessage(sender, destination, namespace, data.toString().toByteArray()))
    }

    private fun await(namespace: String, sequence: Int): JSONObject {
        repeat(48) {
            val event = read()
            val data = handle(event)
            val field = if (namespace == "webrtc") "seqNum" else "requestId"
            if (event.namespace == namespace && data != null && data.opt(field) == sequence) return data
        }
        throw IllegalStateException()
    }

    fun handle(event: CastMessage): JSONObject? {
        if (event.destination != "*" && event.destination != sender) return null
        val source = if (event.namespace == "webrtc") transport else PLATFORM_RECEIVER
        if (event.namespace == "tp.connection" && event.source == transport) throw IllegalStateException()
        if (event.source != source || event.binary) return null
        val data = JSONObject(event.payload.decodeToString(throwOnInvalidSequence = true))
        val type = data.string("type")
        when (event.namespace) {
            "tp.heartbeat" -> if (type == "PING") send("tp.heartbeat", json("type" to "PONG"))
            "tp.connection" -> check(type != "CLOSE")
            "receiver" -> if (type == "RECEIVER_STATUS" && session.isNotEmpty()) {
                if (data.mirror()?.string("sessionId") != session) {
                    session = ""
                    throw IllegalStateException()
                }
            }
        }
        return data
    }

    private fun JSONObject.applications(): List<JSONObject> {
        val state = getJSONObject("status")
        if (!state.has("applications")) return emptyList()
        val apps = state.getJSONArray("applications")
        return List(apps.length()) { index ->
            apps.getJSONObject(index).also { require((it.opt("appId") as? String)?.isNotBlank() == true) }
        }
    }

    private fun JSONObject.mirror(): JSONObject? {
        val mirrors = applications().filter { it.string("appId") == CAST_MIRROR }
        require(mirrors.size <= 1)
        return mirrors.singleOrNull()
    }

    private fun JSONObject.route(field: String) =
        requireNotNull(opt(field) as? String).also {
            require(it.isNotBlank() && it.length <= 128 && it.none(Char::isISOControl))
            require(it != "*" && it != PLATFORM_RECEIVER)
        }
}
