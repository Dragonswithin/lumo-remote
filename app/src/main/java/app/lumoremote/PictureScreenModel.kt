/**
 * Reads firmware picture menus and holds one unfinished draft per selected TV in memory. Workers
 * recheck the original input and mode before writing. A failed save preserves the draft.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.*

internal val pictureGroups =
    linkedMapOf(
        R.string.label_brightness_and_contrast to
            listOf("auto_brightness_control", "backlight", "brightness", "contrast"),
        R.string.label_color_and_detail to
            listOf("color", "tint", "sharpness", "color_temperature", "color_space"),
        R.string.label_motion_and_gaming to
            listOf(
                "game_low_latency",
                "film_mode",
                "clear_action",
                "reduce_judder",
                "reduce_motion_blur",
            ),
        R.string.label_light_processing to
            listOf(
                "active_led_zones",
                "black_detail",
                "gamma",
                "reduce_signal_noise",
                "reduce_block_noise",
            ),
    )
private const val tuner = "$CALIBRATION/color_tuner"
private val calibrationPaths =
    mapOf(
        R.string.label_white_balance to "$tuner/11_point_balance",
        R.string.label_color_tuner to "$tuner/color_tuner_table",
        R.string.label_test_patterns to "$CALIBRATION/calibration_tests",
        R.string.label_calibration_tables to CALIBRATION,
    )
internal val basePages = listOf(R.string.label_calibration, R.string.label_screen_and_inputs)

internal class PictureScreenModel(app: Application) : SettingsEditorModel(app) {
    private val backend
        get() = RemoteBackend.get(getApplication())

    private var device = ""
    var page by mutableIntStateOf(R.string.label_picture)
        private set

    var overview by mutableStateOf<PictureOverview?>(null)
        private set

    var context by mutableStateOf<PictureContext?>(null)
        private set

    var rows by mutableStateOf(emptyList<LocatedControl>())
        private set

    var links by mutableStateOf(emptyList<Int>())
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

    var draftGroup by mutableIntStateOf(pictureGroups.keys.first())
        private set

    var draftIssue by mutableStateOf<Guidance?>(null)
        private set

    var savedNotice by mutableStateOf("")
        private set

    private var adjusted = false

    fun enter(id: String) {
        if (attached && device == id) {
            if (!busy) load()
            return
        }
        if (device != id) {
            draft = null
            adjusted = false
            draftIssue = null
            device = id
        }
        go(R.string.label_picture)
    }

    fun continueMode() {
        go(
            if (adjusted && draft != null) R.string.label_adjust_custom_mode
            else R.string.label_new_custom_mode
        )
    }

    fun go(@androidx.annotation.StringRes name: Int) {
        if (busy && page == R.string.label_adjust_custom_mode && checkingWrite) return
        savedNotice = ""
        page = name
        rows = emptyList()
        links = emptyList()
        choices = emptyList()
        geometry = emptyList()
        context = null
        selected = ""
        adjustment = ""
        enterPage("$device/$name") { load() }
    }

    fun back(navigate: (String) -> Unit) {
        when (page) {
            R.string.label_picture -> navigate("remote")
            R.string.label_adjust_custom_mode -> go(R.string.label_new_custom_mode)
            in calibrationPaths -> go(R.string.label_calibration)
            else -> go(R.string.label_picture)
        }
    }

    private data class Fields(
        val context: PictureContext,
        val rows: List<LocatedControl>,
        val links: List<Int> = emptyList(),
        val choices: List<MenuEntry> = emptyList(),
        val selected: String = "",
        val geometry: List<MenuEntry> = emptyList(),
        val adjustment: String = "",
    )

    fun load() {
        if (busy) return
        progress =
            if (checkingWrite) uiString(R.string.label_reading_picture)
            else uiString(R.string.label_reading_picture_settings)
        checkingWrite = false
        val original = context?.context
        val id = device
        val name = page
        val active = operationActive()
        val group = draftGroup
        val pick = selected
        val size = adjustment
        val newMode = draft?.name.takeIf { name == R.string.label_adjust_custom_mode }
        if (name == R.string.label_picture || name == R.string.label_new_custom_mode) {
            work({ backend.settings.picture(id, active) { overview() } }) {
                val prior = overview?.selection
                overview = it
                if (prior != null && prior != it.selection) editor.close()
                if (name == R.string.label_new_custom_mode && draft == null) {
                    val mode = it.selection.mode.orEmpty().removeSuffix("*")
                    draft =
                        PictureDraft(
                            "",
                            it.presets.find { preset -> preset.equals(mode, true) }.orEmpty(),
                            it.selection.context,
                            emptyMap(),
                        )
                }
            }
            return
        }
        work({
            val current = backend.settings.picture(id, active) { current() }
            fun menu(path: String) = backend.browse(id, "tv", path)
            fun located(path: String, items: List<MenuEntry>) =
                items
                    .filter {
                        it.kind in listOf(ControlKind.RANGE, ControlKind.CHOICE, ControlKind.INFO)
                    }
                    .map { LocatedControl(path, it) }
            fun guarded(row: LocatedControl) =
                if (row.entry.name != LOW_LATENCY) row
                else row.copy(entry = backend.settings.picture(id, active) { lockLowLatency(row.entry, newMode) })
            when (name) {
                in pictureGroups,
                R.string.label_adjust_custom_mode -> {
                    val root = menu("picture")
                    val all =
                        located("picture", root) +
                            if (root.any { it.path == MORE_PICTURE }) located(MORE_PICTURE, menu(MORE_PICTURE))
                            else emptyList()
                    val names =
                        pictureGroups.getValue(
                            if (name == R.string.label_adjust_custom_mode) group else name
                        )
                    Fields(
                        current,
                        names.mapNotNull { setting -> all.find { it.entry.name == setting } }.map(::guarded),
                    )
                }
                R.string.label_calibration -> {
                    val supported =
                        overview?.items?.any { it.path == CALIBRATION && it.enabled } == true
                    val root = if (supported) menu(CALIBRATION) else emptyList()
                    val table =
                        if (root.any { it.name == "color_tuner" && it.enabled }) menu(tuner)
                        else emptyList()
                    val pages =
                        calibrationPaths
                            .filter { (label, path) ->
                                when (label) {
                                    R.string.label_calibration_tables ->
                                        root.any { it.name.startsWith("lut_selection_") }
                                    R.string.label_test_patterns ->
                                        root.any { it.path == path && it.enabled }
                                    else -> table.any { it.path == path && it.enabled }
                                }
                            }
                            .keys
                            .toList()
                    Fields(
                        current,
                        root.filter {
                            it.kind == ControlKind.INFO && it.name !in setOf("picture_mode", "color_temperature") ||
                                it.name == RESET_TUNER && it.kind == ControlKind.ACTION
                        }.map { LocatedControl(CALIBRATION, it) },
                        pages,
                    )
                }
                R.string.label_white_balance,
                R.string.label_color_tuner -> {
                    val path = calibrationPaths.getValue(name)
                    val options = menu(path).filter { it.kind == ControlKind.MENU && it.enabled }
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
                R.string.label_screen_and_inputs -> {
                    val inputs = menu("devices")
                    val options =
                        inputs.filter {
                            it.kind == ControlKind.MENU && it.enabled && it.name != "name_input"
                        }
                    val input =
                        options.find { it.name == pick }
                            ?: options.find {
                                it.label ==
                                    inputs.find { entry -> entry.name == "current_input" }?.value
                            }
                            ?: options.find { it.label == current.inputName }
                            ?: options.firstOrNull()
                    val path = input?.path
                    val items = path?.let(::menu).orEmpty()
                    val sizes =
                        items.filter {
                            it.name in listOf("picture_size", "picture_position") && it.canOpen
                        }
                    val geo = sizes.find { it.name == size } ?: sizes.firstOrNull()
                    val rows =
                        (geo?.path?.let { located(it, menu(it)) } ?: emptyList()) +
                            located("system", menu("system").filter { it.name == "aspect_ratio" })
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
                                name != R.string.label_calibration_tables ||
                                    it.name.startsWith("lut_selection_")
                            },
                        ),
                    )
                }
            }
        }) {
            if (original != null && original != it.context.context) {
                editor.close()
                status = uiString(R.string.picture_changed)
            }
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
        if (busy || (if (isGeometry) geometry else choices).none { it.name == name && it.canOpen })
            return
        editor.close()
        if (isGeometry) adjustment = name
        else {
            selected = name
            adjustment = ""
        }
        load()
    }

    fun selectMode(name: String) {
        val control = overview?.items?.find { it.name == "picture_mode" } ?: return
        if (!canApply(control, name)) return
        checkingWrite = true
        progress = uiString(R.string.label_applying_picture_mode)
        val id = device
        val active = operationActive()
        work({ backend.settings.picture(id, active, true) { select(name) } }) { load() }
    }

    fun modeAction(name: String) {
        val id = device
        val confirmed = overview?.selection ?: return
        if (busy || overview?.tools?.none { it.name == name && it.enabled } != false) return
        checkingWrite = true
        progress = uiString(R.string.label_updating_picture_mode)
        val active = operationActive()
        work({ backend.settings.picture(id, active, true) { action(name, confirmed) } }) { load() }
    }

    fun resetTuner(row: LocatedControl) {
        val confirmed = context ?: return
        if (page != R.string.label_calibration || row !in rows || row.entry.name != RESET_TUNER ||
            row.entry.kind != ControlKind.ACTION || !canApply(row.entry, "")
        ) return
        val id = device
        progress = uiString(R.string.sending_action, titleOf(row.entry))
        checkingWrite = true
        val active = operationActive()
        work({ backend.settings.picture(id, active, true) { resetTuner(confirmed) } }) {
            savedNotice = uiString(R.string.tuner_reset_sent)
            load()
        }
    }

    fun edit(form: PictureDraft) {
        if (busy) return
        adjusted = false
        draftIssue = null
        draft = form.copy(name = form.name.take(128))
    }

    fun discard() {
        if (busy) return
        draft = null
        draftIssue = null
        adjusted = false
        go(R.string.label_picture)
    }

    private fun valid(form: PictureDraft): Boolean {
        val data = overview ?: return false
        val names = data.items.find { it.name == "picture_mode" }?.choices.orEmpty()
        draftIssue =
            pictureNameError(form.name, names)
                ?: if (data.presets.none { it.equals(form.base, true) })
                    Guidance(R.string.choose_starting_preset)
                else null
        return draftIssue == null
    }

    fun startEditing() {
        val form = draft ?: return
        if (!valid(form) || busy) return
        adjusted = true
        draft = form.copy(name = form.name.trim())
        go(R.string.label_adjust_custom_mode)
    }

    fun group(@androidx.annotation.StringRes name: Int) {
        if (busy || name !in pictureGroups) return
        draftGroup = name
        load()
    }

    fun set(item: LocatedControl, value: String) {
        val form = draft
        if (page == R.string.label_adjust_custom_mode && form != null) {
            if (busy || value.isNotEmpty() && !canApply(item.entry, value)) return
            val key = item.folder + "/" + item.entry.name
            draft =
                form.copy(
                    changes =
                        if (value.isEmpty()) form.changes - key else form.changes + (key to value)
                )
        } else {
            if (!canApply(item.entry, value)) return
            val id = device
            val token = context?.context ?: return
            val active = operationActive()
            writeSetting(
                item,
                { backend.settings.change(id, "tv", item.folder, item.entry.name, value, token, active) },
                ::load,
            )
        }
    }

    fun save() {
        val id = device
        val form = draft ?: return
        if (busy || !valid(form) || context?.context != form.context) return
        progress = uiString(R.string.mode_saving)
        checkingWrite = true
        val active = operationActive()
        work(
            { backend.settings.picture(id, active, true) { create(form) } },
            failed = { error ->
                if (error is ModeSaved) {
                    discard()
                    savedNotice = display(error.userMessage())
                } else status = display(error.userMessage())
            },
        ) {
            discard()
            savedNotice = uiString(R.string.mode_verified, it)
        }
    }
}
