/**
 * Identifies the selected TV in a Jellyfin sessions response on a worker. No I/O or persistence. An
 * idle TV, malformed browser identity or ambiguous match cannot supply a fallback player.
 */
package app.lumoremote

import java.net.InetAddress
import java.util.Base64
import org.json.JSONObject

// Jellyfin Web encodes the browser user agent and an optional timestamp in its device ID.
private val smartCastModel =
    Regex("""\bVIZIO SmartCast\([^()|]* Model/([^()|]{1,128})\)(?:\|[0-9]{1,20})?$""")

private fun JSONObject.browserModel(): String? {
    if (!string("Client").equals("Jellyfin Web", ignoreCase = true)) return null
    val id = string("DeviceId")
    if (id.length !in 1..4096) return null
    val agent =
        try {
            Base64.getDecoder().decode(id).decodeToString()
        } catch (_: IllegalArgumentException) {
            return null
        }
    if (!agent.startsWith("Mozilla/")) return null
    return smartCastModel.find(agent)?.groupValues?.get(1)?.trim()
}

private fun JSONObject.clientAddress(): String {
    val endpoint = string("RemoteEndPoint").trim()
    return when {
        endpoint.startsWith("[") -> endpoint.substringAfter('[').substringBefore(']')
        endpoint.count { it == ':' } == 1 -> endpoint.substringBefore(':')
        else -> endpoint
    }
}

private fun JSONObject.hasMedia() = (optJSONObject("NowPlayingItem")?.length() ?: 0) > 0

internal class JellyfinTarget(
    tv: PairedDevice,
    paired: List<PairedDevice>,
    private val otherAliases: Set<InetAddress> = emptySet(),
) {
    val host = tv.endpoint.host
    private val direct = numericAddress(host)
    private val otherHosts =
        paired.filter { it.kind == "tv" && it.id != tv.id }
            .mapNotNull { numericAddress(it.endpoint.host) }.toSet()
    private val model =
        tv.model.trim().takeUnless { it.isEmpty() || it.equals(WifiDevice.TV.genericModel, true) }
    private val uniqueModel =
        model != null &&
            paired.none { it.kind == "tv" && it.id != tv.id && it.model.trim().equals(model, true) }

    fun selectSession(
        sessions: List<JSONObject>,
        matchesAddress: (String) -> Boolean,
    ): JSONObject? {
        val eligible = sessions.filterNot {
            val address = numericAddress(it.clientAddress())
            address in otherHosts || address != direct && address in otherAliases
        }
        // An idle direct session also takes precedence over playing aliases and model matches.
        val addressed = eligible.filter { direct != null && numericAddress(it.clientAddress()) == direct }
            .ifEmpty { eligible.filter { matchesAddress(it.clientAddress()) } }
        if (addressed.isNotEmpty()) {
            // An address shared by an idle TV and an active desktop is not a TV identifier.
            val player = addressed.singleOrNull()?.takeIf { it.hasMedia() } ?: return null
            val reported = player.browserModel()
            return player.takeIf {
                reported == null || model == null || model.equals(reported, true)
            }
        }
        // A reverse proxy can make every client share one address. Never guess from the sole
        // active stream. Another browser of the same model, even if idle, makes this unsafe.
        if (!uniqueModel) return null
        return eligible
            .singleOrNull { model.equals(it.browserModel(), true) }
            ?.takeIf { it.hasMedia() }
    }
}
