/**
 * Owns the selected TV's Google privacy choice, separate from its read-only app terms. Workers
 * use pinned requests and write once after explicit consent. No choice is persisted. Missing
 * reports stay unknown and an unconfirmed write must be checked before offering another attempt.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONObject

internal const val TV_CAST_MENU = "tv-menu/cast"
internal const val GOOGLE_PRIVACY = "google_privacy_policy"
internal const val GOOGLE_POLICY_URL = "https://policies.google.com/privacy"
private const val POLICY_PATH = "/menu_native/dynamic/tv_settings/cast/$GOOGLE_PRIVACY"

internal fun castFlag(value: Any?): Boolean? = when (value?.toString()?.trim()?.lowercase()) {
    "true", "1", "yes", "on", "accepted" -> true
    "false", "0", "no", "off", "not accepted" -> false
    else -> null
}

internal val TvTerms.label: Int
    get() = when (this) {
        TvTerms.ACCEPTED -> R.string.privacy_terms_accepted
        TvTerms.PENDING -> R.string.privacy_terms_pending
        TvTerms.UNKNOWN -> R.string.privacy_terms_unknown
    }

internal data class GoogleOptIn(val tvId: String, val host: String) {
    fun matches(tv: RemoteDevice) = tv.kind == "tv" && tv.id == tvId && tv.host == host
}

/**
 * One TV's Google opt-in as last read. Casting needs it. A TV that doesn't report the choice may
 * still cast, and the Cast page explains what to check.
 */
internal data class CastReading(val tv: String, val optIn: Boolean?) {
    val allowed
        get() = optIn != false
}

internal data class TvCastSetup(
    val terms: TvTerms,
    val googleOptIn: Boolean?,
    val offer: GoogleOptIn? = null,
) {
    val label: Int
        get() = when (googleOptIn) {
            true -> R.string.cast_opt_in_on
            false -> R.string.cast_opt_in_off
            null -> R.string.cast_opt_in_unknown
        }

    val help: Int
        get() = when (terms) {
            TvTerms.PENDING -> R.string.cast_terms_pending
            TvTerms.ACCEPTED -> R.string.cast_terms_accepted
            TvTerms.UNKNOWN -> R.string.cast_terms_unknown
        }
}

private fun JSONObject.policyRow() = string("CNAME") == GOOGLE_PRIVACY && string("TYPE") == "T_STRING_V1"

private fun Device.policy(): JSONObject? {
    val items = get(POLICY_PATH).optJSONArray("ITEMS") ?: return null
    if (items.length() != 1) return null
    return items.optJSONObject(0)?.takeIf { it.policyRow() }
}

// Other firmware can report On/Off, numbers or read-only strings. Only the TV setup flow's
// advertised FALSE → TRUE field supports this particular command.
private fun JSONObject.off() = policyRow() && writable(this) && (opt("VALUE") as? String).equals("FALSE", true)

private fun JSONObject.canOptIn(advertised: AdvertisedSetting?): Boolean {
    val hash = opt("HASHVAL")
    return advertised?.live?.off() == true && advertised.wire.off() && off() &&
        (hash is Int || hash is Long || hash is String && hash.isNotBlank())
}

internal fun Device.readCastSetup(
    terms: TvTerms = readTvTerms(),
    target: String? = null,
    advertised: AdvertisedSetting? = null,
): TvCastSetup {
    val row = runCatching { policy() }.getOrNull()
    val offer = if (target != null && terms == TvTerms.ACCEPTED && row?.canOptIn(advertised) == true)
        GoogleOptIn(target, peer.host)
    else null
    return TvCastSetup(terms, castFlag(row?.opt("VALUE")), offer)
}

internal fun Device.optInToGoogle(offer: GoogleOptIn, active: () -> Boolean) {
    requireInput(active() && peer.host == offer.host && !peer.pin.isNullOrBlank() && !peer.auth.isNullOrBlank()) {
        Guidance(R.string.issue_remote_changed)
    }
    requirePower()
    requireInput(readTvTerms() == TvTerms.ACCEPTED) { Guidance(R.string.cast_choice_changed) }
    val advertised = Menus(this, "tv").items("cast")[GOOGLE_PRIVACY]
    val current = policy()
    requireInput(current != null && current.canOptIn(advertised)) { Guidance(R.string.cast_choice_changed) }
    requireInput(active()) { Guidance(R.string.issue_remote_changed) }
    val value = try {
        modify(POLICY_PATH, current, "TRUE")
        policy()?.opt("VALUE") as? String
    } catch (e: IOException) {
        throw ConnectionProblem(Guidance(R.string.cast_choice_unconfirmed), e)
    }
    checkDevice(value.equals("TRUE", true)) { Guidance(R.string.cast_choice_unconfirmed) }
}
