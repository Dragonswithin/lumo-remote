/**
 * Orders the phone's hardware volume presses on a worker. The main thread shares the matching
 * handset's estimate and readback, or uses a panel-only meter when no matching screen is visible.
 * A worker can retire the target immediately. Only main attaches meters and publishes levels.
 * Failed panel reads back off without delaying a press or
 * its readback. No persistence. Failed keys are never replayed.
 */
package app.lumoremote

import java.util.concurrent.Executor

internal class VolumePanel(
    private val writes: Executor,
    private val reads: Executor,
    private val main: Executor,
    private val schedule: (Runnable, Long) -> Unit,
    private val volume: () -> PhoneVolume,
    private val publish: (Int) -> Unit,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private class Handset(val tv: String, val route: VolumeRoute, val levels: VolumeFeedback) {
        fun matches(target: PhoneVolumeTarget) =
            target.group == null && target.tv.id == tv && target.route == route
    }

    private inner class Session(val target: PhoneVolumeTarget) {
        @Volatile var retired = false
        val active get() = !retired && session === this
        val local = VolumeFeedback(schedule, ::refresh)
        private val interval = PollInterval(6_000)

        fun poll() {
            if (active && feedback === local && clock() >= interval.retryAt) local.refresh()
        }

        private fun refresh(read: VolumeReadback.Read) {
            reads.execute {
                val result = runCatching { volume().level(target) { active && !read.obsolete } }
                main.execute {
                    if (active && local.receive(read, result.getOrNull(), result.exceptionOrNull())) {
                        interval.record(clock(), result.getOrNull() != null)
                    }
                }
            }
        }
    }

    @Volatile private var session: Session? = null
    private var handset: Handset? = null
    private var feedback: VolumeFeedback? = null

    /** Also blocks queued work during the handoff to the main thread's show(null). */
    fun retire() {
        session?.retired = true
    }

    fun attach(tv: String, route: VolumeRoute, levels: VolumeFeedback): AutoCloseable {
        val visible = Handset(tv, route, levels)
        handset = visible
        selectMeter()
        return AutoCloseable {
            if (handset === visible) {
                handset = null
                selectMeter()
            }
        }
    }

    private fun selectMeter() {
        val current = session?.takeIf { it.active } ?: return
        val next = handset?.takeIf { it.matches(current.target) }?.levels ?: current.local
        if (next === feedback) return
        feedback?.onLevel = null
        if (feedback === current.local) current.local.clear()
        feedback = next
        next.onLevel = { if (current.active) volumePanelLevel(it)?.let(publish) }
        if (next === current.local) next.refresh()
    }

    fun show(target: PhoneVolumeTarget?) {
        if (target == session?.target) {
            session?.poll()
            return
        }
        feedback?.onLevel = null
        feedback = null
        session?.local?.clear()
        session = target?.let(::Session)
        selectMeter()
    }

    fun send(action: String?) {
        val current = session?.takeIf { it.active } ?: return
        val meter = feedback ?: return
        if (action == null || action !in volumeActions) return
        val finish = meter.press(action)
        writes.execute {
            val delivered = runCatching {
                if (!current.active) return@runCatching false
                volume().press(current.target, action) { current.active }.meterDelivered(current.target.route)
            }.getOrDefault(false)
            main.execute {
                finish(delivered && current.active)
                if (current.active && feedback !== meter) feedback?.refresh(fresh = true)
            }
        }
    }
}
