/**
 * Scripts initial GATT callbacks and elapsed time on the JVM. No Android, radio, sleeping or
 * storage. Assertions check the order of ownership changes and terminal failures.
 */
package app.lumoremote

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class GattHandshakeTest {
    private class Link {
        var elapsed = 0L
        val handshake = GattHandshake { TimeUnit.MILLISECONDS.toNanos(elapsed) }
        val events = mutableListOf<String>()
        val callbacks = mutableListOf<(Int, Boolean) -> Unit>()
        var allowed = true
        var radio = true
        var afterClose: () -> Unit = {}
        private var owner: Int? = null

        private fun release() {
            val id = owner ?: return
            events.add("close $id")
            owner = null
            afterClose()
        }

        fun connect(action: ((Int, Boolean) -> Unit) -> Unit) {
            handshake.connect(3000, {
                if (!allowed) throw SecurityException()
                radio
            }, ::release) { report ->
                assertNull(owner)
                callbacks.add(report)
                owner = callbacks.size
                events.add("open $owner")
                action(report)
            }
        }
    }

    @Test
    fun transientFailureClosesOldGattBeforeFreshAttemptAndIgnoresOldCallbacks() {
        for (status in listOf(0, 0x13, 0x3e, 133, 257)) {
            val link = Link()
            link.connect { report ->
                if (link.callbacks.size == 1) report(status, false)
                else {
                    assertNotSame(link.callbacks.first(), report)
                    link.callbacks.first()(0, true)
                    report(0, true)
                    link.callbacks.first()(133, false)
                }
            }
            assertEquals(listOf("open 1", "close 1", "open 2"), link.events)
        }
    }

    @Test
    fun twoFailuresCloseBothAndNeverTryAThirdTime() {
        val link = Link()
        assertThrows(IOException::class.java) { link.connect { it(133, false) } }
        assertEquals(listOf("open 1", "close 1", "open 2", "close 2"), link.events)
    }

    @Test
    fun firstSuccessEndsRetryEligibilityEvenIfDisconnectedBeforeTheWorkerResumes() {
        val link = Link()
        assertThrows(IOException::class.java) {
            link.connect { report ->
                report(0, true)
                report(0x13, false)
            }
        }
        assertEquals(listOf("open 1", "close 1"), link.events)
    }

    @Test
    fun cancellationBetweenAttemptsStopsBeforeAnotherOpen() {
        val link = Link()
        link.afterClose = link.handshake::cancel
        assertThrows(IOException::class.java) { link.connect { it(133, false) } }
        assertEquals(listOf("open 1", "close 1"), link.events)
    }

    @Test
    fun timeConsumedByFirstCloseCountsAgainstTheOriginalDeadline() {
        val link = Link()
        link.afterClose = { link.elapsed = 3000 }
        assertThrows(SocketTimeoutException::class.java) { link.connect { it(133, false) } }
        assertEquals(listOf("open 1", "close 1"), link.events)
    }

    @Test
    fun secondAttemptCannotOutliveTheFirstDeadline() {
        val link = Link()
        assertThrows(SocketTimeoutException::class.java) {
            link.connect { report ->
                link.elapsed += 1600
                if (link.callbacks.size == 1) report(133, false) else report(0, true)
            }
        }
        assertEquals(listOf("open 1", "close 1", "open 2", "close 2"), link.events)
    }

    @Test
    fun timeoutAuthenticationAndLocalDisconnectAreTerminal() {
        for (status in listOf(8, 147, 5, 0x16)) {
            val link = Link()
            assertThrows(IOException::class.java) { link.connect { it(status, false) } }
            assertEquals(listOf("open 1", "close 1"), link.events)
        }
    }

    @Test
    fun radioOffAndDeniedPermissionBlockFirstAndSecondAttempts() {
        for (between in listOf(false, true)) {
            val off = Link()
            val denied = Link()
            if (between) {
                off.afterClose = { off.radio = false }
                denied.afterClose = { denied.allowed = false }
            } else {
                off.radio = false
                denied.allowed = false
            }
            assertThrows(IOException::class.java) { off.connect { it(133, false) } }
            assertThrows(SecurityException::class.java) { denied.connect { it(133, false) } }
            val expected = if (between) listOf("open 1", "close 1") else emptyList()
            assertEquals(expected, off.events)
            assertEquals(expected, denied.events)
        }
    }
}
