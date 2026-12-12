/**
 * Validates server preferences and controls playback on workers. Keys stay in private state. Failed
 * requests report errors.
 */
package app.lumoremote

import android.net.InetAddresses
import android.net.Uri
import java.net.URI
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

internal class JellyfinServer(
    val url: String,
    val key: String,
    val addresses: List<String>,
    val agent: String,
)

internal object Jellyfin {
    private val transport = JellyfinTransport()
    private const val ticks = 10_000_000.0

    private fun config(state: JSONObject) =
        state
            .optJSONObject("jellyfin")
            ?.takeIf { it.string("key").isNotEmpty() }
            ?.let {
                JellyfinServer(
                    it.string("url"),
                    it.string("key"),
                    it.optJSONArray("addresses")?.values().orEmpty().map(Any::toString),
                    it.string("agent").ifBlank { "VIZIO SmartCast" },
                )
            }

    fun settings(state: JSONObject): JellyfinSettings {
        val c = config(state)
        return JellyfinSettings(
            url = c?.url.orEmpty(),
            enabled = c != null,
            addresses = c?.addresses.orEmpty().joinToString(),
        )
    }

    /** Validate the form, including LAN DNS, before DeviceStore takes its write lock. */
    fun settingsUpdate(form: JellyfinForm): (JSONObject) -> Unit {
        val url = form.url.trim().trimEnd('/')
        val uri = URI(url)
        require(uri.query == null) { "The Jellyfin address must start with http:// or https://." }
        transport.destination(uri)
        val addresses = form.addresses.split(',').map(String::trim).filter(String::isNotEmpty)
        require(addresses.all(InetAddresses::isNumericAddress)) { "Enter valid TV IP addresses." }
        return { state ->
            val c = state.optJSONObject("jellyfin") ?: JSONObject()
            val key =
                form.key.trim().ifBlank { if (url == c.string("url")) c.string("key") else "" }
            require(Regex("[a-fA-F0-9]{32}").matches(key)) {
                "Enter the server's 32-character hexadecimal API key."
            }
            state.put(
                "jellyfin",
                c.merge(
                    json(
                        "url" to url,
                        "key" to key.lowercase(),
                        "addresses" to JSONArray(addresses),
                    )
                ),
            )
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
        val config = requireNotNull(config(temporary)) { "Enter a Jellyfin server and API key." }
        JSONArray(readSessions(config))
    }

    private fun request(c: JellyfinServer, method: String, path: String) =
        transport.request(c.url, c.key, method, path)

    private fun numeric(text: String) =
        if (InetAddresses.isNumericAddress(text)) InetAddresses.parseNumericAddress(text) else null

    private fun session(c: JellyfinServer, host: String): JSONObject? {
        val addresses = c.addresses.ifEmpty { listOf(host) }.mapNotNull(::numeric)
        val sessions = JSONArray(request(c, "GET", "/Sessions?activeWithinSeconds=900")).rows()
        return selectSession(sessions, c.agent) { numeric(it) in addresses }
    }

    internal fun selectSession(
        sessions: List<JSONObject>,
        agent: String,
        matchesAddress: (String) -> Boolean,
    ): JSONObject? {
        val active = sessions.filter { (it.optJSONObject("NowPlayingItem")?.length() ?: 0) > 0 }
        val matches =
            active.filter {
                val endpoint = it.string("RemoteEndPoint").trim()
                val address =
                    when {
                        endpoint.startsWith("[") ->
                            endpoint.substringAfter('[').substringBefore(']')
                        endpoint.count { ch -> ch == ':' } == 1 -> endpoint.substringBefore(':')
                        else -> endpoint
                    }
                matchesAddress(address)
            }
        if (matches.isNotEmpty()) return matches.singleOrNull()
        return active.singleOrNull {
            val userAgent =
                runCatching {
                        Base64.getDecoder()
                            .decode(it.string("DeviceId"))
                            .toString(Charsets.UTF_8)
                            .substringBeforeLast('|')
                    }
                    .getOrDefault("")
            agent in userAgent
        }
    }

    private fun summarize(session: JSONObject): PlayingSession {
        val item = session.getJSONObject("NowPlayingItem")
        val play = session.optJSONObject("PlayState") ?: JSONObject()
        val series = item.string("SeriesName")
        val number =
            if (!item.isNull("ParentIndexNumber") && !item.isNull("IndexNumber"))
                "S${item.get("ParentIndexNumber")}:E${item.get("IndexNumber")} · "
            else ""
        return PlayingSession(
            session.getString("Id"),
            series.ifEmpty { item.string("Name").ifEmpty { "Unknown" } },
            if (series.isNotEmpty()) number + item.string("Name")
            else item.string("ProductionYear"),
            play.optDouble("PositionTicks", 0.0) / ticks,
            item.optDouble("RunTimeTicks", 0.0) / ticks,
            play.optBoolean("IsPaused"),
            play.optBoolean("CanSeek", true),
        )
    }

    fun playing(state: JSONObject, host: () -> String): PlayingSession? {
        val c = config(state) ?: return null
        return session(c, host())?.let(::summarize)
    }

    fun control(
        state: JSONObject,
        host: String,
        action: String,
        position: Double?,
        expectedSession: String,
    ): PlayingSession {
        val c = config(state) ?: error("Jellyfin playback control is not set up.")
        val command =
            mapOf(
                "play-pause" to "PlayPause",
                "pause" to "Pause",
                "play" to "Unpause",
                "seek" to "Seek",
            )[action] ?: error("Unknown playback action.")
        val playing =
            session(c, host)?.let(::summarize)
                ?: error("Jellyfin is not playing anything on the TV.")
        require(playing.id == expectedSession) { "The playback session changed. Try again." }
        var path = "/Sessions/${Uri.encode(playing.id)}/Playing/$command"
        if (command == "Seek") {
            requireNotNull(position) { "Seek needs a position in seconds." }
            val duration = playing.duration
            val seconds =
                position.coerceAtLeast(0.0).let {
                    if (duration > 0) it.coerceAtMost(duration) else it
                }
            path += "?seekPositionTicks=${(seconds*ticks).toLong()}"
        }
        request(c, "POST", path)
        return playing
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
)
