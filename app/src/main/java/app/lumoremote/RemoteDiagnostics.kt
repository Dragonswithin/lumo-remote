/**
 * Keeps one fixed result per operation in memory on the UI thread. Scope changes clear results.
 * Only the enums can enter a diagnostic log. No raw replies, key names, times, exceptions or
 * device identifiers are written to a log or file. No I/O. Unrecognized failures become Failed.
 */
package app.lumoremote

import java.io.IOException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.util.EnumMap
import javax.net.ssl.SSLException
import org.json.JSONException

internal enum class RemoteCheck(val label: String) {
    DISCOVERY("TV discovery"),
    PIN_REQUEST("Pairing request"),
    PAIRING("TV pairing"),
    POWER_READ("Power status"),
    INPUTS("Input status"),
    AUDIO_READ("Volume status"),
    KEYS("Remote controls"),
    POWER("Power control"),
    VOLUME("Volume control"),
    INPUT("Input selection"),
    SCREEN("Screen control"),
    APP("TV app launch"),
}

internal enum class CheckResult(val label: String) {
    OK("OK"),
    UNCONFIRMED("Unconfirmed"),
    TIMEOUT("Timed out"),
    ACCESS("Permission denied"),
    CONNECTION("Connection failed"),
    TRUST("Secure connection failed"),
    REJECTED("Device refused request"),
    INVALID("Unexpected reply"),
    FAILED("Failed"),
}

internal fun checkFailure(error: Throwable) = when (error) {
    is SecurityException -> CheckResult.ACCESS
    is CertificateException, is SSLException -> CheckResult.TRUST
    is SocketTimeoutException -> CheckResult.TIMEOUT
    is RemoteException -> CheckResult.REJECTED
    is IOException -> CheckResult.CONNECTION
    is JSONException -> CheckResult.INVALID
    else -> CheckResult.FAILED
}

internal class RemoteDiagnostics {
    private val results = EnumMap<RemoteCheck, CheckResult>(RemoteCheck::class.java)
    private var selected: String? = null

    fun select(target: String) {
        if (selected != target) results.clear()
        selected = target
    }

    fun record(check: RemoteCheck, confirmed: Boolean = true) {
        results[check] = if (confirmed) CheckResult.OK else CheckResult.UNCONFIRMED
    }

    fun failed(check: RemoteCheck, error: Throwable) {
        results[check] = checkFailure(error)
    }

    fun snapshot(target: String? = null): Map<RemoteCheck, CheckResult> =
        if (target != selected) emptyMap() else results.toMap()
}
