/**
 * Owns Lumo Player's paired transport for all media sources. Device requests block on a worker,
 * with no server lookup or persistence. Missing or malformed items hide the controls. Commands
 * name the observed item so the TV can refuse a stale gesture. The pending seek and request
 * share one millisecond target. GET and PUT report the same item format. Errors reach the model.
 */
package app.lumoremote

import kotlin.math.roundToLong
import org.json.JSONObject

internal const val LUMO_PLAYER_PATH = "/lumo/player"
internal const val LUMO_FRESH_MS = 2000L

// A player can start between two slow input reads. Identify Lumo by the Hub's fixed input ID,
// never by the app label. The paired endpoint itself reports idle outside active Player transport.
// A stock SmartCast page always keeps its existing TV or Jellyfin route.
internal val TvState?.pollLumoPlayer: Boolean
    get() = this != null && playbackKnown && !smartCast &&
        inputs.singleOrNull { it.id == HUB_INPUT }?.enabledOnRemote == true

/** An old TV is probed once per remote visit. Busy and covered are temporary conditions. */
internal fun nextLumoRead(failure: Throwable?, elapsedMs: Long = 0): Long? =
    when {
        // Count from the start of the read. Leave a gap even if the TV itself took a second.
        failure == null -> (1000L - elapsedMs).coerceAtLeast(150L)
        failure !is RemoteException -> 4000L
        failure.needsPairing -> null
        else -> when (failure.result) {
            "URI_NOT_FOUND", "INVALID_PARAMETER", "NOT_SUPPORTED" -> null
            "BUSY", "BLOCKED" -> 1000L
            else -> 4000L
        }
    }

internal enum class LumoAction { PLAY, PAUSE, SEEK, PREVIOUS, NEXT, STOP }

internal class LumoPlayback private constructor(
    val session: PlayingSession,
    val waiting: Boolean,
    val previous: Boolean,
    val next: Boolean,
) {
    private fun seekMillis(seconds: Double): Long {
        require(session.canSeek && seconds.isFinite())
        return (seconds.coerceIn(0.0, session.duration) * 1000).roundToLong()
    }

    fun seeking(seconds: Double) = LumoPlayback(
        session.copy(position = seekMillis(seconds) / 1000.0, canSeek = false),
        waiting = true,
        previous = previous,
        next = next,
    )

    /** Do not send anything except Stop while Player is opening or waiting for data. */
    fun send(tv: Device, action: LumoAction, seconds: Double? = null): LumoPlayback? {
        require(!waiting || action == LumoAction.STOP)
        val body = json("action" to action.name.lowercase(), "id" to session.id)
        when (action) {
            LumoAction.PREVIOUS -> require(previous)
            LumoAction.NEXT -> require(next)
            LumoAction.SEEK -> body.put("position_ms", seekMillis(requireNotNull(seconds)))
            LumoAction.PLAY, LumoAction.PAUSE, LumoAction.STOP -> Unit
        }
        return parse(tv.put(LUMO_PLAYER_PATH, body))
    }

    companion object {
        private val itemId = Regex("[0-9]{1,20}\\.[0-9]{1,20}\\.[0-9]{1,20}")

        private fun JSONObject.seconds(key: String): Double? {
            val value = opt(key)
            if (value !is Int && value !is Long) return null
            return (value as Number).toLong().takeIf { it >= 0 }?.div(1000.0)
        }

        private fun JSONObject.label(key: String) =
            (opt(key) as? String)?.takeIf { it.codePointCount(0, it.length) <= 64 }

        fun read(tv: Device) = parse(tv.get(LUMO_PLAYER_PATH))

        private fun parse(reply: JSONObject): LumoPlayback? {
            val item = reply.optJSONObject("ITEM") ?: return null
            val state = item.opt("state")
            val waiting = when (state) {
                "plays", "paused" -> false
                "opening", "waits" -> true
                else -> return null
            }
            when (item.opt("kind")) {
                "song", "film", "chapter", "video" -> Unit
                else -> return null
            }
            val id = item.opt("id") as? String ?: return null
            if (!itemId.matches(id)) return null
            val position = item.seconds("position_ms") ?: return null
            val length =
                if (item.opt("length_ms") === JSONObject.NULL) 0.0 else item.seconds("length_ms") ?: return null
            val seekable = item.opt("seekable") as? Boolean ?: return null
            val previous = item.opt("previous") as? Boolean ?: return null
            val next = item.opt("next") as? Boolean ?: return null
            val session = PlayingSession(
                id = id,
                title = item.label("title") ?: return null,
                subtitle = item.label("about") ?: return null,
                position = if (length > 0) position.coerceAtMost(length) else position,
                duration = length,
                paused = state == "paused",
                canSeek = seekable && length > 0 && !waiting,
                serverName = "Lumo Player",
                itemId = id,
            )
            return LumoPlayback(session, waiting, previous && !waiting, next && !waiting)
        }
    }
}
