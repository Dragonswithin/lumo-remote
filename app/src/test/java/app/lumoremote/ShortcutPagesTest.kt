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
    fun lumoOnlyBlocksTheStockBrowserAndKeepsAllSavedButtons() {
        val rows = listOf("tv", "phone", "cast").map { CustomShortcut(it, it, "https://example.org/", it) }
        val pins = rows.map { PinnedShortcut(it.id, it.name) }
        val buttons = ShortcutList(pins, rows)
        assertTrue(buttons.lumoWebsite("tv"))
        assertTrue(buttons.lumoWebsite("42", catalogWebPage = true))
        for (id in listOf("phone", "cast", CAST_APP_ID, "lumo:web.photos", "lumo:lumoplayer")) {
            assertFalse(buttons.lumoWebsite(id, catalogWebPage = true))
        }
        assertFalse(buttons.lumoWebsite("33"))
        assertEquals(pins, buttons.remotePins(true).map { it.value })
        assertEquals(rows, buttons.custom)
    }

    @Test
    fun lumoDirectoryOmitsBrowserPayloadsAndCreatingTvWebsitesOnlyOnThatTv() {
        val website = ListedApp("42", "Page", R.string.category_other, webPage = true)
        val fixed = ListedApp("33", "Fixed app", R.string.category_other)
        val apps = listOf(website, fixed)
        assertEquals(listOf(fixed), webAppCategories(apps, lumo = true).values.flatten())
        assertEquals(setOf(fixed, website, jellyfinListing), webAppCategories(apps).values.flatten().toSet())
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
