/**
 * Starts one service resolution at a time for [NsdSearch] on Android versions before 17. Android's
 * resolver before 14 rejects a second request while one is active, and it never reports one whose
 * device vanished. Any thread may call it. [start] runs under the queue's lock and must only begin
 * asynchronous work. [afterLimit] must run the action it is given once, later, on any thread: that
 * abandons a request that has not answered, so the next one can start without waiting for another
 * event. Nothing is saved. A start that throws is skipped.
 */
package app.lumoremote

internal class ResolveQueue<S : Any>(
    private val start: (S) -> Unit,
    private val afterLimit: (() -> Unit) -> Unit,
) {
    private val waiting = ArrayDeque<S>()
    private var active: S? = null

    @Synchronized
    fun add(service: S) {
        waiting.addLast(service)
        next()
    }

    /** Forget requests that have not started. An active one finishes or reaches its limit. */
    @Synchronized
    fun drop(match: (S) -> Boolean) {
        waiting.removeAll(match)
    }

    /** Android answered for [service], or its limit passed. Either one arriving second changes nothing. */
    @Synchronized
    fun finished(service: S) {
        if (active !== service) return
        active = null
        next()
    }

    private fun next() {
        while (active == null) {
            val service = waiting.removeFirstOrNull() ?: return
            active = service
            try {
                start(service)
                afterLimit { finished(service) }
            } catch (_: RuntimeException) {
                // An answer during the start may already have moved on to another request.
                if (active === service) active = null
            }
        }
    }
}
