/**
 * Keeps the nearest 200 Player rows in memory. Numeric boundaries let a list be reread in
 * either direction without assuming that the TV filled LIMIT. Pure UI-thread calculations,
 * no storage or I/O. A different list cannot supply rows for the current one.
 */
package app.lumoremote

import java.util.TreeMap

internal const val LIBRARY_ROWS = 200
private const val AHEAD = 3
private const val SNAPSHOT_MS = 60_000L

internal data class LibraryCursor(val index: Int = 0, val offset: Int = 0)

/** LazyColumn indices include the optional header. The visible range counts only library rows. */
internal data class LibraryViewport(
    val first: Int = 0,
    val last: Int = 0,
    val top: Int = 0,
    val pixels: Int = 0,
)

/** Keep positions, never rows or thumbnails, when going into a folder. */
internal data class LibraryBookmark(
    val view: LibraryViewport = LibraryViewport(),
    val offsets: Map<Int, Int> = mapOf(0 to 0),
    val high: Int = 0,
) {
    fun cursor(index: Int = view.first): LibraryCursor {
        val start = offsets.keys.filter { it <= index }.maxOrNull() ?: 0
        return LibraryCursor(start, offsets.getValue(start))
    }
}

internal class LibraryWindow private constructor(
    val list: String,
    val rows: Map<Int, LibraryRow>,
    val count: Int,
    val more: Boolean,
    val limited: Boolean,
    private val offsets: Map<Int, Int>,
    private val high: Int,
    private val recent: Set<Int>,
    private val lastPage: Long?,
) {
    constructor(bookmark: LibraryBookmark) :
        this("", emptyMap(), 0, true, false, bookmark.offsets, bookmark.high, emptySet(), null)

    val page get() = LibraryPage(list, rows.values.toList(), null)

    fun remember(view: LibraryViewport) = LibraryBookmark(view, offsets, high)

    fun missing(view: LibraryViewport): LibraryCursor? {
        if (count == 0) return null
        val first = view.first.coerceIn(0, count - 1)
        val last = view.last.coerceIn(first, count - 1)
        // Fill visible holes first. Prefetch behind the finger as well as ahead.
        val end = minOf(last + AHEAD, if (more) count else count - 1)
        val index = (first..end).firstOrNull { it !in rows }
            ?: (first - 1 downTo maxOf(0, first - AHEAD)).firstOrNull { it !in rows }
            ?: return null
        return remember(view).cursor(index)
    }

    // A changed snapshot may repeat part or all of the preceding page. Keep its first
    // position. A reread of the same positions must still be able to replace those rows.
    private fun distinctRows(page: LibraryPage, cursor: LibraryCursor): List<LibraryRow> {
        val seen = mutableSetOf<String>()
        for ((index, row) in rows) if (index < cursor.index) seen += row.ref
        return page.rows.filter { seen.add(it.ref) }
    }

    /** Only genuinely new rows extend the announced range. Rereads never repeat it. */
    fun added(page: LibraryPage, cursor: LibraryCursor): Int {
        val end = minOf(LIBRARY_MAX_OFFSET, cursor.index + distinctRows(page, cursor).size)
        return (end - maxOf(high, cursor.index)).coerceAtLeast(0)
    }

    fun receive(cursor: LibraryCursor, incoming: LibraryPage, view: LibraryViewport, now: Long = 0): LibraryWindow {
        require(list.isEmpty() || list == incoming.list)
        require(incoming.nextOffset == null || incoming.rows.isNotEmpty())
        val start = cursor.index
        val unique = distinctRows(incoming, cursor)
        val end = minOf(LIBRARY_MAX_OFFSET, start + unique.size)
        // A natural end at exactly 5,000 has no continuation. Only promise more if the
        // server offered another page or this response itself crossed the boundary.
        val atLimit = end == LIBRARY_MAX_OFFSET && (incoming.nextOffset != null || start + unique.size > end)
        val terminal = incoming.nextOffset == null || atLimit
        val data = TreeMap(rows)
        val reads = LinkedHashSet(recent)
        val marks = offsets.toMutableMap()
        // OFFSET 0 always starts fresh. A delayed reply or changed ordering can also make
        // the old tail and its offsets invalid. Keep just enough room for the scroll anchor.
        val restart = cursor.offset == 0 || lastPage == null || now - lastPage > SNAPSHOT_MS ||
            unique.size != incoming.rows.size || moved(start, unique)
        if (restart || terminal) {
            data.tailMap(end).clear()
            reads.removeAll { it >= end }
            marks.keys.removeAll { it >= end && it != 0 }
        }
        if (end > start) marks[start] = cursor.offset
        for (position in start until end) {
            data[position] = unique[position - start]
            reads.remove(position)
            reads.add(position)
        }
        // Even a page of duplicates advances the wire cursor, without adding a blank row.
        if (!terminal) marks[end] = requireNotNull(incoming.nextOffset)
        val middle = (view.first + view.last) / 2
        while (data.size > LIBRARY_ROWS) {
            if (middle - data.firstKey() >= data.lastKey() - middle) data.pollFirstEntry()
            else data.pollLastEntry()
        }
        // On a reversal the TV may expire a nearby reference before the farthest row.
        // Refill these holes before offering a tap on an already expired reference.
        while (reads.size > LIBRARY_ROWS) {
            val expired = reads.first()
            reads.remove(expired)
            data.remove(expired)
        }
        // Reserve space for the anchor even if the first reply on a slower link falls short.
        val length = when {
            terminal -> end
            restart -> maxOf(end, minOf(view.last + 1, maxOf(high, count)))
            else -> maxOf(end, count)
        }
        val continues = !terminal && (restart || end >= count || more)
        return LibraryWindow(
            incoming.list, data, length, continues, if (terminal) atLimit else limited && !continues,
            marks, maxOf(high, end), reads, now,
        )
    }

    private fun moved(start: Int, page: List<LibraryRow>): Boolean {
        val refs = page.mapTo(mutableSetOf()) { it.ref }
        return rows.any { (index, row) ->
            when {
                index < start -> false
                index - start < page.size -> row.ref != page[index - start].ref
                else -> row.ref in refs
            }
        }
    }
}
