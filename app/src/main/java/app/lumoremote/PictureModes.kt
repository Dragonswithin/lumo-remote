/**
 * Reads and edits picture modes on workers. The TV stores its modes. Each write is verified. If a
 * save fails, restoration is attempted and any incomplete rollback is reported.
 */
package app.lumoremote

import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

internal const val EDIT_MODES = "picture/picture_mode_edit"
private const val MODE = "/menu_native/dynamic/tv_settings/picture/picture_mode"

private fun canonical(value: Any?) = value.toString().removeSuffix("*").lowercase()

internal class ModeSaved(override val reason: Guidance) : IllegalStateException(), GuidedFailure

internal class PictureModes(private val device: Device) {
    private val menus = Menus(device, "tv")

    private fun modes() = device.leaf(MODE)

    private fun input() = device.inputs().singleOrNull { it.selected }

    private fun context(input: String?, mode: Any?) =
        SmartCastProtocol.sha256Hex(
            JSONArray(
                    listOf(
                        device.peer.host,
                        device.peer.port,
                        device.peer.pin,
                        input,
                        canonical(mode),
                    )
                )
                .toString()
                .toByteArray()
        )

    private fun selection(selected: TvInput?, mode: Any?): PictureContext {
        val source = selected?.id
        val name = selected?.let { it.label.ifBlank { it.id } }
        return PictureContext(
            name,
            mode?.takeUnless { it == JSONObject.NULL }?.toString(),
            context(source, mode),
        )
    }

    fun current() = selection(input(), modes().opt("VALUE"))

    private fun presets(): List<String> {
        val key = device.peer.copy(auth = null)
        cachedPresets[key]?.let {
            return it
        }
        val found =
            (device.value(INFO) as JSONObject)
                .optJSONArray("SYSTEM_PICTURE_MODES")
                ?.values()
                .orEmpty()
                .filterIsInstance<String>()
        if (found.isNotEmpty()) cachedPresets[key] = found
        return found
    }

    fun overview(): PictureOverview {
        val items = menus.browse("picture")
        val mode = items.find { it.name == "picture_mode" }?.value
        val selected = selection(input(), mode)
        val tools =
            if (items.any { it.path == EDIT_MODES }) menus.browse(EDIT_MODES) else emptyList()
        return PictureOverview(items, tools, presets(), selected)
    }

    private fun settle(check: (JSONObject) -> Boolean): JSONObject? {
        repeat(8) {
            val item = modes()
            if (check(item)) return item
            if (it < 7) Thread.sleep(150)
        }
        return null
    }

    private fun listed(item: JSONObject, name: String) =
        item.getJSONArray("ELEMENTS").values().any { canonical(it) == canonical(name) }

    @JvmOverloads
    fun select(name: String, beforeWrite: (String) -> Unit = {}): String {
        val item = modes()
        val target =
            item.getJSONArray("ELEMENTS").values().find { canonical(it) == canonical(name) }
                ?: unavailable(Guidance(R.string.issue_mode_removed))
        if (canonical(item.get("VALUE")) == canonical(target)) return item.getString("VALUE")
        requireInput(writable(item)) { Guidance(R.string.issue_missing_picture_mode) }
        beforeWrite(item.getString("VALUE"))
        device.modify(MODE, item, target)
        val seen =
            settle { canonical(it.get("VALUE")) == canonical(target) }
                ?: unavailable(Guidance(R.string.issue_mode_switch))
        return seen.getString("VALUE")
    }

    fun action(name: String, confirmed: PictureContext): String {
        val value = confirmed.mode
        requireInput(!value.isNullOrBlank() && !confirmed.inputName.isNullOrBlank()) {
            Guidance(R.string.issue_picture_changed)
        }
        val delete =
            when (name) {
                "delete_picture_mode" -> true
                "reset_picture_mode" -> false
                else -> unavailable(Guidance(R.string.issue_unknown_mode_action))
            }
        if (delete) {
            val builtIn = presets()
            requireInput(builtIn.isNotEmpty()) { Guidance(R.string.issue_mode_action) }
            requireInput(builtIn.none { canonical(it) == canonical(value) }) {
                Guidance(R.string.issue_built_in_mode)
            }
        } else requireInput(value.endsWith("*")) { Guidance(R.string.issue_mode_unchanged) }
        requireInput(menus.browse(EDIT_MODES).any { it.name == name && it.enabled }) {
            Guidance(R.string.issue_mode_action)
        }
        val path = "/menu_native/dynamic/tv_settings/$EDIT_MODES/$name"
        val item = device.leaf(path)
        requireInput(
            item.string("CNAME") == name && item.string("TYPE") == "T_ACTION_V1" && writable(item)
        ) {
            Guidance(R.string.issue_mode_action)
        }
        // Fetch the action hash first. A different input, name or modification marker cancels
        // the confirmation. Only the exact name the viewer confirmed may go on the wire.
        requireInput(current() == confirmed) { Guidance(R.string.issue_picture_changed) }
        device.modify(path, item, value, "ACTION")
        val result =
            settle {
                if (delete) !listed(it, value) else it.getString("VALUE") == value.removeSuffix("*")
            }
                ?: unavailable(Guidance(R.string.issue_tv_readback))
        return result.getString("VALUE")
    }

    fun resetTuner(confirmed: PictureContext) {
        requireInput(!confirmed.inputName.isNullOrBlank() && !confirmed.mode.isNullOrBlank()) {
            Guidance(R.string.issue_picture_changed)
        }
        val action = menus.browse(CALIBRATION).singleOrNull { it.name == RESET_TUNER }
        requireInput(action?.kind == ControlKind.ACTION && action.enabled) {
            Guidance(R.string.issue_unsupported_action)
        }
        val path = "/menu_native/dynamic/tv_settings/$CALIBRATION/$RESET_TUNER"
        val field = device.leaf(path)
        requireInput(
            field.string("CNAME") == RESET_TUNER && field.string("TYPE") == "T_ACTION_V1" &&
                writable(field) && !field.isNull("HASHVAL") && !field.isNull("VALUE")
        ) { Guidance(R.string.issue_unsupported_action) }
        requireInput(current() == confirmed) { Guidance(R.string.issue_picture_changed) }
        device.modify(path, field, field.get("VALUE"), "ACTION")
    }

    private data class Edit(val folder: String, val name: String, val old: Any, val target: Any)

    private fun edits(changes: Map<String, String>): List<Edit> {
        val values = mutableListOf<Edit>()
        for ((folder, keys) in changes.keys.groupBy { it.substringBeforeLast('/') }) {
            val items = menus.items(folder)
            for (key in keys) {
                val name = key.substringAfterLast('/')
                val setting = items[name]
                val item = setting?.wire
                requireInput(
                    item != null &&
                        name != "picture_mode" &&
                        setting.live != null &&
                        item.string("TYPE") in editable &&
                        !item.isNull("VALUE")
                ) {
                    Guidance(R.string.issue_not_in_mode)
                }
                val value = changes.getValue(key)
                val marked =
                    if (name == "color_temperature")
                        item.optJSONArray("ELEMENTS")?.values()?.find {
                            canonical(it) == canonical(value)
                        }
                    else null
                val target = settingValue(marked?.toString() ?: value, item)
                if (canonical(item.get("VALUE")) != canonical(target))
                    values.add(Edit(folder, name, item.get("VALUE"), target))
            }
        }
        return values.sortedBy {
            it.name !in listOf("auto_brightness_control", "game_low_latency", "clear_action")
        }
    }

    fun create(draft: PictureDraft): String {
        val name = draft.name.trim()
        pictureNameError(name, emptyList())?.let(::invalidInput)
        val changes = draft.changes
        requireInput(
            changes.size <= 64 &&
                changes.keys.all {
                    '/' in it &&
                        it.substringBeforeLast('/') in listOf("picture", "picture/more_picture")
                }
        ) {
            Guidance(R.string.issue_picture_adjustments)
        }
        val start = modes()
        val original = start.getString("VALUE")
        val source = input()?.id
        requireInput(source != null && draft.context == context(source, original)) {
            Guidance(R.string.issue_new_mode_changed)
        }
        requireInput(!listed(start, name)) { Guidance(R.string.issue_duplicate_mode) }
        val base = draft.base
        requireInput(presets().any { canonical(it) == canonical(base) }) {
            Guidance(R.string.issue_mode_base)
        }
        val attempted = mutableListOf<Edit>()
        fun onInput() =
            checkDevice(input()?.id == source) { Guidance(R.string.issue_input_changed) }
        fun onBase() {
            onInput()
            checkDevice(canonical(modes().get("VALUE")) == canonical(base)) {
                Guidance(R.string.issue_mode_save_changed)
            }
        }
        fun checkSelection(actual: String, expected: String) {
            onInput()
            checkDevice(canonical(actual) == canonical(expected)) {
                Guidance(R.string.issue_mode_save_changed)
            }
        }
        fun restore(saved: Boolean): Boolean {
            onInput()
            val active = modes().getString("VALUE")
            val destination = if (saved) name else original
            if (attempted.isEmpty() && canonical(active) == canonical(destination)) return true
            if (saved && canonical(active) == canonical(name)) {
                if (attempted.isNotEmpty()) select(base) { checkSelection(it, name) }
            } else checkSelection(active, base)
            var complete = true
            for (edit in attempted.asReversed()) {
                onBase()
                try {
                    menus.change(edit.folder, edit.name, edit.old) { live ->
                        // Do not overwrite a later adjustment from a different controller.
                        checkDevice(canonical(live) == canonical(edit.target)) {
                            Guidance(R.string.issue_mode_save_changed)
                        }
                        onBase()
                    }
                } catch (_: Exception) {
                    complete = false
                }
            }
            onInput()
            select(destination) { checkSelection(it, base) }
            return complete
        }
        fun incomplete(saved: Boolean): Nothing {
            val affected = (listOf(base) + attempted.map { settingLabel(it.name, "") }).joinToString()
            if (saved) throw ModeSaved(guidance(R.string.saved_check_preset, name, affected))
            unavailable(guidance(R.string.issue_restore_picture, affected))
        }
        var saveSent = false
        var failure: Exception? = null
        try {
            select(base) { checkSelection(it, original) }
            for (edit in edits(changes)) {
                onBase()
                menus.change(edit.folder, edit.name, edit.target) { live ->
                    checkDevice(canonical(live) == canonical(edit.old)) {
                        Guidance(R.string.issue_mode_save_changed)
                    }
                    onBase()
                    attempted.add(edit)
                }
            }
            onBase()
            requireInput(
                menus.browse(EDIT_MODES).any { it.name == "save_picture_mode" && it.enabled }
            ) {
                Guidance(R.string.issue_save_disabled)
            }
            menus.action(EDIT_MODES, "save_picture_mode", valueName = name) {
                onBase()
                saveSent = true
            }
            requireInput(settle { listed(it, name) } != null) {
                Guidance(R.string.issue_mode_not_listed)
            }
        } catch (e: Exception) {
            failure = e
        }
        // A lost save reply can mean either outcome. Retry only the read, never the save.
        val saved = failure == null || (saveSent && (savedAfterFailure(name) ?: incomplete(false)))
        if (!runCatching { restore(saved) }.getOrDefault(false)) incomplete(saved)
        if (!saved) throw checkNotNull(failure)
        return verify(name, attempted)
    }

    private fun savedAfterFailure(name: String): Boolean? {
        repeat(3) {
            try {
                return listed(modes(), name)
            } catch (_: Exception) {
                if (it < 2) Thread.sleep(150)
            }
        }
        return null
    }

    private fun verify(name: String, edits: List<Edit>): String {
        for (edit in edits) {
            val actual =
                try {
                    menus.items(edit.folder).getValue(edit.name).wire.get("VALUE")
                } catch (_: Exception) {
                    throw ModeSaved(guidance(R.string.saved_verify_changes, name))
                }
            if (canonical(actual) != canonical(edit.target))
                throw ModeSaved(
                    guidance(R.string.saved_check_setting, name, settingLabel(edit.name, ""))
                )
        }
        return name
    }

    companion object {
        private val cachedPresets = ConcurrentHashMap<Endpoint, List<String>>()
    }
}
