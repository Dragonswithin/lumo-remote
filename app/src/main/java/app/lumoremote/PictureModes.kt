/**
 * Reads and edits picture modes on workers. The TV stores its modes. Each write is verified.
 * If a save fails, restoration is attempted and any incomplete rollback is reported.
 */
package app.lumoremote

import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

internal const val EDIT_MODES = "picture/picture_mode_edit"
private const val MODE = "/menu_native/dynamic/tv_settings/picture/picture_mode"

private fun canonical(value: Any?) = value.toString().removeSuffix("*").lowercase()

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
                ?: error("That picture mode is no longer on the TV.")
        if (canonical(item.get("VALUE")) == canonical(target)) return item.getString("VALUE")
        require(writable(item)) { "Picture mode is unavailable on the current input." }
        device.modify(MODE, item, target)
        val seen =
            settle { canonical(it.get("VALUE")) == canonical(target) }
                ?: error("The TV did not switch to the selected picture mode.")
        return seen.getString("VALUE")
    }

    fun action(name: String): String {
        val value = modes().getString("VALUE")
        val delete =
            when (name) {
                "delete_picture_mode" -> true
                "reset_picture_mode" -> false
                else -> error("Unknown picture mode action.")
            }
        if (delete)
            require(presets().none { canonical(it) == canonical(value) }) {
                "Built-in picture modes cannot be deleted."
            }
        else require(value.endsWith("*")) { "This picture mode already has its default settings." }
        val path = "/menu_native/dynamic/tv_settings/$EDIT_MODES/$name"
        val item = device.leaf(path)
        require(
            item.string("CNAME") == name && item.string("TYPE") == "T_ACTION_V1" && writable(item)
        ) {
            "This action is unavailable for this mode."
        }
        device.modify(path, item, value, "ACTION")
        val result =
            settle { if (delete) !listed(it, value) else !it.getString("VALUE").endsWith("*") }
                ?: error("The TV acknowledged the request but did not confirm the mode change.")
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
                require(
                    item != null &&
                        name != "picture_mode" &&
                        setting.live != null &&
                        item.string("TYPE") in editable &&
                        !item.isNull("VALUE")
                ) {
                    "This setting cannot be included in a picture mode."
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
        require(printableName(name) && !name.endsWith("*")) {
            "Use 1 to 24 printable characters. The TV reserves a trailing *."
        }
        val changes = draft.changes
        require(
            changes.size <= 64 &&
                changes.keys.all {
                    '/' in it &&
                        it.substringBeforeLast('/') in listOf("picture", "picture/more_picture")
                }
        ) {
            "Invalid picture adjustments."
        }
        val start = modes()
        val original = start.getString("VALUE")
        val source = input()?.id
        require(source != null && draft.context == context(source, original)) {
            "The active TV, input or mode changed. Reopen New custom mode."
        }
        require(!listed(start, name)) { "That mode name already exists. Choose a new name." }
        val base = draft.base
        require(presets().any { canonical(it) == canonical(base) }) {
            "Choose a built-in starting preset."
        }
        val attempted = mutableListOf<Edit>()
        fun onInput() = check(input()?.id == source) { "The TV input changed during the save." }
        fun onBase() {
            onInput()
            check(canonical(modes().get("VALUE")) == canonical(base)) {
                "The active picture mode changed during the save."
            }
        }
        fun restore(destination: String) {
            onInput()
            check(
                canonical(modes().get("VALUE")) in listOf(original, base, name).map(::canonical)
            ) {
                "The active picture mode changed during the save."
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
            check(failed.isEmpty()) { "Check ${failed.joinToString()} on the starting preset." }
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
            require(menus.browse(EDIT_MODES).any { it.name == "save_picture_mode" && it.enabled }) {
                "The TV has Save disabled for this preset. Change a picture level and try again."
            }
            saveSent = true
            menus.action(EDIT_MODES, "save_picture_mode", valueName = name)
            require(settle { listed(it, name) } != null) { "The TV has not listed the new mode." }
        } catch (e: Exception) {
            val saved = saveSent && listed(modes(), name)
            try {
                restore(if (saved) name else original)
            } catch (recovery: Exception) {
                error(
                    "Could not finish restoring the TV. Check its active mode and settings. ${recovery.message}"
                )
            }
            if (!saved) throw e
            return verify(name, attempted)
        }
        try {
            restore(name)
        } catch (e: Exception) {
            error(
                "Mode $name was saved. Check the starting preset and select the new mode. ${e.message}"
            )
        }
        return verify(name, attempted)
    }

    private fun verify(name: String, edits: List<Edit>): String {
        for (edit in edits) require(
            canonical(menus.items(edit.folder).getValue(edit.name).wire.get("VALUE")) ==
                canonical(edit.target)
        ) {
            "Mode $name was saved, but the TV reports a different ${edit.name}."
        }
        return name
    }

    companion object {
        private val cachedPresets = ConcurrentHashMap<Endpoint, List<String>>()
    }
}
