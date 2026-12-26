/**
 * Reads privacy choices and reset availability and verifies privacy writes on workers. Setup saves
 * the control states through DeviceStore. Terms are separate from those choices. A TV with Lumo TV
 * has none of these controls and brings its own choices from LumoTvPrivacy. Unsupported
 * controls and unconfirmed readings have distinct outcomes.
 */
package app.lumoremote

import org.json.JSONObject

internal data class PrivacyControl(
    val name: String,
    val folder: String,
    val privateValue: String,
    val savedKey: String,
    @param:androidx.annotation.StringRes val title: Int,
)

internal val privacyControls =
    listOf(
        PrivacyControl(
            "smart_interactivity",
            TV_ADMIN,
            "Off",
            "Viewing Data",
            R.string.data_viewing,
        ),
        PrivacyControl(
            "limit_ad_tracking",
            TV_ADS,
            "On",
            "Limit Ad Tracking",
            R.string.tracking_limit,
        ),
        PrivacyControl(
            "ad_replacement",
            TV_ADS,
            "Off",
            "Ad Replacement",
            R.string.ad_replacement,
        ),
    )

internal enum class PrivacyState(val saved: String) {
    PRIVATE("private"),
    SHARED("shared"),
    UNAVAILABLE("unavailable"),
    UNVERIFIED("unverified"),
}

// Only confirmed values belong in the count. A missing menu and an unanswered read differ.
internal enum class QuickStartState { VERIFIED, UNAVAILABLE, UNVERIFIED }

internal data class PrivacyReport(
    val states: Map<PrivacyControl, PrivacyState>,
    val deferred: Boolean = false,
    val quickStart: QuickStartState? = null,
) {
    val confirmed = states.values.count { it == PrivacyState.PRIVATE }
    val checked = confirmed + states.values.count { it == PrivacyState.SHARED }
    val hasUnknown = PrivacyState.UNVERIFIED in states.values
}

internal fun JSONObject.savedPrivacy(): PrivacyReport =
    PrivacyReport(
        privacyControls.associateWith { control ->
            val value = string(control.savedKey)
            PrivacyState.entries.find { it.saved == value } ?: PrivacyState.UNVERIFIED
        },
        deferred = optBoolean("deferred"),
        quickStart = QuickStartState.entries.find { it.name == string("quickStart") },
    )

internal data class PrivacyReading(
    val control: PrivacyControl,
    val state: PrivacyState,
    val value: String?,
    val enabled: Boolean,
    val choices: List<String>,
) {
    val canMakePrivate
        get() = enabled && value != control.privateValue && control.privateValue in choices
}

internal data class PrivacySnapshot(
    val readings: List<PrivacyReading>,
    val terms: TvTerms,
    val resetAvailable: Boolean,
    val resetAdvertisingId: Boolean,
    val lumoTv: LumoTvPrivacy? = null,
) {
    val canClearTerms
        get() = terms == TvTerms.ACCEPTED && resetAvailable
}

internal fun Menus.privacy(
    apply: Boolean = false,
    terms: TvTerms = TvTerms.UNKNOWN,
): PrivacySnapshot {
    val folders =
        privacyControls
            .map { it.folder }
            .distinct()
            .associateWith { runCatching { items(it) }.getOrNull() }
    val readings =
        privacyControls.map { control ->
            val (name, path, target) = control
            val menu = folders[path]
            val item = menu?.get(name)
            var status =
                if (menu == null || item != null) PrivacyState.UNVERIFIED
                else PrivacyState.UNAVAILABLE
            var entry: MenuEntry? = null
            if (item?.live != null) {
                try {
                    entry = describe(path, name, item, item.live.opt("VALUE"))
                    if (entry != null) {
                        if (apply && entry.enabled && target in entry.choices)
                            entry = entry.copy(value = change(path, name, target, item).toString())
                        status =
                            when (entry.value) {
                                target -> PrivacyState.PRIVATE
                                "On",
                                "Off" -> PrivacyState.SHARED
                                else -> PrivacyState.UNVERIFIED
                            }
                    }
                } catch (_: Exception) {
                    // Leave this setting unconfirmed and keep checking the others.
                }
            }
            PrivacyReading(
                control,
                status,
                entry?.value?.takeIf(String::isNotEmpty),
                entry?.enabled == true,
                entry?.choices.orEmpty(),
            )
        }
    val reset =
        folders[TV_ADMIN]
            ?.get(TV_FACTORY_RESET)
            ?.takeUnless { it.wire.flag("HIDDEN") }
            ?.let { describe(TV_ADMIN, TV_FACTORY_RESET, it) }
    val advertising = folders[TV_ADS]?.get(RESET_AD_ID)
        ?.takeIf { it.live != null && !it.wire.flag("HIDDEN") }
        ?.let { describe(TV_ADS, RESET_AD_ID, it) }
    return PrivacySnapshot(
        readings,
        terms,
        reset?.typed != null && reset.enabled,
        advertising?.kind == ControlKind.ACTION && advertising.enabled,
    )
}

/** First pairing can apply private defaults. Repeat pairing only reads the current choices. */
internal fun Device.setupPrivacy(applyDefaults: Boolean): JSONObject {
    val ready = runCatching { power() == DevicePower.ON }.getOrDefault(false)
    return JSONObject().apply {
        if (!ready) {
            if (applyDefaults) put("deferred", true)
            privacyControls.forEach { put(it.savedKey, PrivacyState.UNVERIFIED.saved) }
        } else
            Menus(this@setupPrivacy, "tv").privacy(apply = applyDefaults).readings.forEach {
                put(it.control.savedKey, it.state.saved)
            }
    }
}
