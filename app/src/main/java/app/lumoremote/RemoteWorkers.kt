/**
 * Runs device work on independent queues and delivers results to the UI thread. Keys and typing
 * stay ordered during scans, launches and downloads. Closing a screen invalidates its pending
 * callbacks. This layer persists nothing and reports domain failures to the screen.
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
    LAUNCH(Executors.newSingleThreadExecutor()),
    SETUP(Executors.newSingleThreadExecutor()),
    VOLUME(Executors.newSingleThreadExecutor()),
    MUTATION(Executors.newSingleThreadExecutor()),
    READ(Executors.newFixedThreadPool(4)),
    CATALOG(Executors.newSingleThreadExecutor()),
    ARTWORK(Executors.newFixedThreadPool(3)),
}

internal abstract class RemoteScreenModel(app: Application) : AndroidViewModel(app) {
    protected val main = Handler(Looper.getMainLooper())
    private var generation = 0
    var message by mutableStateOf("")
        protected set

    protected fun <T> run(
        worker: RemoteWorker,
        action: RemoteBackend.() -> T,
        failed: (Throwable) -> Unit = { message = it.localizedMessage ?: "Remote unavailable." },
        receive: (T) -> Unit = {},
    ) {
        val ticket = generation
        worker.executor.execute {
            val result =
                try {
                    Result.success(RemoteBackend.get(getApplication()).action())
                } catch (error: Exception) {
                    Result.failure(error)
                }
            main.post { if (ticket == generation) result.fold(receive, failed) }
        }
    }

    fun dismiss() {
        message = ""
    }

    open fun leave() {
        generation++
        message = ""
        main.removeCallbacksAndMessages(null)
    }

    override fun onCleared() = leave()
}
