/**
 * Associates a main player's position and level with a public file already requested by WebView.
 * The UI reads a bounded numeric result. The decoder consumes immutable snapshots. No I/O or
 * saved state. A stale, paused, muted, seeking or unrelated player cannot supply a position.
 */
package app.lumoremote

import java.net.URI
import org.json.JSONObject

internal data class MovieClock(val timeUs: Long, val observedNs: Long, val level: Int) {
    fun currentUs(now: Long): Long? {
        val elapsed = now - observedNs
        return if (elapsed in 0..400_000_000L) timeUs + elapsed / 1000 else null
    }

    companion object {
        // Milliseconds keep even long movies inside the WebView bridge's signed integer range.
        fun read(result: String?, observedNs: Long): MovieClock? {
            if (result == null || result.length !in 5..24 || !result.startsWith('[') || !result.endsWith(']')) {
                return null
            }
            val fields = result.substring(1, result.lastIndex).split(',')
            if (fields.size != 2) return null
            val time = fields[0].toLongOrNull() ?: return null
            val level = fields[1].toIntOrNull() ?: return null
            if (time !in 0..604_800_000L || level !in 1..1000) return null
            return MovieClock(time * 1000, observedNs, level)
        }

        // Compare the exact public request in the renderer. The page cannot return a URL or
        // instruct the decoder to load any other media.
        fun script(url: URI) = """
            (() => {
                if (self !== top || location.origin !== "${ArchiveLink.PLAYER}" || document.hidden) return null;
                const v = document.querySelector("video.stage-video");
                if (!v || v.paused || v.ended || v.muted || v.seeking || v.volume <= 0 || v.readyState < 3 ||
                    v.mediaKeys || v.srcObject || v.playbackRate !== 1 || v.crossOrigin !== null) return null;
                if (v.currentSrc.split("#", 1)[0] !== ${JSONObject.quote(url.toASCIIString())}) return null;
                return [Math.round(v.currentTime * 1000), Math.round(v.volume * 1000)];
            })()
        """
    }
}
