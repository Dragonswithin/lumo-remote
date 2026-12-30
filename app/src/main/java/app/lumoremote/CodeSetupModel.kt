/**
 * Runs Scan Code: what the camera found, whether to pair a known TV again, and one [CodePairing]
 * at a time on the setup worker. State changes on main. The number and the pairing live only in
 * memory. Leaving the page or the app ends the attempt and closes the question on the TV. A pairing
 * that the TV has confirmed is saved even if the page closed meanwhile.
 */
package app.lumoremote

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The TV offers this by showing its code. The phone needs the build switch, a camera and LE. */
@ChecksSdkIntAtLeast(api = BLUETOOTH_MIN_API)
internal fun Context.canScanCode(): Boolean =
    Build.VERSION.SDK_INT >= BLUETOOTH_MIN_API && BuildConfig.CODE_SETUP &&
        packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) &&
        packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)

internal sealed interface CodeStage {
    data object Scanning : CodeStage

    /** This phone already controls the TV that shows the code. */
    data class Known(val label: String) : CodeStage

    data object Connecting : CodeStage

    data class Asking(val number: String) : CodeStage

    /** Allowed on the TV. The pairing now completes even if the viewer leaves. */
    data object Finishing : CodeStage

    data class Stopped(val reason: String) : CodeStage
}

internal class CodeSetupModel(app: Application) : ScreenWorkerModel(app, RemoteWorker.SETUP.executor) {
    private val backend
        get() = RemoteBackend.get(getApplication())
    private val main = Handler(Looper.getMainLooper())

    var stage by mutableStateOf<CodeStage>(CodeStage.Scanning)
        private set

    /** Why the last code did not count, while the camera stays open. */
    var hint by mutableStateOf("")
        private set

    private var code: SetupCode? = null
    private var pairing: CodePairing? = null
    private val clearHint = Runnable { hint = "" }

    fun enter() = enterPage("code") {}

    /** Called on the camera thread for every frame with a code. Only the first Lumo code counts. */
    fun found(scanned: ScannedCode) {
        main.post {
            if (!attached || stage != CodeStage.Scanning || busy) return@post
            when (scanned) {
                ScannedCode.Other -> {
                    hint = uiString(R.string.code_other)
                    main.removeCallbacks(clearHint)
                    main.postDelayed(clearHint, HINT_MS)
                }
                ScannedCode.Newer -> stop(uiString(R.string.code_newer))
                is ScannedCode.Lumo -> {
                    code = scanned.code
                    work({ backend.codeTv(scanned.code) }, ::failed) { known ->
                        if (known != null) stage = CodeStage.Known(known.model) else connect()
                    }
                }
            }
        }
    }

    fun cameraFailed() {
        main.post { if (attached && stage == CodeStage.Scanning) stop(uiString(R.string.code_camera_failed)) }
    }

    /** Starts the exchange with the scanned TV, after the viewer agreed to replace a known pairing. */
    fun connect() {
        val scanned = code ?: return
        if (Build.VERSION.SDK_INT < BLUETOOTH_MIN_API || busy) return
        stage = CodeStage.Connecting
        val active = operationActive()
        work(
            {
                val attempt = backend.codePairing(scanned)
                main.post { if (active()) pairing = attempt else attempt.cancel() }
                attempt.run(
                    { number -> main.post { if (active()) stage = CodeStage.Asking(number) } },
                    { main.post { if (active()) stage = CodeStage.Finishing } },
                ) { tv -> backend.saveCodeTv(scanned, tv) }
            },
            ::failed,
        ) {
            code = null
            pairing = null
            saved = it
        }
    }

    /** The finished pairing, for the wizard's last page. */
    var saved by mutableStateOf<DeviceRoster?>(null)
        private set

    fun scanAgain() {
        if (busy) return
        clearDraft()
    }

    /** Android stops the camera in the background, and an unattended question should not stay open. */
    fun interrupt() {
        if (stage != CodeStage.Connecting && stage !is CodeStage.Asking) return
        leave()
        enter()
        stop(uiString(R.string.code_lost))
    }

    private fun failed(error: Throwable) = stop(display(error.userMessage()))

    private fun stop(reason: String) {
        code = null
        pairing = null
        hint = ""
        stage = CodeStage.Stopped(reason)
    }

    override fun clearDraft() {
        pairing?.cancel()
        pairing = null
        code = null
        saved = null
        hint = ""
        main.removeCallbacks(clearHint)
        stage = CodeStage.Scanning
    }

    private companion object {
        const val HINT_MS = 3_000L
    }
}
