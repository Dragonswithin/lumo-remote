/**
 * Watches the LAN for one DNS-SD service type on behalf of device discovery and Cast receiver
 * matching, and hides how each Android version does it. Android 17 resolves every announcement
 * of a type through one registration and receives multicast for the foreground app. Earlier
 * versions list names first, then resolve them one at a time through [ResolveQueue] while the
 * watch holds a Wi-Fi multicast lock. Workers start and close a watch; events arrive on Android's
 * NSD thread. Before Android 17 a timer thread abandons a resolution Android has not answered,
 * and ends when no search needs it. Nothing is saved or logged. A search that cannot start
 * reports [ServiceWatcher.failed]. A service that never resolves is simply absent.
 */
package app.lumoremote

import android.content.Context
import android.net.Network
import android.net.nsd.DiscoveryRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.RequiresApi
import java.net.Inet4Address
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Android 17 added the search that resolves every announcement of a type together. */
private const val JOINT_SEARCH_API = 37

/** A resolution Android has not answered after this long stops holding up the next one. */
private const val RESOLVE_LIMIT_MS = 1500L

/** One resolved announcement. Android reports its network from version 13; [routed] says so. */
internal class FoundService(
    val name: String,
    val port: Int,
    val attributes: Map<String, ByteArray?>,
    /** IPv4 only. Before Android 14 the resolver returns a single address. */
    val addresses: List<String>,
    val network: Network?,
    val routed: Boolean,
) {
    /** True when this Android version cannot report a network, or reported [expected]. */
    fun on(expected: Network) = !routed || network == expected
}

/** Receives one watch's events on Android's NSD thread. */
internal interface ServiceWatcher {
    fun updated(service: FoundService)

    fun lost(name: String, network: Network?) = Unit

    fun failed()
}

@Suppress("DEPRECATION")
internal class NsdSearch(context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)

    // Created by the first search before Android 17. Its one thread ends after five idle seconds.
    private val limits by lazy {
        ScheduledThreadPoolExecutor(1).apply {
            setKeepAliveTime(5, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
        }
    }
    private val resolver = ResolveQueue<Pending>(::resolve) { abandon ->
        limits.schedule(Runnable { abandon() }, RESOLVE_LIMIT_MS, TimeUnit.MILLISECONDS)
    }

    /** A null [network] searches every network. Close the result to stop the search. */
    fun watch(type: String, network: Network?, watcher: ServiceWatcher): AutoCloseable =
        if (Build.VERSION.SDK_INT >= JOINT_SEARCH_API) together(type, network, watcher)
        else Listing(type, network, watcher).also(Listing::start)

    @RequiresApi(JOINT_SEARCH_API)
    private fun together(type: String, network: Network?, watcher: ServiceWatcher): AutoCloseable {
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = watcher.failed()

            override fun onServiceInfoCallbackUnregistered() = Unit

            override fun onServiceLost() = Unit

            override fun onServiceLost(info: NsdServiceInfo) = watcher.lost(info.serviceName, info.network)

            override fun onServiceUpdated(info: NsdServiceInfo) = watcher.updated(found(info, info))
        }
        val request = DiscoveryRequest.Builder(type)
        if (network != null) request.setNetwork(network)
        nsd.registerServiceInfoCallback(request.build(), Runnable::run, callback)
        return AutoCloseable { nsd.unregisterServiceInfoCallback(callback) }
    }

    private fun networkOf(info: NsdServiceInfo) = if (Build.VERSION.SDK_INT >= 33) info.network else null

    /** [listed] is the announcement. Its network also identifies the later loss of the service. */
    private fun found(resolved: NsdServiceInfo, listed: NsdServiceInfo): FoundService {
        val hosts = if (Build.VERSION.SDK_INT >= 34) resolved.hostAddresses else listOfNotNull(resolved.host)
        return FoundService(
            resolved.serviceName,
            resolved.port,
            resolved.attributes,
            hosts.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress },
            networkOf(listed) ?: networkOf(resolved),
            Build.VERSION.SDK_INT >= 33,
        )
    }

    private class Pending(val watch: Listing, val listed: NsdServiceInfo)

    private fun resolve(pending: Pending) {
        nsd.resolveService(
            pending.listed,
            object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = resolver.finished(pending)

                override fun onServiceResolved(info: NsdServiceInfo) {
                    if (pending.watch.open) pending.watch.watcher.updated(found(info, pending.listed))
                    resolver.finished(pending)
                }
            },
        )
    }

    /** The search used before Android 17: list names, then queue each one for resolution. */
    private inner class Listing(
        private val type: String,
        private val network: Network?,
        val watcher: ServiceWatcher,
    ) : NsdManager.DiscoveryListener, AutoCloseable {
        @Volatile var open = true
            private set

        // Older system resolvers do not all keep Wi-Fi multicast reception on by themselves.
        private val reception = wifi?.createMulticastLock("lumo-remote:discovery")

        fun start() {
            runCatching { reception?.acquire() }
            try {
                if (network != null && Build.VERSION.SDK_INT >= 33)
                    nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, network, Runnable::run, this)
                else nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, this)
            } catch (error: RuntimeException) {
                release()
                throw error
            }
        }

        private fun release() {
            runCatching { reception?.takeIf { it.isHeld }?.release() }
        }

        override fun onDiscoveryStarted(serviceType: String) = Unit

        override fun onDiscoveryStopped(serviceType: String) = Unit

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = watcher.failed()

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

        override fun onServiceFound(info: NsdServiceInfo) {
            if (open) resolver.add(Pending(this, info))
        }

        override fun onServiceLost(info: NsdServiceInfo) {
            resolver.drop { it.watch === this && it.listed.serviceName == info.serviceName }
            if (open) watcher.lost(info.serviceName, networkOf(info))
        }

        override fun close() {
            open = false
            resolver.drop { it.watch === this }
            runCatching { nsd.stopServiceDiscovery(this) }
            release()
        }
    }
}
