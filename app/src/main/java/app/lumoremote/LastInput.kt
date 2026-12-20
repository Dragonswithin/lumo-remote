/**
 * Returns a TV to the input it showed when Lumo last turned it off, for firmware that always starts
 * on a fixed port. Only Lumo's own actions count, so nothing polls the TV in the background: turning
 * the TV off in Lumo saves the input the remote last showed, choosing an input in Lumo saves that
 * input, and turning the TV on or restarting it from Lumo starts one short follow-up. Changes made
 * with another remote are picked up the next time Lumo turns the TV off.
 *
 * The opt-in and the saved input ID live with the paired TV in remote.json, which DeviceStore owns,
 * so both go away with the TV. Callers run on workers. The follow-up runs on this class's own
 * scheduled worker, waits for the TV to answer On, switches once and confirms once. A later power
 * action or input choice in Lumo replaces it. A hidden or missing port is never replaced by another.
 * Read and switch failures end the attempt quietly, because the user can still pick an input.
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

internal class LastInput(private val store: DeviceStore, private val apps: TvAppAccess, private val lock: Any) {
    private val worker = Executors.newSingleThreadScheduledExecutor()
    // Each TV's newest Lumo action; a follow-up stops once its ticket is no longer the newest.
    private val generations = ConcurrentHashMap<String, Int>()

    private fun bump(tvId: String) = checkNotNull(generations.merge(tvId, 1, Int::plus))

    private fun enabled(tvId: String) = publicDevices(store.snapshot()).devices.any {
        it.id == tvId && it.returnLastInput
    }

    /** Lumo is about to turn the TV off. shown, the input it displays, is asked only when opted in. */
    fun poweringOff(tvId: String, shown: () -> TvInput?) {
        bump(tvId)
        if (!enabled(tvId)) return
        rememberedInput(shown())?.let { store.saveLastInput(tvId, it) }
    }

    /** The user chose an input in Lumo; it wins over any follow-up still waiting. */
    fun chosen(tvId: String, input: String) {
        bump(tvId)
        if (enabled(tvId)) store.saveLastInput(tvId, input)
    }

    fun poweredOn(tvId: String) = follow(tvId, ReturnWait.POWER_ON)

    fun restarted(tvId: String) = follow(tvId, ReturnWait.RESTART)

    private fun follow(tvId: String, wait: ReturnWait) {
        if (!enabled(tvId) || store.lastInput(tvId) == null) return
        val ticket = bump(tvId)
        val current = { generations[tvId] == ticket && enabled(tvId) }
        var down = !wait.needsDown
        var left = wait.checks
        lateinit var check: Runnable
        check = Runnable {
            if (!current()) return@Runnable
            val on = runCatching { apps.device(tvId).power() == DevicePower.ON }.getOrDefault(false)
            if (!on) down = true
            if (!on || !down) {
                if (--left > 0) worker.schedule(check, wait.intervalMs, TimeUnit.MILLISECONDS)
                return@Runnable
            }
            returnNow(tvId, current)
            worker.schedule({ if (current()) returnNow(tvId, current) }, RETURN_CONFIRM_MS, TimeUnit.MILLISECONDS)
        }
        worker.schedule(check, wait.firstMs, TimeUnit.MILLISECONDS)
    }

    private fun returnNow(tvId: String, current: () -> Boolean) {
        runCatching {
            val device = apps.device(tvId)
            val remembered = store.lastInput(tvId)
            val input = returnTarget(device.inputs(), remembered) ?: return
            if (HomePause.appliesTo(tvId)) return
            // A launch or Home return in progress settles first; a choice made meanwhile wins.
            synchronized(lock) {
                device.switchInput(input) {
                    current() && !HomePause.appliesTo(tvId) && store.lastInput(tvId) == remembered
                }
            }
        }
    }
}
