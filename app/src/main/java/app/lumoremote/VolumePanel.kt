/**
 * Orders phone volume writes separately from panel reads. Main-thread calls own pending counts.
 * Workers use a volatile session identity to drop obsolete I/O. A failed write is never replayed,
 * a failed read waits for the next refresh, and no state is persisted.
 */
package app.lumoremote

import java.util.concurrent.Executor

internal class VolumePanel(
    private val writes: Executor,
    private val reads: Executor,
    private val main: Executor,
    private val volume: () -> PhoneVolume,
    private val publish: (Int) -> Unit,
) {
    private class Session(val target: PhoneVolumeTarget) {
        var pending = 0
        var revision = 0L
        var reading = false
    }

    @Volatile private var session: Session? = null

    fun show(target: PhoneVolumeTarget?) {
        if (target != session?.target) session = target?.let(::Session)
        session?.let(::refresh)
    }

    fun send(action: String?) {
        val current = session ?: return
        if (action == null) return
        current.pending++
        current.revision++
        writes.execute {
            try {
                if (session === current) volume().press(current.target, action) { session === current }
            } catch (_: Exception) {
                // A lost reply could mean the key arrived. Read back once after the burst.
            } finally {
                main.execute {
                    current.pending--
                    refresh(current)
                }
            }
        }
    }

    private fun refresh(current: Session) {
        if (session !== current || current.reading || current.pending != 0) return
        current.reading = true
        val revision = current.revision
        reads.execute {
            val level = runCatching { volume().level(current.target) { session === current } }.getOrNull()
            main.execute {
                current.reading = false
                if (session === current) {
                    if (current.revision != revision) refresh(current)
                    else if (level != null) publish(level)
                }
            }
        }
    }
}
