/**
 * Shows and changes whether phone assistants can use Lumo. Android owns the saved state of every
 * AssistantFunction, so this model keeps only the last answer and never writes a preference. Calls
 * and answers use the main thread and return at once. If Android can't report or change a function,
 * the switch is unavailable or shows what Android last confirmed, with a message.
 */
package app.lumoremote

import android.app.Application
import android.app.appfunctions.AppFunctionManager
import android.os.OutcomeReceiver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel

/** Collects one answer per function, then reports once. A failed answer counts as null. */
internal class AssistantAnswers<T>(private var waiting: Int, private val done: (List<T?>) -> Unit) {
    private val answers = mutableListOf<T?>()

    fun receiver() = object : OutcomeReceiver<T, Exception> {
        override fun onResult(result: T) = add(result)

        override fun onError(error: Exception) = add(null)
    }

    private fun add(answer: T?) {
        answers += answer
        if (--waiting == 0) done(answers)
    }
}

internal class AssistantModel(app: Application) : AndroidViewModel(app) {
    private val manager = app.getSystemService(AppFunctionManager::class.java)
    private val main = app.mainExecutor

    /** Null until Android reports every function. */
    var enabled by mutableStateOf<Boolean?>(null)
        private set

    var failed by mutableStateOf(false)
        private set

    fun refresh() = read { enabled = it }

    fun allow(wanted: Boolean) {
        val functions = manager ?: return
        val state = if (wanted) AppFunctionManager.APP_FUNCTION_STATE_ENABLED
            else AppFunctionManager.APP_FUNCTION_STATE_DISABLED
        failed = false
        enabled = null
        // Success has no value, so the result is read back instead of assumed.
        val answers = AssistantAnswers<Void>(AssistantFunction.entries.size) {
            read {
                enabled = it
                failed = it != wanted
            }
        }
        AssistantFunction.entries.forEach { functions.setAppFunctionEnabled(it.id, state, main, answers.receiver()) }
    }

    /** A mixed result counts as on, so the switch can always turn everything off. */
    private fun read(show: (Boolean?) -> Unit) {
        val functions = manager ?: return show(null)
        val answers = AssistantAnswers<Boolean>(AssistantFunction.entries.size) { states ->
            show(if (null in states) null else true in states)
        }
        AssistantFunction.entries.forEach { functions.isAppFunctionEnabled(it.id, main, answers.receiver()) }
    }
}

@Composable
internal fun AssistantSwitch(model: AssistantModel = viewModel()) {
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    PreferenceSwitch(
        stringResource(R.string.assistant_access),
        stringResource(R.string.assistant_access_detail),
        model.enabled == true,
        model.enabled != null,
        model::allow,
    )
    if (model.failed) StatusMessage(stringResource(R.string.assistant_access_failed))
}
