/**
 * Lists the forms in which a page or app can go to a TV and picks one before a cast starts. A Cast receiver
 * accepts any offer and can't say what it plays smoothly, so a TV that states nothing gets [CastVideo.HD].
 * The phone's encoder and its network can only lower what the TV states. [CastFlow] adjusts a running cast.
 * Probes and encoder startup run on workers. Missing capabilities or failed startup fall back to 720p
 * before creating any display. No saved state.
 */
package app.lumoremote

import java.io.IOException
import java.util.concurrent.CancellationException

/**
 * Best first, and each form asks no more of a TV, encoder or network than the one before it. [rate] is the most
 * bits per second: about a tenth of a bit for each pixel at 30 pictures, and less for each at 60, because two
 * pictures in a row then differ less. [level] is the lowest H.264 level that allows the size at that speed.
 */
internal enum class CastVideo(val width: Int, val height: Int, val fps: Int, val rate: Int, val level: String) {
    FULL_60(1920, 1080, 60, 10_000_000, "4.2"),
    FULL_30(1920, 1080, 30, 6_000_000, "4"),
    HD(1280, 720, 30, 3_000_000, "3.1");

    /** A page is laid out for 1280 x 720 in every form, so a larger one only makes it sharper. */
    val density get() = 160 * height / HD.height

    /** The same size with fewer pictures. [CastFlow] handles an optional size change at the lowest cap. */
    val slower get() = entries.firstOrNull { it.height == height && it.fps < fps }
}

private val stated = Regex("([0-9]{3,4})x([0-9]{3,4})@([0-9]{2,3})")

/** [value] is the largest picture and most pictures per second that a TV states, such as `1920x1080@60`. */
internal fun castLimit(value: Any?): CastVideo {
    val (width, height, fps) = stated.matchEntire(value as? String ?: "")?.destructured ?: return CastVideo.HD
    return CastVideo.entries.firstOrNull {
        it.width <= width.toInt() && it.height <= height.toInt() && it.fps <= fps.toInt()
    } ?: CastVideo.HD
}

internal class CastHardwareEncoder(val name: String, val supports: (CastVideo) -> Boolean)

/** A null name lets Android choose its usual 720p encoder, including a software one. */
internal data class CastEncoding(val video: CastVideo, val encoderName: String?)

/**
 * [uplink] is Android's estimate in bits per second, or zero if unknown. Check both picture rates on
 * the same encoder so the sender can step down without changing the display or the negotiated size.
 */
internal fun castVideo(
    limit: CastVideo,
    uplink: Long,
    hardware: () -> List<CastHardwareEncoder>,
): CastEncoding {
    val fallback = CastEncoding(CastVideo.HD, null)
    val offers = CastVideo.entries.filter { it != CastVideo.HD && it >= limit && (uplink <= 0 || it.rate <= uplink) }
    if (offers.isEmpty()) return fallback
    val encoders = try {
        hardware()
    } catch (_: RuntimeException) {
        return fallback
    }
    for (video in offers) {
        val encoder = encoders.firstOrNull {
            try {
                it.supports(video) && video.slower?.let(it.supports) != false
            } catch (_: RuntimeException) {
                false
            }
        }
        if (encoder != null) return CastEncoding(video, encoder.name)
    }
    return fallback
}

/** Some codecs reject optional latency settings. Retry the same format before trying a smaller one. */
internal fun <T> withCastLatencyHint(active: () -> Boolean, open: (Boolean) -> T): T = try {
    open(true)
} catch (failure: Exception) {
    if (failure is CancellationException || failure !is IOException && failure !is RuntimeException) throw failure
    if (!active()) throw failure
    open(false)
}

/** Only the initial codec can fall back, before creating a projection display or drawing the first frame. */
internal fun <T> startCastEncoder(
    flow: CastFlow,
    encoderName: String?,
    active: () -> Boolean,
    open: (String?) -> T,
): T = try {
    open(encoderName)
} catch (failure: Exception) {
    if (failure is CancellationException || failure !is IOException && failure !is RuntimeException) throw failure
    if (flow.video == CastVideo.HD || !active()) throw failure
    flow.fallback()
    open(null)
}
