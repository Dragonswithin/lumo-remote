/**
 * Shares firmware range and name rules between editors and device adapters. Pure value checks
 * return field guidance for invalid input. They never read or change a device or saved file.
 */
package app.lumoremote

import kotlin.math.roundToLong

internal data class SettingRange(val low: Int, val high: Int, val step: Int) {
    fun accepts(number: Int) =
        step > 0 && number in low..high && (number.toLong() - low) % step == 0L

    val lastIndex: Long
        get() = if (step <= 0) 0 else ((high.toLong() - low) / step).coerceAtLeast(0)

    fun at(index: Long) = (low + index.coerceIn(0, lastIndex) * step).toInt()

    fun nearest(value: Float) = at(((value.toDouble() - low) / step).roundToLong())

    fun error(value: String): Guidance? {
        val number = value.toIntOrNull() ?: return Guidance(R.string.issue_whole_number)
        if (step <= 0 || low > high) return Guidance(R.string.issue_missing_range)
        if (number !in low..high) return guidance(R.string.enter_value_in_range, low, high)
        if (!accepts(number)) return guidance(R.string.enter_step_from, step, low)
        return null
    }
}

internal fun MenuEntry.range(): SettingRange? {
    if (kind != ControlKind.RANGE) return null
    return SettingRange(min ?: return null, max ?: return null, step ?: return null)
}

internal fun pictureNameError(raw: String, existing: List<String>): Guidance? {
    val name = raw.trim()
    return when {
        name.isBlank() -> Guidance(R.string.issue_mode_name_required)
        name.codePointCount(0, name.length) > 24 -> Guidance(R.string.issue_name_length)
        !printableName(name) -> Guidance(R.string.issue_visible_spaces)
        name.endsWith("*") -> Guidance(R.string.issue_mode_name_suffix)
        existing.any { it.removeSuffix("*").equals(name, true) } ->
            Guidance(R.string.issue_mode_name_taken)
        else -> null
    }
}

internal fun MenuEntry.inputError(input: String): Guidance? {
    if (!enabled || fixed) return Guidance(R.string.issue_read_only)
    return when (kind) {
        ControlKind.RANGE -> {
            val bounds = range() ?: return Guidance(R.string.issue_missing_range)
            bounds.error(input)
        }
        ControlKind.CHOICE -> if (input in choices) null else Guidance(R.string.issue_select_value)
        ControlKind.TEXT ->
            if (allowEmpty && input.isEmpty() || printableName(input.trim())) null
            else Guidance(R.string.issue_input_name)
        ControlKind.ACTION ->
            when {
                typed != null && input != typed -> guidance(R.string.issue_confirm_text, typed)
                named != null -> pictureNameError(input, emptyList())
                else -> null
            }
        else -> Guidance(R.string.issue_read_only)
    }
}

internal fun settingLabel(name: String, firmware: String): String {
    val label = firmware.trim()
    if (label.isNotEmpty() && label != name && !label.contains('_')) return label
    return name.replace('_', ' ').replaceFirstChar(Char::uppercase)
}
