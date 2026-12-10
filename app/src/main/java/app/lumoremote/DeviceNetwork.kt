/**
 * Selects LAN routes, discovers devices and exchanges pinned HTTPS requests on workers.
 * Clients stay in memory. Permission, discovery and transport failures propagate to callers.
 */
package app.lumoremote

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject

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

    override fun wifiGateway(): String =
        lanNetworks().firstNotNullOfOrNull { network ->
            connectivity
                .getLinkProperties(network)
                ?.routes
                ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
                ?.gateway
                ?.hostAddress
        } ?: ""

    override fun exchange(
        device: Endpoint,
        method: String,
        path: String,
        body: JSONObject?,
    ): DeviceReply {
        checkPermission()
        require(device.auth == null || device.pin != null) {
            "Pair this TV before sending a command."
        }
        val network =
            networkFor(InetAddress.getByName(device.host))
                ?: throw IOException("Connect this phone to the device’s local network.")
        val peer = Peer(device.host, device.port, device.pin, network)
        val client =
            if (device.pin == null) SmartCastClient(device.host, device.port, null, network)
            else
                clients.computeIfAbsent(peer) {
                    SmartCastClient(device.host, device.port, device.pin, network)
                }
        return synchronized(client) {
            val reply = client.call(method, path, device.auth, body)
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
        private val BAR_MODEL = Regex("""sound\s*bar|\bSB\d""", RegexOption.IGNORE_CASE)
    }
}
