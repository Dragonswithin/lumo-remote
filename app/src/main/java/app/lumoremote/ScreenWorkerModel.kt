/**
 * Runs one settings screen's device operations on a serial worker. Results and errors are delivered
 * on the main thread only while the same screen is open. This class never persists UI state.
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

internal abstract class ScreenWorkerModel(app: Application, sharedWorker: ExecutorService? = null) :
    AndroidViewModel(app) {
    var busy by mutableStateOf(false)
        private set

    var status by mutableStateOf("")
        protected set

    private var page: String? = null
    protected val attached
        get() = page != null

    private var generation = 0
    private val ownedWorker =
        if (sharedWorker == null) Executors.newSingleThreadExecutor() else null
    private val worker = sharedWorker ?: requireNotNull(ownedWorker)
    private val main = Handler(Looper.getMainLooper())

    protected fun enterPage(id: String, load: () -> Unit) {
        if (page == id) return
        leave()
        page = id
        load()
    }

    fun leave() {
        if (page == null) return
        generation++
        page = null
        busy = false
        status = ""
        clearDraft()
    }

    protected open fun clearDraft() {}

    protected fun <T> work(
        action: () -> T,
        failed: (Throwable) -> Unit = { status = display(it.userMessage()) },
        receive: (T) -> Unit,
    ) {
        if (busy) return
        busy = true
        status = ""
        val request = generation
        worker.execute {
            val result =
                try {
                    Result.success(action())
                } catch (e: Exception) {
                    Result.failure(e)
                }
            main.post {
                if (request == generation) {
                    busy = false
                    result.fold(receive, failed)
                }
            }
        }
    }

    override fun onCleared() {
        leave()
        ownedWorker?.shutdownNow()
    }
}
