/**
 * Selects LAN routes, binds device setup to its Wi-Fi network and sends HTTPS requests on workers.
 * Setup can either ask Android to join a device's setup Wi-Fi for this app or notice one the user
 * joined in Wi-Fi settings; network callbacks arrive on ConnectivityManager threads. Clients stay in
 * memory. Permission, discovery and transport failures propagate to callers.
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
import android.os.Build
import android.os.PatternMatcher
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

internal interface SetupNetwork : DeviceTransport {
    fun deviceName(): String

    fun setupHotspot(): SetupHotspot

    fun discover(type: String): List<DiscoveredDevice>

    fun lanAddress(input: String): String
}

internal data class SetupHotspot(
    val host: String,
    val isConnected: () -> Boolean,
    val transport: DeviceTransport,
)

internal data class DiscoveredDevice(val host: String, val name: String)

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
        if (
            Build.VERSION.SDK_INT >= 37 &&
                context.checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK) !=
                    PackageManager.PERMISSION_GRANTED
        ) {
            throw IOException(
                "Allow Nearby devices in Android settings to reach your TV and soundbar."
            )
        }
    }

    private fun lanNetworks() =
        connectivity.allNetworks.filter { network ->
            val caps = connectivity.getNetworkCapabilities(network)
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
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

    fun onLan(host: String): Boolean = networkFor(InetAddress.getByName(host)) != null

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
            .singleOrNull()
            ?: throw IOException(
                "Join the device’s setup Wi-Fi, choose to stay connected without internet, " +
                    "then return here once Wi-Fi settings shows Connected."
            )
    }

    /**
     * Observe a Wi-Fi change explicitly requested in setup, including networks without internet.
     */
    fun watchForSetupWifi(ready: (SetupHotspot) -> Unit): AutoCloseable {
        checkPermission()
        val previous = wifiNetworks().toSet()
        val request =
            NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                    if (network !in previous) hotspot(network, properties)?.let(ready)
                }
            }
        connectivity.registerNetworkCallback(request, callback)
        return AutoCloseable { connectivity.unregisterNetworkCallback(callback) }
    }

    /**
     * Ask Android to join a device's setup Wi-Fi for this app only. Android shows its own picker of
     * nearby networks whose name starts with [SETUP_SSID_PREFIX], so the user never leaves Lumo.
     * [ready] runs once, on a ConnectivityManager thread, when the network has an IPv4 gateway.
     * [failed] runs if the user cancels or Android cannot join. Closing the result releases the
     * network, and Android then returns the phone to its usual Wi-Fi.
     */
    fun requestSetupWifi(ready: (SetupHotspot) -> Unit, failed: () -> Unit): AutoCloseable {
        checkPermission()
        val specifier =
            WifiNetworkSpecifier.Builder()
                .setSsidPattern(PatternMatcher(SETUP_SSID_PREFIX, PatternMatcher.PATTERN_PREFIX))
                .build()
        val request =
            NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier)
                .build()
        val delivered = AtomicBoolean(false)
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                    val wifi = hotspot(network, properties) ?: return
                    if (delivered.compareAndSet(false, true)) ready(wifi)
                }

                override fun onUnavailable() {
                    if (delivered.compareAndSet(false, true)) failed()
                }
            }
        connectivity.requestNetwork(request, callback)
        return AutoCloseable { connectivity.unregisterNetworkCallback(callback) }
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
                ?: throw IOException("Connect this phone to the device’s local network.")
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
        require(device.auth == null || device.pin != null) {
            "Pair this TV before sending a command."
        }
        val peer = Peer(device.host, device.port, device.pin, network)
        val client =
            if (device.pin == null) SmartCastClient(device.host, device.port, null, network)
            else
                clients.computeIfAbsent(peer) {
                    SmartCastClient(device.host, device.port, device.pin, network)
                }
        return synchronized(client) {
            val reply = client.call(method, path, device.auth, body, timeoutMs)
            DeviceReply(
                reply,
                client.seenFingerprint ?: device.pin ?: error("Missing device certificate."),
            )
        }
    }

    override fun lanAddress(input: String): String {
        val parts = input.split('.')
        require(
            parts.size == 4 &&
                parts.all { it.toIntOrNull() in 0..255 && it.toInt().toString() == it }
        ) {
            "Enter the device’s IPv4 address on your home network."
        }
        val address = InetAddress.getByName(input)
        require(
            !address.isLoopbackAddress &&
                !address.isMulticastAddress &&
                !address.isAnyLocalAddress &&
                onLan(input)
        ) {
            "Connect to the same Wi-Fi or Ethernet network as the device and check its address."
        }
        return input
    }

    /** Older Android versions support one service resolution at a time. */
    @Synchronized
    override fun discover(type: String): List<DiscoveredDevice> {
        try {
            checkPermission()
            val found = ConcurrentHashMap<String, NsdServiceInfo>()
            val stopped = CountDownLatch(1)
            val search =
                object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(t: String) = Unit

                    override fun onDiscoveryStopped(t: String) = Unit

                    override fun onStartDiscoveryFailed(t: String, code: Int) = stopped.countDown()

                    override fun onStopDiscoveryFailed(t: String, code: Int) = Unit

                    override fun onServiceFound(info: NsdServiceInfo) {
                        found[info.serviceName] = info
                    }

                    override fun onServiceLost(info: NsdServiceInfo) {
                        found.remove(info.serviceName)
                    }
                }
            val multicast =
                context
                    .getSystemService(WifiManager::class.java)
                    ?.createMulticastLock("vizio:discovery")
            multicast?.acquire()
            try {
                nsd.discoverServices(type.trimEnd('.'), NsdManager.PROTOCOL_DNS_SD, search)
                try {
                    stopped.await(1800, TimeUnit.MILLISECONDS)
                } finally {
                    runCatching { nsd.stopServiceDiscovery(search) }
                }
            } finally {
                multicast?.release()
            }

            val devices = mutableMapOf<String, DiscoveredDevice>()
            for (service in found.values.sortedBy { it.serviceName }) {
                val info = resolve(service) ?: continue
                val host =
                    if (Build.VERSION.SDK_INT >= 34)
                        info.hostAddresses.filterIsInstance<Inet4Address>().firstOrNull()
                    else info.host as? Inet4Address
                val ip = host?.hostAddress ?: continue
                val txt = info.attributes.mapValues { it.value?.toString(Charsets.UTF_8).orEmpty() }
                if (
                    type.startsWith("_viziocast") &&
                        info.port in listOf(7345, 9000) &&
                        (txt["dt"] == "0" || ("dt" !in txt && "mdl" in txt))
                ) {
                    devices[ip] = DiscoveredDevice(ip, txt["mdl"] ?: info.serviceName)
                } else if (
                    type.startsWith("_googlecast") && BAR_MODEL.containsMatchIn(txt["md"].orEmpty())
                ) {
                    devices[ip] = DiscoveredDevice(ip, txt.getValue("md"))
                }
            }
            return devices.values.toList()
        } catch (e: Exception) {
            throw IOException(e.message ?: "Discovery unavailable. Enter the LAN IP address.", e)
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
        private val BAR_MODEL = Regex("""sound\s*bar|\bSB\d""", RegexOption.IGNORE_CASE)
    }
}
