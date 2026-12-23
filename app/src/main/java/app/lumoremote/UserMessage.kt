/**
 * Maps failures to localizable, app-authored guidance. Domain code retains only resource IDs and
 * approved formatting arguments. The UI resolves them against the current Android resources. No I/O
 * or storage. Framework, parser and device exceptions can contain private request data.
 */
package app.lumoremote

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import java.io.IOException
import java.net.URISyntaxException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.contract
import org.json.JSONException

internal data class Guidance(@param:StringRes val id: Int, val arguments: List<Any> = emptyList()) {
    fun resolve(resources: Resources): String {
        if (arguments.isEmpty()) return resources.getString(id)
        val values = arguments.map { if (it is Guidance) it.resolve(resources) else it }
        return resources.getString(id, *values.toTypedArray())
    }
}

internal fun guidance(@StringRes id: Int, vararg values: Any) = Guidance(id, values.toList())

internal fun AndroidViewModel.display(value: Guidance) =
    value.resolve(getApplication<android.app.Application>().resources)

internal fun AndroidViewModel.uiString(@StringRes id: Int, vararg values: Any): String {
    val app = getApplication<android.app.Application>()
    return if (values.isEmpty()) app.getString(id) else app.getString(id, *values)
}

internal interface GuidedFailure {
    val reason: Guidance
}

private class InvalidInput(override val reason: Guidance) :
    IllegalArgumentException(), GuidedFailure

private class Unavailable(override val reason: Guidance) : IllegalStateException(), GuidedFailure

internal class ConnectionProblem(override val reason: Guidance, cause: Throwable? = null) :
    IOException(null, cause), GuidedFailure

@OptIn(ExperimentalContracts::class)
internal inline fun requireInput(condition: Boolean, reason: () -> Guidance) {
    contract { returns() implies condition }
    if (!condition) invalidInput(reason())
}

internal fun invalidInput(reason: Guidance): Nothing = throw InvalidInput(reason)

internal fun unavailable(reason: Guidance): Nothing = throw Unavailable(reason)

internal fun Throwable.userMessage(): Guidance =
    when (this) {
        is UnreadableRemotes -> Guidance(R.string.saved_remotes_unreadable)
        is GuidedFailure -> reason
        is SecurityException -> Guidance(R.string.check_nearby_access)
        is RemoteException ->
            when {
                needsPairing -> Guidance(R.string.issue_pair_again)
                result == "INVALID_PARAMETER" -> Guidance(R.string.issue_choice_rejected)
                result == "BUSY" || result == "BLOCKED" -> Guidance(R.string.issue_device_busy)
                result == "UNANSWERED" -> Guidance(R.string.samsung_not_let_in)
                else -> Guidance(R.string.issue_device_declined)
            }
        is CertificateException,
        is SSLException -> Guidance(R.string.secure_connection_failed)
        is URISyntaxException -> Guidance(R.string.issue_web_address)
        is IOException -> Guidance(R.string.no_device_response)
        is JSONException,
        is NoSuchElementException,
        is IndexOutOfBoundsException,
        is ClassCastException -> Guidance(R.string.unexpected_device_reply)
        else -> Guidance(R.string.action_failed)
    }

internal inline fun <T : Any> requireInputValue(value: T?, reason: () -> Guidance): T =
    value ?: invalidInput(reason())

internal inline fun checkDevice(condition: Boolean, reason: () -> Guidance) {
    if (!condition) unavailable(reason())
}
