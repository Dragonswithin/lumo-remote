/**
 * Returns a TV to the input it showed when Lumo last turned it off, for firmware that always starts
 * on a fixed port. Turning the TV off in Lumo saves the input the remote last showed. Choosing an
 * input saves that input. Turning the TV on or restarting it from Lumo starts one short follow-up.
 * InputRecovery learns changes made with other remotes and handles other restarts while the monitor
 * runs. Otherwise such changes are picked up the next time Lumo turns the TV off.
 *
 * The opt-in and the saved input ID live with the paired TV in remote.json, which DeviceStore owns,
 * so both go away with the TV. Callers run on workers. The follow-up runs on this class's own
 * scheduled worker, waits for the TV to answer On, switches once and confirms once. The confirmation
 * switches again only while the TV still shows the input it started on, so a choice made by another
 * phone or remote stands. Losing the last foreground or opted-in service owner ends the follow-up.
 * A later power action or input choice in Lumo replaces it. A hidden or missing port is never
 * replaced by another. Read and switch failures end the attempt quietly, because the user can still
 * pick an input.
 */
package app.lumoremote

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal const val RETURN_LAST_INPUT = "return_last_input"
internal const val LAST_INPUT = "last_input"

/** The input to switch to, or null when the TV already shows it or it can't be selected. */
internal fun returnTarget(inputs: List<TvInput>, remembered: String?): TvInput? {
    if (remembered.isNullOrBlank() || inputs.singleOrNull { it.selected }?.id == remembered) return null
    return inputs.firstOrNull { it.id == remembered && it.availableOnRemote }
}

/** The input worth remembering from what the remote showed, or null for none or a hidden port. */
internal fun rememberedInput(shown: TvInput?) = shown?.takeIf { it.availableOnRemote }?.id

/**
 * How the follow-up waits for the TV. A restart must first see the TV go away, because it keeps
 * answering On for a few seconds after accepting the command. Times are milliseconds.
 */
internal enum class ReturnWait(val firstMs: Long, val intervalMs: Long, val checks: Int, val needsDown: Boolean) {
    POWER_ON(3_000, 2_000, 15, needsDown = false),
    RESTART(5_000, 5_000, 40, needsDown = true),
}

/** Sends the TV back to the saved input this long after the first switch, in case firmware moved it. */
internal const val RETURN_CONFIRM_MS = 10_000L

internal class LastInput(
    private val store: DeviceStore,
    private val apps: TvAppAccess,
    private val lifetime: PollingLifetime,
    private val schedule: (Runnable, Long) -> Unit = { task, delay ->
        worker.schedule(task, delay, TimeUnit.MILLISECONDS)
    },
) {
    private companion object {
        val worker = Executors.newSingleThreadScheduledExecutor()
    }

    private class Unsaved(val epoch: String, val input: String)
    private val unsaved = ConcurrentHashMap<String, Unsaved>()

    private fun enabled(tvId: String) = publicDevices(store.snapshot()).devices.any {
        it.id == tvId && it.returnLastInput
    }

    /** Capture a manual choice before waiting for any other work. Only the original TV can remember it. */
    fun select(target: String, input: String, settingsLock: Any, active: () -> Boolean = { true }): Boolean {
        val state = publicDevices(store.snapshot())
        val source = state.activeTv
        requireInput(state.selected == target && source != null) { Guidance(R.string.issue_remote_changed) }
        val request = apps.choices.begin(source.id)
        val device = apps.device(request, active)
        return synchronized(settingsLock) {
            requireInput(request.current()) { Guidance(R.string.issue_remote_changed) }
            device.requirePower()
            val confirmed = device.selectInput(input) {
                val latest = publicDevices(store.snapshot())
                latest.selected == target && latest.groupTarget == state.groupTarget &&
                    latest.activeTv?.id == source.id && request.current()
            }
            if (confirmed) remember(request, input)
            confirmed
        }
    }

    /** A failed optional read or save must never suppress a power command. */
    fun poweringOff(request: TvChoices.Choice, shown: () -> TvInput?): Boolean {
        if (!enabled(request.tv.id)) return true
        val input = try {
            rememberedInput(shown())
        } catch (_: Exception) {
            return false
        }
        return input == null || remember(request, input)
    }

    private fun remember(request: TvChoices.Choice, input: String): Boolean = synchronized(store) {
        val id = request.tv.id
        if (!request.current() || !enabled(id)) return true
        unsaved.entries.removeIf { store.tvEpoch(it.key) != it.value.epoch }
        unsaved[id] = Unsaved(request.epoch, input)
        retrySave(id)
    }

    /** Only retry local persistence. Power and input commands are never replayed here. */
    fun retrySave(id: String): Boolean = synchronized(store) {
        val saved = unsaved[id] ?: return true
        try {
            if (store.tvEpoch(id) == saved.epoch && enabled(id))
                store.saveLastInput(id, saved.input)
            unsaved.remove(id, saved)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun begin(id: String, expected: PairedDevice? = null) = apps.choices.begin(id, expected)

    fun cancel(id: String) {
        apps.choices.begin(id)
        unsaved.remove(id)
    }

    private fun remembered(request: TvChoices.Choice): String? {
        val id = request.tv.id
        return unsaved[id]?.takeIf { it.epoch == request.epoch }?.input ?: store.lastInput(id)
    }

    /** Capture ownership before sending power. Only a successful command starts the follow-up. */
    fun prepareReturn(request: TvChoices.Choice, wait: ReturnWait): Runnable {
        val active = lifetime.capture()
        return Runnable { follow(request, wait, active) }
    }

    private fun follow(request: TvChoices.Choice, wait: ReturnWait, active: () -> Boolean) {
        val tvId = request.tv.id
        if (!active() || !enabled(tvId) || !request.current()) return
        val port = remembered(request) ?: return
        fun current() = active() && request.current() && enabled(tvId) && remembered(request) == port
        val device = apps.device(request, ::current)
        var down = !wait.needsDown
        var left = wait.checks
        lateinit var check: Runnable
        check = Runnable {
            if (!current()) return@Runnable
            val on = runCatching { device.power() == DevicePower.ON }.getOrDefault(false)
            if (!on) down = true
            if (!on || !down) {
                if (--left > 0 && current()) schedule(check, wait.intervalMs)
                return@Runnable
            }
            var boot: String? = null
            fun returnNow() {
                if (!current() || HomePause.appliesTo(tvId)) return
                runCatching {
                    val inputs = device.inputs()
                    val shown = inputs.singleOrNull { it.selected }?.id
                    if (boot == null) boot = shown
                    else if (shown != boot) return@runCatching
                    val input = returnTarget(inputs, port) ?: return@runCatching
                    device.switchInput(input) { current() && !HomePause.appliesTo(tvId) }
                }
            }
            returnNow()
            if (current()) schedule(Runnable(::returnNow), RETURN_CONFIRM_MS)
        }
        schedule(check, wait.firstMs)
    }
}
