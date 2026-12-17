/**
 * Formats shortcut drafts, validates web addresses and filters pins without editing the saved order. Pure
 * parsing cannot resolve hosts or fetch pages. Errors never include user-supplied secrets.
 */
package app.lumoremote

import java.net.URI
import java.net.URISyntaxException

internal const val SHORTCUT_URL_LIMIT = 500

internal enum class ShortcutScheme(val prefix: String) {
    HTTPS("https://"),
    HTTP("http://"),
}

internal val CustomShortcut.scheme: ShortcutScheme
    get() = if (url.startsWith(ShortcutScheme.HTTP.prefix)) ShortcutScheme.HTTP else ShortcutScheme.HTTPS

// The editor supplies its current scheme first. A pasted URL can replace it. Only consume
// consecutive leading schemes, leaving links in the path, query and fragment untouched.
internal fun CustomShortcut.editorDraft(): CustomShortcut {
    val raw = url.trim()
    var start = 0
    var protocol = ShortcutScheme.HTTPS
    while (start < raw.length) {
        val next = ShortcutScheme.entries.firstOrNull { raw.startsWith(it.prefix, start, ignoreCase = true) }
            ?: break
        protocol = next
        start += next.prefix.length
        while (start < raw.length && raw[start].isWhitespace()) start++
    }
    if (opens == "cast") protocol = ShortcutScheme.HTTPS
    // A truncated paste must remain too long to save even after switching to the shorter prefix.
    val body = raw.substring(start, start + minOf(raw.length - start, SHORTCUT_URL_LIMIT))
    return copy(url = protocol.prefix + body)
}

private val spaces = Regex("""\s+""")
private val privateField =
    Regex(
        """(?i)(?:^|[?&#;])(?:api[_-]?key|access[_-]?token|auth[_-]?token|token|password|passwd)="""
    )
private val embeddedKey = Regex("(?i)(?<![0-9a-f])[0-9a-f]{32}(?![0-9a-f])")

internal fun shortcutName(raw: String) = raw.trim().replace(spaces, " ")

internal fun shortcutNameError(raw: String): Guidance? {
    val value = shortcutName(raw)
    return when {
        value.isEmpty() -> Guidance(R.string.issue_name_required)
        value.codePointCount(0, value.length) > 30 -> Guidance(R.string.issue_pin_name_length)
        value.codePoints().anyMatch { Character.isISOControl(it) || it in 0xD800..0xDFFF } ->
            Guidance(R.string.issue_visible_characters)
        else -> null
    }
}

internal fun webAddressError(url: String): Guidance? {
    val invalid = Guidance(R.string.issue_full_web_address)
    if (url.isEmpty()) return Guidance(R.string.issue_address_required)
    if (url.length > SHORTCUT_URL_LIMIT) return Guidance(R.string.issue_url_length)
    val uri =
        try {
            URI(url)
        } catch (_: URISyntaxException) {
            return invalid
        }
    if (uri.scheme !in listOf("https", "http") || uri.host.isNullOrBlank()) return invalid
    val authority = uri.rawAuthority ?: return invalid
    if (
        authority.contains('@') ||
            uri.rawUserInfo != null ||
            privateField.containsMatchIn(uri.schemeSpecificPart) ||
            privateField.containsMatchIn(uri.fragment.orEmpty()) ||
            embeddedKey.containsMatchIn(uri.schemeSpecificPart) ||
            embeddedKey.containsMatchIn(uri.fragment.orEmpty())
    ) {
        return Guidance(R.string.issue_embedded_credentials)
    }
    if (authority.endsWith(':') || uri.port != -1 && uri.port !in 1..65535)
        return Guidance(R.string.issue_port)
    return null
}

internal fun safeWebsite(url: String): String {
    if (webAddressError(url) != null) return ""
    return URI(url).rawAuthority
}

internal fun shortcutIconPage(url: String): String? {
    if (webAddressError(url) != null || !url.startsWith("https://")) return null
    return url.substringBefore('#').substringBefore('?')
}

internal data class ShortcutErrors(
    val name: Guidance? = null,
    val address: Guidance? = null,
    val destination: Guidance? = null,
) {
    val first
        get() = name ?: address ?: destination
}

internal fun CustomShortcut.addressError(): Guidance? {
    val address = url.trim()
    if (address == scheme.prefix) return Guidance(R.string.issue_address_required)
    return webAddressError(address)
        ?: if (opens == "cast" && !address.startsWith("https://")) Guidance(R.string.cast_https)
        else null
}

internal val CustomShortcut.canCast: Boolean
    get() =
        opens in listOf("tv", "cast") && url.startsWith("https://") && webAddressError(url) == null

internal fun CustomShortcut.errors() =
    ShortcutErrors(
        shortcutNameError(name),
        addressError(),
        if (opens in listOf("tv", "phone", "cast")) null
        else Guidance(R.string.issue_shortcut_destination),
    )

internal fun ShortcutList.editShortcut(row: CustomShortcut, pin: Boolean): ShortcutList {
    row.errors().first?.let(::invalidInput)
    val old = custom.find { it.id == row.id }
    val saved =
        row.copy(
            id = row.id.ifEmpty { "custom-" + uid().take(16) },
            name = shortcutName(row.name),
            url = row.url.trim(),
        )
    val updated =
        if (old == null) custom + saved else custom.map { if (it.id == row.id) saved else it }
    val labels =
        if (old == null && pin) pins + PinnedShortcut(saved.id, saved.name)
        else
            pins.map {
                if (it.app == old?.id && it.label == old.name) it.copy(label = saved.name) else it
            }
    return ShortcutList(labels, updated)
}

internal fun ShortcutList.withoutShortcut(id: String) =
    ShortcutList(pins.filterNot { it.app == id }, custom.filterNot { it.id == id })

/** Apps manages every saved pin. The handset shows only usable destinations. */
internal fun ShortcutList.remotePins(tvReady: Boolean): List<PinnedShortcut> =
    pins.filter { pin ->
        val shortcut = custom.find { it.id == pin.app }
        when (shortcut?.opens) {
            null -> tvReady
            "phone" -> webAddressError(shortcut.url) == null
            "tv" -> tvReady && webAddressError(shortcut.url) == null
            "cast" -> tvReady && shortcut.canCast
            else -> false
        }
    }

internal fun ShortcutList.moved(from: Int, to: Int): ShortcutList {
    if (from !in pins.indices || to !in pins.indices || from == to) return this
    return copy(pins = pins.toMutableList().apply { add(to, removeAt(from)) })
}

internal fun ShortcutList.toggled(id: String, label: String) =
    copy(
        pins =
            if (pins.any { it.app == id }) pins.filterNot { it.app == id }
            else pins + PinnedShortcut(id, label)
    )

// Legacy lists may have more than one button for the same app.
internal fun pinKeys(pins: List<PinnedShortcut>): List<String> {
    val seen = mutableMapOf<String, Int>()
    return pins.map {
        val occurrence = seen.getOrDefault(it.app, 0)
        seen[it.app] = occurrence + 1
        "pin:${it.app}:$occurrence"
    }
}

internal fun ShortcutList.limitError() =
    when {
        custom.size > 50 -> Guidance(R.string.issue_shortcut_limit)
        pins.size > 100 -> Guidance(R.string.issue_pin_limit)
        else -> null
    }
