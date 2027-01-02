/**
 * Maps saved JSON and firmware into the roster, device order, TV app restrictions and preferences,
 * and says which Android versions offer Full screen. Runs in memory without blocking or persisting
 * changes. Invalid device identities are rejected.
 */
package app.lumoremote

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal fun json(vararg pairs: Pair<String, Any?>) =
    JSONObject().apply { for ((key, value) in pairs) put(key, value ?: JSONObject.NULL) }

internal fun JSONObject.string(key: String) = if (isNull(key)) "" else optString(key)

internal fun JSONObject.copyJson() = JSONObject(toString())

internal fun JSONObject.merge(other: JSONObject) = apply {
    other.keys().forEach { put(it, other.get(it)) }
}

internal fun JSONObject.fields(vararg names: String) =
    JSONObject().also { out -> names.filter(::has).forEach { out.put(it, get(it)) } }

internal fun JSONArray.values() = (0 until length()).map(::get)

internal fun JSONArray.rows() = values().filterIsInstance<JSONObject>()

internal fun JSONObject.rows(key: String) = optJSONArray(key)?.rows().orEmpty()

internal fun JSONObject.items() = getJSONArray("ITEMS").rows()

internal fun JSONObject.firstItem() = getJSONArray("ITEMS").getJSONObject(0)

internal fun JSONObject.flag(key: String) = string(key).equals("true", true)

internal fun uid() = UUID.randomUUID().toString().replace("-", "")

private val genericModels = setOf(
    "tv", "display", "smartcast", "vizio", "vizio tv", "unknown", "n/a", "none", "null",
    "soundbar", "sound bar", "smartcast soundbar", "smartcast sound bar", "vizio soundbar",
    "vizio sound bar", "vizio smartcast soundbar", "vizio smartcast sound bar", "smartcast tv",
)

internal fun usableModel(model: String) = safeDeviceText(model) && model.trim().lowercase() !in genericModels

private fun modelFields(info: JSONObject, hint: String) =
    sequenceOf(info.opt("MODEL_NAME"), info.optJSONObject("SYSTEM_INFO")?.opt("MODEL_NAME"), hint)
        .filterIsInstance<String>()

/** The display name is editable. Only explicit model fields and the discovery model guide setup. */
internal fun reportedModel(info: JSONObject, advertised: String = "") =
    modelFields(info, advertised).firstOrNull(::usableModel).orEmpty().trim()

internal fun model(info: JSONObject, hint: String = "") =
    (modelFields(info, hint).firstOrNull { it.isNotBlank() } ?: info.string("NAME")).trim().take(100)

internal fun serial(info: JSONObject) =
    sequenceOf(info, info.optJSONObject("SYSTEM_INFO"))
        .mapNotNull { source -> source?.string("SERIAL_NUMBER")?.let(::stableDeviceSerial) }
        .firstOrNull().orEmpty()

internal fun JSONObject.savedSerial() = stableDeviceSerial(string("serial"))

internal fun safeDeviceText(text: String) =
    text.length in 1..100 && text.isNotBlank() &&
        text.none { it.isISOControl() || it.category == CharCategory.FORMAT }

/** A missing or placeholder serial must never identify a device across LAN changes or resets. */
internal fun stableDeviceSerial(number: String) = number.trim().takeIf {
    safeDeviceText(it) && it.any { c -> c != '0' } && it.lowercase() !in setOf("unknown", "none", "n/a", "null")
}

internal const val SAMSUNG_GENERIC_MODEL = "Samsung TV"

/** SmartCast preferences and backups also belong to legacy rows without a maker. */
internal fun JSONObject.smartCastTv() =
    string("kind") == "tv" && DeviceMaker.saved(string("maker")) == DeviceMaker.VIZIO

internal data class RemoteDevice(
    val id: String,
    val kind: String,
    val host: String,
    val model: String,
    val needsIdentity: Boolean,
    val privacy: PrivacyReport?,
    val volume: VolumeRoute?,
    val returnLastInput: Boolean = false,
    val termsPending: Boolean = false,
    val appsEnabled: Boolean = true,
    val homeInput: String? = null,
    val homePrefersInput: Boolean = false,
    val maker: DeviceMaker = DeviceMaker.VIZIO,
    val powerOnOpen: Boolean = false,
    val powerWith: Set<String> = emptySet(),
    val samsungWake: SamsungWake? = null,
    val wakeAllowed: Boolean = false,
) {
    /** False for a TV of another maker, which answers none of the SmartCast requests. */
    val smartCast
        get() = maker == DeviceMaker.VIZIO

    /** Let the owner switch off a previous choice even after forgetting the wake address. */
    val canEditPowerOnOpen
        get() = powerOnOpen || samsungWake == null || wakeAllowed

    /** False until a TV that was set up over Bluetooth has been met on the home network. */
    val hasAddress
        get() = host != NO_ADDRESS

    /** Says on labels where Lumo finds the device. */
    val place
        get() = if (hasAddress) host else "Bluetooth"

    val appsAllowed
        get() = kind == "tv" && smartCast && appsEnabled && !termsPending

    /** The input Home goes to: the fallback of a restricted TV, or one chosen over SmartCast. */
    val returnInput
        get() =
            homeInput?.takeIf {
                kind == "tv" && (!appsAllowed || homePrefersInput) && it.isNotBlank()
            }
}

/**
 * Android 11 added the control that keeps hidden system bars hidden. Android 10's older flags
 * bring the bars back whenever a dialog opens or Lumo loses focus, and leave them showing. Full
 * screen therefore starts with Android 11. A saved choice is kept and applies again after an
 * Android update.
 */
internal const val FULL_SCREEN_API = 30

internal const val FULL_SCREEN = "full_screen"
internal const val AUTO_DIM = "auto_dim"

/** A choice for every TV. Never infer a tuner from a model name or an input label. */
internal const val SHOW_CHANNELS = "show_channels"

internal fun fullScreenAvailable(api: Int) = api >= FULL_SCREEN_API

internal data class DeviceRoster(
    val devices: List<RemoteDevice>,
    val selected: String?,
    val complete: Boolean,
    val lastTv: String?,
    val autoDim: Boolean = true,
    val fullScreen: Boolean = true,
    val autoDimLevel: Int = DarkRoom.DEFAULT_LEVEL,
    val showAllDevices: Boolean = false,
    val showChannels: Boolean = false,
    val groups: List<DeviceGroup> = emptyList(),
    val groupId: String = "all",
    val appearance: RemoteAppearance = RemoteAppearance(),
    val placement: RemotePlacement = RemotePlacement(),
) {
    val groupAvailable get() = showAllDevices && devices.size > 1
    val groupTarget: DeviceGroup?
        get() = if (selected == "all" && groupAvailable)
            resolveGroup(groupId, groups, devices.map { it.id }.toSet())
        else null

    val current
        get() = devices.find { it.id == selected }

    val volumeBar: RemoteDevice?
        get() {
            val id = current?.volume?.activeBarId ?: return null
            return devices.singleOrNull { it.kind == "soundbar" && it.id == id }
        }

    /** The SmartCast TV that background controls watch. A Samsung TV has none of them. */
    val activeTv: RemoteDevice?
        get() {
            val members = groupTarget?.members.orEmpty()
            return devices.singleOrNull { it.kind == "tv" && it.smartCast && (selected == it.id || it.id in members) }
        }

    fun adjacentRemote(next: Boolean): String? {
        if (devices.size < 2) return null
        val index =
            if (selected == "all" && groupAvailable) devices.size else devices.indexOfFirst { it.id == selected }
        if (index < 0) return null
        val step = if (next) 1 else -1
        val destination = Math.floorMod(index + step, if (groupAvailable) devices.size + 1 else devices.size)
        return devices.getOrNull(destination)?.id ?: "all"
    }

    fun label(device: RemoteDevice) =
        if (devices.count { it.kind == device.kind && it.model == device.model } > 1)
            "${device.model} · ${device.place}"
        else device.model
}

internal fun publicDevices(state: JSONObject): DeviceRoster {
    val devices =
        state.rows("devices").map { row ->
            val kind = row.string("kind")
            val model = row.string("model")
            val privacy = row.optJSONObject("privacy_setup")
            val maker = DeviceMaker.saved(row.string("maker")) ?: DeviceMaker.VIZIO
            val smartCastTv = row.smartCastTv()
            RemoteDevice(
                row.getString("id"),
                kind,
                row.getString("host"),
                model.ifEmpty {
                    when {
                        maker == DeviceMaker.SAMSUNG -> SAMSUNG_GENERIC_MODEL
                        kind == "tv" -> WifiDevice.TV.genericModel
                        else -> WifiDevice.SOUNDBAR.genericModel
                    }
                },
                // Only a SmartCast device reports the serial number that an identity check reads.
                maker == DeviceMaker.VIZIO && (model.isEmpty() || row.savedSerial() == null),
                privacy?.takeIf { smartCastTv }?.savedPrivacy(),
                if (smartCastTv) volumeRoute(state, row) else null,
                returnLastInput = smartCastTv && row.optBoolean(RETURN_LAST_INPUT),
                termsPending = smartCastTv && row.optBoolean(TV_TERMS_PENDING),
                appsEnabled = row.optBoolean(TV_APPS_ENABLED, true),
                homeInput = if (smartCastTv) row.effectiveHomeInput() else null,
                homePrefersInput = smartCastTv && row.optBoolean(HOME_PREFERS_INPUT),
                maker = maker,
                powerOnOpen = row.optBoolean(POWER_ON_OPEN),
                powerWith = powerPartners(state, row),
                samsungWake = row.samsungWakeSource(),
                wakeAllowed = row.allowsSamsungWake(),
            )
        }
    return DeviceRoster(
        devices,
        state.opt("selected") as? String,
        state.optBoolean("setup_complete"),
        state.opt("last_tv") as? String,
        autoDim = state.optBoolean(AUTO_DIM, true),
        fullScreen = state.optBoolean(FULL_SCREEN, true),
        autoDimLevel =
            state.optInt(DarkRoom.LEVEL, DarkRoom.DEFAULT_LEVEL).coerceIn(DarkRoom.LEVELS),
        showAllDevices = state.showAllDevices,
        showChannels = state.optBoolean(SHOW_CHANNELS),
        groups = state.groups(),
        groupId = state.activeGroupId(),
        appearance = RemoteAppearance.read(state),
        placement = RemotePlacement.read(state),
    )
}

internal fun matching(state: JSONObject, kind: String, details: JSONObject): JSONObject? {
    val rows = state.rows("devices").filter { it.string("kind") == kind && (kind != "tv" || it.smartCastTv()) }
    val serial = details.savedSerial()
    // TVs without a network address share a placeholder. Only the certificate tells them apart.
    val unplaced = details.string("host") == NO_ADDRESS
    val addresses = rows.filter {
        it.string("host") == details.string("host") && (!unplaced || it.string("pin") == details.string("pin"))
    }
    val matches = if (serial == null) emptyList() else rows.filter { it.savedSerial() == serial }
    val address = addresses.singleOrNull()
    requireInput(
        addresses.size <= 1 && matches.size <= 1 &&
            (address == null || (serial == null || address.savedSerial() == null || serial == address.savedSerial()) &&
                (matches.isEmpty() || matches.single() === address))
    ) { Guidance(R.string.issue_address_conflict) }
    val old = address ?: matches.singleOrNull()
    requireInput(old == null || old.string("pin") == details.string("pin")) {
        Guidance(R.string.issue_certificate_changed)
    }
    return old
}

internal fun JSONObject.activeRemote(id: String, kind: String, volumeFor: String?): Boolean {
    if (volumeFor == null) return string("selected") == id
    if (kind != "soundbar" || string("selected") != volumeFor) return false
    val tv = rows("devices").singleOrNull { it.smartCastTv() && it.string("id") == volumeFor }
    return tv != null && volumeRoute(this, tv).activeBarId == id
}

/** The selected SmartCast TV or soundbar used for settings, backups and shortcut edits. */
internal fun selectedDeviceRecord(
    state: JSONObject,
    id: String,
    type: WifiDevice = WifiDevice.TV,
    volumeFor: String? = null,
): JSONObject =
    requireInputValue(
        state.rows("devices").singleOrNull {
            it.string("id") == id && it.string("kind") == type.kind &&
                (type != WifiDevice.TV || it.smartCastTv()) && state.activeRemote(id, type.kind, volumeFor)
        }
    ) { Guidance(R.string.issue_active_pairing_changed) }

internal fun checkedWifiRecord(
    state: JSONObject,
    id: String,
    type: WifiDevice,
    peer: Endpoint,
    serial: String,
    selectedAtOpen: String?,
): JSONObject {
    val tv = type == WifiDevice.TV
    val row = state.rows("devices").singleOrNull { it.string("id") == id && it.string("kind") == type.kind }
    requireInput(
        row != null && state.string("selected") == selectedAtOpen &&
            PairedDevice.read(row).endpoint == peer &&
            (row.savedSerial() == null || row.savedSerial() == stableDeviceSerial(serial))
    ) { Guidance(if (tv) R.string.issue_pairing_changed else R.string.issue_soundbar_changed) }
    return row
}

/** A verified move keeps the row and its links. Never merge it into a different saved remote. */
internal fun moveDeviceAddress(state: JSONObject, row: JSONObject, host: String, serial: String) {
    val verified = stableDeviceSerial(serial)
    requireInput(
        state.rows("devices").none {
            it !== row && it.string("kind") == row.string("kind") &&
                DeviceMaker.saved(it.string("maker")) == DeviceMaker.saved(row.string("maker")) &&
                (it.string("host") == host || verified != null && it.savedSerial() == verified)
        }
    ) { Guidance(R.string.issue_address_conflict) }
    row.put("host", host)
    if (verified != null) row.put("serial", verified)
}

internal fun selectDevice(state: JSONObject, id: String) {
    val rows = state.rows("devices")
    val row = rows.find { it.string("id") == id }
    requireInput(row != null || (id == "all" && state.groupAvailable())) {
        Guidance(R.string.issue_remote_removed)
    }
    state.rememberIndividual(id)
    state.put("selected", id)
    if (row?.string("kind") == "tv") state.put("last_tv", id)
}

/** A handset preference for TVs that always start on one port. Turning it off forgets the input. */
internal fun returnToLastInput(state: JSONObject, id: String, enabled: Boolean) {
    val row = state.rows("devices").find { it.string("id") == id && it.smartCastTv() }
    requireInput(row != null && state.string("selected") == id) {
        Guidance(R.string.issue_remote_changed)
    }
    if (enabled) row.put(RETURN_LAST_INPUT, true)
    else {
        row.remove(RETURN_LAST_INPUT)
        row.remove(LAST_INPUT)
    }
}

internal fun remember(state: JSONObject, kind: String, details: JSONObject): String {
    val row =
        matching(state, kind, details)
            ?: json("id" to uid(), "kind" to kind).also {
                if (kind == "soundbar") retainVolumeRoutes(state)
                if (kind == "tv" && state.rows("devices").any { row -> row.smartCastTv() })
                    it.startTvPreferences(state)
                state.getJSONArray("devices").put(it)
                state.put("linked_volume", false)
            }
    val serial = details.savedSerial() ?: row.savedSerial()
    row.merge(details)
    if (details.has("auth") || details.has(BACKUP_PAIR)) row.remove(BLUETOOTH_CONTROL)
    if (serial != null) row.put("serial", serial) else row.remove("serial")
    return row.getString("id").also { selectDevice(state, it) }
}

internal fun removeDevice(state: JSONObject, id: String) {
    val rows = state.getJSONArray("devices")
    val index = rows.rows().indexOfFirst { it.string("id") == id }
    requireInput(index >= 0) { Guidance(R.string.issue_remove_device) }
    val removed = rows.getJSONObject(index)
    if (removed.smartCastTv()) {
        forgetJellyfinAddresses(state, id)
        if (rows.rows().count { it.smartCastTv() } == 1) {
            // An unrelated TV added later must not inherit the last removed TV's legacy choices.
            state.remove("home_app")
            state.remove("shortcuts")
        }
    }
    if (DeviceMaker.saved(removed.string("maker")) == DeviceMaker.VIZIO) {
        clearVolumeRoutes(state, id)
        state.put("linked_volume", false)
    }
    rows.remove(index)
    if (state.string("last_tv") == id) state.remove("last_tv")
    if (state.string("selected") == id)
        state.put("selected", rows.optJSONObject(0)?.get("id") ?: JSONObject.NULL)
    state.removeGroupMember(id)
}
