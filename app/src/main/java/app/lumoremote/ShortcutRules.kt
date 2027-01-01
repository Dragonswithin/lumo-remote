/**
 * Formats shortcut drafts, validates web addresses and filters pins without editing the saved order. Pure
 * parsing cannot resolve hosts or fetch pages. Errors never include user-supplied secrets.
 */
package app.lumoremote

import java.net.URI
import java.net.URISyntaxException

internal const val SHORTCUT_URL_LIMIT = 500
internal const val MAX_PINS = 100

private const val HTTPS = "https://"
private val pastedScheme = Regex("""^(?:https?://\s*)+""", RegexOption.IGNORE_CASE)

/** True when typed or pasted text starts with its own scheme, so the form shows none in front of it. */
internal fun bringsWebScheme(address: String) = pastedScheme.containsMatchIn(address.trimStart())

/** A pasted full URL can replace the initial prefix. Keep HTTP visible for explicit repair. */
internal fun CustomShortcut.editorDraft(): CustomShortcut {
    val raw = url.trim()
    val schemes = pastedScheme.find(raw)?.value.orEmpty()
    val prefix = if (schemes.trimEnd().endsWith("http://", true)) "http://" else HTTPS
    return copy(url = prefix + raw.drop(schemes.length).take(SHORTCUT_URL_LIMIT))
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
    if (uri.scheme != "https" || uri.host.isNullOrBlank()) return invalid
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
    if (webAddressError(url) != null) return null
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
    if (address == HTTPS || address == "http://") return Guidance(R.string.issue_address_required)
    return webAddressError(address)
}

internal val CustomShortcut.canCast: Boolean
    get() = opens == "cast" && webAddressError(url) == null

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

/**
 * The Shortcuts page manages every saved pin. The handset shows only usable destinations, which
 * leaves out stock programs on Lumo TV and Cast an app on a phone that cannot offer it.
 * Keep saved indices so editing the visible buttons never edits a hidden one.
 */
internal fun ShortcutList.remotePins(
    tvReady: Boolean,
    appCast: Boolean = true,
    lumo: Boolean = false,
): List<IndexedValue<PinnedShortcut>> =
    pins.withIndex().filter { (_, pin) ->
        val shortcut = custom.find { it.id == pin.app }
        when (shortcut?.opens) {
            null -> tvReady && if (pin.app == CAST_APP_ID) appCast else !lumo || isLumoAppId(pin.app)
            "phone" -> webAddressError(shortcut.url) == null
            "tv" -> tvReady && webAddressError(shortcut.url) == null
            "cast" -> tvReady && shortcut.canCast
            else -> false
        }
    }

/**
 * What the Shortcuts page lists: the buttons on the remote in their order, then the user's own
 * shortcuts that aren't on it. [shown] holds the saved indices of the pins the remote can show.
 */
internal fun ShortcutList.listed(shown: Set<Int>): List<PinnedShortcut> {
    val names = custom.associate { it.id to it.name }
    val pinned = pins.filterIndexed { i, pin -> i in shown || pin.app in names }
    return (pinned.map { it.copy(label = names[it.app] ?: it.label) } + custom.map { PinnedShortcut(it.id, it.name) })
        .distinctBy { it.app }
}

/** Puts the visible pins, given by saved index, in a new [order]. Hidden pins keep their places. */
internal fun ShortcutList.reordered(order: List<Int>): ShortcutList {
    if (order.distinct().size != order.size || order.any { it !in pins.indices }) return this
    val places = order.sorted()
    val updated = pins.toMutableList()
    order.forEachIndexed { i, from -> updated[places[i]] = pins[from] }
    return copy(pins = updated)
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
        pins.size > MAX_PINS -> Guidance(R.string.issue_pin_limit)
        else -> null
    }
