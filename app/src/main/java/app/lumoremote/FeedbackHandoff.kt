/**
 * Hands only the reviewed text to an email composer or the clipboard after a tap on the UI thread.
 * No direct sending, files, storage or network requests. If a handler is missing or access is
 * denied the caller keeps the preview available. The mail URI never carries the report.
 */
package app.lumoremote

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import androidx.core.net.toUri

internal fun Activity.composeFeedback(report: FeedbackReport): Boolean =
    try {
        val intent = Intent(Intent.ACTION_SENDTO, "mailto:$SUPPORT_EMAIL".toUri())
            .putExtra(Intent.EXTRA_SUBJECT, report.subject)
            .putExtra(Intent.EXTRA_TEXT, report.body)
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

internal fun Activity.copyFeedback(report: FeedbackReport): Boolean {
    val clipboard = getSystemService(ClipboardManager::class.java) ?: return false
    val clip = ClipData.newPlainText(getString(R.string.feedback_title), report.body)
    // Android 13 added the clipboard preview and this flag, which keeps the report out of it.
    if (Build.VERSION.SDK_INT >= 33) {
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    return try {
        clipboard.setPrimaryClip(clip)
        true
    } catch (_: SecurityException) {
        false
    }
}
