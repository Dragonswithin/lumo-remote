/**
 * Exercises the Player row window, numeric bookmarks and announcement counts on the JVM.
 * A deterministic in-memory TV cuts some pages short. No waiting, network or storage.
 * JUnit reports any change in order, scroll position, bounds or list ownership.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class LibraryWindowTest {
    private val token = "ab".repeat(16)
    private val artists = List(1_000) { index ->
        LibraryRow(index.toString(16).padStart(32, '0'), "artist", "Artist $index", "", null, null, setOf("LIST"))
    }

    // The next wire offset deliberately differs from the number of displayed rows.
    private fun page(cursor: LibraryCursor, limit: Int): LibraryPage {
        val start = cursor.index
        assertEquals(2 * start, cursor.offset)
        val size = if (start % 3 == 0) limit - 3 else limit
        val end = minOf(start + size, artists.size)
        return LibraryPage(token, artists.subList(start, end), if (end < artists.size) 2 * end else null)
    }

    private fun scroll(limit: Int, header: Boolean) {
        var window = LibraryWindow(LibraryBookmark())
        val announced = mutableListOf<LibraryRow>()
        var peak = 0
        var recovered = false
        var lostAnchor: Pair<LibraryViewport, LibraryRow>? = null

        fun receive(cursor: LibraryCursor, view: LibraryViewport) {
            val reply = page(cursor, limit)
            if (!recovered && cursor.index >= 500) {
                // The TV already produced the page. Save only the position through the loss.
                // Apply the poll result for that same cursor, then refill any visible holes.
                val bookmark = window.remember(view)
                lostAnchor = view to window.rows.getValue(view.first)
                window = LibraryWindow(bookmark)
                assertTrue(window.rows.isEmpty())
                assertEquals("", window.list)
                assertEquals(cursor, bookmark.cursor(cursor.index))
                assertEquals(view, bookmark.view)
                recovered = true
            }
            val added = window.added(reply, cursor)
            announced += reply.rows.takeLast(added)
            window = window.receive(cursor, reply, view)
            assertEquals(0, window.added(reply, cursor))
            peak = maxOf(peak, window.rows.size)
            assertTrue(window.rows.size <= 200)
            assertEquals(window.rows.keys.map(artists::get), window.page.rows)
            assertEquals(token, window.page.list)
        }

        fun visible(index: Int): LibraryRow {
            val first = minOf(index, artists.size - 4)
            val top = if (header && first > 0) first + 1 else first
            val view = LibraryViewport(first, first + 3, top, index % 47)
            var reads = 0
            while (true) {
                val cursor = window.missing(view) ?: break
                assertTrue("Visible rows must fill in a bounded number of reads", ++reads <= 6)
                receive(cursor, view)
            }
            lostAnchor?.let { (anchor, row) ->
                assertEquals(anchor, window.remember(view).view)
                assertEquals(row, window.rows[anchor.first])
                lostAnchor = null
            }
            for (i in view.first..view.last) assertEquals(artists[i], window.rows[i])
            return window.rows.getValue(index)
        }

        receive(LibraryCursor(), LibraryViewport())
        assertEquals(artists.take(limit - 3), announced)
        assertEquals(artists, artists.indices.map(::visible))
        assertTrue(recovered)
        assertEquals(artists.size, window.count)
        assertFalse(window.more)
        assertEquals(artists, announced)
        assertEquals(artists.asReversed(), artists.indices.reversed().map(::visible))
        assertEquals(artists, announced)
        assertEquals(200, peak)
        // Returning through offset zero has started another snapshot. Its end is unknown.
        assertTrue(window.more)
        assertEquals(window.rows.size, window.count)
        assertEquals(artists.take(window.count), window.page.rows)
        assertEquals(artists, artists.indices.map(::visible))
        assertEquals(artists, announced)
        assertEquals(artists.size, window.count)
        assertFalse(window.more)
    }

    @Test
    fun wifiScrollsBothWaysThroughAThousandArtistsWithASearchHeader() = scroll(20, header = true)

    @Test
    fun bluetoothScrollsBothWaysThroughAThousandArtistsWithoutAHeader() = scroll(8, header = false)

    @Test
    fun prefetchBeginsExactlyThreeRowsBeforeTheEdgeAndStopsAtTheEnd() {
        val start = LibraryCursor()
        val empty = LibraryWindow(LibraryBookmark())
        assertNull(empty.missing(LibraryViewport()))
        val first = LibraryPage(token, artists.take(8), 21)
        val window = empty.receive(start, first, LibraryViewport())
        assertNull(window.missing(LibraryViewport(1, 4)))
        val next = LibraryCursor(8, 21)
        assertEquals(next, window.missing(LibraryViewport(2, 5)))
        val last = window.receive(next, LibraryPage(token, artists.subList(8, 10), null), LibraryViewport(2, 5))
        assertFalse(last.more)
        assertNull(last.missing(LibraryViewport(6, 9)))
    }

    @Test
    fun returningToASourceRestoresItsHeaderAndPixelOffsetAcrossASmallerLimit() {
        val view = LibraryViewport(first = 14, last = 16, top = 15, pixels = 39)
        val initial = LibraryWindow(LibraryBookmark()).receive(LibraryCursor(), page(LibraryCursor(), 20), view)
        val bookmark = initial.remember(view)
        assertEquals(LibraryCursor(), bookmark.cursor())
        assertEquals(LibraryCursor(17, 34), bookmark.cursor(17))
        var restored = LibraryWindow(bookmark)
        assertTrue(restored.page.rows.isEmpty())
        var cursor = bookmark.cursor()
        for (start in listOf(0, 5, 13)) {
            assertEquals(start, cursor.index)
            val reply = page(cursor, 8)
            // The final Bluetooth read overlaps the end of the old Wi-Fi page.
            assertEquals(if (start == 13) 4 else 0, restored.added(reply, cursor))
            restored = restored.receive(cursor, reply, bookmark.view)
            assertTrue(restored.count > view.last)
            if (start != 13) cursor = checkNotNull(restored.missing(bookmark.view))
        }
        assertEquals(15, bookmark.view.top)
        assertEquals(39, bookmark.view.pixels)
        assertEquals(artists[14], restored.rows[bookmark.view.first])
        assertNull(restored.missing(bookmark.view))
    }

    @Test
    fun onlyTruncationShowsTheLimitAndNoContinuationCanLoadRow5001() {
        for (size in listOf(8, 20)) {
            val cursor = LibraryCursor(5_000 - size, 5_000 - size)
            val view = LibraryViewport(4_996, 4_999)
            val page = LibraryPage(token, artists.take(size), 5_000)
            val empty = LibraryWindow(LibraryBookmark())
            val full = empty.receive(cursor, page, view)
            assertEquals(5_000, full.count)
            assertTrue(full.limited)
            assertFalse(full.more)
            assertNull(full.missing(view))
            val exact = empty.receive(cursor, page.copy(nextOffset = null), view)
            assertFalse(exact.more)
            assertFalse(exact.limited)
            val across = LibraryCursor(cursor.index + 1, cursor.offset + 1)
            val overshoot = empty.receive(across, page.copy(nextOffset = null), view)
            assertTrue(overshoot.limited)
            assertEquals(size - 1, empty.added(page, across))
            assertEquals(4_999, overshoot.rows.keys.max())
            val earlier = full.receive(
                LibraryCursor(size, size), LibraryPage(token, artists.subList(size, 2 * size), 2 * size), view,
            )
            assertTrue(earlier.limited)
            assertFalse(earlier.more)
            val fresh = full.receive(LibraryCursor(), LibraryPage(token, artists.take(size), size), LibraryViewport())
            assertFalse(fresh.limited)
            assertTrue(fresh.more)
            assertEquals(size, fresh.count)
        }
    }

    @Test
    fun reversingAtTheCacheBoundaryRefreshesExpiredNearbyReferences() {
        var window = LibraryWindow(LibraryBookmark())
        fun read(start: Int, view: LibraryViewport) {
            val reply = LibraryPage(token, artists.subList(start, start + 20), start + 20)
            window = window.receive(LibraryCursor(start, start), reply, view)
        }
        for (start in 0..200 step 20) read(start, LibraryViewport(start, start + 4))
        val view = LibraryViewport(21, 24)
        read(0, view)
        assertNull(window.rows[21])
        assertNull(window.rows[219])
        assertEquals(LibraryCursor(20, 20), window.missing(view))
        read(20, view)
        assertNull(window.missing(view))
        assertEquals(artists[21], window.rows[21])
    }

    @Test
    fun discardingBothRowsAndBookmarkOnRevocationResetsHistoryAndAnnouncements() {
        val first = LibraryCursor()
        val view = LibraryViewport(2, 4, 3, 21)
        val reply = page(first, 8)
        var window = LibraryWindow(LibraryBookmark()).receive(first, reply, view)
        assertEquals(0, window.added(reply, first))
        assertEquals(LibraryCursor(5, 10), window.remember(view).cursor(5))
        window = LibraryWindow(LibraryBookmark())
        assertEquals(0, window.count)
        assertEquals("", window.list)
        assertTrue(window.page.rows.isEmpty())
        assertEquals(LibraryBookmark(), window.remember(LibraryViewport()))
        assertEquals(reply.rows.size, window.added(reply, first))
    }

    @Test
    fun aDifferentListAndAnEmptyContinuingPageCannotReplaceGoodRows() {
        val first = LibraryCursor()
        val view = LibraryViewport()
        val reply = page(first, 8)
        val window = LibraryWindow(LibraryBookmark()).receive(first, reply, view)
        val cursor = checkNotNull(window.missing(LibraryViewport(1, 4)))
        assertThrows(IllegalArgumentException::class.java) {
            window.receive(cursor, page(cursor, 8).copy(list = "cd".repeat(16)), view)
        }
        assertThrows(IllegalArgumentException::class.java) {
            window.receive(cursor, LibraryPage(token, emptyList(), 19), view)
        }
        assertEquals(reply.rows, window.page.rows)
        assertEquals(reply.rows.size, window.count)
    }

    @Test
    fun aChangedSnapshotSkipsRepeatedReferencesAndAdvancesEvenOnAnAllDuplicatePage() {
        val first = LibraryCursor()
        val view = LibraryViewport(0, 1)
        var window = LibraryWindow(LibraryBookmark()).receive(first, LibraryPage(token, artists.take(2), 5), view, 1)
        val duplicate = LibraryPage(token, artists.take(2), 11)
        val cursor = checkNotNull(window.missing(view))
        assertEquals(LibraryCursor(2, 5), cursor)
        assertEquals(0, window.added(duplicate, cursor))
        window = window.receive(cursor, duplicate, view, 60_002)
        assertEquals(artists.take(2), window.page.rows)
        val next = checkNotNull(window.missing(view))
        assertEquals(LibraryCursor(2, 11), next)
        val sameName = artists[2].copy(name = artists[1].name)
        val changed = LibraryPage(token, listOf(artists[1], sameName, sameName, artists[3]), null)
        assertEquals(2, window.added(changed, next))
        window = window.receive(next, changed, view, 60_004)
        assertEquals(artists.take(2) + sameName + artists[3], window.page.rows)
        assertEquals(4, window.count)
        assertFalse(window.more)
        assertNull(window.missing(view))
    }

    @Test
    fun aReferenceMovingFromTheTailLeavesNoSecondCopyOrHole() {
        val view = LibraryViewport(2, 3)
        var window = LibraryWindow(LibraryBookmark()).receive(
            LibraryCursor(), LibraryPage(token, artists.take(6), null), view,
        )
        val moved = LibraryPage(token, listOf(artists[5]), 13)
        window = window.receive(LibraryCursor(2, 7), moved, view, 1)
        assertEquals(artists.take(2) + artists[5], window.page.rows)
        assertEquals(LibraryCursor(3, 13), window.missing(view))
        window = window.receive(LibraryCursor(3, 13), LibraryPage(token, artists.subList(2, 5), null), view, 2)
        assertEquals(6, window.count)
        assertEquals(artists.take(6).toSet(), window.page.rows.toSet())
        assertNull(window.missing(view))
    }

    @Test
    fun previouslyFinalPageCanGrowAndThenShrinkWithoutChangingListId() {
        val view = LibraryViewport(2, 3)
        val first = LibraryCursor()
        val second = LibraryCursor(2, 8)
        var window = LibraryWindow(LibraryBookmark()).receive(first, LibraryPage(token, artists.take(2), 8), view)
        val page = LibraryPage(token, artists.subList(2, 4), null)
        window = window.receive(second, page, view, 10)
        assertFalse(window.more)
        window = window.receive(second, page.copy(nextOffset = 19), view, 60_011)
        assertEquals(LibraryCursor(4, 19), window.missing(view))
        window = window.receive(LibraryCursor(4, 19), LibraryPage(token, artists.subList(4, 6), null), view, 60_012)
        assertEquals(6, window.count)
        window = window.receive(second, LibraryPage(token, emptyList(), null), view, 120_013)
        assertEquals(artists.take(2), window.page.rows)
        assertEquals(2, window.count)
        assertNull(window.missing(view))
        assertEquals(first, window.remember(view).cursor(5))
    }

    @Test
    fun rereadingFromZeroReplacesStaleRowsEvenWithinAMinute() {
        val view = LibraryViewport()
        val first = LibraryCursor()
        var window = LibraryWindow(LibraryBookmark()).receive(first, LibraryPage(token, artists.take(2), 2), view)
        window = window.receive(LibraryCursor(2, 2), LibraryPage(token, artists.subList(2, 4), null), view, 1)
        window = window.receive(first, LibraryPage(token, listOf(artists[3]), 9), view, 2)
        assertEquals(listOf(artists[3]), window.page.rows)
        assertEquals(LibraryCursor(1, 9), window.missing(view))
        assertEquals(LibraryCursor(1, 9), window.remember(view).cursor(4))
    }

    @Test
    fun anEarlyEndDropsOldRowsAndOffsetsPastTheNewBoundary() {
        val view = LibraryViewport(2, 4)
        val first = LibraryCursor()
        val initial = LibraryWindow(LibraryBookmark()).receive(first, page(first, 20), view)
        val shorter = initial.receive(first, LibraryPage(token, artists.take(6), null), view)
        assertEquals(6, shorter.count)
        assertFalse(shorter.more)
        assertEquals(artists.take(6), shorter.page.rows)
        assertEquals(first, shorter.remember(view).cursor(17))
        assertEquals(0, shorter.added(page(first, 20), first))
    }
}
