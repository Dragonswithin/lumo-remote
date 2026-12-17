/**
 * Tracks one approved app share across activity changes in memory. Main-thread updates invalidate
 * worker reads immediately. A stale result cannot revive a stopped session or replace its target.
 * No projection grants, frames, package names or TV details beyond the local ID are retained.
 */
package app.lumoremote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal fun RemoteDevice?.allowsAppCast(target: String): Boolean =
    target.isNotBlank() && target != "all" && this?.id == target && appsAllowed

internal class AppCastSession(val target: String, val ticket: Int) {
    @Volatile var active = true
        internal set
    var receiving by mutableStateOf(false)
        internal set
}

internal class AppCastState {
    private var next = 0
    var session by mutableStateOf<AppCastSession?>(null)
        private set
    var problem by mutableStateOf<Guidance?>(null)

    fun begin(target: String): AppCastSession? {
        if (target.isBlank() || target == "all" || session != null) return null
        problem = null
        return AppCastSession(target, ++next).also { session = it }
    }

    fun connected(request: AppCastSession) {
        if (request === session) request.receiving = true
    }

    fun finish(request: AppCastSession, reason: Guidance? = null) {
        if (request !== session) return
        request.active = false
        session = null
        problem = reason
    }
}
