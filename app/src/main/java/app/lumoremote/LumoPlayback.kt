/**
 * Owns Lumo Player's paired transport for all media sources. Device requests block on a worker,
 * with no server lookup or persistence. Missing or malformed items hide the controls. Commands
 * name the observed item so the TV can refuse a stale gesture. The pending seek and request
 * share one millisecond target. GET and PUT report the same item format. Errors reach the model.
 * The model owns one in-memory watch on its thread. Silence disables controls before hiding them.
 * A library tap reads current playback separately. Unknown state requires a generic warning.
 */
package app.lumoremote

import kotlin.math.roundToLong
import org.json.JSONObject

internal const val LUMO_PLAYER_PATH = "/lumo/player"
private const val DISABLE_AFTER_MS = 2000L
private const val HIDE_AFTER_MS = 8000L

// A player can start between two slow input reads. Identify Lumo by the Hub's fixed input ID,
// never by the app label. The paired endpoint itself reports idle outside active Player transport.
// A stock SmartCast page always keeps its existing TV or Jellyfin route.
internal val TvState?.pollLumoPlayer: Boolean
    get() = this != null && playbackKnown && !smartCast &&
        inputs.singleOrNull { it.id == HUB_INPUT }?.enabledOnRemote == true

/** Count from the start of the read. Leave a gap even if the TV itself took a second. */
internal fun nextLumoRead(elapsedMs: Long): Long = (1000L - elapsedMs).coerceAtLeast(150L)

/** An old TV is probed once per remote visit. Busy and covered are temporary conditions. */
internal fun Throwable.endsLumoWatch(): Boolean =
    this is RemoteException &&
        (needsPairing || result == "URI_NOT_FOUND" || result == "INVALID_PARAMETER" || result == "NOT_SUPPORTED")

internal data class LumoFrame(val item: LumoPlayback, val observedAt: Long, val enabled: Boolean, val delay: Long)

/** Only a TV answer renews the clock. A local seek leaves the last answer's deadlines intact. */
internal class LumoWatch {
    private var current: LumoPlayback? = null
    private var observedAt = 0L
    private var misses = 0

    fun answer(item: LumoPlayback?, now: Long) {
        current = item
        observedAt = now
        misses = 0
    }

    fun seek(seconds: Double) {
        current = current?.seeking(seconds)
    }

    fun failed(): Long = if (++misses <= 2) 1000L else 4000L

    fun frame(now: Long): LumoFrame? {
        val item = current ?: return null
        val elapsed = now - observedAt
        if (elapsed >= HIDE_AFTER_MS) {
            current = null
            return null
        }
        val enabled = elapsed < DISABLE_AFTER_MS
        val deadline = if (enabled) DISABLE_AFTER_MS else HIDE_AFTER_MS
        return LumoFrame(item, observedAt, enabled, deadline - elapsed)
    }
}

internal enum class LumoAction { PLAY, PAUSE, SEEK, PREVIOUS, NEXT, STOP }

/** No warning means it is safe to proceed. A warning without a title means playback is uncertain. */
internal class PlaybackWarning(val title: String? = null)

internal class LumoPlayback private constructor(
    val session: PlayingSession,
    val kind: String,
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
        kind = kind,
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
        internal val itemId = Regex("[0-9]{1,20}\\.[0-9]{1,20}\\.[0-9]{1,20}")

        private fun JSONObject.seconds(key: String): Double? {
            val value = opt(key)
            if (value !is Int && value !is Long) return null
            return (value as Number).toLong().takeIf { it >= 0 }?.div(1000.0)
        }

        private fun JSONObject.label(key: String) =
            (opt(key) as? String)?.takeIf { it.codePointCount(0, it.length) <= 64 }

        fun read(tv: Device) = parse(tv.get(LUMO_PLAYER_PATH))

        fun replacementWarning(tv: Device): PlaybackWarning? {
            val item = tv.get(LUMO_PLAYER_PATH).optJSONObject("ITEM") ?: return PlaybackWarning()
            when (item.opt("state")) {
                "idle" -> return null
                "plays", "paused", "opening", "waits" -> Unit
                else -> return PlaybackWarning()
            }
            return when (item.opt("kind")) {
                "song", "chapter", "photo" -> null
                "film", "video" -> PlaybackWarning(item.label("title")?.filterNot(Char::isISOControl)
                    ?.takeIf { it.isNotBlank() })
                else -> PlaybackWarning()
            }
        }

        private fun parse(reply: JSONObject): LumoPlayback? {
            val item = reply.optJSONObject("ITEM") ?: return null
            val state = item.opt("state")
            val waiting = when (state) {
                "plays", "paused" -> false
                "opening", "waits" -> true
                else -> return null
            }
            val kind = item.opt("kind") as? String ?: return null
            when (kind) {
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
            return LumoPlayback(session, kind, waiting, previous && !waiting, next && !waiting)
        }
    }
}
