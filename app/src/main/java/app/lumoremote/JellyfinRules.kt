/**
 * Checks editable server fields and playback identities without I/O. No DNS lookup runs in a field
 * validator. The transport checks resolved LAN addresses on its worker. Errors omit secrets.
 */
package app.lumoremote

import java.net.URI

internal const val ADDRESS_LIST_LIMIT = 1024
private val keyPattern = Regex("[a-fA-F0-9]{32}")

internal data class ServerErrors(
    val name: Guidance? = null,
    val player: Guidance? = null,
    val url: Guidance? = null,
    val key: Guidance? = null,
    val addresses: Guidance? = null,
) {
    val first
        get() = name ?: player ?: url ?: key ?: addresses
}

internal fun jellyfinNameError(name: String, others: List<String>): Guidance? =
    shortcutNameError(name)
        ?: if (others.any { shortcutName(it).equals(shortcutName(name), true) })
            Guidance(R.string.issue_duplicate_server)
        else null

internal fun playerOrigin(player: String): String? {
    val url = player.trim()
    if (webAddressError(url) != null) return null
    val uri = URI(url)
    return uri.scheme + "://" + uri.rawAuthority
}

internal fun apiAddressError(raw: String): Guidance? {
    val address = raw.trim()
    val website = webAddressError(address)
    if (website != null) return website
    val uri = URI(address)
    if (uri.query != null || uri.fragment != null) return Guidance(R.string.use_server_base_address)
    return null
}

internal fun parseTvAddresses(raw: String) =
    raw.split(',').map(String::trim).filter(String::isNotEmpty).distinct()

internal fun isNumericIp(text: String): Boolean {
    if (text.length !in 2..45) return false
    if (':' !in text) return isIpv4(text)
    if (text.any { it !in "0123456789abcdefABCDEF:." }) return false
    return runCatching { URI("http://[$text]/").host != null }.getOrDefault(false)
}

internal fun JellyfinForm.errors(savedUrl: String): ServerErrors {
    val aliases = parseTvAddresses(addresses.take(ADDRESS_LIST_LIMIT + 1))
    return ServerErrors(
        url = apiAddressError(url),
        key =
            when {
                key.isBlank() && savedUrl.isNotEmpty() && savedUrl == url.trim().trimEnd('/') ->
                    null
                key.isBlank() && savedUrl.isNotEmpty() -> Guidance(R.string.issue_replacement_key)
                !keyPattern.matches(key.trim()) -> Guidance(R.string.issue_api_key)
                else -> null
            },
        addresses =
            when {
                addresses.length > ADDRESS_LIST_LIMIT || aliases.size > 16 ->
                    Guidance(R.string.issue_tv_address_limit)
                aliases.any { !isNumericIp(it) } -> Guidance(R.string.issue_tv_addresses)
                else -> null
            },
    )
}
