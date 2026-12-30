/**
 * The Scan Code pages of the setup wizard: permissions, camera, the number to compare and why an
 * attempt stopped. Compose and permission results run on main. [CodeSetupModel] owns the exchange
 * and [CodeCamera] the frames. The camera runs only while its preview is on the screen, and both
 * permissions are asked for only after a tap on Scan Code. Stopping the app ends the attempt, a
 * rotation does not.
 */
package app.lumoremote

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.CAMERA
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.res.Configuration
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect

private val codePermissions
    @RequiresApi(BLUETOOTH_MIN_API) get() = arrayOf(CAMERA, BLUETOOTH_CONNECT)

@RequiresApi(BLUETOOTH_MIN_API)
private fun Context.codeAccess() = codePermissions.all { checkSelfPermission(it) == PERMISSION_GRANTED }

private fun Context.bluetoothOn() = try {
    getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
} catch (_: SecurityException) {
    false
}

@RequiresApi(BLUETOOTH_MIN_API)
@Composable
internal fun CodeSetup(model: CodeSetupModel, finished: (DeviceRoster) -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var asked by rememberSaveable { mutableStateOf(false) }
    var granted by remember { mutableStateOf(context.codeAccess()) }
    var radio by remember { mutableStateOf(granted && context.bluetoothOn()) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = context.codeAccess()
        radio = granted && context.bluetoothOn()
    }
    LifecycleStartEffect(model) {
        model.enter()
        // Both can change while Android's own settings are open.
        granted = context.codeAccess()
        radio = granted && context.bluetoothOn()
        onStopOrDispose { if (activity?.isChangingConfigurations != true) model.interrupt() }
    }
    DisposableEffect(model) {
        onDispose { if (activity?.isChangingConfigurations != true) model.leave() }
    }
    LaunchedEffect(granted) {
        if (!granted && !asked) {
            asked = true
            ask.launch(codePermissions)
        }
    }
    LaunchedEffect(model.saved) { model.saved?.let(finished) }
    when (val stage = model.stage) {
        CodeStage.Scanning -> when {
            !granted -> CodeAccess { ask.launch(codePermissions) }
            !radio -> BluetoothHelp(BluetoothStatus.RADIO_OFF)
            else -> Scan(model)
        }
        is CodeStage.Known -> {
            Text(stage.label, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.code_known))
            SetupButton(stringResource(R.string.label_pair_again), true, model::connect)
        }
        CodeStage.Connecting -> StatusMessage(stringResource(R.string.code_connecting))
        is CodeStage.Asking -> {
            // The viewer may have to walk to the TV's buttons. A locked phone ends the attempt.
            val view = LocalView.current
            DisposableEffect(view) {
                view.keepScreenOn = true
                onDispose { view.keepScreenOn = false }
            }
            // The TV shows its number as large as this.
            Text(
                stage.number,
                Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.displayLarge,
                textAlign = TextAlign.Center,
            )
            StatusMessage(stringResource(R.string.code_compare))
        }
        CodeStage.Finishing -> StatusMessage(stringResource(R.string.code_finishing))
        is CodeStage.Stopped -> {
            StatusMessage(stage.reason)
            SetupButton(stringResource(R.string.code_scan), true, model::scanAgain)
        }
    }
}

/** After a second refusal Android answers without a dialog, so app settings must stay reachable. */
@Composable
private fun CodeAccess(ask: () -> Unit) {
    val context = LocalContext.current
    var missing by remember { mutableStateOf(false) }
    Text(stringResource(R.string.code_access))
    SetupButton(stringResource(R.string.code_allow), true, ask)
    SetupButton(stringResource(R.string.label_open_app_settings), true) {
        missing = !openBluetoothSettings(context, permission = true)
    }
    if (missing) StatusMessage(stringResource(R.string.bluetooth_settings_missing))
}

@Composable
private fun Scan(model: CodeSetupModel) {
    Text(stringResource(R.string.code_point))
    // The camera delivers a wide picture and Android turns it to match the screen.
    val wide = CodeCamera.PREVIEW.width.toFloat() / CodeCamera.PREVIEW.height
    val portrait = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { context ->
                SurfaceView(context).apply {
                    contentDescription = context.getString(R.string.code_camera)
                    holder.setFixedSize(CodeCamera.PREVIEW.width, CodeCamera.PREVIEW.height)
                    holder.addCallback(CameraSurface(context, model))
                }
            },
            modifier = Modifier.fillMaxWidth(PREVIEW_WIDTH).aspectRatio(if (portrait) 1 / wide else wide),
        )
    }
    // Below the picture, so that a message never moves it.
    StatusMessage(model.hint)
}

/** The camera lives exactly as long as the surface it draws on. */
private class CameraSurface(private val context: Context, private val model: CodeSetupModel) :
    SurfaceHolder.Callback {
    private var camera: CodeCamera? = null

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        // The first call can still have the size of the view instead of the camera's.
        if (camera != null || width != CodeCamera.PREVIEW.width || height != CodeCamera.PREVIEW.height) return
        camera = CodeCamera(context, holder.surface, model::found, model::cameraFailed)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        camera?.close()
        camera = null
    }
}

/** Leaves room for the instructions above a tall preview. */
private const val PREVIEW_WIDTH = 0.7f
