/**
 * Drives the desktop keyboard on one simulated main thread. A virtual clock controls screen
 * replies, missed acknowledgements and repeats. The paired TV deduplicates synthetic events
 * across links. No blocking, device access or persistence. Assertions check dispatch and effects.
 */
package app.lumoremote

import app.lumoremote.DesktopEvent.Key
import app.lumoremote.DesktopEvent.Text
import app.lumoremote.DesktopModifier.ALT
import app.lumoremote.DesktopModifier.CTRL
import app.lumoremote.DesktopModifier.SHIFT
import app.lumoremote.DesktopModifier.SUPER
import org.junit.Assert.*
import org.junit.Test

class DesktopKeyboardTest {
    private class Job(val time: Long, val task: Runnable)

    private class Attempt(
        val request: DesktopWrite,
        val answer: (DesktopReply) -> Unit,
        val time: Long,
        val bluetooth: Boolean,
        val checks: Int,
    ) {
        val batch = checkNotNull(request.payload)
    }

    private class Link : DesktopLink {
        private var time = 20_000L
        private val jobs = mutableListOf<Job>()
        private val seen = mutableMapOf<Pair<Long, Long>, DesktopBatch>()
        val attempts = mutableListOf<Attempt>()
        val effects = mutableListOf<DesktopEvent>()
        var screen: DesktopStatus? = DesktopStatus.AVAILABLE
        var bluetooth = false
        var checks = 0
        var readDelay = 0L
        var loseAll = false
        private var pending: Attempt? = null

        override fun now() = time
        override fun after(delay: Long, action: Runnable) {
            jobs.add(Job(time + delay.coerceAtLeast(0), action))
        }

        override fun cancel(action: Runnable) {
            jobs.removeAll { it.task === action }
        }

        fun advance(ms: Long = 0) {
            val end = time + ms
            var steps = 0
            while (true) {
                val next = jobs.minByOrNull { it.time }?.takeIf { it.time <= end } ?: break
                check(++steps <= 2_000) { "Unbounded keyboard callbacks" }
                jobs.remove(next)
                time = next.time
                next.task.run()
            }
            time = end
        }

        override fun checkScreen(active: () -> Boolean, result: (DesktopStatus?, Boolean) -> Unit) {
            checks++
            val status = screen
            val radio = bluetooth
            after(readDelay) { if (active()) result(status, radio) }
        }

        override fun write(request: DesktopWrite, result: (DesktopReply) -> Unit) {
            assertNull("Another write is outstanding", pending?.request?.payload)
            val sent = Attempt(request, result, time, bluetooth, checks)
            pending = sent
            attempts.add(sent)
            if (loseAll) after(10) {
                if (pending === sent && request.payload != null) answer(DesktopReply.LOST)
            }
        }

        fun answer(reply: DesktopReply = DesktopReply.ACCEPTED, applied: Boolean = reply == DesktopReply.ACCEPTED) {
            val attempt = checkNotNull(pending)
            checkNotNull(attempt.request.payload)
            pending = null
            if (applied) {
                val batch = attempt.batch
                val previous = seen.putIfAbsent(batch.visit to batch.sequence, batch)
                if (previous == null) effects.add(batch.event)
                else assertEquals(previous.body().toString(), batch.body().toString())
            }
            attempt.answer(reply)
        }
    }

    private val link = Link()
    private var enters = 0
    private var exits = 0
    private val keyboard = DesktopKeyboard(link, { enters++ }, { exits++ })

    private fun open() {
        keyboard.focus(true)
        link.advance()
        assertTrue(keyboard.showing && keyboard.ready)
        assertFalse(keyboard.ordinary)
    }

    @Test
    fun aMissingEndpointLeavesTheOrdinaryKeyboardAlone() {
        link.screen = DesktopStatus.MISSING
        keyboard.focus(true)
        link.advance(10_000)
        assertTrue(keyboard.ordinary)
        assertFalse(keyboard.showing || keyboard.ready)
        assertEquals(0, enters)
        assertEquals(1, link.checks)
        assertTrue(link.attempts.isEmpty())
    }

    @Test
    fun waitingPollsOnlyWhileOpenAndChangesCadenceWithTheLink() {
        link.screen = DesktopStatus.WAITING
        keyboard.refresh()
        link.advance(5_000)
        assertEquals(0, link.checks)
        keyboard.focus(true)
        link.advance(1_999)
        assertEquals(1, link.checks)
        assertTrue(keyboard.ordinary)
        link.bluetooth = true
        link.advance(1)
        assertEquals(2, link.checks)
        link.screen = DesktopStatus.AVAILABLE
        link.advance(2_999)
        assertEquals(2, link.checks)
        link.advance(1)
        assertTrue(keyboard.showing)
        assertEquals(1, enters)
        keyboard.focus(false)
        val closed = link.checks
        link.advance(6_000)
        assertEquals(closed, link.checks)
        link.screen = DesktopStatus.WAITING
        keyboard.pad(true)
        link.advance(3_000)
        assertEquals(closed + 2, link.checks)
        keyboard.pad(false)
        keyboard.refresh()
        link.advance(6_000)
        assertEquals(closed + 2, link.checks)
    }

    @Test
    fun lostReplyRechecksTheDesktopThenResendsOnlyTheSameBatchAcrossLinks() {
        open()
        keyboard.text("漢字")
        keyboard.key("TAB")
        val first = link.attempts.single()
        assertFalse(first.bluetooth)
        assertEquals(1L, first.batch.sequence)
        assertEquals(first.time + 10_000, first.request.deadline)
        link.bluetooth = true
        link.answer(DesktopReply.LOST, applied = true)
        link.advance(1_000)
        assertEquals(2, link.attempts.size)
        val retry = link.attempts.last()
        assertTrue(retry.bluetooth && retry.checks > first.checks)
        assertEquals(first.batch.body().toString(), retry.batch.body().toString())
        assertEquals(first.request.deadline, retry.request.deadline)
        link.answer()
        link.advance()
        assertEquals(3, link.attempts.size)
        val next = link.attempts.last().batch
        assertEquals(first.batch.visit, next.visit)
        assertEquals(2L, next.sequence)
        link.answer()
        assertEquals(listOf(Text("漢字"), Key("TAB")), link.effects)
    }

    @Test
    fun aLostRequestBeforeDeliveryHasOneEffectAfterTheRetry() {
        open()
        keyboard.key("ENTER")
        link.answer(DesktopReply.LOST)
        link.advance(1_000)
        assertTrue(link.effects.isEmpty())
        link.answer()
        link.advance(10_000)
        assertEquals(2, link.attempts.size)
        assertEquals(listOf(Key("ENTER")), link.effects)
    }

    @Test
    fun aMissingScreenReplyCannotAuthorizeAnotherSend() {
        open()
        keyboard.key("ENTER")
        link.screen = null
        link.answer(DesktopReply.LOST, applied = true)
        link.advance(3_000)
        assertTrue(link.checks >= 2)
        assertTrue(keyboard.showing && !keyboard.ordinary)
        assertEquals(1, link.attempts.size)
        link.screen = DesktopStatus.AVAILABLE
        keyboard.refresh()
        link.advance()
        link.answer()
        assertEquals(2, link.attempts.size)
        assertEquals(listOf(Key("ENTER")), link.effects)
    }

    @Test
    fun tenSecondDeadlineDropsUncertainTextAndLeavesOnlyTheUnsentTailForManualSend() {
        open()
        link.loseAll = true
        val uncertain = "x".repeat(256)
        keyboard.text(uncertain + "京都🚀")
        assertEquals(Text(uncertain), link.attempts.single().batch.event)
        link.advance(9_999)
        assertFalse(keyboard.needsSend)
        link.advance(1)
        assertTrue(keyboard.needsSend)
        assertEquals(3, keyboard.draftSize)
        val attempts = link.attempts.size
        assertTrue(attempts > 1)
        val first = link.attempts.first()
        for (sent in link.attempts) {
            assertTrue(sent.time < first.request.deadline)
            assertEquals(first.request.deadline, sent.request.deadline)
            assertEquals(first.batch.body().toString(), sent.batch.body().toString())
        }
        link.loseAll = false
        keyboard.key("BACKSPACE")
        assertEquals(2, keyboard.draftSize)
        keyboard.text("駅")
        keyboard.key("TAB")
        link.advance(5_000)
        assertEquals(attempts, link.attempts.size)
        assertEquals(3, keyboard.draftSize)
        keyboard.sendRemaining()
        keyboard.sendRemaining()
        link.advance()
        assertEquals(attempts + 1, link.attempts.size)
        link.answer()
        assertEquals(listOf(Text("京都駅")), link.effects)
        assertFalse(keyboard.needsSend)
        assertEquals(0, keyboard.draftSize)
    }

    @Test
    fun refusalIsShownAndNeverResentEvenWhenTheDesktopStillAnswers() {
        open()
        keyboard.modifier(CTRL)
        keyboard.modifier(ALT)
        keyboard.key("F2")
        assertEquals(Key("F2", setOf(CTRL, ALT)), link.attempts.single().batch.event)
        val before = link.checks
        link.answer(DesktopReply.REFUSED)
        link.advance(12_000)
        assertEquals(R.string.desktop_refused, keyboard.notice)
        assertTrue(link.checks > before)
        assertEquals(1, link.attempts.size)
        assertTrue(link.effects.isEmpty())
    }

    @Test
    fun aFullQueueOnTheTvDelaysALongTextAndLosesNothing() {
        assertEquals(DesktopReply.REFUSED, desktopReply(RemoteException("", "INVALID_PARAMETER")))
        assertEquals(DesktopReply.REFUSED, desktopReply(RemoteException("", "FAILURE")))
        open()
        val pasted = "a".repeat(256) + "b".repeat(256)
        keyboard.text(pasted)
        link.answer(desktopReply(RemoteException("", "BUSY")))
        link.advance(400)
        assertEquals(2, link.attempts.size)
        assertSame(link.attempts[0].batch, link.attempts[1].batch)
        link.answer()
        link.answer()
        assertEquals(pasted, link.effects.joinToString("") { (it as Text).value })
        assertNull(keyboard.notice)
        assertFalse(keyboard.needsSend)
    }

    @Test
    fun failedAndExpiredWritesCannotRetry() {
        for (reply in listOf(DesktopReply.FAILED, DesktopReply.EXPIRED)) {
            open()
            val before = link.attempts.size
            keyboard.key("TAB")
            link.answer(reply)
            link.advance(12_000)
            assertEquals(before + 1, link.attempts.size)
            keyboard.focus(false)
        }
        assertTrue(link.effects.isEmpty())
    }

    @Test
    fun aLostShortcutAllowsANewPressButAnUncertainTextBatchKeepsLaterEditsManual() {
        open()
        keyboard.key("F5")
        link.answer(DesktopReply.LOST)
        link.advance(10_000)
        assertTrue(keyboard.ready)
        keyboard.key("F6")
        link.answer()
        keyboard.text("old")
        link.answer(DesktopReply.EXPIRED)
        link.advance()
        assertTrue(keyboard.needsSend)
        assertEquals(0, keyboard.draftSize)
        keyboard.text("new")
        keyboard.key("ENTER")
        assertEquals(3, keyboard.draftSize)
        keyboard.sendRemaining()
        link.answer()
        assertEquals(listOf(Key("F6"), Text("new")), link.effects)
    }

    @Test
    fun anInputChangePausesNewWritesUntilTheDesktopIsConfirmedAgain() {
        open()
        keyboard.text("first")
        keyboard.text("tail")
        link.screen = DesktopStatus.WAITING
        link.readDelay = 500
        keyboard.refresh()
        link.answer()
        keyboard.text("later")
        link.advance(500)
        assertFalse(keyboard.showing || keyboard.ordinary || keyboard.needsSend)
        assertEquals(0, keyboard.maskedCount)
        assertEquals(1, exits)
        assertEquals(1, link.attempts.size)
        assertEquals(listOf(Text("first")), link.effects)
    }

    @Test
    fun desktopDisappearingDuringRetryDropsTheBatchAndQueuedText() {
        open()
        keyboard.key("HOME")
        keyboard.text("test")
        link.screen = DesktopStatus.WAITING
        link.answer(DesktopReply.LOST)
        link.advance(1_000)
        assertFalse(keyboard.showing)
        assertEquals(1, exits)
        assertFalse(keyboard.needsSend)
        assertEquals(0, keyboard.draftSize)
        link.screen = DesktopStatus.AVAILABLE
        keyboard.refresh()
        link.advance(12_000)
        assertEquals(1, link.attempts.size)
        assertTrue(link.effects.isEmpty())
    }

    @Test
    fun closeAndLeaveInvalidateOutstandingWritesRepeatsModifiersAndLateReads() {
        open()
        keyboard.lock(ALT)
        keyboard.press("RIGHT")
        keyboard.text("test")
        val outstanding = link.attempts.single().request
        keyboard.focus(false)
        assertNull(outstanding.payload)
        assertEquals(DesktopLatch.OFF, keyboard.modifierState(ALT))
        assertFalse(keyboard.showing || keyboard.needsSend)
        link.advance(12_000)
        assertEquals(1, link.attempts.size)
        link.readDelay = 500
        keyboard.focus(true)
        keyboard.leave()
        link.advance(12_000)
        assertFalse(keyboard.showing || keyboard.ready)
        assertEquals(1, link.attempts.size)
        assertEquals(1, enters)
    }

    @Test
    fun closingDuringARetryCannotMoveOldTextOrAnAnswerIntoTheNewField() {
        open()
        keyboard.text("old")
        keyboard.text("tail")
        val old = link.attempts.single()
        link.answer(DesktopReply.LOST)
        keyboard.focus(false)
        assertNull(old.request.payload)
        open()
        keyboard.text("new")
        val current = link.attempts.last()
        assertEquals(1L, current.batch.sequence)
        old.answer(DesktopReply.REFUSED)
        assertNull(keyboard.notice)
        assertFalse(keyboard.needsSend)
        link.answer()
        link.advance(12_000)
        assertEquals(listOf(Text("new")), link.effects)
        assertEquals(2, link.attempts.size)
    }

    @Test
    fun backspaceKeepsItsPlaceInTheQueueAndUpdatesTheMaskByOneCharacter() {
        open()
        keyboard.text("文")
        keyboard.text("字🚀")
        keyboard.key("BACKSPACE")
        assertEquals(2, keyboard.maskedCount)
        link.answer()
        link.answer()
        link.answer()
        keyboard.key("BACKSPACE")
        link.answer()
        assertEquals(listOf(Text("文"), Text("字🚀"), Key("BACKSPACE"), Key("BACKSPACE")), link.effects)
        assertEquals(1, keyboard.maskedCount)
        keyboard.leave()
        assertEquals(0, keyboard.maskedCount)
    }

    @Test
    fun interruptedDraftStopsAtTheFirstQueuedKeyEvenWhenItWasBackspace() {
        for (refused in listOf(false, true)) {
            for (key in listOf("ENTER", "TAB", "BACKSPACE")) {
                for (prefix in listOf("", "ls")) {
                    open()
                    val sent = link.effects.size
                    keyboard.text("first")
                    keyboard.text(prefix)
                    keyboard.key(key)
                    keyboard.text("rm x")
                    link.answer(if (refused) DesktopReply.REFUSED else DesktopReply.LOST)
                    link.advance(10_000)
                    assertEquals(
                        if (refused) R.string.desktop_refused_dropped else R.string.desktop_lost_dropped,
                        keyboard.notice,
                    )
                    assertEquals(prefix.length, keyboard.draftSize)
                    keyboard.sendRemaining()
                    if (prefix.isNotEmpty()) link.answer()
                    link.advance(1_000)
                    assertEquals(listOfNotNull(prefix.takeIf { it.isNotEmpty() }?.let(::Text)), link.effects.drop(sent))
                    assertNull(link.attempts.last().request.payload)
                    keyboard.focus(false)
                }
            }
        }
    }

    @Test
    fun oneShotModifiersApplyOnlyToTheFirstCharacterOfAnImeCommit() {
        open()
        keyboard.modifier(CTRL)
        assertEquals(DesktopLatch.ONCE, keyboard.modifierState(CTRL))
        keyboard.text("café")
        assertEquals(DesktopLatch.OFF, keyboard.modifierState(CTRL))
        link.answer()
        link.advance()
        link.answer()
        assertEquals(listOf(Key("C", setOf(CTRL)), Text("afé")), link.effects)
    }

    @Test
    fun doubleTapAndExplicitLockPersistUntilToggled() {
        open()
        keyboard.modifier(ALT)
        link.advance(320)
        keyboard.modifier(ALT)
        assertEquals(DesktopLatch.LOCKED, keyboard.modifierState(ALT))
        keyboard.lock(SUPER)
        keyboard.modifier(SHIFT)
        keyboard.key("LEFT")
        assertEquals(DesktopLatch.OFF, keyboard.modifierState(SHIFT))
        link.answer()
        keyboard.key("RIGHT")
        link.answer()
        assertEquals(listOf(Key("LEFT", setOf(ALT, SUPER, SHIFT)), Key("RIGHT", setOf(ALT, SUPER))), link.effects)
        keyboard.modifier(ALT)
        keyboard.modifier(SUPER)
        assertEquals(DesktopLatch.OFF, keyboard.modifierState(ALT))
        assertEquals(DesktopLatch.OFF, keyboard.modifierState(SUPER))
        keyboard.modifier(CTRL)
        link.advance(321)
        keyboard.modifier(CTRL)
        assertNotEquals(DesktopLatch.LOCKED, keyboard.modifierState(CTRL))
    }

    @Test
    fun repeatsStartAtFourHundredMillisecondsSkipBusyTicksAndEndOnLift() {
        open()
        for (name in listOf("LEFT", "RIGHT", "UP", "DOWN", "DELETE", "BACKSPACE")) {
            val first = link.attempts.size
            keyboard.press(name)
            link.answer()
            link.advance(399)
            assertEquals(first + 1, link.attempts.size)
            link.advance(1)
            assertEquals(first + 2, link.attempts.size)
            link.advance(350)
            assertEquals(first + 2, link.attempts.size)
            link.answer()
            link.advance(49)
            assertEquals(first + 2, link.attempts.size)
            link.advance(1)
            assertEquals(first + 3, link.attempts.size)
            keyboard.lift()
            link.answer()
            link.advance(500)
            assertEquals(List(3) { Key(name) }, link.effects.drop(first))
        }
    }
}
