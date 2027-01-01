/**
 * Tests live keyboard state with delayed in-memory key replies. Runs synchronously on the JVM
 * without disk or device access. JUnit reports ordering, validation and cancellation failures.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class RemoteTypingTest {
    private var enabled = true
    private val sends = mutableListOf<Pair<String, Int>>()
    private val fields = mutableListOf<String>()
    private val replies = ArrayDeque<(TypingFailure?) -> Unit>()
    private val keyboard =
        RemoteTyping({ enabled }) { (text, back, field), done ->
            sends += text to back
            fields += field
            replies.addLast(done)
        }

    private fun complete(failure: Guidance? = null) = replies.removeFirst()(failure?.let { TypingFailure(it) })

    @Test
    fun samsungDoneWaitsForTheLastWholeFieldAndIsNeverImplicit() {
        val events = mutableListOf<String>()
        val field = RemoteTyping({ enabled }, SamsungProtocol::typingError, { events += "Done" }) { edit, done ->
            events += edit.field
            replies.addLast(done)
        }
        assertFalse(field.canErase)
        field.erase()
        field.done()
        assertTrue(events.isEmpty())
        field.edit("café")
        field.edit("café🚀")
        assertTrue(field.canErase)
        field.done()
        field.finish()
        field.edit("次")
        complete()
        assertEquals(listOf("café", "café🚀"), events)
        complete()
        assertEquals(listOf("café", "café🚀", "Done", "次"), events)
        complete()
        field.edit("次🚀")
        complete()
        field.erase()
        complete()
        assertEquals("次", events.last())
        field.finish()
        assertEquals(1, events.count { it == "Done" })
        for (bad in listOf("abc\n", "\u0000", "\u2028", "\udc00", "a".repeat(201))) {
            field.edit(bad)
            assertNotNull(field.problem)
            assertEquals("", field.text)
            assertThrows(IllegalArgumentException::class.java) { SamsungProtocol.text(bad) }
        }
    }

    @Test
    fun middleEditReplacesOnlyTheChangedSuffixAndRejectsAnUnsupportedPasteInFull() {
        keyboard.edit("abdc")
        for (value in listOf("café", "a🚀z", "a".repeat(201))) {
            keyboard.edit(value)
            assertNotNull(keyboard.problem)
            assertEquals("abdc", keyboard.text)
        }
        keyboard.edit("abcd")
        assertNull(keyboard.problem)
        assertEquals(listOf("abdc" to 0), sends)
        complete()
        assertEquals("cd" to 2, sends.last())
        complete()
        keyboard.erase()
        assertEquals("abc", keyboard.text)
        assertEquals("" to 1, sends.last())
        complete()
        assertTrue(replies.isEmpty())
    }

    /** A Samsung TV replaces its whole field, so an earlier field's text must never come back. */
    @Test
    fun theWholeFieldIsReportedAndStartsEmptyInEachSession() {
        keyboard.edit("abdc")
        complete()
        keyboard.edit("abcd")
        complete()
        keyboard.erase()
        complete()
        keyboard.finish()
        keyboard.edit("x")
        complete()
        keyboard.edit("xy")
        complete(Guidance(R.string.typing_length))
        keyboard.edit("z")
        complete()
        assertEquals(listOf("abdc", "abcd", "abc", "x", "xy", "z"), fields)
        // Backspace in an empty field reaches text the TV already had. There is nothing left to show.
        keyboard.finish()
        keyboard.erase()
        assertEquals("", fields.last())
    }

    @Test
    fun aNewSessionNeverEditsTextFromAFieldThatAlreadyLostFocus() {
        keyboard.edit("a")
        keyboard.edit("ab")
        keyboard.edit("abc")
        keyboard.finish()
        assertEquals("", keyboard.text)
        keyboard.edit("x")
        complete()
        assertEquals("x", keyboard.text)
        complete()
        complete()
        assertEquals(listOf("a" to 0, "bc" to 0, "x" to 0), sends)
        assertTrue(replies.isEmpty())
        assertEquals("x", keyboard.text)
    }

    @Test
    fun extraDeletesRespectTheBackspaceLimitAndPrecedeReplacementText() {
        keyboard.edit("a".repeat(200))
        keyboard.edit("")
        keyboard.erase()
        keyboard.erase()
        keyboard.edit("ab")
        complete()
        assertEquals("" to 200, sends.last())
        complete()
        assertEquals("ab" to 2, sends.last())
        complete()
        assertTrue(replies.isEmpty())
    }

    @Test
    fun changingRemotesOrPowerStateDiscardsPendingEditsAndLateReplies() {
        keyboard.edit("one")
        keyboard.edit("one more")
        keyboard.clear()
        keyboard.edit("two")
        keyboard.edit("two more")
        complete(Guidance(R.string.no_device_response))
        assertNull(keyboard.problem)
        assertEquals("two more", keyboard.text)
        enabled = false
        complete()
        keyboard.edit("three")
        keyboard.erase()
        assertEquals("", keyboard.text)
        assertEquals(listOf("one" to 0, "two" to 0), sends)
        assertTrue(replies.isEmpty())
    }

    @Test
    fun uncertainBatchAndLaterEditKeepOnlyUnsentTextUntilExplicitSend() {
        val sent = "m".repeat(16)
        keyboard.edit(sent + "a")
        keyboard.edit(sent + "ab")
        val notice = Guidance(R.string.typing_interrupted)
        replies.removeFirst()(TypingFailure(notice, 1))
        assertEquals("ab", keyboard.text)
        assertEquals(notice, keyboard.problem)
        assertTrue(keyboard.needsSend)
        keyboard.erase()
        keyboard.edit("ac")
        assertEquals(1, sends.size)
        assertTrue(replies.isEmpty())
        keyboard.sendRemaining()
        keyboard.sendRemaining()
        assertEquals(listOf(sent + "a" to 0, "ac" to 0), sends)
        assertFalse(keyboard.needsSend)
        complete()
        assertNull(keyboard.problem)
    }

    @Test
    fun closeBeforeOrAfterFailureNeverRecoversTextFromAnOldField() {
        for (before in listOf(true, false)) {
            keyboard.edit("a".repeat(18))
            if (before) keyboard.finish()
            replies.removeFirst()(TypingFailure(Guidance(R.string.typing_interrupted), 2))
            if (!before) keyboard.finish()
            assertEquals("", keyboard.text)
            assertFalse(keyboard.needsSend)
            keyboard.sendRemaining()
            assertTrue(replies.isEmpty())
        }
    }

    @Test
    fun oldFailureCanOnlyKeepTheNewFieldsOwnTextAndClearingDoesNotResumeLiveSending() {
        keyboard.edit("a".repeat(18))
        keyboard.finish()
        keyboard.edit("new")
        replies.removeFirst()(TypingFailure(Guidance(R.string.typing_interrupted), 2))
        assertEquals("new", keyboard.text)
        keyboard.edit("")
        keyboard.sendRemaining()
        keyboard.edit("other")
        assertTrue(keyboard.needsSend)
        assertTrue(replies.isEmpty())
        keyboard.sendRemaining()
        assertEquals("other" to 0, sends.last())
        complete()
    }

    @Test
    fun emptyManualDraftDeletesOncePerPressWithoutSendingNewTextOnReply() {
        keyboard.edit("a".repeat(18))
        replies.removeFirst()(TypingFailure(Guidance(R.string.typing_interrupted), 2))
        keyboard.edit("")
        keyboard.erase()
        keyboard.erase()
        keyboard.edit("new")
        complete()
        complete()
        assertTrue(keyboard.needsSend)
        assertEquals("new", keyboard.text)
        assertEquals(listOf("" to 1, "" to 1), sends.drop(1))
        keyboard.sendRemaining()
        assertEquals("new" to 0, sends.last())
        complete()
    }

    @Test
    fun correctionsAcrossTheUncertainPrefixDoNotResendItsUnchangedSuffix() {
        fun recover(vararg edits: String): String {
            keyboard.finish()
            keyboard.edit("abcdef")
            edits.forEach(keyboard::edit)
            replies.removeFirst()(TypingFailure(Guidance(R.string.typing_interrupted), 2))
            return keyboard.text
        }
        assertEquals("efnew", recover("abcdefnew"))
        assertEquals("Xef", recover("aXcdef"))
        assertEquals("f", recover("af"))
        assertEquals("", recover("a"))
        assertEquals("ef", recover())
        assertEquals("efg", recover("acdef", "acdefg"))
        assertEquals("ef", recover("acdef", "acdefg", "acdef"))
        assertEquals("f", recover("abcdf"))
    }

    @Test
    fun failureDoesNotResendUncertainInput() {
        keyboard.erase()
        keyboard.edit("more")
        val reason = Guidance(R.string.no_device_response)
        complete(reason)
        assertEquals(reason, keyboard.problem)
        assertEquals("", keyboard.text)
        keyboard.edit("retry")
        assertNull(keyboard.problem)
        complete()
        assertEquals(listOf("" to 1, "retry" to 0), sends)
    }
}
