/**
 * Reads Google’s privacy choice separately from the TV app terms on the selected TV. Workers
 * perform the pinned reads. No choice is saved, and missing or unrecognized data stays unknown.
 */
package app.lumoremote

internal const val TV_CAST_MENU = "tv-menu/cast"
internal const val GOOGLE_PRIVACY = "google_privacy_policy"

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

internal data class TvCastSetup(val terms: TvTerms, val googleOptIn: Boolean?) {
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

internal fun Device.readCastSetup(terms: TvTerms = readTvTerms()): TvCastSetup {
    val privacy = runCatching {
        val row = get("/menu_native/dynamic/tv_settings/cast/$GOOGLE_PRIVACY").items().single()
        check(row.string("CNAME") == GOOGLE_PRIVACY && row.string("TYPE") == "T_STRING_V1")
        castFlag(row.opt("VALUE"))
    }.getOrNull()
    return TvCastSetup(terms, privacy)
}
