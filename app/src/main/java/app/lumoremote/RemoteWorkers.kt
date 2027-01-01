/**
 * Runs device work on independent queues and delivers results to the UI thread. Keys and typing
 * stay ordered during scans, pointer movement, launches and downloads. Closing a screen invalidates its pending
 * callbacks and skips queued screen reads. Writes retain their own delivery rules. This layer
 * persists nothing and reports domain failures to the screen.
 */
package app.lumoremote

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

internal enum class RemoteWorker(val executor: ExecutorService) {
    KEY(Executors.newSingleThreadExecutor()),
    POINTER(Executors.newSingleThreadExecutor()),
    // Serialize opt-out, closing and the next selection. Probes always run on READ.
    BLUETOOTH(Executors.newSingleThreadExecutor()),
    GROUP(Executors.newSingleThreadExecutor()),
    LAUNCH(Executors.newSingleThreadExecutor()),
    CAST_CONTROL(Executors.newSingleThreadExecutor()),
    CAST_MEDIA(Executors.newSingleThreadExecutor()),
    CAST_AUDIO(Executors.newSingleThreadExecutor()),
    CAST_SOUNDTRACK(Executors.newSingleThreadExecutor()),
    BACKUPS(Executors.newSingleThreadExecutor()),
    SETUP(Executors.newSingleThreadExecutor()),
    VOLUME(Executors.newSingleThreadExecutor()),
    PLAYBACK(Executors.newSingleThreadExecutor()),
    LIBRARY(Executors.newSingleThreadExecutor()),
    MUTATION(Executors.newSingleThreadExecutor()),
    READ(Executors.newFixedThreadPool(4)),
    CATALOG(Executors.newSingleThreadExecutor()),
    ARTWORK(Executors.newFixedThreadPool(3)),
}

/** Capture on the main thread, before queuing work. Leaving and reopening never revives an old request. */
internal class RequestLifetime {
    @Volatile private var generation = 0

    fun capture(): () -> Boolean {
        val request = generation
        return { generation == request }
    }

    fun end() {
        generation++
    }
}

internal abstract class RemoteScreenModel(app: Application) : AndroidViewModel(app) {
    protected val main = Handler(Looper.getMainLooper())
    private val lifetime = RequestLifetime()

    protected fun operationActive() = lifetime.capture()
    var message by mutableStateOf("")
        protected set

    var launching by mutableStateOf<String?>(null)
        private set

    protected open fun showFailure(error: Throwable) {
        message = display(error.userMessage())
    }

    protected fun launchApp(
        target: String,
        id: String,
        name: String,
        refresh: () -> Unit = {},
        diagnostics: RemoteDiagnostics? = null,
        refused: () -> Unit = {},
        open: RemoteBackend.() -> Boolean = { launch(target, id) },
    ) {
        if (launching != null) return
        dismiss()
        launching = id
        run(
            RemoteWorker.LAUNCH,
            open,
            {
                val error = (it as? SavedLaunchRefused)?.reply ?: it
                diagnostics?.failed(RemoteCheck.APP, error)
                launching = null
                showFailure(error)
                if (it is SavedLaunchRefused) refused()
            },
        ) {
            diagnostics?.record(RemoteCheck.APP, it)
            launching = null
            if (!it) message = uiString(R.string.unconfirmed_launch, name)
            refresh()
        }
    }

    protected fun <T> run(
        worker: RemoteWorker,
        action: RemoteBackend.() -> T,
        failed: (Throwable) -> Unit = ::showFailure,
        receive: (T) -> Unit = {},
    ) {
        val active = operationActive()
        worker.executor.execute {
            if (worker == RemoteWorker.READ && !active()) return@execute
            val result =
                try {
                    Result.success(RemoteBackend.get(getApplication()).action())
                } catch (error: Exception) {
                    Result.failure(error)
                }
            main.post { if (active()) result.fold(receive, failed) }
        }
    }

    /** Reports a device linked to a Power button, for as long as the same remote stays open. */
    protected fun linkedPowerFailed(): (PairedDevice, Exception) -> Unit {
        val active = operationActive()
        return { device, error ->
            val label = if (device.kind == "tv") R.string.tv_volume_error else R.string.bar_volume_error
            main.post { if (active()) message = uiString(label, display(error.userMessage())) }
        }
    }

    fun dismiss() {
        message = ""
    }

    open fun leave() {
        lifetime.end()
        launching = null
        message = ""
        main.removeCallbacksAndMessages(null)
    }

    override fun onCleared() = leave()
}
