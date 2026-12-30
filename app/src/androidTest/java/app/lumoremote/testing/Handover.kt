/**
 * Exercises interrupted commands on PointerCheck's guarded debug emulator. The virtual TV applies
 * each selected write and cuts Wi-Fi before answering it. Main owns the handset model. Only the
 * instrumentation thread waits, checks both routes and restores Wi-Fi, including on failure.
 * The peer checks actual deliveries. Only fixed stages, counts and timings leave the test.
 */
package app.lumoremote.testing

import android.app.Instrumentation
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import app.lumoremote.*
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

internal fun Instrumentation.handover(
    activity: MainActivity,
    backend: RemoteBackend,
    tv: Device,
    metrics: Bundle,
    stage: (String) -> Unit,
) {
    fun <T> ui(action: () -> T): T = FutureTask { action() }.also { runOnMainSync(it) }.get()
    fun now() = SystemClock.elapsedRealtime()
    fun await(interval: Long = 50, ready: () -> Boolean) {
        val deadline = now() + 20_000
        while (!ready()) {
            check(now() < deadline)
            SystemClock.sleep(interval)
        }
    }

    val model = ui { ViewModelProvider(activity)[DeviceRemoteModel::class.java] }
    val pad = model.pointer
    fun onLink(status: BluetoothStatus) = backend.bluetooth.route(tv.peer)?.status == status
    fun linked(status: BluetoothStatus) {
        await { onLink(status) && ui { model.power == DevicePower.ON } }
    }

    // Wait for all writes already on this queue. Subsequent main-thread checks see their callbacks.
    fun drain(worker: RemoteWorker) {
        worker.executor.submit {}.get(10, TimeUnit.SECONDS)
    }

    // A synchronous, separate press proves that the new link can answer a fresh write.
    fun back(status: BluetoothStatus) {
        check(onLink(status))
        tv.key("back", "tv")
        check(onLink(status))
    }

    fun wifi() {
        ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand("svc wifi enable")).use {
            it.readBytes()
        }
    }

    fun interrupt(name: String, start: () -> Unit, recovered: () -> Unit = {}) {
        stage("$name start")
        val began = now()
        try {
            start()
            linked(BluetoothStatus.CONNECTED)
            metrics.putLong("${name}ToLeMs", now() - began)
            stage("$name LE")
            recovered()
            back(BluetoothStatus.CONNECTED)
        } finally {
            wifi()
        }
        val enabled = now()
        linked(BluetoothStatus.WIFI)
        metrics.putLong("${name}ToWifiMs", now() - enabled)
        stage("$name Wi-Fi")
        back(BluetoothStatus.WIFI)
    }

    metrics.putString("link", "handover")
    stage("initial Wi-Fi")
    linked(BluetoothStatus.WIFI)
    val hold = SeekHold()
    interrupt("hold", {
        // Repeat with the same token even if a quick failure already cancelled the press.
        await(450) {
            ui { model.key("seek-forward", hold) }
            !hold.active
        }
    })
    metrics.putBoolean("holdCancelled", !hold.active)

    val lan = VolumeRoute()
    val radio = lan.forControl(true, BluetoothVolume.TV)
    fun level(route: VolumeRoute) = ui { model.volumeDisplayFor(route).reading?.level }
    stage("initial meter")
    await { level(lan) != null }
    val before = checkNotNull(level(lan))
    interrupt("volume", { ui { model.volume("up") } }) {
        drain(RemoteWorker.VOLUME)
        await { level(radio) == before + 1 }
    }
    await { level(lan) == before + 1 }
    metrics.putInt("volumeSteps", 1)

    interrupt("typing", {
        ui {
            // One full wire batch, an unsent tail and a further edit during the first batch.
            model.keyboard.edit("a".repeat(17))
            model.keyboard.edit("a".repeat(18))
        }
    }) {
        drain(RemoteWorker.KEY)
        check(ui { model.keyboard.text.isEmpty() })
    }
    metrics.putBoolean("draftCleared", true)

    stage("touchpad")
    await { ui { pad.available && !pad.open && !pad.closing } }
    interrupt("drag", {
        ui {
            pad.toggle()
            pad.send(PointerEvent.Down(1))
            pad.send(PointerEvent.Move(5, 0))
        }
    }) {
        drain(RemoteWorker.POINTER)
        ui { pad.close() }
        await { ui { !pad.open && !pad.closing } }
    }
    metrics.putBoolean("padClosed", true)
}
