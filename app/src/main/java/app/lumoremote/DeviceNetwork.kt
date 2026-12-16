/**
 * Selects LAN routes, locates a paired Cast receiver and sends device HTTPS requests on workers.
 * Setup can either ask Android to join a device's setup Wi-Fi for this app or notice one the user
 * joined in Wi-Fi settings; network callbacks arrive on ConnectivityManager threads. Clients stay
 * in memory. Each request owns its connection, so polling cannot lock out keys. Permission,
 * discovery and transport failures propagate to callers.
 */
package app.lumoremote

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.PatternMatcher
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** Never let shorthand, octal-looking values or hostnames fall through to the system resolver. */
internal fun isIpv4(input: String): Boolean {
    if (input.length !in 7..15) return false
    val parts = input.split('.')
    return parts.size == 4 &&
        parts.all { it.toIntOrNull() in 0..255 && it.toInt().toString() == it }
}

internal fun isLanIpv4(input: String): Boolean {
    if (!isIpv4(input)) return false
    val parts = input.split('.')
    val first = parts[0].toInt()
    val second = parts[1].toInt()
    return first == 10 ||
        first == 172 && second in 16..31 ||
        first == 192 && second == 168 ||
        first == 169 && second == 254
}

internal fun Context.localAccess() =
    checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK) ==
        PackageManager.PERMISSION_GRANTED

internal interface SetupNetwork : DeviceTransport {
    fun deviceName(): String

    fun setupHotspot(): SetupHotspot

    fun discover(type: WifiDevice): List<DiscoveredDevice>

    fun lanAddress(input: String): String
}

internal data class SetupHotspot(
    val host: String,
    val isConnected: () -> Boolean,
    val transport: DeviceTransport,
)

internal data class DiscoveredDevice(val host: String, val name: String, val model: String = "")

/** Android LAN services called only from the remote's worker threads. */
@Suppress("DEPRECATION")
internal class DeviceNetwork(private val context: Context) : SetupNetwork {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val nsd = context.getSystemService(NsdManager::class.java)

    private data class Peer(
        val host: String,
        val port: Int,
        val pin: String?,
        val network: Network,
    )

    private val clients = ConcurrentHashMap<Peer, SmartCastClient>()

    override fun deviceName() = "Lumo Remote"

    private fun checkPermission() {
        if (!context.localAccess()) throw SecurityException()
    }

    private fun lanNetworks() =
        connectivity.allNetworks.filter { network ->
            val caps = connectivity.getNetworkCapabilities(network)
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        }

    fun localAddress(host: String) = lanNetworks().any { network ->
        connectivity.getLinkProperties(network)?.linkAddresses?.any { it.address.hostAddress == host } == true
    }

    private fun networkFor(address: InetAddress): Network? {
        val networks = lanNetworks().sortedByDescending { it == connectivity.activeNetwork }
        val direct =
            networks.firstOrNull { network ->
                connectivity.getLinkProperties(network)?.routes?.any { route ->
                    !route.isDefaultRoute && route.destination.contains(address)
                } == true
            }
        // Home Wi-Fi and wired devices can be on separately routed private subnets.
        return direct ?: networks.firstOrNull()?.takeIf { address.isSiteLocalAddress }
    }

    private fun wifiNetworks() =
        connectivity.allNetworks.filter { network ->
            val caps = connectivity.getNetworkCapabilities(network)
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }

    private fun hotspot(network: Network, properties: LinkProperties?): SetupHotspot? {
        val routes = properties?.routes.orEmpty()
        val gateway =
            routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway
                ?: return null
        if (routes.none { !it.hasGateway() && it.destination.contains(gateway) }) return null
        val host = gateway.hostAddress ?: return null
        return SetupHotspot(host, { connectivity.getNetworkCapabilities(network) != null }) {
            peer,
            method,
            path,
            body ->
            require(peer.host == host)
            exchangeOn(network, peer, method, path, body, HOTSPOT_TIMEOUT_MS)
        }
    }

    override fun setupHotspot(): SetupHotspot {
        checkPermission()
        return wifiNetworks()
            .mapNotNull { hotspot(it, connectivity.getLinkProperties(it)) }
            .singleOrNull() ?: throw ConnectionProblem(Guidance(R.string.issue_join_setup_wifi))
    }

    /** Hold a picker request or observe a Wi-Fi change initiated in Android settings. */
    fun requestSetupWifi(manual: Boolean, state: (SetupWifiEvent) -> Unit): AutoCloseable {
        checkPermission()
        val previous = if (manual) wifiNetworks().toSet() else emptySet()
        val request =
            NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (!manual) {
            // Older displays and soundbars share this prefix. The picker must work for both.
            val specifier =
                WifiNetworkSpecifier.Builder()
                    .setSsidPattern(
                        PatternMatcher(SETUP_SSID_PREFIX, PatternMatcher.PATTERN_PREFIX)
                    )
                    .build()
            request.setNetworkSpecifier(specifier)
        }
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                // Android serializes events for this callback on its connectivity thread.
                private var connecting: Network? = null
                private var delivered = false

                override fun onAvailable(network: Network) {
                    if (network in previous || connecting != null) return
                    connecting = network
                    state(SetupWifiEvent.WaitingForAddress)
                }

                override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                    if (delivered || network != connecting) return
                    val wifi = hotspot(network, properties) ?: return
                    delivered = true
                    state(SetupWifiEvent.Ready(wifi))
                }

                override fun onLost(network: Network) {
                    if (network == connecting) state(SetupWifiEvent.Lost)
                }

                override fun onUnavailable() = state(SetupWifiEvent.Unavailable)
            }
        if (manual) connectivity.registerNetworkCallback(request.build(), callback)
        else connectivity.requestNetwork(request.build(), callback)
        return AutoCloseable { runCatching { connectivity.unregisterNetworkCallback(callback) } }
    }

    override fun exchange(
        device: Endpoint,
        method: String,
        path: String,
        body: JSONObject?,
    ): DeviceReply {
        checkPermission()
        val network =
            networkFor(InetAddress.getByName(device.host))
                ?: throw ConnectionProblem(Guidance(R.string.issue_connect_lan))
        return exchangeOn(network, device, method, path, body)
    }

    private fun exchangeOn(
        network: Network,
        device: Endpoint,
        method: String,
        path: String,
        body: JSONObject?,
        timeoutMs: Int = SmartCastClient.TIMEOUT_MS,
    ): DeviceReply {
        requireInput(device.auth == null || device.pin != null) { Guidance(R.string.issue_pair_tv) }
        val peer = Peer(device.host, device.port, device.pin, network)
        val client =
            if (device.pin == null) SmartCastClient(device.host, device.port, null, network)
            else
                clients.computeIfAbsent(peer) {
                    SmartCastClient(device.host, device.port, device.pin, network)
                }
        // Pinned clients share a TLS socket factory. Connections and response bodies are per call.
        // A first-contact client is private to one request, including its observed certificate.
        val reply = client.call(method, path, device.auth, body, timeoutMs)
        return DeviceReply(
            reply,
            device.pin
                ?: client.seenFingerprint
                ?: unavailable(Guidance(R.string.issue_missing_certificate)),
        )
    }

    override fun lanAddress(input: String): String {
        requireInput(isLanIpv4(input)) { Guidance(R.string.issue_private_ipv4) }
        requireInput(networkFor(InetAddress.getByName(input)) != null) {
            Guidance(R.string.issue_same_network)
        }
        return input
    }

    fun castChannel(receiver: CastReceiver): CastChannel {
        checkPermission()
        val address = InetAddress.getByName(receiver.host)
        val route = networkFor(address) ?: throw ConnectionProblem(Guidance(R.string.issue_connect_lan))
        receiver.find(nsd, route)
        checkPermission()
        val trust = context.resources.openRawResource(R.raw.cast_roots).use { roots ->
            context.resources.openRawResource(R.raw.cast_crl_root).use { revocation ->
                CastTrust(roots, revocation)
            }
        }
        return CastChannel(trust, route, address)
    }

    /** Keep discovery scans and their service resolutions together on the setup worker. */
    @Synchronized
    override fun discover(type: WifiDevice): List<DiscoveredDevice> {
        try {
            checkPermission()
            // Listen for both kinds of soundbar advertisement in the same discovery window.
            // The native SmartCast service can remain available when Cast is offline.
            val found = RemoteService.forDevice(type).associateWith { ConcurrentHashMap<String, NsdServiceInfo>() }
            val stopped = CountDownLatch(found.size)
            fun listener(results: ConcurrentHashMap<String, NsdServiceInfo>) =
                object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(t: String) = Unit

                    override fun onDiscoveryStopped(t: String) = Unit

                    override fun onStartDiscoveryFailed(t: String, code: Int) = stopped.countDown()

                    override fun onStopDiscoveryFailed(t: String, code: Int) = Unit

                    override fun onServiceFound(info: NsdServiceInfo) {
                        results[info.serviceName] = info
                    }

                    override fun onServiceLost(info: NsdServiceInfo) {
                        results.remove(info.serviceName)
                    }
                }
            val multicast =
                context
                    .getSystemService(WifiManager::class.java)
                    ?.createMulticastLock("vizio:discovery")
            val searches = mutableListOf<NsdManager.DiscoveryListener>()
            multicast?.acquire()
            try {
                for ((service, results) in found) {
                    val search = listener(results)
                    nsd.discoverServices(service.type, NsdManager.PROTOCOL_DNS_SD, search)
                    searches.add(search)
                }
                stopped.await(1800, TimeUnit.MILLISECONDS)
            } finally {
                searches.forEach { runCatching { nsd.stopServiceDiscovery(it) } }
                multicast?.release()
            }

            val devices = mutableMapOf<String, DiscoveredDevice>()
            for ((source, results) in found) {
                for (service in results.values.sortedBy { it.serviceName }) {
                    val info = resolve(service) ?: continue
                    val txt = info.attributes.mapValues { it.value?.toString(Charsets.UTF_8).orEmpty() }
                    val name = source.label(info.port, txt, info.serviceName) ?: continue
                    val model = source.advertisedModel(txt)
                    // A device switching interfaces can advertise both addresses. Merge
                    // duplicate IPs, preferring the Cast model name when both are present.
                    for (address in info.hostAddresses.filterIsInstance<Inet4Address>()) {
                        val ip = address.hostAddress ?: continue
                        devices[ip] = DiscoveredDevice(ip, name, model.ifEmpty { devices[ip]?.model.orEmpty() })
                    }
                }
            }
            return devices.values.toList()
        } catch (e: Exception) {
            throw ConnectionProblem(Guidance(R.string.issue_discovery_failed), e)
        }
    }

    private fun resolve(service: NsdServiceInfo): NsdServiceInfo? {
        val done = CountDownLatch(1)
        var resolved: NsdServiceInfo? = null
        nsd.resolveService(
            service,
            object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, code: Int) = done.countDown()

                override fun onServiceResolved(info: NsdServiceInfo) {
                    resolved = info
                    done.countDown()
                }
            },
        )
        return if (done.await(1500, TimeUnit.MILLISECONDS)) resolved else null
    }

    companion object {
        // A freshly booted soundbar can take over ten seconds to answer on its setup hotspot.
        private const val HOTSPOT_TIMEOUT_MS = 25_000

        /**
         * Name prefix of the open setup Wi-Fi a SmartCast TV or soundbar broadcasts before it joins
         * home Wi-Fi. Tested TVs use VIZIOCastDisplay followed by a code. Android matches it with
         * case, so a device using another prefix needs the Wi-Fi settings fallback.
         */
        private const val SETUP_SSID_PREFIX = "VIZIO"
    }
}
