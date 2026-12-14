/**
 * Adds masked accessibility text to secure Compose fields. Runs on the UI thread, retaining only
 * the number of obscured characters. The underlying secure editor handles input and errors. No I/O,
 * saving or replacement of focus, paste or editing actions.
 */
package app.lumoremote

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.inputText
import androidx.compose.ui.semantics.isSensitiveData
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString

// A visually hidden OutlinedSecureTextField can still publish the raw editor value to Android.
internal fun Modifier.maskCredential(field: TextFieldState) = semantics {
    val mask = AnnotatedString("•".repeat(field.text.length))
    editableText = mask
    inputText = mask
    password()
    isSensitiveData = true
}
