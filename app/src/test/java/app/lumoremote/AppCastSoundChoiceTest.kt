/**
 * Checks the app-sharing sound preference on the JVM. No prompts, storage or threads are
 * involved. Assertions catch skipped notices or repeat prompts after declining sound.
 */
package app.lumoremote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppCastSoundChoiceTest {
    @Test
    fun firstShareAndLaterSharesWithPermissionAlwaysOfferTheNotice() {
        val first = AppCastSoundChoice.read(null)
        assertEquals(AppCastSoundChoice.ASK, first)
        assertTrue(first.reviewed(granted = false).offerSound)
        assertTrue(first.reviewed(granted = true).offerSound)
        val enabled = AppCastSoundChoice.read(AppCastSoundChoice.ENABLED.name)
        assertTrue(enabled.reviewed(granted = true).offerSound)
    }

    @Test
    fun optingOutOrDenyingPermissionStaysPictureOnlyEvenAfterAnExternalGrant() {
        for (choice in listOf(AppCastSoundChoice.DISABLED, AppCastSoundChoice.DENIED)) {
            val restored = AppCastSoundChoice.read(choice.name)
            assertEquals(choice, restored)
            assertFalse(restored.reviewed(granted = false).offerSound)
            assertFalse(restored.reviewed(granted = true).offerSound)
        }
        assertFalse(AppCastSoundChoice.read("unknown").offerSound)
    }

    @Test
    fun revokedOrExpiredPermissionStopsAutomaticPrompts() {
        val revoked = AppCastSoundChoice.ENABLED.reviewed(granted = false)
        assertEquals(AppCastSoundChoice.DENIED, revoked)
        assertFalse(revoked.offerSound)
    }

    @Test
    fun reEnablingOnlyRequiresAndroidSettingsWhenTheSystemCannotAskAgain() {
        val denied = AppCastSoundChoice.DENIED
        assertTrue(denied.needsSettings(granted = false, canAskAgain = false))
        assertFalse(denied.needsSettings(granted = false, canAskAgain = true))
        assertFalse(denied.needsSettings(granted = true, canAskAgain = false))
        assertFalse(AppCastSoundChoice.ASK.needsSettings(granted = false, canAskAgain = false))
        assertFalse(AppCastSoundChoice.DISABLED.needsSettings(granted = false, canAskAgain = false))
    }
}
