/**
 * Reads firmware picture menus and holds one unfinished draft per selected TV in memory. Workers
 * recheck the original input and mode before writing. A failed save preserves the draft.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.*

internal val pictureGroups =
    linkedMapOf(
        "Brightness & contrast" to
            listOf("auto_brightness_control", "backlight", "brightness", "contrast"),
        "Color & detail" to
            listOf("color", "tint", "sharpness", "color_temperature", "color_space"),
        "Motion & gaming" to
            listOf(
                "game_low_latency",
                "film_mode",
                "clear_action",
                "reduce_judder",
                "reduce_motion_blur",
            ),
        "Light & noise processing" to
            listOf(
                "active_led_zones",
                "black_detail",
                "gamma",
                "reduce_signal_noise",
                "reduce_block_noise",
            ),
    )
private const val calibration = "picture/color_calibration"
private const val tuner = "$calibration/color_tuner"
private val calibrationPaths =
    mapOf(
        "White balance" to "$tuner/11_point_balance",
        "Color tuner" to "$tuner/color_tuner_table",
        "Test patterns" to "$calibration/calibration_tests",
        "Calibration tables" to calibration,
    )
internal val basePages = listOf("Calibration", "Screen & inputs")

internal class PictureScreenModel(app: Application) : ScreenWorkerModel(app) {
    private val backend
        get() = RemoteBackend.get(getApplication())

    private var device = ""
    var page by mutableStateOf("Picture")
        private set

    var overview by mutableStateOf<PictureOverview?>(null)
        private set

    var context by mutableStateOf<PictureContext?>(null)
        private set

    var rows by mutableStateOf(emptyList<LocatedControl>())
        private set

    var links by mutableStateOf(emptyList<String>())
        private set

    var choices by mutableStateOf(emptyList<MenuEntry>())
        private set

    var geometry by mutableStateOf(emptyList<MenuEntry>())
        private set

    var selected by mutableStateOf("")
        private set

    var adjustment by mutableStateOf("")
        private set

    var draft by mutableStateOf<PictureDraft?>(null)
        private set

    var draftGroup by mutableStateOf(pictureGroups.keys.first())
        private set

    fun enter(id: String) {
        if (device != id) {
            draft = null
            device = id
        }
        go("Picture")
    }

    fun go(name: String) {
        page = name
        selected = ""
        adjustment = ""
        enterPage("$device/$name") { load() }
    }

    fun back(navigate: (String) -> Unit) {
        when (page) {
            "Picture" -> navigate("settings")
            "Adjust custom mode" -> go("New custom mode")
            in calibrationPaths -> go("Calibration")
            else -> go("Picture")
        }
    }

    private data class Fields(
        val context: PictureContext,
        val rows: List<LocatedControl>,
        val links: List<String> = emptyList(),
        val choices: List<MenuEntry> = emptyList(),
        val selected: String = "",
        val geometry: List<MenuEntry> = emptyList(),
        val adjustment: String = "",
    )

    fun load() {
        val id = device
        val name = page
        val group = draftGroup
        val pick = selected
        val size = adjustment
        rows = emptyList()
        links = emptyList()
        choices = emptyList()
        geometry = emptyList()
        context = null
        if (name == "Picture" || name == "New custom mode") {
            work({ backend.picture(id) { overview() } }) {
                overview = it
                if (name == "New custom mode" && draft == null) {
                    val mode =
                        it.items
                            .find { item -> item.name == "picture_mode" }
                            ?.value
                            .toString()
                            .removeSuffix("*")
                    draft =
                        PictureDraft(
                            "",
                            it.presets.find { preset -> preset.equals(mode, true) }.orEmpty(),
                            it.context,
                            emptyMap(),
                        )
                }
            }
            return
        }
        work({
            val current = backend.picture(id) { current() }
            fun menu(path: String) = backend.browse(id, "tv", path)
            fun located(path: String, items: List<MenuEntry>) =
                items
                    .filter {
                        it.kind in listOf(ControlKind.RANGE, ControlKind.CHOICE, ControlKind.INFO)
                    }
                    .map { LocatedControl(path, it) }
            when (name) {
                in pictureGroups,
                "Adjust custom mode" -> {
                    val root = menu("picture")
                    val more = "picture/more_picture"
                    val all =
                        located("picture", root) +
                            if (root.any { it.path == more }) located(more, menu(more))
                            else emptyList()
                    val names =
                        pictureGroups.getValue(if (name == "Adjust custom mode") group else name)
                    Fields(
                        current,
                        names.mapNotNull { setting -> all.find { it.entry.name == setting } },
                    )
                }
                "Calibration" -> {
                    val root = menu(calibration)
                    val table =
                        if (root.any { it.name == "color_tuner" && it.enabled }) menu(tuner)
                        else emptyList()
                    val pages =
                        calibrationPaths
                            .filter { (label, path) ->
                                when (label) {
                                    "Calibration tables" ->
                                        root.any { it.name.startsWith("lut_selection_") }
                                    "Test patterns" -> root.any { it.path == path && it.enabled }
                                    else -> table.any { it.path == path && it.enabled }
                                }
                            }
                            .keys
                            .toList()
                    Fields(
                        current,
                        located(calibration, root.filter { it.kind == ControlKind.INFO }),
                        pages,
                    )
                }
                "White balance",
                "Color tuner" -> {
                    val path = calibrationPaths.getValue(name)
                    val options = menu(path).filter { it.kind == ControlKind.MENU }
                    val active = options.find { it.name == pick } ?: options.firstOrNull()
                    val folder = active?.path
                    Fields(
                        current,
                        if (folder != null && active.enabled) located(folder, menu(folder))
                        else emptyList(),
                        choices = options,
                        selected = active?.name.orEmpty(),
                    )
                }
                "Screen & inputs" -> {
                    val inputs = menu("devices")
                    val options =
                        inputs.filter { it.kind == ControlKind.MENU && it.name != "name_input" }
                    val input =
                        options.find { it.name == pick }
                            ?: options.find {
                                it.label ==
                                    inputs.find { entry -> entry.name == "current_input" }?.value
                            }
                            ?: options.firstOrNull()
                    val path = input?.path
                    val items = path?.let(::menu).orEmpty()
                    val sizes =
                        items.filter {
                            it.name in listOf("picture_size", "picture_position") && it.enabled
                        }
                    val geo = sizes.find { it.name == size } ?: sizes.firstOrNull()
                    val rows =
                        located("system", menu("system").filter { it.name == "aspect_ratio" }) +
                            located(path.orEmpty(), items.filter { it.name == "hdmi_color" }) +
                            (geo?.path?.let { located(it, menu(it)) } ?: emptyList())
                    Fields(
                        current,
                        rows,
                        choices = options,
                        selected = input?.name.orEmpty(),
                        geometry = sizes,
                        adjustment = geo?.name.orEmpty(),
                    )
                }
                else -> {
                    val path = calibrationPaths.getValue(name)
                    Fields(
                        current,
                        located(
                            path,
                            menu(path).filter {
                                name != "Calibration tables" || it.name.startsWith("lut_selection_")
                            },
                        ),
                    )
                }
            }
        }) {
            context = it.context
            rows = it.rows
            links = it.links
            choices = it.choices
            selected = it.selected
            geometry = it.geometry
            adjustment = it.adjustment
        }
    }

    fun pick(name: String, isGeometry: Boolean) {
        if (isGeometry) adjustment = name
        else {
            selected = name
            adjustment = ""
        }
        load()
    }

    fun selectMode(name: String) {
        val id = device
        work({ backend.picture(id, true) { select(name) } }) { load() }
    }

    fun modeAction(name: String) {
        val id = device
        val token = overview?.context ?: return
        work({
            backend.picture(id, true) {
                require(overview().context == token) {
                    "The active picture mode or input changed. Check the current selection and try again."
                }
                action(name)
            }
        }) {
            load()
        }
    }

    fun edit(form: PictureDraft) {
        draft = form
    }

    fun discard() {
        draft = null
        go("Picture")
    }

    fun startEditing() {
        val form = draft ?: return
        val names = overview?.items?.find { it.name == "picture_mode" }?.choices.orEmpty()
        val name = form.name.trim()
        if (!printableName(name) || name.endsWith("*")) {
            status = "Enter a name without a trailing *."
            return
        }
        if (names.any { it.toString().removeSuffix("*").equals(name, true) }) {
            status = "A mode already has this name."
            return
        }
        edit(form.copy(name = name))
        go("Adjust custom mode")
    }

    fun group(name: String) {
        draftGroup = name
        load()
    }

    fun set(item: LocatedControl, value: String) {
        val form = draft
        if (page == "Adjust custom mode" && form != null) {
            val key = item.folder + "/" + item.entry.name
            edit(
                form.copy(
                    changes =
                        if (value.isEmpty()) form.changes - key else form.changes + (key to value)
                )
            )
        } else {
            val id = device
            val token = context?.context ?: return
            work({ backend.change(id, "tv", item.folder, item.entry.name, value, token) }) {
                load()
            }
        }
    }

    fun save() {
        val id = device
        val form = draft ?: return
        work({ backend.picture(id, true) { create(form) } }) { discard() }
    }
}
