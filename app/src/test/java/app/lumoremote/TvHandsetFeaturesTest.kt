/**
 * Exercises per-TV optional control visibility on the JVM. Simulated reads stay in memory, run
 * synchronously and never change devices. JUnit reports stale buttons or a lost screen restore.
 */
package app.lumoremote

import java.net.SocketException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException
import org.junit.Assert.*
import org.junit.Test

class TvHandsetFeaturesTest {
    private val mode = MenuEntry(
        "picture_mode", "Picture", true, ControlKind.CHOICE, "Normal", choices = listOf("Normal", "Game")
    )
    private val timer = MenuEntry(
        "sleep_timer", "Timer", true, ControlKind.CHOICE, "Off", choices = listOf("Off", "30")
    )
    private val blank = MenuEntry("blank_screen", "Blank", true, ControlKind.ACTION)

    @Test
    fun eachKeyFollowsItsOwnFirmwareEntry() {
        for (picture in listOf(false, true)) {
            for (sleep in listOf(false, true)) {
                for (screen in listOf(false, true)) {
                    val actual = TvHandsetFeatures.from(
                        mode.takeIf { picture }, timer.takeIf { sleep }, blank.takeIf { screen }, false
                    )
                    assertEquals(TvHandsetFeatures(picture, sleep, screen), actual)
                }
            }
        }
    }

    @Test
    fun readOnlyUnknownAndEmptyOptionsDoNotCreateKeys() {
        fun noKeys(picture: MenuEntry?, sleep: MenuEntry?, screen: MenuEntry?) {
            assertEquals(TvHandsetFeatures(false, false, false), TvHandsetFeatures.from(picture, sleep, screen, false))
        }
        noKeys(timer, mode, timer)
        noKeys(mode.copy(enabled = false), timer.copy(fixed = true), blank.copy(enabled = false))
        noKeys(mode.copy(choices = emptyList()), timer.copy(choices = listOf("OFF")), null)
        noKeys(null, null, blank.copy(kind = ControlKind.INFO))
        noKeys(mode.copy(kind = ControlKind.INFO), timer.copy(enabled = false), blank.copy(fixed = true))
        noKeys(mode.copy(value = null), timer.copy(value = ""), null)
    }

    @Test
    fun theScreenCanAlwaysBeRestoredIfPreviouslyBlanked() {
        for (entry in listOf(null, blank.copy(enabled = false))) {
            assertTrue(TvHandsetFeatures.from(null, null, entry, true).screen)
            assertFalse(TvHandsetFeatures.from(null, null, entry, false).screen)
        }
    }

    @Test
    fun aTimeoutOnFirstReadAllowsOneRetryButMissingAndLockedKeysNeverPoll() {
        val option = HandsetOption()
        for (error in listOf(SocketTimeoutException(), SocketException())) {
            option.request(fresh = true).failed(error)
            assertTrue(option.retryOnPoll)
            assertFalse(option.reading)
            val retry = option.request(fresh = false)
            assertFalse(option.retryOnPoll)
            retry.failed(error)
            assertFalse(option.retryOnPoll)
        }
        option.request(fresh = true)(null)
        assertFalse(option.retryOnPoll)
        option.request(fresh = true)(mode.copy(enabled = false))
        assertFalse(option.retryOnPoll)
        option.request(fresh = true).failed(RemoteException("unsupported"))
        assertFalse(option.retryOnPoll)
        option.request(fresh = true).failed(SSLException("unverified"))
        assertFalse(option.retryOnPoll)
    }

    @Test
    fun lateFailuresAndPickerRefreshesDoNotRemoveWorkingKeysOrScheduleRetries() {
        val option = HandsetOption()
        val previous = option.request(fresh = true)
        option.request(fresh = true)(mode)
        previous.failed(SocketTimeoutException())
        option.request(fresh = false).failed(SocketException())
        assertSame(mode, option.entry)
        assertFalse(option.retryOnPoll)
        option.request(fresh = true).failed(SocketException())
        option.clear()
        assertNull(option.entry)
        assertFalse(option.retryOnPoll)
    }

    @Test
    fun switchingTvOrInputDropsThePreviousKeysAndDiscardsLateReplies() {
        val screen = HandsetOption()
        val previous = screen.request(fresh = true)
        screen.clear()
        val current = screen.request(fresh = true)
        previous(blank)
        assertFalse(TvHandsetFeatures.from(null, null, screen.entry, false).screen)
        current(blank)
        assertTrue(TvHandsetFeatures.from(null, null, screen.entry, false).screen)
        screen.request(fresh = true)(null)
        assertFalse(TvHandsetFeatures.from(null, null, screen.entry, false).screen)
    }

    @Test
    fun unreadOptionsKeepTheirDisabledKeysUntilTheMenuAnswers() {
        val pending = TvHandsetFeatures.from(null, null, null, false, false, false, false)
        assertTrue(pending.showPicture && pending.showSleep && pending.showScreen)
        assertFalse(pending.picture || pending.sleep || pending.screen)
        val missing = TvHandsetFeatures.from(null, null, null, false)
        assertFalse(missing.showPicture || missing.showSleep || missing.showScreen)
        val offered = TvHandsetFeatures.from(mode, timer, blank, false, false, false, false)
        assertTrue(offered.picture && offered.showPicture && offered.sleep && offered.screen)
    }

    @Test
    fun anOptionIsAnsweredByAReplyOrFailureAndResetBySwitchingSource() {
        val option = HandsetOption()
        assertFalse(option.answered)
        option.request(fresh = true)(null)
        assertTrue(option.answered)
        option.request(fresh = false)
        assertTrue(option.answered)
        option.request(fresh = true).also { assertFalse(option.answered) }.failed(SSLException("closed"))
        assertTrue(option.answered)
        val late = option.request(fresh = true)
        option.clear()
        late(mode)
        assertFalse(option.answered)
        assertNull(option.entry)
    }
}
