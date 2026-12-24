/**
 * Defines the opt-in All devices remote and its named groups. Pure adapters run on a worker
 * inside DeviceStore's atomic updates. Groups contain pairing IDs only. Unknown targets and
 * stale selections cannot expand a command to other devices. Invalid edits return guidance.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject

internal data class DeviceGroup(val id: String, val name: String, val members: Set<String>) {
    val everyone get() = id == "all"
}

internal const val SHOW_ALL_DEVICES = "show_all_devices"
private const val GROUPS = "device_groups"
private const val ACTIVE = "active_group"
private const val PREVIOUS = "before_group"

internal val JSONObject.showAllDevices get() = opt(SHOW_ALL_DEVICES) == true

internal fun JSONObject.groupAvailable() = showAllDevices && rows("devices").size > 1

internal fun JSONObject.groups(): List<DeviceGroup> =
    rows(GROUPS).map { group ->
        DeviceGroup(
            group.getString("id"),
            group.getString("name"),
            group.getJSONArray("members").values().map { it as String }.toSet(),
        )
    }

internal fun JSONObject.activeGroupId() = if (has(ACTIVE)) string(ACTIVE) else "all"

internal fun JSONObject.groupTarget(): DeviceGroup? {
    if (string("selected") != "all" || !groupAvailable()) return null
    return resolveGroup(activeGroupId(), groups(), rows("devices").map { it.string("id") }.toSet())
}

internal fun resolveGroup(group: String, groups: List<DeviceGroup>, paired: Set<String>): DeviceGroup? {
    if (group == "all") return DeviceGroup("all", "", paired)
    return groups.singleOrNull { it.id == group && it.members.isNotEmpty() && paired.containsAll(it.members) }
}

internal fun JSONObject.validateGroups(paired: Set<String>) {
    if (has(GROUPS)) require(getJSONArray(GROUPS).values().all { it is JSONObject })
    val seen = mutableSetOf<String>()
    for (group in groups()) {
        require(!group.everyone && group.id.isNotBlank() && seen.add(group.id))
        require(printableName(group.name) && group.members.isNotEmpty() && paired.containsAll(group.members))
    }
}

internal fun JSONObject.rememberIndividual(id: String) {
    if (id != "all") remove(PREVIOUS)
    else if (string("selected") != "all") put(PREVIOUS, string("selected"))
}

/** Older installs had an always-visible group and might have been left on its remote. */
internal fun JSONObject.leaveHiddenGroup(): Boolean {
    if (string("selected") != "all" || groupTarget() != null) return false
    val ids = rows("devices").map { it.string("id") }
    val previous = listOf(string(PREVIOUS), string("last_tv")).firstOrNull { it in ids }
    val next = previous ?: ids.firstOrNull()
    remove(PREVIOUS)
    if (next == null) put("selected", JSONObject.NULL) else selectDevice(this, next)
    return true
}

/** Ignore a missing saved group only after taking its remote out of use. */
internal fun JSONObject.recoverGroupSelection(): Boolean {
    val left = leaveHiddenGroup()
    val id = activeGroupId()
    if (id == "all" || groups().any { it.id == id }) return left
    remove(ACTIVE)
    return true
}

internal fun setGroupVisible(state: JSONObject, show: Boolean) {
    state.put(SHOW_ALL_DEVICES, show)
    state.leaveHiddenGroup()
}

internal fun groupError(name: String, members: Set<String>, others: List<DeviceGroup>): Guidance? {
    val label = name.trim()
    return when {
        !printableName(label) -> Guidance(R.string.group_name_hint)
        label.equals("All devices", true) || others.any { it.name.equals(label, true) } ->
            Guidance(R.string.group_duplicate)
        members.isEmpty() -> Guidance(R.string.group_empty)
        else -> null
    }
}

private fun JSONObject.writeGroups(items: List<DeviceGroup>) {
    put(GROUPS, JSONArray(items.map {
        json("id" to it.id, "name" to it.name, "members" to JSONArray(it.members.toList()))
    }))
    recoverGroupSelection()
}

internal fun JSONObject.saveGroup(original: DeviceGroup?, name: String, members: Set<String>) {
    val items = groups()
    val paired = rows("devices").map { it.string("id") }.toSet()
    requireInput(groupAvailable() && (original == null || original in items) && paired.containsAll(members)) {
        Guidance(R.string.issue_remote_changed)
    }
    groupError(name, members, items.filterNot { it == original })?.let(::invalidInput)
    val updated = DeviceGroup(original?.id ?: uid(), name.trim(), members)
    writeGroups(if (original == null) items + updated else items.map { if (it == original) updated else it })
}

internal fun JSONObject.chooseGroup(id: String) {
    requireInput(groupAvailable() && string("selected") == "all" && (id == "all" || groups().any { it.id == id })) {
        Guidance(R.string.issue_remote_changed)
    }
    put(ACTIVE, id)
}

internal fun JSONObject.deleteGroup(group: DeviceGroup) {
    val items = groups()
    requireInput(showAllDevices && group in items) { Guidance(R.string.issue_remote_changed) }
    writeGroups(items - group)
}

internal fun JSONObject.removeGroupMember(id: String) {
    if (string(PREVIOUS) == id) remove(PREVIOUS)
    val items = groups()
    if (items.any { id in it.members }) {
        writeGroups(items.map { it.copy(members = it.members - id) }.filter { it.members.isNotEmpty() })
    }
    leaveHiddenGroup()
}
