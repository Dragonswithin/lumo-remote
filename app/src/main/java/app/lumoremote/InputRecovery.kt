/**
 * Returns the selected TV to its last input after it turns on or restarts, as a background control.
 * MonitorSession calls this from its single serial worker, so the in-memory tracking needs no lock.
 * Tracking outlives monitor sessions and starts over when the selected TV or its pairing changes.
 *
 * Each check reads power and, while the TV is on, its current input. An input change seen while the
 * TV stays on, made with any remote or phone, becomes the saved last input in remote.json through
 * DeviceStore. Saving it never restarts the monitor. LastInput owns the opt-in and Lumo's own power
 * and restart follow-ups. HomePause suspends returns. A hidden or missing port is never replaced.
 *
 * Several phones or remotes may control one TV, so InputTracker returns the TV only after this phone
 * saw it on, then off or briefly unreachable, then on again, and only while it still shows the input
 * it started on. Whoever changes the input first after startup wins, and every watching phone then
 * learns that choice. Reads that fail with an I/O error count as the TV being unreachable. Other
 * failures propagate to MonitorSession, which retries on a later pass.
 */
package app.lumoremote

import java.io.IOException

/** One automatic reading of the TV. [On.input] is null when the shown port can't be remembered. */
internal sealed interface TvReading {
    data object Off : TvReading

    data object Unreachable : TvReading

    data class On(val input: String?) : TvReading
}

/** What the monitor does after a reading. [Return.boot] is the input the TV started on. */
internal sealed interface InputStep {
    data object Wait : InputStep

    data class Remember(val input: String) : InputStep

    data class Return(val boot: String) : InputStep
}

/**
 * Pure restart detection for one TV. Times are elapsed-realtime milliseconds. A gap between readings
 * longer than [GAP_MS] means nobody watched the TV, so the next reading learns instead of returning.
 */
internal class InputTracker {
    companion object {
        /** Longer than the monitor's slowest retry, so only a stopped or sleeping monitor exceeds it. */
        const val GAP_MS = 90_000L

        /** Losing contact longer than this is a phone away from home, not a TV restart. */
        const val RESTART_MS = 5 * 60_000L

        /** How long a return keeps retrying while the TV still shows the input it started on. */
        const val SETTLE_MS = 20_000L

        /** Check cadence while the TV is off, restarting or settling, and while it stays on. */
        const val WATCH_MS = 5_000L
        const val STEADY_MS = 10_000L
    }

    private var lastReadAt: Long? = null
    private var known = false
    private var armed = false
    private var on = false
    private var lostAt: Long? = null
    private var lostWhileOn = false
    private var shown: String? = null
    private var boot: String? = null
    private var settleUntil = 0L

    /** True while a return may still switch the TV, so Home must not move it meanwhile. */
    val settling
        get() = boot != null

    val delay
        get() = if (on && boot == null) STEADY_MS else WATCH_MS

    private fun forget() {
        // Only a TV last seen in standby can't have changed inputs unseen, short of being used and
        // turned off again while nobody watched.
        armed = armed && known && !on && lostAt == null
        known = false
        on = false
        lostAt = null
        shown = null
        boot = null
    }

    fun read(now: Long, reading: TvReading): InputStep {
        lastReadAt?.let { if (now - it > GAP_MS) forget() }
        lastReadAt = now
        val lost = lostAt
        when (reading) {
            TvReading.Unreachable -> {
                if (known && lost == null) {
                    lostAt = now
                    lostWhileOn = on
                }
                on = false
                shown = null
                boot = null
                return InputStep.Wait
            }
            TvReading.Off -> {
                if (lost != null && lostWhileOn && now - lost > RESTART_MS) armed = false
                known = true
                on = false
                lostAt = null
                shown = null
                boot = null
                return InputStep.Wait
            }
            is TvReading.On -> {
                val restarted = armed && known && !on && (lost == null || now - lost <= RESTART_MS)
                known = true
                on = true
                lostAt = null
                val input = reading.input
                if (restarted && input != null) {
                    boot = input
                    shown = input
                    settleUntil = now + SETTLE_MS
                    return InputStep.Return(input)
                }
                boot?.let { start ->
                    if (input == start && now < settleUntil) return InputStep.Return(start)
                    boot = null
                    // Unchanged after settling: keep the saved input instead of learning the start port.
                    if (input == start) return InputStep.Wait
                }
                armed = true
                if (input == null || input == shown) return InputStep.Wait
                shown = input
                return InputStep.Remember(input)
            }
        }
    }
}

internal class InputRecovery(private val store: DeviceStore, private val clock: () -> Long) {
    private var watched: Pair<String, String>? = null
    private var tracker = InputTracker()
    private var cached: List<TvInput>? = null

    /** Whether Home should leave the TV alone during this pass. */
    val settling
        get() = tracker.settling

    private fun target(): RemoteDevice? {
        val tv = publicDevices(store.snapshot()).activeTv?.takeIf { it.returnLastInput } ?: return null
        val key = tv.id to store.tvEpoch(tv.id).orEmpty()
        if (watched != key) {
            watched = key
            tracker = InputTracker()
            cached = null
        }
        return tv
    }

    /** Record a failed exchange from another monitor step. */
    fun lost() {
        if (target() != null) tracker.read(clock(), TvReading.Unreachable)
    }

    /** Reads the TV once and may learn or restore its input. Returns milliseconds to the next check. */
    fun check(transport: DeviceTransport, active: () -> Boolean): Long {
        val tv = target() ?: return InputTracker.STEADY_MS
        val device = TvAppAccess(store, transport).device(tv.id)
        val reading = try {
            when (device.power()) {
                DevicePower.ON -> {
                    val inputs = device.currentInputs(cached).also { cached = it }
                    TvReading.On(rememberedInput(inputs.singleOrNull { it.selected }))
                }
                DevicePower.OFF -> TvReading.Off
                DevicePower.UNKNOWN -> return tracker.delay
            }
        } catch (_: IOException) {
            TvReading.Unreachable
        }
        if (reading !is TvReading.On) cached = null
        when (val step = tracker.read(clock(), reading)) {
            InputStep.Wait -> Unit
            is InputStep.Remember -> synchronized(store) {
                if (active() && target()?.id == tv.id) store.saveLastInput(tv.id, step.input)
            }
            is InputStep.Return -> restore(device, tv.id, step.boot, active)
        }
        return tracker.delay
    }

    private fun restore(device: Device, id: String, boot: String, active: () -> Boolean) {
        fun allowed() = active() && !HomePause.appliesTo(id) && target()?.id == id
        if (!allowed()) return
        val inputs = device.inputs().also { cached = it }
        // Another phone or remote already chose a source after startup: leave it there.
        if (inputs.singleOrNull { it.selected }?.id != boot) return
        val input = returnTarget(inputs, store.lastInput(id)) ?: return
        device.switchInput(input, ::allowed)
    }
}
