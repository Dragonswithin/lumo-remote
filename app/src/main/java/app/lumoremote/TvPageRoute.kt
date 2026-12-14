/**
 * Watches Android presentation displays on the main thread while the Cast screen is visible. Cast
 * started in Settings may leave the app's media route on local audio. Only an unambiguous external
 * display may host a page. No storage or network access. Errors leave setup available.
 */
package app.lumoremote

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION
import android.media.MediaRouter
import android.media.MediaRouter.ROUTE_TYPE_LIVE_VIDEO
import android.provider.Settings
import android.view.Display
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class TvPageRoute(private val activity: Activity) : DisplayManager.DisplayListener {
    private val manager = activity.getSystemService(DisplayManager::class.java)
    private val router = activity.getSystemService(MediaRouter::class.java)

    var output by mutableStateOf<Display?>(null)
        private set

    var name by mutableStateOf("")
        private set

    var unsupported by mutableStateOf(false)
        private set

    var settingsMissing by mutableStateOf(false)
        private set

    fun start() {
        manager?.registerDisplayListener(this, null)
        update()
    }

    fun stop() {
        manager?.unregisterDisplayListener(this)
        output = null
        name = ""
    }

    fun settings() {
        try {
            // Keep Settings out of the Lumo task offered in Android's single-app picker.
            activity.startActivity(
                Intent(Settings.ACTION_CAST_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: ActivityNotFoundException) {
            settingsMissing = true
        } catch (_: SecurityException) {
            settingsMissing = true
        }
    }

    private fun update() {
        val candidates =
            manager?.getDisplays(DISPLAY_CATEGORY_PRESENTATION).orEmpty().filter {
                it.isValid &&
                    it.displayId != Display.DEFAULT_DISPLAY &&
                    it.displayId != activity.window.decorView.display?.displayId &&
                    it.flags and Display.FLAG_PRIVATE == 0
            }
        val selected =
            router?.getSelectedRoute(ROUTE_TYPE_LIVE_VIDEO)?.takeIf { it.remoteVideo }?.presentationDisplay
        val next =
            candidates.singleOrNull { it.displayId == selected?.displayId }
                ?: candidates.singleOrNull()
        unsupported = candidates.isNotEmpty() && next == null
        name = next?.let { displayName(it) }.orEmpty()
        // Some Android releases return a new Display wrapper on each enumeration.
        if (output?.displayId != next?.displayId || output?.isValid == false) output = next
    }

    private fun displayName(display: Display): String {
        if (router != null) {
            for (index in 0 until router.routeCount) {
                val route = router.getRouteAt(index)
                if (route.remoteVideo && route.presentationDisplay?.displayId == display.displayId)
                    return route.name.toString()
            }
        }
        return display.name
    }

    // Android can assign the first presentation display to its local "Phone" route too.
    private val MediaRouter.RouteInfo.remoteVideo
        get() =
            this != router?.defaultRoute &&
                playbackType == MediaRouter.RouteInfo.PLAYBACK_TYPE_REMOTE &&
                supportedTypes and ROUTE_TYPE_LIVE_VIDEO != 0

    override fun onDisplayAdded(displayId: Int) = update()

    override fun onDisplayChanged(displayId: Int) = update()

    override fun onDisplayRemoved(displayId: Int) = update()
}
