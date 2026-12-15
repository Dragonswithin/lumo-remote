/**
 * Matches one SmartCast TV to its own advertised Google Cast video receiver on the same LAN.
 * A worker waits briefly for Android NSD. Callbacks only compare service attributes and signal
 * completion. No device names, credentials or addresses are saved. No match means no connection.
 */
package app.lumoremote

import android.net.Network
import android.net.nsd.DiscoveryRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.Inet4Address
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

internal class CastReceiver(val host: String, val id: String) {
    init {
        require(isLanIpv4(host) && castId(id) == id)
    }

    fun matches(addresses: List<String>, port: Int, advertised: String, capabilities: String) =
        host in addresses && port == CAST_PORT && castId(advertised) == id &&
            capabilities.toUIntOrNull()?.and(1u) == 1u // VIDEO_OUT, never an audio-only route.

    fun find(nsd: NsdManager, network: Network) {
        val signal = CountDownLatch(1)
        var matched = false
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = signal.countDown()

            override fun onServiceInfoCallbackUnregistered() = Unit

            override fun onServiceLost() = Unit

            override fun onServiceUpdated(info: NsdServiceInfo) {
                val txt = info.attributes
                if (info.network != network) return
                if (matches(
                        info.hostAddresses.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress },
                        info.port,
                        txt["id"]?.toString(Charsets.US_ASCII).orEmpty(),
                        txt["ca"]?.toString(Charsets.US_ASCII).orEmpty(),
                    )
                ) {
                    matched = true
                    signal.countDown()
                }
            }
        }
        val request = DiscoveryRequest.Builder("_googlecast._tcp").setNetwork(network).build()
        nsd.registerServiceInfoCallback(request, Runnable::run, callback)
        try {
            if (!signal.await(3500, TimeUnit.MILLISECONDS) || !matched) {
                unavailable(Guidance(R.string.cast_not_found))
            }
        } finally {
            runCatching { nsd.unregisterServiceInfoCallback(callback) }
        }
    }
}
