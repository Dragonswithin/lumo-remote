/**
 * Recognises model codes for voluntary TV reports and limits SmartCast questions to unconfirmed
 * models after three different days of control. Pure calculations on the caller's thread.
 * DeviceStore owns the local progress. Names and malformed records never qualify for a question.
 */
package app.lumoremote

import org.json.JSONObject

// Pairings can have a friendly name in place of a model. Never use that name as a report field.
private val vizioCode = Regex(
    """(?:OLED|PX|V4K|V(?:FD|HD|QM|QD|FQ|QP)|[DEMPV])[0-9]{2,3}[A-Z0-9]{0,3}-[A-Z]?[0-9]{1,4}"""
)
// A Samsung retail code has a market prefix, screen size, series and optional regional suffix.
// A family name alone (such as S90D) cannot identify the set. Keep the full code for review.
private val samsungCode = Regex(
    """(?:[UQ][AEN]|[GTK][QU])(?:[1-9][0-9]|1[0-2][0-9])""" +
        """(?:[ABCDHJKMNQRST]U|[EHJK][HS]|LS|QN|SF|[C-HJKMNPQRSTU])[0-9]{1,4}(?:[A-Z][A-Z0-9]{0,6})?"""
)
private val confirmedTvs = BuildConfig.CONFIRMED_TVS.split(',').toSet()

internal fun feedbackTvModel(value: String): String? {
    val code = normalizedTvModel(value) ?: return null
    if (vizioCode.matches(code)) return code
    if (value.trimStart().startsWith("VIZIO ", ignoreCase = true)) return null
    return code.removePrefix("SAMSUNG ").trimStart().takeIf(samsungCode::matches)
}

internal fun unconfirmedTvModel(value: String) =
    normalizedTvModel(value)?.takeIf(vizioCode::matches)?.takeUnless(confirmedTvs::contains)

internal const val TV_FEEDBACK = "tv_feedback"

@ConsistentCopyVisibility
internal data class TvFeedbackPrompt private constructor(
    private val days: Int = 0,
    private val lastDay: Long? = null,
    private val shown: Boolean = false,
) {
    val ready get() = days == REQUIRED_DAYS

    fun used(today: Long): TvFeedbackPrompt {
        if (shown || ready || lastDay != null && today <= lastDay) return this
        val next = days + 1
        return TvFeedbackPrompt(next, today.takeIf { next < REQUIRED_DAYS })
    }

    fun save(state: JSONObject, model: String) {
        val history = state.optJSONObject(TV_FEEDBACK) ?: JSONObject().also { state.put(TV_FEEDBACK, it) }
        val progress = if (shown) json("shown" to true) else json("days" to days)
        if (lastDay != null) progress.put("last_day", lastDay)
        history.put(model, progress)
    }

    companion object {
        private const val REQUIRED_DAYS = 3
        val seen = TvFeedbackPrompt(shown = true)

        fun read(state: JSONObject, model: String): TvFeedbackPrompt {
            if (!state.has(TV_FEEDBACK)) return TvFeedbackPrompt()
            val history = state.optJSONObject(TV_FEEDBACK) ?: return seen
            if (!history.has(model)) return TvFeedbackPrompt()
            val entry = history.optJSONObject(model) ?: return seen
            if (entry.has("shown")) return seen
            val days = entry.opt("days") as? Int ?: return seen
            if (days == REQUIRED_DAYS && !entry.has("last_day")) return TvFeedbackPrompt(days)
            if (days !in 1 until REQUIRED_DAYS) return seen
            val day = entry.opt("last_day") as? Number ?: return seen
            if (day !is Int && day !is Long) return seen
            return TvFeedbackPrompt(days, day.toLong())
        }
    }
}
