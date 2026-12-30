/**
 * Matches one SmartCast TV to its own advertised Google Cast video receiver on the same LAN and reads what
 * that TV says its player can show. A worker waits briefly for [NsdSearch]. Callbacks only compare service
 * attributes and signal completion. No device names, credentials or addresses are saved. No match means no
 * connection.
 */
package app.lumoremote

import android.net.Network
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal const val CAST_PORT = 8009

private val receiverId = Regex("[a-f0-9]{32}|[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")

internal fun castId(value: String): String? =
    value.trim().lowercase().takeIf(receiverId::matches)?.replace("-", "")?.takeIf { id ->
        id.any { it != '0' }
    }

internal fun Device.googleCastId(): String {
    val id = value("/menu_native/dynamic/tv_settings/cast/google_cast_id")
    return castId(id as? String ?: "") ?: unavailable(Guidance(R.string.cast_no_id))
}

/** Only Lumo TV has this entry, and only while its player shows more than every receiver does. */
internal fun Device.castLimit(): CastVideo {
    val stated = runCatching { Menus(this, "tv").liveItems("cast")["google_video"]?.opt("VALUE") }
    return castLimit(stated.getOrNull())
}

internal class CastReceiver(val host: String, val id: String, val limit: CastVideo = CastVideo.HD) {
    init {
        require(isLanIpv4(host) && castId(id) == id)
    }

    fun matches(addresses: List<String>, port: Int, advertised: String, capabilities: String) =
        host in addresses && port == CAST_PORT && castId(advertised) == id &&
            capabilities.toUIntOrNull()?.and(1u) == 1u // VIDEO_OUT, never an audio-only route.

    fun find(search: NsdSearch, network: Network) {
        val signal = CountDownLatch(1)
        var matched = false
        val watch = search.watch("_googlecast._tcp", network, object : ServiceWatcher {
            override fun failed() = signal.countDown()

            override fun updated(service: FoundService) {
                val txt = service.attributes
                // Android before 13 reports no network. The TV's own address still has to match.
                if (!service.on(network)) return
                if (matches(
                        service.addresses,
                        service.port,
                        txt["id"]?.toString(Charsets.US_ASCII).orEmpty(),
                        txt["ca"]?.toString(Charsets.US_ASCII).orEmpty(),
                    )
                ) {
                    matched = true
                    signal.countDown()
                }
            }
        })
        try {
            if (!signal.await(3500, TimeUnit.MILLISECONDS) || !matched) {
                unavailable(Guidance(R.string.cast_not_found))
            }
        } finally {
            runCatching { watch.close() }
        }
    }
}
