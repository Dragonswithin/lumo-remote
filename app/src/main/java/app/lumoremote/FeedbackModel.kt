/**
 * Owns a single feedback editor and freezes its validated preview on the UI thread. A rotation
 * keeps the draft in memory. Closing it discards the text. No saved state, file or network access.
 * Missing email or clipboard handlers leave the preview open for recovery.
 */
package app.lumoremote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel

internal class FeedbackModel : ViewModel() {
    var draft by mutableStateOf<FeedbackDraft?>(null)
        private set
    var report by mutableStateOf<FeedbackReport?>(null)
        private set
    var message by mutableStateOf<Int?>(null)
        private set

    fun open(context: FeedbackContext) {
        if (draft == null) draft = FeedbackDraft(context)
    }

    fun change(next: FeedbackDraft) {
        if (report != null || next.context !== draft?.context) return
        if (next.model.length > MODEL_LIMIT || next.note.length > FEEDBACK_LIMIT) {
            message = if (next.model.length > MODEL_LIMIT) R.string.feedback_invalid_model
                else R.string.feedback_too_long
            return
        }
        draft = next
        message = null
    }

    fun review() {
        val current = draft ?: return
        message = current.issue()
        if (message == null) report = current.preview()
    }

    fun edit() {
        report = null
        message = null
    }

    fun close() {
        edit()
        draft = null
    }

    fun share(
        preview: FeedbackReport,
        copy: Boolean,
        action: (FeedbackReport) -> Boolean,
        onShared: (String) -> Unit,
    ) {
        if (preview !== report) return
        val success = action(preview)
        message = when {
            copy && success -> R.string.feedback_copied
            copy -> R.string.feedback_copy_failed
            success -> R.string.feedback_draft_opened
            else -> R.string.feedback_email_missing
        }
        if (success) preview.model?.let(onShared)
    }
}
