/**
 * Owns the paired TV's Home input. Workers use DeviceStore for the input ID and for the flag that
 * keeps it as Home while TV apps are allowed, and recheck the TV before switching. A restricted TV
 * with no preference starts with the current usable input, and an explicit empty choice disables
 * its return. An allowed TV returns only from SmartCast's own Home screen. A hidden or unavailable
 * Home input stays saved. Lumo never substitutes another port. User actions report errors. The
 * monitor retries missed reads on a later pass.
 */
package app.lumoremote

import org.json.JSONObject

internal const val HOME_INPUT = "home_input"
internal const val HOME_FALLBACK = "restricted_home_input"

/** Old records share one input. Only an explicit fallback edit adds a separate restricted choice. */
internal fun JSONObject.effectiveHomeInput(): String? {
    val restricted = !optBoolean(TV_APPS_ENABLED, true) || optBoolean(TV_TERMS_PENDING)
    return opt(if (restricted && has(HOME_FALLBACK)) HOME_FALLBACK else HOME_INPUT) as? String
}

/** Saved with the TV when its input was chosen as Home while TV apps were allowed. */
internal const val HOME_PREFERS_INPUT = "home_prefers_input"

internal val TvInput.homeEligible
    get() =
        availableOnRemote && id.isNotBlank() && id.length <= 128 && !smartCast && name.isNotBlank()

internal fun List<TvInput>.homeInputs(): List<TvInput> =
    filter { it.homeEligible }.distinctBy { it.id }.withDistinctLabels()

internal fun JSONObject.startHomeInput(inputs: List<TvInput>) {
    if (has(HOME_INPUT) || has(HOME_FALLBACK)) return
    val current = inputs.singleOrNull { it.selected } ?: return
    if (current.homeEligible) put(HOME_INPUT, current.id)
}

/** Choosing SmartCast Home or an app returns an allowed TV's Home to that choice. */
internal fun JSONObject.releaseHomeInput(id: String) {
    rows("devices").firstOrNull { it.string("id") == id }?.remove(HOME_PREFERS_INPUT)
}

/**
 * Pause automatic Home during a terms review, a cast website or Android app sharing.
 * The Home key still goes to the chosen input.
 */
internal object HomePause {
    @Volatile var review: String? = null
    @Volatile var casting: String? = null
    @Volatile var appCast: String? = null

    fun appliesTo(tvId: String) = tvId == review || tvId == casting || tvId == appCast
}

internal class TvHome(private val store: DeviceStore, private val apps: TvAppAccess) {
    private fun selectedTv(state: JSONObject, id: String): RemoteDevice {
        val tv = publicDevices(state).activeTv
        requireInput(tv?.id == id) { Guidance(R.string.issue_remote_changed) }
        return checkNotNull(tv)
    }

    private fun row(state: JSONObject, id: String) =
        state.rows("devices").first { it.string("id") == id }

    fun inputs(id: String): List<TvInput> {
        val saved = store.snapshot()
        val restricted = !selectedTv(saved, id).appsAllowed
        val tv = apps.device(id)
        tv.requirePower()
        val inputs = tv.inputs()
        if (
            restricted &&
                row(saved, id).effectiveHomeInput() == null &&
                inputs.singleOrNull { it.selected }?.homeEligible == true
        ) {
            store.update { state ->
                // An allowed TV has no fallback to start: its Home input is always chosen.
                if (selectedTv(state, id).appsAllowed) return@update
                val latest = row(state, id)
                requireInput(PairedDevice.read(latest).endpoint == tv.peer) {
                    Guidance(R.string.issue_remote_changed)
                }
                latest.startHomeInput(inputs)
            }
        }
        return inputs.homeInputs()
    }

    /** An allowed TV turns its Home input off by choosing SmartCast Home or an app instead. */
    fun choose(id: String, choice: String) {
        val restricted = !selectedTv(store.snapshot(), id).appsAllowed
        requireInput(restricted || choice.isNotEmpty()) { Guidance(R.string.issue_select_input) }
        val tv = apps.device(id)
        if (choice.isNotEmpty()) {
            tv.requirePower()
            requireInput(tv.inputs().any { it.id == choice && it.homeEligible }) {
                Guidance(R.string.issue_select_input)
            }
        }
        store.update { state ->
            requireInput(selectedTv(state, id).appsAllowed != restricted) { Guidance(R.string.issue_remote_changed) }
            val latest = row(state, id)
            requireInput(PairedDevice.read(latest).endpoint == tv.peer) {
                Guidance(R.string.issue_remote_changed)
            }
            if (restricted) latest.put(HOME_FALLBACK, choice)
            else latest.put(HOME_INPUT, choice).put(HOME_PREFERS_INPUT, true)
        }
    }

    fun go(tv: RemoteDevice, automatic: Boolean, active: () -> Boolean): Boolean {
        if (tv.returnInput == null || automatic && HomePause.appliesTo(tv.id) || !active()) return false
        val request = if (automatic) null else apps.choices.begin(tv.id)
        val choice = tv.returnInput
        val saved = store.snapshot()
        val latest = selectedTv(saved, tv.id)
        requireInput(latest.returnInput == choice) { Guidance(R.string.issue_remote_changed) }
        val paired = PairedDevice.read(row(saved, tv.id))
        val device = if (request == null) apps.device(tv.id) else apps.device(request)
        device.requirePower()
        val sources = device.inputs()
        val source = sources.singleOrNull { it.selected }
        if (automatic && source?.smartCast != true) return false
        if (automatic && latest.appsAllowed) {
            // TV apps stay usable: only SmartCast's own Home screen returns to the input.
            if (!device.visibleApp(sources).isStockHome()) return false
        } else if (automatic && latest.appsEnabled && apps.check(tv.id) == TvTerms.ACCEPTED) {
            // Someone may have accepted on the TV without pressing Check again in Lumo.
            return false
        }
        val input =
            sources.firstOrNull { it.id == choice && it.homeEligible }
                ?: unavailable(Guidance(R.string.issue_select_input))
        if (source?.id == choice) return true
        return device.switchInput(input) {
            // A manual switch while obtaining the write hash wins, even on TVs whose current_input
            // label differs from the name in current_inputs.
            if (automatic) {
                val live = device.inputs()
                if (live.singleOrNull { it.selected }?.smartCast != true) return@switchInput false
                if (live.none { it.id == choice && it.homeEligible }) return@switchInput false
                if (latest.appsAllowed && !device.visibleApp(live).isStockHome())
                    return@switchInput false
            }
            val state = store.snapshot()
            val now = selectedTv(state, tv.id)
            now.returnInput == choice &&
                now.appsAllowed == latest.appsAllowed &&
                PairedDevice.read(row(state, tv.id)) == paired &&
                paired.endpoint == device.peer &&
                !(automatic && HomePause.appliesTo(tv.id)) &&
                active()
        }
    }
}
