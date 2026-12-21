/**
 * Orders the phone's hardware volume presses on a worker. The main thread shares the matching
 * handset's estimate and readback, or uses a panel-only meter when no matching screen is visible.
 * Session checks drop obsolete work. Failed panel reads back off without delaying a press or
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
        val local = VolumeFeedback(schedule, ::refresh)
        private val interval = PollInterval(6_000)

        fun poll() {
            if (feedback === local && clock() >= interval.retryAt) local.refresh()
        }

        private fun refresh(read: VolumeReadback.Read) {
            reads.execute {
                val result = runCatching { volume().level(target) { session === this && !read.obsolete } }
                main.execute {
                    if (session === this && local.receive(read, result.getOrNull(), result.exceptionOrNull())) {
                        interval.record(clock(), result.getOrNull() != null)
                    }
                }
            }
        }
    }

    @Volatile private var session: Session? = null
    private var handset: Handset? = null
    private var feedback: VolumeFeedback? = null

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
        val current = session ?: return
        val next = handset?.takeIf { it.matches(current.target) }?.levels ?: current.local
        if (next === feedback) return
        feedback?.onLevel = null
        if (feedback === current.local) current.local.clear()
        feedback = next
        next.onLevel = { volumePanelLevel(it)?.let(publish) }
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
        val current = session ?: return
        val meter = feedback ?: return
        if (action == null || action !in volumeActions) return
        val finish = meter.press(action)
        writes.execute {
            val delivered = runCatching {
                if (session !== current) return@runCatching false
                volume().press(current.target, action) { session === current }.meterDelivered(current.target.route)
            }.getOrDefault(false)
            main.execute {
                finish(delivered)
                if (session === current && feedback !== meter) feedback?.refresh(fresh = true)
            }
        }
    }
}
