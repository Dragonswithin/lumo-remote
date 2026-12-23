/**
 * Opens Android's single-app consent UI and shows the stop control or connection failure in Lumo.
 * All callbacks run on main. Only the pending TV ID survives activity recreation. A cancellation,
 * changed remote or unavailable picker starts no service. No app list or capture data is stored.
 * Android before 17 cannot limit its picker to one app, so nothing opens there.
 */
package app.lumoremote

import android.app.Activity
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

internal class AppCastPicker(
    private val activity: ComponentActivity,
    private val allowed: (String) -> Boolean,
) {
    var target: String? = null
    private val result = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val tv = target
        target = null
        val grant = it.data
        if (tv != null && it.resultCode == Activity.RESULT_OK && grant != null) {
            if (allowed(tv)) AppCastService.start(activity, tv, grant)
            else AppCastService.state.problem = Guidance(R.string.issue_remote_changed)
        }
    }

    fun open(tv: RemoteDevice) {
        if (Build.VERSION.SDK_INT < APP_CAST_API) return
        if (target != null || AppCastService.state.session != null || !allowed(tv.id)) return
        AppCastService.state.problem = null
        target = tv.id
        try {
            val config = MediaProjectionConfig.Builder()
                .setSourceEnabled(MediaProjectionConfig.PROJECTION_SOURCE_APP, true)
                .setInitiallySelectedSource(MediaProjectionConfig.PROJECTION_SOURCE_APP)
                .setSourceEnabled(MediaProjectionConfig.PROJECTION_SOURCE_DISPLAY, false)
                .setSourceEnabled(MediaProjectionConfig.PROJECTION_SOURCE_APP_CONTENT, false)
                .setAudioRequested(false)
                .setRequesterHint(activity.getString(R.string.cast_app_request, tv.model))
                .build()
            val manager = checkNotNull(activity.getSystemService(MediaProjectionManager::class.java))
            result.launch(manager.createScreenCaptureIntent(config))
        } catch (_: RuntimeException) {
            target = null
            AppCastService.state.problem = Guidance(R.string.cast_app_unavailable)
        }
    }
}

@Composable
internal fun AppCastPanel() {
    val state = AppCastService.state
    val request = state.session
    val reason = state.problem
    if (request == null && reason == null) return
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().background(panelFill).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ShortcutBadge(ShortcutDestination.CAST)
        if (request != null) {
            val detail = if (request.receiving) R.string.cast_app_active else R.string.cast_app_connecting
            Text(stringResource(detail), Modifier.weight(1f), color = keyInk)
            SettingsButton(stringResource(R.string.cast_app_stop), { AppCastService.stop(context) })
        } else if (reason != null) {
            StatusMessage(reason.text(), Modifier.weight(1f))
            SettingsButton(stringResource(R.string.label_dismiss), { state.problem = null })
        }
    }
}
