/**
 * Brings other devices to a power state on this class's own workers: the ones linked to a Power
 * button that was just used, and the ones that turn on when Lumo opens. A command the user has given
 * finishes even if they leave the remote or close Lumo right away, because nothing here belongs to a
 * screen. A newer command for the same device, or a changed pairing, ends an older one.
 *
 * Each device is read first, so one that HDMI-CEC already switched gets no command. A soundbar that is
 * still entering standby is checked again until it settles. Only one explicit on or off key is ever
 * sent. Failures go to the caller's callback on a worker thread. Nothing is saved.
 */
package app.lumoremote

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val RETRY_MS = 2_000L

/** Covers the 48 seconds SoundbarStandby allows a soundbar to settle. */
private const val LINK_CHECKS = 26

/** Wi-Fi can still be reconnecting when Lumo opens. */
private const val OPEN_CHECKS = 5

internal class PowerLinks(
    private val paired: (PairedDevice) -> Boolean,
    private val read: (PairedDevice) -> PowerReading,
    private val send: (device: PairedDevice, wanted: DevicePower, current: () -> Boolean) -> Unit,
    private val schedule: (Runnable, Long) -> Unit = { task, delay ->
        workers.schedule(task, delay, TimeUnit.MILLISECONDS)
    },
) {
    private companion object {
        val workers = Executors.newScheduledThreadPool(4)
    }

    class Opening(val device: PairedDevice, val partners: List<PairedDevice>)

    private val latest = ConcurrentHashMap<String, Any>()

    /** Call before sending a device its own power command, so that no earlier follow-up can undo it. */
    fun replace(id: String): Any = Any().also { latest[id] = it }

    fun follow(partners: List<PairedDevice>, wanted: DevicePower, failed: (PairedDevice, Exception) -> Unit) {
        for (device in partners) start(device, wanted, LINK_CHECKS, { failed(device, it) })
    }

    /** Turns on the devices that are off, each with the devices linked to its Power button. */
    fun open(devices: List<Opening>) {
        for (row in devices) start(row.device, DevicePower.ON, OPEN_CHECKS, {}, waitForAnswer = true) {
            follow(row.partners, DevicePower.ON) { _, _ -> }
        }
    }

    private fun start(
        device: PairedDevice,
        wanted: DevicePower,
        checks: Int,
        failed: (Exception) -> Unit,
        waitForAnswer: Boolean = false,
        sent: () -> Unit = {},
    ) {
        val ticket = replace(device.id)
        val current = { latest[device.id] === ticket && paired(device) }
        var left = checks
        lateinit var check: Runnable
        check = Runnable {
            try {
                if (!current()) return@Runnable
                val reading = read(device)
                if (!current()) return@Runnable
                val done = if (reading.enteringStandby) wanted == DevicePower.OFF else reading.state == wanted
                if (done) return@Runnable
                if (reading.enteringStandby || waitForAnswer && reading.state == DevicePower.UNKNOWN) {
                    if (--left > 0) schedule(check, RETRY_MS)
                    return@Runnable
                }
                send(device, wanted, current)
                sent()
            } catch (error: Exception) {
                failed(error)
            }
        }
        schedule(check, 0)
    }
}
