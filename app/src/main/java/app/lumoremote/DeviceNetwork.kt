/**
 * Selects LAN routes, locates a paired Cast receiver and sends device HTTPS requests on workers.
 * Setup can either ask Android to join a device's setup Wi-Fi for this app or notice one the user
 * joined in Wi-Fi settings; network callbacks arrive on ConnectivityManager threads. [NsdSearch]
 * owns the LAN search and its differences between Android versions. Clients stay in memory. Saved
 * devices of both makes reuse theirs through [PinnedClients], which lets Android keep connections
 * open. The foreground TV can opt into one serialized Bluetooth stream. Discovery, pairing
 * and all other devices retain their separate LAN connections. Permission, discovery
 * and transport failures propagate to callers.
 */
package app.lumoremote

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.PatternMatcher
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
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

/**
 * The address to connect to. Android would take [NO_ADDRESS] for this phone itself, so a TV that is
 * known only over Bluetooth fails here like one that isn't on the network.
 */
internal fun networkAddress(host: String): InetAddress =
    InetAddress.getByName(host).takeUnless { it.isAnyLocalAddress || it.isLoopbackAddress }
        ?: throw ConnectionProblem(Guidance(R.string.issue_connect_lan))

/** Android 17 put local network access behind the Nearby devices permission. */
internal const val LOCAL_ACCESS_API = 37

/** Earlier Android versions have no such permission, so the LAN is always available there. */
internal fun Context.localAccess() =
    Build.VERSION.SDK_INT < LOCAL_ACCESS_API ||
        checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED

internal interface SetupNetwork : DeviceTransport {
    fun deviceName(): String

    fun setupHotspot(): SetupHotspot

    /** [heard] gets the devices so far on the calling worker whenever they change during the search. */
    fun discover(
        type: WifiDevice,
        budget: DiscoveryBudget = DiscoveryBudget(),
        heard: (List<DiscoveredDevice>) -> Unit = {},
    ): List<DiscoveredDevice>

    fun timedProbes(budget: DiscoveryBudget): DeviceTransport? = null

    /** A Samsung TV at a LAN address, pinned once [pin] is known. Null where none can be reached. */
    fun samsung(host: String, pin: String?): SamsungTv? = null

    fun lanAddress(input: String): String
}

internal data class SetupHotspot(
    val host: String,
    val isConnected: () -> Boolean,
    val transport: DeviceTransport,
)

internal data class DiscoveredDevice(
    val host: String,
    val name: String,
    val model: String = "",
    val maker: DeviceMaker = DeviceMaker.VIZIO,
)

/** Android LAN services called only from the remote's worker threads. */
@Suppress("DEPRECATION")
internal class DeviceNetwork(private val context: Context) : SetupNetwork {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val search = NsdSearch(context)
    var bluetooth: BluetoothControl? = null

    fun viaBluetooth(endpoint: Endpoint) = bluetooth?.route(endpoint)?.viaBluetooth == true

    fun libraryTransport(art: Boolean, wide: Boolean = false): DeviceTransport =
        libraryRequests(art, wide, this, ::viaBluetooth) { peer, method, path, body ->
            val control = if (wide) bluetooth?.route(peer) else null
            control?.exchange(method, path, body, wide = true)
                ?: exchangeOn(route(peer), peer, method, path, body, libraryArt = art)
        }

    fun bluetoothVolume(peer: Endpoint) = bluetooth?.route(peer)?.volume ?: BluetoothVolume.CHECKING

    fun volumeTransport(tv: Endpoint, expected: VolumeRoute) =
        expected.transport(tv, { bluetooth?.route(tv) }) { peer, method, path, body ->
            lan(peer, method, path, body, null)
        }

    private val clients = PinnedClients<Network, SmartCastClient>()
    private val samsungClients = PinnedClients<Network, SamsungClient>()
    private val pools = listOf(clients, samsungClients)

    fun retainPairings(current: Map<Endpoint, String>) = pools.forEach { it.retainPairings(current) }

    /** One passive observer on the process-wide backend. Route selection also prunes on each use. */
    fun watchNetworks() {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        runCatching {
            connectivity.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    bluetooth?.networkChanged()
                }

                override fun onLost(network: Network) {
                    pools.forEach { it.lost(network) }
                    bluetooth?.networkChanged()
                }
            })
        }
    }

    override fun deviceName() = "Lumo Remote"

    private fun checkPermission() {
        if (!context.localAccess()) throw SecurityException()
    }

    private fun lanNetworks() =
        connectivity.allNetworks.filter { network ->
            val caps = connectivity.getNetworkCapabilities(network)
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        }.also { networks -> pools.forEach { it.retainNetworks(networks) } }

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

    private fun route(device: Endpoint) = lanRoute(device.host)

    override fun exchange(device: Endpoint, method: String, path: String, body: JSONObject?) =
        bluetooth?.route(device)?.exchange(method, path, body)
            ?: exchangeOn(route(device), device, method, path, body)

    /** The probe must never come back through the fallback it is deciding whether to use. */
    fun lan(device: Endpoint, method: String, path: String, body: JSONObject?, attempt: LanAttempt?): DeviceReply {
        if (attempt == null) return exchangeOn(route(device), device, method, path, body)
        if (!context.localAccess()) throw ConnectionProblem(Guidance(R.string.issue_connect_lan))
        return exchangeOn(route(device), device, method, path, body, attempt.readMs, attempt)
    }

    override fun timedProbes(budget: DiscoveryBudget) = DeviceTransport { device, method, path, body ->
        exchangeOn(route(device), device, method, path, body, budget.timeout())
    }

    private fun exchangeOn(
        network: Network,
        device: Endpoint,
        method: String,
        path: String,
        body: JSONObject?,
        timeoutMs: Int = SmartCastClient.TIMEOUT_MS,
        attempt: LanAttempt? = null,
        libraryArt: Boolean = false,
    ): DeviceReply {
        requireInput(device.auth == null || device.pin != null) { Guidance(R.string.issue_pair_tv) }
        // SmartCast requests never go to another maker's TV, whichever caller asked.
        if (device.maker != DeviceMaker.VIZIO) unavailable(Guidance(R.string.issue_needs_smartcast))
        val client = clients.get(device, network) {
            SmartCastClient(device.host, device.port, device.pin, network)
        }
        // Pinned clients share a TLS socket factory. Connections and response bodies are per call.
        // A first-contact client is private to one request, including its observed certificate.
        val reply = client.call(method, path, device.auth, body, timeoutMs, attempt, libraryArt)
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

    /** Every connection to a saved device over the network starts here. */
    private fun lanRoute(host: String): Network {
        checkPermission()
        return networkFor(networkAddress(host))
            ?: throw ConnectionProblem(Guidance(R.string.issue_connect_lan))
    }

    /** Setup's own client. Cancelling its wait must not end the channel of an open remote. */
    override fun samsung(host: String, pin: String?): SamsungTv = SamsungClient(host, pin, lanRoute(host))

    /** A saved Samsung TV. Its power readings share one connection. */
    fun samsung(device: Endpoint): SamsungTv {
        require(device.maker == DeviceMaker.SAMSUNG && !device.pin.isNullOrBlank() && isLanIpv4(device.host))
        val route = lanRoute(device.host)
        return samsungClients.get(device, route) { SamsungClient(device.host, device.pin, route) }
    }

    fun castChannel(receiver: CastReceiver): CastChannel {
        val route = lanRoute(receiver.host)
        receiver.find(search, route)
        checkPermission()
        val trust = context.resources.openRawResource(R.raw.cast_roots).use { roots ->
            context.resources.openRawResource(R.raw.cast_crl_root).use { revocation ->
                CastTrust(roots, revocation)
            }
        }
        val uplink = connectivity.getNetworkCapabilities(route)?.linkUpstreamBandwidthKbps ?: 0
        val encoding = castVideo(receiver.limit, uplink * 1000L, ::castHardwareEncoders)
        return CastChannel(trust, route, networkAddress(receiver.host), encoding.video, encoding.encoderName)
    }

    /** Collects every announcement that resolves within the budget's one shared search window. */
    override fun discover(
        type: WifiDevice,
        budget: DiscoveryBudget,
        heard: (List<DiscoveredDevice>) -> Unit,
    ): List<DiscoveredDevice> {
        try {
            checkPermission()
            val found = RemoteService.forDevice(type, budget.maker).associateWith {
                ConcurrentHashMap<Pair<Network?, String>, FoundService>()
            }
            var last = emptyList<DiscoveredDevice>()
            val report = {
                val now = devices(found)
                if (now != last) {
                    last = now
                    heard(now)
                }
            }
            val finished = budget.listen(type, heard = report) { kind, stopped ->
                val results = found.getValue(kind)
                search.watch(kind.type, null, object : ServiceWatcher {
                    override fun failed() = stopped()

                    override fun lost(name: String, network: Network?) {
                        results.remove(network to name)
                    }

                    override fun updated(service: FoundService) {
                        results[service.network to service.name] = service
                    }
                })
            }
            return if (finished) devices(found) else emptyList()
        } catch (e: Exception) {
            throw ConnectionProblem(Guidance(R.string.issue_discovery_failed), e)
        }
    }

    private fun devices(found: Map<RemoteService, Map<Pair<Network?, String>, FoundService>>): List<DiscoveredDevice> {
        val devices = mutableMapOf<Pair<String, DeviceMaker>, DiscoveredDevice>()
        for ((source, results) in found) {
            for (info in results.values.sortedBy { it.name }) {
                val txt = info.attributes.mapValues { it.value?.toString(Charsets.UTF_8).orEmpty() }
                val name = source.label(info.port, txt, info.name) ?: continue
                val model = source.advertisedModel(txt)
                for (ip in info.addresses.filter(::isLanIpv4)) {
                    val key = ip to source.maker
                    val number = model.ifEmpty { devices[key]?.model.orEmpty() }
                    devices[key] = DiscoveredDevice(ip, name, number, source.maker)
                }
            }
        }
        return devices.values.toList()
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
