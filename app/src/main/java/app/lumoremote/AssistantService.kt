/**
 * Receives calls from a phone assistant through Android's AppFunctions. Only the system can bind
 * this service, and it refuses calls until AssistantModel enables the functions. Android delivers
 * each call on the main thread. The work moves to the function's RemoteWorker and always answers
 * the callback once. A call stops before its next device request once it is cancelled or passes
 * CALL_LIMIT_MS. Nothing is saved or logged, and failures carry only the app's own guidance text.
 */
package app.lumoremote

import android.app.appfunctions.AppFunctionException
import android.app.appfunctions.AppFunctionService
import android.app.appfunctions.ExecuteAppFunctionRequest
import android.app.appfunctions.ExecuteAppFunctionResponse
import android.app.appsearch.GenericDocument
import android.content.pm.SigningInfo
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import android.os.SystemClock
import java.util.concurrent.CancellationException

/** Some phones freeze Lumo in the middle of a call. What is left must not run when it wakes much later. */
private const val CALL_LIMIT_MS = 20_000L

internal fun callWindow(clock: () -> Long, wanted: () -> Boolean): () -> Boolean {
    val end = clock() + CALL_LIMIT_MS
    return { wanted() && clock() < end }
}

class AssistantService : AppFunctionService() {
    override fun onExecuteFunction(
        request: ExecuteAppFunctionRequest,
        callingPackage: String,
        callingPackageSigningInfo: SigningInfo,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<ExecuteAppFunctionResponse, AppFunctionException>,
    ) {
        val function = AssistantFunction.entries.find { it.id == request.functionIdentifier }
        if (function == null) {
            callback.onError(AppFunctionException(AppFunctionException.ERROR_FUNCTION_NOT_FOUND, null))
            return
        }
        val app = applicationContext
        val argument = function.argument?.let(request.parameters::getPropertyString).orEmpty()
        val steps = request.parameters.getPropertyLong(ASSISTANT_STEPS)
        val active = callWindow(SystemClock::elapsedRealtime) { !cancellationSignal.isCanceled }
        function.worker.executor.execute {
            val result = runCatching {
                if (!active()) throw CancellationException()
                if (!app.localAccess()) unavailable(Guidance(R.string.check_nearby_access))
                RemoteBackend.get(app).assist(function, argument, steps, active).toString()
            }
            result.fold(
                { callback.onResult(response(it)) },
                { callback.onError(AppFunctionException(it.assistantCode(), it.userMessage().resolve(app.resources))) },
            )
        }
    }

    private fun response(text: String) =
        ExecuteAppFunctionResponse(
            GenericDocument.Builder<GenericDocument.Builder<*>>("", "", "")
                .setPropertyString(ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE, text)
                .build()
        )
}

internal fun Throwable.assistantCode() =
    when (this) {
        is CancellationException -> AppFunctionException.ERROR_CANCELLED
        is IllegalArgumentException -> AppFunctionException.ERROR_INVALID_ARGUMENT
        else -> AppFunctionException.ERROR_APP_UNKNOWN_ERROR
    }
