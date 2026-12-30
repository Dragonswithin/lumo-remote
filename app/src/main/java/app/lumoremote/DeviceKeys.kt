/**
 * Validates SmartCast keys and printable TV edits, then sends bounded batches on a device worker.
 * No persistence or retries. A batch failure reports how many characters never reached dispatch.
 */
package app.lumoremote

import org.json.JSONArray

internal val groupKeys = setOf("volume-up", "volume-down", "power-on", "power-off")

internal const val KEY_COMMAND = "/key_command/"

internal const val MAX_TYPED_CHARS = 200

/** The failed batch may already have been applied. No characters are kept in the exception. */
internal class InterruptedTyping(val remaining: Int, cause: Exception) : Exception(null, cause)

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
    var remaining = codes.size
    for (batch in codes.chunked(16)) {
        remaining -= batch.size
        try {
            presses(batch)
        } catch (error: Exception) {
            // Backspaces precede all text. Never queue uncertain deletes for another attempt.
            throw InterruptedTyping(minOf(text.length, remaining), error)
        }
    }
}
