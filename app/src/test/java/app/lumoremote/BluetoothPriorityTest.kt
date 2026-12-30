/**
 * Checks connection priority with a manual timer queue and scripted hint results on the JVM.
 * No real time, threads, radio or storage. Assertions expose stale timers and repeated requests.
 */
package app.lumoremote

import java.util.concurrent.RejectedExecutionException
import org.junit.Assert.*
import org.junit.Test

class BluetoothPriorityTest {
    private val calls = mutableListOf<Boolean>()
    private val timers = ArrayDeque<Runnable>()
    private var accept: (Boolean) -> Boolean = { true }
    private val priority = BluetoothPriority({ high ->
        calls.add(high)
        accept(high)
    }) { task, delay ->
        assertEquals(10_000L, delay)
        timers.addLast(task)
    }

    @Test
    fun onlyTheLastKeysTenSecondTimerEndsTheBurst() {
        priority.key()
        priority.key()
        val stale = timers.removeFirst()
        stale.run()
        assertEquals(listOf(true), calls)
        val last = timers.removeFirst()
        last.run()
        assertEquals(listOf(true, false), calls)
        priority.key()
        last.run()
        assertEquals(listOf(true, false, true), calls)
        timers.removeFirst().run()
        assertEquals(listOf(true, false, true, false), calls)
    }

    @Test
    fun theTouchpadTakesOverABurstAndBalancesAsSoonAsItCloses() {
        priority.key()
        priority.pointer(true)
        priority.pointer(true)
        priority.key()
        timers.removeFirst().run()
        assertTrue(timers.isEmpty())
        assertEquals(listOf(true), calls)
        priority.pointer(false)
        priority.pointer(false)
        assertEquals(listOf(true, false), calls)
        priority.key()
        timers.removeFirst().run()
        assertEquals(listOf(true, false, true, false), calls)
    }

    @Test
    fun theTouchpadNeedsNoKeysAndADelayedTimerCannotBalanceANewerBurst() {
        priority.pointer(true)
        assertEquals(listOf(true), calls)
        assertTrue(timers.isEmpty())
        priority.pointer(false)
        priority.key()
        priority.pointer(true)
        priority.pointer(false)
        priority.key()
        timers.removeFirst().run()
        assertEquals(listOf(true, false, true, false, true), calls)
        timers.removeFirst().run()
        assertEquals(false, calls.last())
    }

    @Test
    fun refusedTouchpadHintsDoNotStopKeysOrScheduleTimersWhileOpen() {
        accept = { throw SecurityException() }
        priority.pointer(true)
        accept = { true }
        priority.key()
        assertTrue(timers.isEmpty())
        priority.pointer(false)
        priority.close()
        priority.pointer(true)
        assertEquals(listOf(true, true, false), calls)
    }

    @Test
    fun rejectedHighLeavesTheNextKeyFreeToTryAgain() {
        accept = { false }
        priority.key()
        accept = { throw SecurityException() }
        priority.key()
        assertTrue(timers.isEmpty())
        accept = { true }
        priority.key()
        timers.removeFirst().run()
        assertEquals(listOf(true, true, true, false), calls)
    }

    @Test
    fun rejectedBalanceWaitsForTheNextBurstWithoutPolling() {
        accept = { it }
        priority.key()
        timers.removeFirst().run()
        assertTrue(timers.isEmpty())
        accept = { true }
        priority.key()
        timers.removeFirst().run()
        assertEquals(listOf(true, false, false), calls)
    }

    @Test
    fun closingInvalidatesBothPendingTimersAndFutureKeys() {
        priority.key()
        priority.key()
        priority.close()
        priority.close()
        timers.removeFirst().run()
        timers.removeFirst().run()
        priority.key()
        assertTrue(timers.isEmpty())
        assertEquals(listOf(true), calls)
    }

    @Test
    fun aShuttingDownSchedulerDoesNotLeaveHighPriorityRequested() {
        BluetoothPriority(calls::add) { _, _ -> throw RejectedExecutionException() }.key()
        assertEquals(listOf(true, false), calls)
    }
}
