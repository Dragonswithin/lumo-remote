/**
 * Presents manual feedback, a one-time inline TV question and the exact report preview. Compose
 * runs on the UI thread. The ViewModels validate edits and save question progress. The host handles
 * email and clipboard requests. Errors keep the user's draft available in memory.
 */
package app.lumoremote

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal val LocalFeedback = staticCompositionLocalOf<() -> Unit> { error("Missing feedback host") }

@Composable
internal fun FeedbackLink() {
    SettingsLink(
        stringResource(R.string.feedback_title),
        LocalFeedback.current,
        detail = stringResource(R.string.feedback_link),
    )
}

@Composable
internal fun FeedbackQuestion(number: String, model: DeviceRemoteModel) {
    val open = LocalFeedback.current
    val close = stringResource(R.string.feedback_hide, number)
    // Layout bounds alone would count a question hidden behind the guide or feedback editor.
    val watch = if (LocalWindowInfo.current.isWindowFocused)
        Modifier.onVisibilityChanged(minDurationMs = 800L, minFractionVisible = .6f) {
            if (it) model.markFeedbackShown(number)
        }
    else Modifier
    Row(
        Modifier.fillMaxWidth()
            .clip(keyShape)
            .background(panelFill)
            .border(1.dp, litInk, keyShape)
            .then(watch),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp).focusRing().clickable(role = Role.Button) {
                model.dismissFeedback(number)
                open()
            }.padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RemoteIcon(R.drawable.remote_feedback, litInk)
            Text(
                stringResource(R.string.feedback_prompt, number),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                color = litInk,
            )
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            RemoteIcon(R.drawable.remote_chevron, litInk, 16.dp, if (rtl) -90f else 90f)
        }
        IconButton(
            onClick = { model.dismissFeedback(number) },
            modifier = Modifier.size(48.dp).semantics { contentDescription = close },
        ) {
            RemoteIcon(R.drawable.remote_close, MaterialTheme.colorScheme.onSurfaceVariant, 20.dp)
        }
    }
}

@Composable
internal fun FeedbackDialog(
    model: FeedbackModel,
    email: (FeedbackReport) -> Boolean,
    copy: (FeedbackReport) -> Boolean,
    shared: (String) -> Unit,
) {
    val draft = model.draft ?: return
    val preview = model.report
    val back = if (preview != null) model::edit else model::close
    Dialog(
        onDismissRequest = back,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        val title = if (preview == null) R.string.feedback_title else R.string.feedback_preview
        NativeSettingsPage(
            stringResource(title),
            back = back,
            backLabel = stringResource(if (preview == null) R.string.close else R.string.feedback_title),
        ) {
            if (preview == null) FeedbackEditor(draft, model)
            else {
                Text(stringResource(R.string.feedback_to, SUPPORT_EMAIL), fontWeight = FontWeight.SemiBold)
                SettingsNote(stringResource(R.string.feedback_preview_help))
                SettingsPanel {
                    Text(preview.subject, fontWeight = FontWeight.Bold, color = litInk)
                    HorizontalDivider()
                    Text(preview.body)
                }
                model.message?.let { StatusMessage(stringResource(it)) }
                Button(
                    onClick = { model.share(preview, false, email, shared) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.feedback_email)) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsButton(
                        stringResource(R.string.feedback_copy),
                        { model.share(preview, true, copy, shared) },
                        Modifier.weight(1f),
                    )
                    SettingsButton(stringResource(R.string.feedback_edit), model::edit, Modifier.weight(1f))
                }
                TextButton(model::close, Modifier.fillMaxWidth()) { Text(stringResource(R.string.close)) }
            }
        }
    }
}

@Composable
private fun FeedbackEditor(draft: FeedbackDraft, model: FeedbackModel) {
    val tv = stringResource(R.string.feedback_tv)
    val general = stringResource(R.string.feedback_general)
    SettingsChoices(listOf(tv, general), if (draft.tv) tv else general, true) {
        model.change(draft.copy(tv = it == tv))
    }
    if (draft.tv) {
        Text(
            stringResource(R.string.feedback_question),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
        )
        SettingsNote(stringResource(R.string.feedback_reason))
        OutlinedTextField(
            value = draft.model,
            onValueChange = { model.change(draft.copy(model = it)) },
            label = { Text(stringResource(R.string.feedback_model)) },
            modifier = Modifier.fillMaxWidth(),
            isError = model.message == R.string.feedback_invalid_model,
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
        )
        if (draft.context.model == null) SettingsNote(stringResource(R.string.feedback_model_help))
        val choices = TvResult.entries.associateBy { stringResource(it.title) }
        SettingsChoices(choices.keys.toList(), draft.result?.let { stringResource(it.title) }, true) {
            model.change(draft.copy(result = choices.getValue(it)))
        }
    }
    OutlinedTextField(
        value = draft.note,
        onValueChange = { model.change(draft.copy(note = it)) },
        label = { Text(stringResource(if (draft.tv) R.string.feedback_note_optional else R.string.feedback_note)) },
        placeholder = {
            Text(stringResource(if (draft.tv) R.string.feedback_controls else R.string.feedback_idea))
        },
        modifier = Modifier.fillMaxWidth(),
        minLines = 2,
        maxLines = 5,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        supportingText = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.feedback_privacy), Modifier.weight(1f))
                Text(stringResource(R.string.feedback_length, draft.note.length, FEEDBACK_LIMIT))
            }
        },
    )
    PreferenceSwitch(
        stringResource(R.string.feedback_include_log),
        stringResource(
            if (draft.context.includesChecks(draft.number)) R.string.feedback_log_detail
            else R.string.feedback_log_local,
        ),
        draft.includeLog,
        true,
    ) { model.change(draft.copy(includeLog = it)) }
    model.message?.let { StatusMessage(stringResource(it)) }
    Button(model::review, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.feedback_review))
    }
}
