/**
 * Disambiguates identical player landing pages on worker threads. Only a confirmed launch on
 * the same pairing counts. Leaving the player or editing its addresses expires the hint. No
 * credentials are copied to storage. Missing or ambiguous matches return no playback profile.
 */
package app.lumoremote

import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject

internal class PlayerHints {
    private class Hint(val peer: Endpoint, val id: String, val player: String, val server: String)
    private val last = AtomicReference<Hint?>()

    fun forget(peer: Endpoint) {
        val current = last.get()
        if (current?.peer == peer) last.compareAndSet(current, null)
    }

    fun launched(peer: Endpoint, state: JSONObject, id: String, page: String?) {
        val row = state.rows("custom_apps").singleOrNull { it.string("id") == id }
        val server = row?.optJSONObject("jellyfin")
        val hint = if (page != null && server != null && row.string("url") == page)
            Hint(peer, id, page, server.string("url"))
        else null
        last.set(hint)
    }

    fun resolve(peer: Endpoint, state: JSONObject, foreground: () -> JSONObject): PlayerMatch? {
        val hint = last.get()?.takeIf { it.peer == peer }
        val valid = hint != null && state.rows("custom_apps").any {
            it.string("id") == hint.id && it.string("url") == hint.player &&
                it.optJSONObject("jellyfin")?.string("url") == hint.server
        }
        val match = playbackProfile(state, hint?.id.takeIf { valid }.orEmpty(), foreground)
        // An incomplete reply cannot prove that the viewer left the confirmed player.
        if (hint != null && (!valid || match != null && match.profile?.string("id") != hint.id)) {
            last.compareAndSet(hint, null)
        }
        return match
    }
}
