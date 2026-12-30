/**
 * Checks which kind a button shows, which Shortcuts pages a TV can open and where a dragged button
 * lands, on the JVM. In-memory values only, with no device or saved files.
 */
package app.lumoremote

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.*
import org.junit.Test

class ShortcutPagesTest {
    @Test
    fun lumoHidesStockProgramsWithoutMovingTheSavedPinsOrDroppingWebsiteControls() {
        val rows = listOf("tv", "phone", "cast").map { CustomShortcut(it, it, "https://example.org/", it) }
        val ids = listOf("33", "tv", "44", "phone", "stock:3/99", "cast", "lumo:lumoplayer", "input:page",
            "lumo:web.photos", "99999", CAST_APP_ID)
        val pins = ids.map { PinnedShortcut(it, "Same name") }
        val buttons = ShortcutList(pins, rows)
        val visible = buttons.remotePins(true, lumo = true)
        assertEquals(listOf(1, 3, 5, 6, 8, 10), visible.map { it.index })
        assertEquals(visible.dropLast(1), buttons.remotePins(true, appCast = false, lumo = true))
        assertEquals(listOf(3), buttons.remotePins(false, lumo = true).map { it.index })
        assertEquals(visible.map { it.value.app }, buttons.listed(visible.map { it.index }.toSet()).map { it.app })
        assertTrue(ShortcutList(defaultPins, emptyList()).remotePins(true, lumo = true).isEmpty())
        assertEquals(pins, buttons.remotePins(true).map { it.value })
        assertEquals(rows, buttons.custom)
    }

    @Test
    fun switchingToLumoClosesAnOpenStockDirectoryAndKeepsTheTvList() {
        for (page in listOf(AppsPage.WEB_APPS, AppsPage.CATEGORY)) {
            assertEquals(AppsPage.ADD, page.available(true, true, null, lumo = true))
            assertEquals(page, page.available(true, true, null, lumo = false))
        }
        assertEquals(AppsPage.INSTALLED, AppsPage.INSTALLED.available(true, true, null, lumo = true))
        assertEquals(AppsPage.CAST, AppsPage.CAST.available(true, true, null, lumo = true))
    }

    @Test
    fun kindFollowsHowTheButtonOpens() {
        val installed = builtInApps.filterValues { it.payload.installed }.keys
        val custom = listOf("tv", "phone", "cast").map { CustomShortcut(it, it, "https://media.example/", it) }
        val saved = ShortcutList(emptyList(), custom)
        val kinds = listOf("34", "44", "33", "tv", "cast", "phone", CAST_APP_ID).map { saved.kind(it, installed) }
        assertEquals(
            listOf(
                ShortcutKind.INSTALLED, ShortcutKind.INSTALLED, ShortcutKind.WEB_APP, ShortcutKind.WEBSITE,
                ShortcutKind.CAST, ShortcutKind.PHONE, ShortcutKind.CAST,
            ),
            kinds,
        )
        // An app from a list that was cleared is still an app.
        assertEquals(ShortcutKind.WEB_APP, saved.kind("99999", installed))
    }

    @Test
    fun pagesThatNeedTvAppsOrCastingFallBackToWhereTheyAreAllowed() {
        fun page(from: AppsPage, tvApps: Boolean, cast: Boolean, opens: String? = null) =
            from.available(tvApps, cast, opens)
        for (page in AppsPage.entries - AppsPage.FORM) assertEquals(page, page(page, true, true))
        for (page in listOf(AppsPage.INSTALLED, AppsPage.WEB_APPS, AppsPage.CATEGORY, AppsPage.CAST))
            assertEquals(AppsPage.ADD, page(page, false, true))
        assertEquals(AppsPage.SHORTCUTS, page(AppsPage.SHORTCUTS, false, false))
        assertEquals(AppsPage.ADD, page(AppsPage.CAST, true, false))
        assertEquals(AppsPage.FORM, page(AppsPage.FORM, false, false, "phone"))
        assertEquals(AppsPage.FORM, page(AppsPage.FORM, true, false, "tv"))
        assertEquals(AppsPage.ADD, page(AppsPage.FORM, false, true, "tv"))
        assertEquals(AppsPage.ADD, page(AppsPage.FORM, true, false, "cast"))
        assertEquals(AppsPage.ADD, page(AppsPage.FORM, true, true, null))
    }

    @Test
    fun castingNeedsTheOptInUnlessTheTvDoesNotReportIt() {
        assertTrue(CastReading("tv", true).allowed)
        assertTrue(CastReading("tv", null).allowed)
        assertFalse(CastReading("tv", false).allowed)
    }

    @Test
    fun aDraggedButtonTakesAPlaceOnlyWhenItIsWellInsideIt() {
        val places = listOf(Rect(0f, 0f, 100f, 50f), Rect(110f, 0f, 210f, 50f), Rect(0f, 60f, 100f, 110f))
        assertNull(placeUnder(Offset(50f, 25f), places, 0))
        assertNull(placeUnder(Offset(105f, 25f), places, 0))
        assertEquals(1, placeUnder(Offset(150f, 30f), places, 0))
        assertEquals(2, placeUnder(Offset(40f, 80f), places, 0))
        assertNull(placeUnder(Offset(160f, 85f), places, 0))
    }
}
