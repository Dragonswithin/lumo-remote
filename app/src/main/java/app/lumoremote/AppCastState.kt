/**
 * Tracks one approved app share across activity changes in memory, and says which Android versions
 * offer the feature. Sound consent belongs to this session alone. The panel and notification
 * share the same status. Main-thread updates invalidate worker reads immediately. A stale result cannot
 * revive a stopped session or replace its target. No projection grants, frames, package names or
 * TV details beyond the local ID are retained.
 */
package app.lumoremote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Android 17 added the picker that offers one app and nothing else. Earlier pickers also offer
 * the entire screen, or only that, so Cast an app stays hidden there.
 */
internal const val APP_CAST_API = 37

/** Callers pass the phone's API level, so the rule stays a plain function for JVM tests. */
internal fun appCastAvailable(api: Int) = api >= APP_CAST_API

internal fun RemoteDevice?.allowsAppCast(target: String): Boolean =
    target.isNotBlank() && target != "all" && this?.id == target && appsAllowed

internal class AppCastSession(val target: String, val ticket: Int, val withSound: Boolean) {
    @Volatile var active = true
        internal set
    var receiving by mutableStateOf(false)
        internal set
    internal var soundFailed by mutableStateOf(false)
    internal var sharingSound by mutableStateOf(false)

    val detail get() = when {
        soundFailed -> R.string.cast_app_sound_unavailable
        sharingSound -> R.string.cast_app_sound_active
        withSound -> R.string.cast_app_sound_connecting
        receiving -> R.string.cast_app_active
        else -> R.string.cast_app_connecting
    }
}

internal class AppCastState {
    private var next = 0
    var session by mutableStateOf<AppCastSession?>(null)
        private set
    var problem by mutableStateOf<Guidance?>(null)

    fun begin(target: String, withSound: Boolean = false): AppCastSession? {
        if (target.isBlank() || target == "all" || session != null) return null
        problem = null
        return AppCastSession(target, ++next, withSound).also { session = it }
    }

    fun connected(request: AppCastSession) {
        if (request === session) request.receiving = true
    }

    /** A failed capture cannot be re-enabled by a delayed callback or a later share. */
    fun sound(request: AppCastSession, available: Boolean): Boolean {
        if (request !== session || !request.withSound || request.soundFailed) return false
        request.soundFailed = !available
        request.sharingSound = available
        return true
    }

    fun finish(request: AppCastSession, reason: Guidance? = null) {
        if (request !== session) return
        request.active = false
        session = null
        problem = reason
    }
}
