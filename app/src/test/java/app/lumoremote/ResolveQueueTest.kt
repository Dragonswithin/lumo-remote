/**
 * Checks the one-at-a-time resolution order used before Android 17 with recorded starts and
 * limits fired by hand. No Android, timers or threads. A request that never answers, cannot start
 * or answers at once must not hold up the others.
 */
package app.lumoremote

import org.junit.Assert.assertEquals
import org.junit.Test

class ResolveQueueTest {
    private val started = mutableListOf<String>()
    private val limits = mutableListOf<() -> Unit>()
    private val queue = ResolveQueue<String>({ started.add(it) }, { limits.add(it) })

    @Test
    fun startsOneRequestAtATimeInArrivalOrder() {
        for (service in listOf("tv", "bar", "speaker")) queue.add(service)
        assertEquals(listOf("tv"), started)
        queue.finished("tv")
        assertEquals(listOf("tv", "bar"), started)
        queue.finished("bar")
        queue.finished("speaker")
        assertEquals(listOf("tv", "bar", "speaker"), started)
    }

    @Test
    fun droppedRequestsNeverStartAndTheActiveOneStillFinishes() {
        for (service in listOf("tv", "bar", "speaker")) queue.add(service)
        queue.drop { it == "bar" }
        queue.finished("tv")
        assertEquals(listOf("tv", "speaker"), started)
        queue.drop { true }
        queue.add("later")
        assertEquals(listOf("tv", "speaker"), started)
        queue.finished("speaker")
        assertEquals(listOf("tv", "speaker", "later"), started)
    }

    @Test
    fun aRequestWithNoAnswerStopsBlockingAtItsLimitWithoutAnotherEvent() {
        for (service in listOf("gone", "tv", "bar")) queue.add(service)
        assertEquals(listOf("gone"), started)
        limits[0]()
        assertEquals(listOf("gone", "tv"), started)
        // The abandoned request answers late. The one that replaced it keeps its turn.
        queue.finished("gone")
        assertEquals(listOf("gone", "tv"), started)
        queue.finished("tv")
        assertEquals(listOf("gone", "tv", "bar"), started)
    }

    @Test
    fun aLimitThatPassesAfterTheAnswerLeavesTheNextRequestItsTurn() {
        for (service in listOf("tv", "bar", "speaker")) queue.add(service)
        queue.finished("tv")
        limits[0]()
        assertEquals(listOf("tv", "bar"), started)
        limits[1]()
        assertEquals(listOf("tv", "bar", "speaker"), started)
        assertEquals(3, limits.size)
    }

    @Test
    fun aRequestThatCannotStartIsSkippedAndGetsNoLimit() {
        val strict = ResolveQueue<String>({
            require(it != "bad")
            started.add(it)
        }, { limits.add(it) })
        strict.add("bad")
        strict.add("tv")
        strict.add("bar")
        assertEquals(listOf("tv"), started)
        assertEquals(1, limits.size)
        strict.finished("tv")
        assertEquals(listOf("tv", "bar"), started)
    }

    @Test
    fun anAnswerDuringTheStartMovesStraightToTheNextRequest() {
        lateinit var direct: ResolveQueue<String>
        direct = ResolveQueue({
            started.add(it)
            if (it != "slow") direct.finished(it)
        }, { limits.add(it) })
        direct.add("slow")
        for (service in listOf("tv", "bar")) direct.add(service)
        assertEquals(listOf("slow"), started)
        direct.finished("slow")
        assertEquals(listOf("slow", "tv", "bar"), started)
        // Limits for requests that already answered change nothing.
        limits.forEach { it() }
        assertEquals(listOf("slow", "tv", "bar"), started)
    }

    @Test
    fun aLimitThatCannotBeSetSkipsOnlyThatRequest() {
        val unscheduled = ResolveQueue<String>({ started.add(it) }, { check(started.size > 1) })
        unscheduled.add("tv")
        unscheduled.add("bar")
        assertEquals(listOf("tv", "bar"), started)
        unscheduled.add("speaker")
        assertEquals(listOf("tv", "bar"), started)
        unscheduled.finished("bar")
        assertEquals(listOf("tv", "bar", "speaker"), started)
    }
}
