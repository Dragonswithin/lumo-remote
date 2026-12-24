/**
 * Carries this phone's app settings between phones in the settings file that BackupFile defines:
 * appearance, remote placement, channel controls, dimming, full screen and the All devices remote. The
 * file lists only settings that differ from their default, and each device's PowerCopy. Loading applies
 * one only where the phone still has the default, so it never replaces a choice made here.
 *
 * Collecting, checking and merging are pure. PreferenceBackup reads and commits through DeviceStore on
 * the backup worker. A failed write leaves every setting as it was.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONObject

private class AppPreference(val key: String, val default: Any, val valid: (Any) -> Boolean = { true }) {
    /** The saved value, or null if it is missing, unusable or the default. */
    fun changed(state: JSONObject): Any? =
        state.opt(key)?.takeIf { it::class == default::class && valid(it) && it != default }
}

private val appPreferences = listOf(
    AppPreference(RemoteAppearance.THEME, RemoteAppearance.DEFAULT_THEME.id) { id ->
        HandsetTheme.entries.any { it.id == id }
    },
    AppPreference(RemoteAppearance.BLACK, false),
    AppPreference(RemotePlacement.FLIPPED, false),
    AppPreference(RemotePlacement.BOTTOM, false),
    AppPreference(SHOW_CHANNELS, false),
    AppPreference(AUTO_DIM, true),
    AppPreference(DarkRoom.LEVEL, DarkRoom.DEFAULT_LEVEL) { it in DarkRoom.LEVELS },
    AppPreference(FULL_SCREEN, true),
    AppPreference(SHOW_ALL_DEVICES, false),
)

private const val POWER = "power"

/** Changed settings by their saved name, and the changed power choices of each device. */
internal data class PreferenceCopy(
    val values: Map<String, Any> = emptyMap(),
    val power: PowerCopy = PowerCopy(),
) {
    val empty get() = values.isEmpty() && power.rows.isEmpty()

    fun encode() = JSONObject(values).apply { if (power.rows.isNotEmpty()) put(POWER, power.encode()) }

    companion object {
        private fun changed(state: JSONObject) =
            appPreferences.mapNotNull { row -> row.changed(state)?.let { row.key to it } }.toMap()

        fun collect(state: JSONObject) = PreferenceCopy(changed(state), PowerCopy.collect(state))

        /** Throws on a value of the wrong type. Skips a value or setting that this version doesn't know. */
        fun decode(body: JSONObject): PreferenceCopy {
            for (row in appPreferences) require(!body.has(row.key) || body.get(row.key)::class == row.default::class)
            val power = if (body.has(POWER)) PowerCopy.decode(body.getJSONObject(POWER)) else PowerCopy()
            return PreferenceCopy(changed(body), power)
        }
    }
}

internal class PreferenceBackup(private val store: DeviceStore) {
    fun copy() = PreferenceCopy.collect(store.snapshot())

    /** True if loading [saved] changed a setting on this phone. */
    fun load(saved: PreferenceCopy): Boolean {
        // An unchanged load must not restart the monitor or cancel pending commands.
        val state = store.snapshot()
        val missing = saved.values - PreferenceCopy.collect(state).values.keys
        if (missing.isEmpty() && !saved.power.merge(state)) return false
        try {
            store.update { latest ->
                for ((key, value) in saved.values - PreferenceCopy.collect(latest).values.keys) latest.put(key, value)
                saved.power.merge(latest)
            }
        } catch (_: IOException) {
            unavailable(Guidance(R.string.backup_save_failed))
        }
        return true
    }
}
