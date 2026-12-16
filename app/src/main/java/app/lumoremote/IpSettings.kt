/**
 * Validates the built-in DHCP and manual IPv4 form on the selected TV or soundbar. Reads and
 * writes block on the settings worker. Nothing is saved on the phone or sent to a new address.
 * A changed form cancels the write. Losing contact after a change leaves the result unconfirmed.
 */
package app.lumoremote

import java.io.IOException
import javax.net.ssl.SSLException
import org.json.JSONObject

internal const val MANUAL_SETUP = "manual_setup"
private const val ZERO_IP = "0.0.0.0"

private fun bits(ipv4: String) = ipv4.split('.').fold(0) { total, part -> (total shl 8) or part.toInt() }

private fun dnsAddress(ipv4: String): Boolean {
    if (ipv4.isEmpty() || ipv4 == ZERO_IP) return true
    if (!isIpv4(ipv4)) return false
    val first = ipv4.substringBefore('.').toInt()
    return first in 1..223 && first != 127
}

internal data class IpSettings(
    val automatic: Boolean,
    val address: String,
    val mask: String,
    val gateway: String,
    val primary: String,
    val secondary: String,
) {
    fun error(): Guidance? {
        if (automatic) return null
        if (!isLanIpv4(address) || address.startsWith("169.254.")) return Guidance(R.string.issue_private_ipv4)
        if (!isIpv4(mask)) return Guidance(R.string.invalid_network_mask)
        val network = bits(mask)
        val host = network.inv()
        if (host !in 3..0x00ffffff || (host and (host + 1)) != 0)
            return Guidance(R.string.invalid_network_mask)
        val own = bits(address)
        fun usable(ip: Int) = (ip and host) != 0 && (ip and host) != host
        if (!usable(own)) return Guidance(R.string.invalid_network_host)
        if (!isLanIpv4(gateway) || gateway == address || !usable(bits(gateway)) ||
            (own and network) != (bits(gateway) and network)
        ) return Guidance(R.string.invalid_network_gateway)
        if (!dnsAddress(primary) || !dnsAddress(secondary)) return Guidance(R.string.invalid_network_dns)
        return null
    }

    fun wire() = json(
        "DHCP_MODE" to if (automatic) "On" else "Off",
        "IP_ADDRESS" to address,
        "SUBNET_MASK" to mask,
        "DEFAULT_GATEWAY" to gateway,
        "PREF_DNS" to primary.ifEmpty { ZERO_IP },
        "ALT_DNS" to secondary.ifEmpty { ZERO_IP },
    )

    companion object {
        /** Ignore status aliases and hardware addresses. Only a complete, live IP form can be submitted. */
        fun read(item: JSONObject): IpSettings? {
            if (item.string("CNAME") != MANUAL_SETUP || item.string("TYPE") != "T_MANUAL_IP_CONFIG_V1" ||
                !writable(item) || item.isNull("HASHVAL")
            ) return null
            val value = item.optJSONObject("VALUE") ?: return null
            val automatic = when (value.opt("DHCP_MODE")) {
                "On" -> true
                "Off" -> false
                else -> return null
            }
            fun ip(key: String) = (value.opt(key) as? String)?.takeIf(::isIpv4)
            fun dns(key: String) = (value.opt(key) as? String)?.takeIf(::dnsAddress)?.let {
                if (it == ZERO_IP) "" else it
            }
            return IpSettings(
                automatic,
                ip("IP_ADDRESS") ?: return null,
                ip("SUBNET_MASK") ?: return null,
                ip("DEFAULT_GATEWAY") ?: return null,
                dns("PREF_DNS") ?: return null,
                dns("ALT_DNS") ?: return null,
            )
        }
    }
}

/** A success is reported only for a verified result. Never retry a write after losing the connection. */
internal fun Device.changeIp(
    type: WifiDevice,
    original: IpSettings,
    requested: IpSettings,
    inUse: (String) -> Boolean,
): Boolean {
    val wanted = if (requested.automatic) original.copy(automatic = true) else requested
    wanted.error()?.let(::invalidInput)
    if (!wanted.automatic && wanted.address != original.address)
        requireInput(!inUse(wanted.address)) { Guidance(R.string.address_in_use) }
    requirePower(type)
    val setting = Menus(this, type.kind).items("network")[MANUAL_SETUP]
    val endpoint = "/menu_native/dynamic/${type.root}/network/$MANUAL_SETUP"
    requireInput(setting != null && writable(setting.wire) && setting.live?.let(IpSettings::read) == original) {
        Guidance(R.string.ip_settings_changed)
    }
    val current = leaf(endpoint)
    requireInput(IpSettings.read(current) == original) { Guidance(R.string.ip_settings_changed) }
    if (original == wanted) return true
    try {
        modify(endpoint, current, wanted.wire())
    } catch (error: IOException) {
        if (error is SSLException) throw error
        return false
    }
    val actual = runCatching { IpSettings.read(leaf(endpoint)) }.getOrNull() ?: return false
    return actual == wanted || wanted.automatic && actual.automatic
}
