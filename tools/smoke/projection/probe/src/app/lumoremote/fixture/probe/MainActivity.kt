/**
 * Hosts Lumo's app picker and share controls on the disposable Android 17 emulator.
 * The picker handles consent and saved state on main, and stores the sound choice on a worker.
 * No grant or capture data reaches this host. Close immediately outside the fixture environment.
 */
package app.lumoremote.fixture.probe

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.lumoremote.AppCastPanel
import app.lumoremote.AppCastPicker
import app.lumoremote.AppCastService
import app.lumoremote.R
import app.lumoremote.RemoteDevice
import app.lumoremote.SettingsButton
import app.lumoremote.allowsAppCast
import app.lumoremote.localAccess
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    companion object {
        const val TAG = "LumoToneTest"

        fun emulator() = Build.VERSION.SDK_INT == 37 && Build.HARDWARE in setOf("ranchu", "goldfish")
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val tv = RemoteDevice("fixture", "tv", "127.0.0.1", "Test TV", false, null, null)
    private val picker = AppCastPicker(this, worker, { true }) { target ->
        tv.takeIf { localAccess() && it.allowsAppCast(target) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!emulator() || !localAccess()) {
            finish()
            return
        }
        picker.restore(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface {
                    Column(
                        Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        AppCastPanel()
                        SettingsButton(
                            stringResource(R.string.cast_app),
                            { picker.open(tv) },
                            enabled = AppCastService.state.session == null,
                        )
                        picker.SoundPreference()
                        picker.SoundNotice()
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        picker.resume()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        picker.save(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }
}
