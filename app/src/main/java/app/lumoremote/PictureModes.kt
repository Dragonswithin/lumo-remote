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

    private fun input() = device.inputs().find { it.selected }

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

    fun current(): PictureContext {
        val selected = input()
        val source = selected?.id
        val name = selected?.let { it.label.ifBlank { it.id } }
        val mode = modes().opt("VALUE")
        return PictureContext(
            name,
            mode?.takeUnless { it == JSONObject.NULL }?.toString(),
            context(source, mode),
        )
    }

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
        val source = input()?.id
        val tools =
            if (items.any { it.path == EDIT_MODES }) menus.browse(EDIT_MODES) else emptyList()
        return PictureOverview(items, tools, presets(), context(source, mode))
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

    fun select(name: String): String {
        val item = modes()
        val target =
            item.getJSONArray("ELEMENTS").values().find { canonical(it) == canonical(name) }
                ?: unavailable(Guidance(R.string.issue_mode_removed))
        if (canonical(item.get("VALUE")) == canonical(target)) return item.getString("VALUE")
        requireInput(writable(item)) { Guidance(R.string.issue_missing_picture_mode) }
        device.modify(MODE, item, target)
        val seen =
            settle { canonical(it.get("VALUE")) == canonical(target) }
                ?: unavailable(Guidance(R.string.issue_mode_switch))
        return seen.getString("VALUE")
    }

    fun action(name: String): String {
        val value = modes().getString("VALUE")
        val delete =
            when (name) {
                "delete_picture_mode" -> true
                "reset_picture_mode" -> false
                else -> unavailable(Guidance(R.string.issue_unknown_mode_action))
            }
        if (delete)
            requireInput(presets().none { canonical(it) == canonical(value) }) {
                Guidance(R.string.issue_built_in_mode)
            }
        else requireInput(value.endsWith("*")) { Guidance(R.string.issue_mode_unchanged) }
        val path = "/menu_native/dynamic/tv_settings/$EDIT_MODES/$name"
        val item = device.leaf(path)
        requireInput(
            item.string("CNAME") == name && item.string("TYPE") == "T_ACTION_V1" && writable(item)
        ) {
            Guidance(R.string.issue_mode_action)
        }
        device.modify(path, item, value, "ACTION")
        val result =
            settle { if (delete) !listed(it, value) else !it.getString("VALUE").endsWith("*") }
                ?: unavailable(Guidance(R.string.issue_tv_readback))
        return result.getString("VALUE")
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
        fun restore(destination: String) {
            onInput()
            checkDevice(
                canonical(modes().get("VALUE")) in listOf(original, base, name).map(::canonical)
            ) {
                Guidance(R.string.issue_mode_save_changed)
            }
            val failed = mutableListOf<String>()
            if (attempted.isNotEmpty()) select(base)
            for (edit in attempted.asReversed()) {
                onBase()
                try {
                    val current = menus.items(edit.folder).getValue(edit.name).wire
                    if (canonical(current.get("VALUE")) != canonical(edit.old))
                        menus.change(edit.folder, edit.name, edit.old)
                } catch (_: Exception) {
                    failed.add(edit.name)
                }
            }
            onInput()
            select(destination)
            checkDevice(failed.isEmpty()) {
                guidance(R.string.check_preset_values, failed.joinToString())
            }
        }
        var saveSent = false
        try {
            select(base)
            for (edit in edits(changes)) {
                onBase()
                attempted.add(edit)
                menus.change(edit.folder, edit.name, edit.target)
            }
            onBase()
            requireInput(
                menus.browse(EDIT_MODES).any { it.name == "save_picture_mode" && it.enabled }
            ) {
                Guidance(R.string.issue_save_disabled)
            }
            saveSent = true
            menus.action(EDIT_MODES, "save_picture_mode", valueName = name)
            requireInput(settle { listed(it, name) } != null) {
                Guidance(R.string.issue_mode_not_listed)
            }
        } catch (e: Exception) {
            val saved = saveSent && listed(modes(), name)
            try {
                restore(if (saved) name else original)
            } catch (_: Exception) {
                if (saved) throw ModeSaved(guidance(R.string.saved_check_preset, name))
                unavailable(Guidance(R.string.issue_restore_picture))
            }
            if (!saved) throw e
            return verify(name, attempted)
        }
        try {
            restore(name)
        } catch (e: Exception) {
            throw ModeSaved(guidance(R.string.saved_select_new_mode, name))
        }
        return verify(name, attempted)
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
