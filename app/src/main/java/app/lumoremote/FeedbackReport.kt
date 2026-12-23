/**
 * Builds the exact plain-text feedback preview from bounded user input and fixed diagnostic values.
 * Pure in-memory work on the caller's thread. Invalid drafts stay in the editor. No Android logs,
 * credentials, exception text, raw JSON, device addresses, network requests or persistence.
 */
package app.lumoremote

import androidx.annotation.StringRes

internal const val SUPPORT_EMAIL = "support@lumotv.org"
internal const val FEEDBACK_LIMIT = 800
internal const val MODEL_LIMIT = 24

internal enum class TvResult(@get:StringRes val title: Int, val reported: String) {
    WORKED(R.string.feedback_worked, "Worked"),
    PARTLY(R.string.feedback_partly, "Partly worked"),
    FAILED(R.string.feedback_failed, "Did not work"),
}

internal enum class FeedbackScope(val description: String) {
    TV("TV"),
    SOUNDBAR("Soundbar"),
    GROUP("Group"),
    SETUP("Setup"),
}

// Snapshot only the information that can appear in the report. Never hold a RemoteDevice here.
internal class FeedbackContext(
    val scope: FeedbackScope,
    val nearby: Boolean,
    val api: Int,
    val model: String? = null,
    val output: VolumeOutput? = null,
    val checks: Map<RemoteCheck, CheckResult> = emptyMap(),
) {
    fun includesChecks(forModel: String?) =
        forModel == null || forModel == model || scope == FeedbackScope.SETUP && model == null

    fun log(forModel: String?): String = buildString {
        appendLine("Diagnostic log")
        appendLine("Lumo Remote ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})")
        appendLine("Android API $api")
        appendLine(
            when {
                api < LOCAL_ACCESS_API -> "Nearby devices permission not needed"
                nearby -> "Nearby devices permission granted"
                else -> "Nearby devices permission missing"
            }
        )
        // A manually entered model may belong to another TV. Do not attach the selected remote's results.
        if (!includesChecks(forModel)) return@buildString
        appendLine("Screen — ${scope.description}")
        val volume = when (output) {
            VolumeOutput.TV -> "TV"
            VolumeOutput.SOUNDBAR -> "Soundbar"
            VolumeOutput.BOTH -> "TV and soundbar"
            null -> null
        }
        if (volume != null) appendLine("Volume controls — $volume")
        for ((check, result) in checks) appendLine("${check.label} — ${result.label}")
    }.trimEnd()
}

// User notes are separate from the generated log. Catch common accidental pastes before preview.
private val privateNote = Regex(
    """@|://|\bwww\.|\b(?:\d{1,3}\.){3}\d{1,3}\b|(?:[0-9a-f]{0,4}:){2,}|""" +
        """(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}|""" +
        """\b(?:token|auth(?:[ _-]?token)?|password|passwd|api[ _-]?key|ssid|serial(?:\s*(?:no\.?|number))?)""" +
        """\s*(?:[:=#]|\bis\s+|\bwas\s+)|""" +
        """\b(?:pin|code)\D{0,8}\d{4}\b|\b\d{4}\b(?![ -]?(?:hz|p|pixels))|[a-z0-9_-]{24,}""",
    RegexOption.IGNORE_CASE,
)

internal class FeedbackReport(val subject: String, val body: String, val model: String?)

// Drafts and previews intentionally have no generated toString containing user text.
internal data class FeedbackDraft(
    val context: FeedbackContext,
    val tv: Boolean = context.scope == FeedbackScope.TV || context.scope == FeedbackScope.SETUP,
    val model: String = context.model.orEmpty(),
    val result: TvResult? = null,
    val note: String = "",
    val includeLog: Boolean = false,
) {
    override fun toString() = "FeedbackDraft"

    val number get() = if (tv && model.length <= MODEL_LIMIT) feedbackTvModel(model) else null

    private fun privateComment(): Boolean {
        if (note.any { (it.isISOControl() && it != '\n') || it.category == CharCategory.FORMAT }) return true
        // The reviewed model itself can end in four digits. Still check the rest of the comment for PINs.
        val text = number?.let { note.replace(it, " ", ignoreCase = true) } ?: note
        return privateNote.containsMatchIn(text)
    }

    fun issue(): Int? = when {
        tv && number == null -> R.string.feedback_invalid_model
        tv && result == null -> R.string.feedback_need_result
        !tv && note.isBlank() -> R.string.feedback_need_text
        note.length > FEEDBACK_LIMIT -> R.string.feedback_too_long
        privateComment() -> R.string.feedback_private_text
        else -> null
    }

    fun preview(): FeedbackReport? {
        if (issue() != null) return null
        val code = number
        val subject = if (code == null) "Lumo Remote feedback"
            else "Lumo Remote TV report · $code · ${checkNotNull(result).reported}"
        val sections = mutableListOf<String>()
        if (code != null) sections.add("TV model — $code\nResult — ${checkNotNull(result).reported}")
        if (note.isNotBlank()) sections.add(note.trim())
        if (includeLog) sections.add(context.log(code))
        return FeedbackReport(subject, sections.joinToString("\n\n"), code)
    }
}
