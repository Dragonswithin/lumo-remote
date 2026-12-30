/**
 * Owns Lumo Player's paired transport for all media sources. Device requests block on a worker,
 * with no server lookup or persistence. Missing or malformed items hide the controls. Commands
 * name the observed item so the TV can refuse a stale gesture. Device errors reach the model.
 */
package app.lumoremote

import kotlin.math.roundToLong
import org.json.JSONObject

internal const val LUMO_PLAYER_PATH = "/lumo/player"

// A player can start between two slow input reads. Identify Lumo by the Hub's fixed input ID,
// never by the app label. The paired endpoint itself reports idle outside active Player transport.
// A stock SmartCast page always keeps its existing TV or Jellyfin route.
internal val TvState?.pollLumoPlayer: Boolean
    get() = this != null && playbackKnown && !smartCast &&
        inputs.singleOrNull { it.id == HUB_INPUT }?.enabledOnRemote == true

/** An old TV is probed once per remote visit. Busy and covered are temporary conditions. */
internal fun nextLumoRead(failure: Throwable?): Long? =
    when {
        failure == null -> 1000L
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
    /** Do not send anything except Stop while Player is opening or waiting for data. */
    fun send(tv: Device, action: LumoAction, seconds: Double? = null) {
        require(!waiting || action == LumoAction.STOP)
        val body = json("action" to action.name.lowercase(), "id" to session.id)
        when (action) {
            LumoAction.PREVIOUS -> require(previous)
            LumoAction.NEXT -> require(next)
            LumoAction.SEEK -> {
                require(session.canSeek && seconds != null && seconds.isFinite())
                val end = session.duration.takeIf { it > 0 } ?: Double.MAX_VALUE
                body.put("position_ms", (seconds.coerceIn(0.0, end) * 1000).roundToLong())
            }
            LumoAction.PLAY, LumoAction.PAUSE, LumoAction.STOP -> Unit
        }
        tv.put(LUMO_PLAYER_PATH, body)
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

        fun read(tv: Device): LumoPlayback? {
            val item = tv.get(LUMO_PLAYER_PATH).optJSONObject("ITEM") ?: return null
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
                canSeek = seekable && !waiting,
                serverName = "Lumo Player",
                itemId = id,
            )
            return LumoPlayback(session, waiting, previous && !waiting, next && !waiting)
        }
    }
}
