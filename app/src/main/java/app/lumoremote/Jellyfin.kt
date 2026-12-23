/**
 * Validates server preferences and controls playback on workers. Rechecks the TV player before each
 * command. A successful Stop releases the player. Keys stay in private state. A server loaded from a
 * settings file has no key: its address stays editable, but no request is made. Failed requests report
 * errors.
 */
package app.lumoremote

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

private const val ticks = 10_000_000.0

internal class JellyfinServer(val url: String, val key: String, val addresses: List<String>)

/** False for a server loaded from a settings file until the user enters its key. */
internal fun JSONObject.jellyfinConnected() = optJSONObject("jellyfin")?.string("key").orEmpty().isNotEmpty()

internal object Jellyfin {
    private val transport = JellyfinTransport()

    private fun config(state: JSONObject) =
        state
            .optJSONObject("jellyfin")
            ?.takeIf { state.jellyfinConnected() }
            ?.let {
                JellyfinServer(
                    it.string("url"),
                    it.string("key"),
                    it.optJSONArray("addresses")?.values().orEmpty().map(Any::toString),
                )
            }

    fun settings(state: JSONObject): JellyfinSettings {
        val saved = state.optJSONObject("jellyfin")
        val url = saved?.string("url").orEmpty()
        val connected = state.jellyfinConnected()
        return JellyfinSettings(
            url = url,
            enabled = connected || url.isNotEmpty(),
            addresses = saved?.optJSONArray("addresses")?.values().orEmpty().joinToString(),
            needsKey = !connected && url.isNotEmpty(),
        )
    }

    /** Validate the HTTPS address before DeviceStore takes its write lock. */
    fun settingsUpdate(form: JellyfinForm): (JSONObject) -> Unit {
        val url = form.url.trim().trimEnd('/')
        apiAddressError(form.url)?.let(::invalidInput)
        return { state ->
            val c = state.optJSONObject("jellyfin") ?: JSONObject()
            val prior = if (c.string("key").isNotEmpty()) c.string("url") else ""
            form.errors(prior).first?.let(::invalidInput)
            val key = form.key.trim().ifBlank { c.string("key") }
            state.put("jellyfin", c.put("url", url).put("key", key.lowercase()))
        }
    }

    /** Verify session access with the supplied credentials without saving the form. */
    fun test(
        state: JSONObject,
        form: JellyfinForm,
        readSessions: (JellyfinServer) -> String = {
            request(it, "GET", "/Sessions?activeWithinSeconds=1")
        },
    ) {
        val temporary = state.fields("jellyfin").copyJson()
        settingsUpdate(form)(temporary)
        val config =
            requireInputValue(config(temporary)) { Guidance(R.string.issue_server_and_key) }
        JSONArray(readSessions(config))
    }

    private fun request(c: JellyfinServer, method: String, path: String) =
        transport.request(c.url, c.key, method, path)

    private fun session(c: JellyfinServer, target: JellyfinTarget): JSONObject? {
        val aliases = c.addresses.mapNotNull(::numericAddress).toSet()
        val sessions = JSONArray(request(c, "GET", "/Sessions?activeWithinSeconds=900")).rows()
        return target.selectSession(sessions) { numericAddress(it) in aliases }
    }

    private fun summarize(session: JSONObject): PlayingSession {
        val item = session.getJSONObject("NowPlayingItem")
        val play = session.optJSONObject("PlayState") ?: JSONObject()
        val series = item.string("SeriesName")
        val id = session.string("Id")
        requireInput(id.isNotBlank() && id.length <= 256) {
            Guidance(R.string.issue_player_session)
        }
        val number =
            if (!item.isNull("ParentIndexNumber") && !item.isNull("IndexNumber"))
                "S${item.get("ParentIndexNumber")}:E${item.get("IndexNumber")} · "
            else ""
        return PlayingSession(
            id,
            series.ifEmpty { item.string("Name").ifEmpty { "Unknown" } },
            if (series.isNotEmpty()) number + item.string("Name")
            else item.string("ProductionYear"),
            play.optDouble("PositionTicks", 0.0) / ticks,
            item.optDouble("RunTimeTicks", 0.0) / ticks,
            play.optBoolean("IsPaused"),
            play.optBoolean("CanSeek", true),
            itemId = item.string("Id"),
        )
    }

    fun playing(state: JSONObject, target: () -> JellyfinTarget): PlayingSession? {
        val c = config(state) ?: return null
        return session(c, target())?.let(::summarize)
    }

    fun control(
        state: JSONObject,
        target: JellyfinTarget,
        command: PlayerCommand,
        expected: PlayingSession,
        stillSelected: () -> Boolean,
    ): PlayingSession? {
        val c = config(state) ?: unavailable(Guidance(R.string.issue_player_setup))
        val playing =
            session(c, target)?.let(::summarize)
                ?: unavailable(Guidance(R.string.issue_nothing_playing))
        val action = command.prepare(playing, expected)
        requireInput(stillSelected()) { Guidance(R.string.issue_server_changed) }
        request(c, "POST", "/Sessions/${Uri.encode(playing.id)}/Playing/${action.path}")
        return action.next
    }
}

internal data class PlayingSession(
    val id: String,
    val title: String,
    val subtitle: String,
    val position: Double,
    val duration: Double,
    val paused: Boolean,
    val canSeek: Boolean,
    val profileId: String = "",
    val serverName: String = "",
    val itemId: String = "",
)

/** Recheck the player and loaded item before posting any command, even on the same browser. */
internal sealed class PlayerCommand {
    data object Toggle : PlayerCommand()

    data object Stop : PlayerCommand()

    class Seek(val seconds: Double) : PlayerCommand()

    class Request(val path: String, val next: PlayingSession?)

    fun prepare(current: PlayingSession, expected: PlayingSession): Request {
        requireInput(current.id == expected.id && current.itemId == expected.itemId) {
            Guidance(R.string.issue_playback_changed)
        }
        return when (this) {
            Toggle -> Request("PlayPause", current.copy(paused = !current.paused))
            Stop -> Request("Stop", null)
            is Seek -> {
                requireInput(current.canSeek) { Guidance(R.string.issue_seek_unavailable) }
                requireInput(seconds.isFinite()) { Guidance(R.string.issue_seek_position) }
                val end = if (current.duration > 0) current.duration else Double.MAX_VALUE
                val position = seconds.coerceIn(0.0, end)
                Request(
                    "Seek?seekPositionTicks=${(position * ticks).toLong()}",
                    current.copy(position = position),
                )
            }
        }
    }
}
