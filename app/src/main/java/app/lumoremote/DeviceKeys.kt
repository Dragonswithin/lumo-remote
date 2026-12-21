/**
 * Validates SmartCast keys and printable TV edits, then sends bounded batches on a device worker.
 * No persistence or retries. Validation and transport failures propagate to the calling model.
 */
package app.lumoremote

import org.json.JSONArray

internal val groupKeys = setOf("volume-up", "volume-down", "power-on", "power-off")

internal const val KEY_COMMAND = "/key_command/"

internal const val MAX_TYPED_CHARS = 200

internal fun Device.presses(keys: List<Pair<Int, Int>>) {
    put(
        KEY_COMMAND,
        json(
            "KEYLIST" to
                JSONArray(
                    keys.map { (set, code) ->
                        json("CODESET" to set, "CODE" to code, "ACTION" to "KEYPRESS")
                    }
                )
        ),
    )
}

internal fun Device.key(key: String, kind: String) {
    requireInput(kind == "tv" || key in groupKeys) { Guidance(R.string.issue_unknown_soundbar_key) }
    presses(listOf(TvKey.codes(key)))
}

internal fun typingError(text: String) =
    when {
        text.length > MAX_TYPED_CHARS -> Guidance(R.string.typing_length)
        text.any { it.code !in 32..126 } -> Guidance(R.string.typing_characters)
        else -> null
    }

internal fun Device.type(text: String, back: Int = 0) {
    typingError(text)?.let(::invalidInput)
    requireInput(back in 0..MAX_TYPED_CHARS) { Guidance(R.string.issue_backspace_count) }
    val codes = List(back) { 0 to 8 } + text.map { 0 to it.code }
    requireInput(codes.isNotEmpty()) { Guidance(R.string.issue_empty_text) }
    codes.chunked(16).forEach(::presses)
}
