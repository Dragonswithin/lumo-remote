/**
 * Listens for room light while Lumo is resumed and dims this window to the chosen level in a dark
 * room. A serial worker owns sensor registration and reads Android's brightness preference. Only
 * the UI thread changes this window or the level. A preview shows the level in any light until it
 * is released. Missing sensors, invalid readings and permission failures leave Android in control.
 * No readings or brightness are saved.
 */
package app.lumoremote

import android.database.ContentObserver
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Window
import java.util.concurrent.Executor

internal class AutoDimSession(
    private val window: Window,
    private val worker: Executor,
    private var level: Int,
    private val available: (Boolean) -> Unit,
) : SensorEventListener {
    private val app = window.context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val original = window.attributes.screenBrightness
    private var active = false
    private var dark = false
    private var previewing = false
    private val dimmed
        get() = dark || previewing
    // Only the serial worker accesses registrations, including when pause races startup.
    private var sensors: SensorManager? = null
    private var observing = false
    private val brightnessChanges =
        object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                if (active && dimmed) refreshBrightness()
            }
        }

    /** Applies a dim level at once. A preview holds it on screen until a call without one. */
    fun show(value: Int, preview: Boolean) {
        level = value
        previewing = preview
        if (!active) return
        if (dimmed) refreshBrightness() else applyBrightness(original)
    }

    fun start() {
        active = true
        worker.execute {
            try {
                val manager = app.getSystemService(SensorManager::class.java)
                val light = manager?.getDefaultSensor(Sensor.TYPE_LIGHT)
                if (light != null) {
                    val uri = Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS)
                    app.contentResolver.registerContentObserver(uri, false, brightnessChanges)
                    observing = true
                    if (
                        manager.registerListener(
                            this,
                            light,
                            SensorManager.SENSOR_DELAY_NORMAL,
                            main,
                        )
                    )
                        sensors = manager
                }
            } catch (_: RuntimeException) {
                // Sensor and settings services may be restricted by the device.
            }
            val supported = sensors != null
            if (!supported) unregister()
            main.post { if (active) available(supported) }
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!active) return
        val next = DarkRoom.detect(event.values.firstOrNull() ?: Float.NaN, dark)
        if (next == dark) return
        dark = next
        if (dimmed) refreshBrightness() else applyBrightness(original)
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    private fun refreshBrightness() {
        worker.execute {
            val setting =
                try {
                    Settings.System.getInt(
                        app.contentResolver,
                        Settings.System.SCREEN_BRIGHTNESS,
                        -1,
                    )
                } catch (_: RuntimeException) {
                    -1
                }
            main.post {
                if (active && dimmed)
                    applyBrightness(DarkRoom.brightness(setting, original, level))
            }
        }
    }

    private fun applyBrightness(brightness: Float) {
        val attributes = window.attributes
        if (attributes.screenBrightness == brightness) return
        attributes.screenBrightness = brightness
        window.attributes = attributes
    }

    fun stop() {
        active = false
        previewing = false
        applyBrightness(original)
        worker.execute { unregister() }
    }

    private fun unregister() {
        try {
            sensors?.unregisterListener(this)
        } catch (_: RuntimeException) {
            // The sensor service may have gone away since registration.
        }
        sensors = null
        if (observing) {
            try {
                app.contentResolver.unregisterContentObserver(brightnessChanges)
            } catch (_: RuntimeException) {
                // The session ignores late callbacks even if the provider has stopped.
            }
            observing = false
        }
    }
}
