/**
 * Gates SmartCast app launches on the per-TV Lumo switch and the TV's read-only terms status. Workers use
 * DeviceStore for both preferences and propagate save failures. A newly paired TV starts with the
 * switch off. Missing firmware support keeps the last known restriction. Lumo never writes this
 * terms choice to the TV. Google's terms on Lumo TV are another one, see LumoTvPrivacy. Over
 * Bluetooth nothing is read, because only Lumo TV answers there and it has no such terms.
 */
package app.lumoremote

import org.json.JSONObject

internal enum class TvTerms {
    PENDING,
    ACCEPTED,
    UNKNOWN,
}

internal const val TV_TERMS_PATH = "cast/tos_accepted"

internal fun Device.readTvTerms(): TvTerms {
    val value =
        try {
            val item = get("/menu_native/dynamic/tv_settings/$TV_TERMS_PATH").items().single()
            if (item.has("CNAME") && item.string("CNAME") != TV_TERMS_PATH.substringAfter('/'))
                return TvTerms.UNKNOWN
            item.opt("VALUE")
        } catch (_: Exception) {
            return TvTerms.UNKNOWN
        }
    return when (castFlag(value)) {
        true -> TvTerms.ACCEPTED
        false -> TvTerms.PENDING
        null -> TvTerms.UNKNOWN
    }
}

internal const val TV_APPS_ENABLED = "tv_apps_enabled"
internal const val TV_TERMS_PENDING = "tv_terms_pending"

internal fun JSONObject.recordTvTerms(terms: TvTerms) {
    when (terms) {
        TvTerms.PENDING -> put(TV_TERMS_PENDING, true)
        TvTerms.ACCEPTED -> remove(TV_TERMS_PENDING)
        TvTerms.UNKNOWN -> Unit
    }
}

/**
 * A newly paired TV offers no TV apps until the user allows them. Home then stays SmartCast Home,
 * because only a user who restricts a TV expects it to return to an input. A TV that still waits
 * for its terms keeps the automatic Home input.
 */
internal fun JSONObject.startWithTvAppsOff() {
    put(TV_APPS_ENABLED, false)
    if (!optBoolean(TV_TERMS_PENDING)) put(HOME_FALLBACK, "")
}

internal class TvAppAccess(
    private val store: DeviceStore,
    private val network: DeviceTransport,
    private val overBluetooth: (Endpoint) -> Boolean = { false },
) {
    val choices = TvChoices(store)

    private fun paired(state: JSONObject, id: String): JSONObject =
        state.rows("devices").firstOrNull { it.string("id") == id && it.smartCastTv() }
            ?: unavailable(Guidance(R.string.issue_remote_removed))

    fun device(choice: TvChoices.Choice, active: () -> Boolean = { true }) =
        choice.device(network.whileActive(active))

    fun device(id: String) = PairedDevice.read(paired(store.snapshot(), id)).connect(network)

    fun setEnabled(id: String, enabled: Boolean): DeviceRoster =
        store.update { state ->
            requireInput(state.string("selected") == id) { Guidance(R.string.issue_remote_changed) }
            val row = paired(state, id)
            if (enabled) row.remove(TV_APPS_ENABLED) else row.put(TV_APPS_ENABLED, false)
            publicDevices(state)
        }

    fun launchBlock(id: String): Guidance? {
        if (!paired(store.snapshot(), id).optBoolean(TV_APPS_ENABLED, true))
            return Guidance(R.string.tv_apps_paused)
        check(id)
        val row = paired(store.snapshot(), id)
        return when {
            !row.optBoolean(TV_APPS_ENABLED, true) -> Guidance(R.string.tv_apps_paused)
            row.optBoolean(TV_TERMS_PENDING) -> Guidance(R.string.tv_terms_required)
            else -> null
        }
    }

    fun check(id: String): TvTerms {
        val original = paired(store.snapshot(), id)
        val tv = PairedDevice.read(original)
        if (overBluetooth(tv.endpoint)) return TvTerms.UNKNOWN
        val terms = tv.connect(network).readTvTerms()
        if (terms == TvTerms.UNKNOWN) return terms
        if (original.optBoolean(TV_TERMS_PENDING) != (terms == TvTerms.PENDING)) {
            store.update { state ->
                val current = paired(state, id)
                requireInput(PairedDevice.read(current).endpoint == tv.endpoint) {
                    Guidance(R.string.issue_active_pairing_changed)
                }
                current.recordTvTerms(terms)
            }
        }
        return terms
    }
}
