/**
 * Keeps the nearest 200 Player rows in memory. Numeric boundaries let a list be reread in
 * either direction without assuming that the TV filled LIMIT. Pure UI-thread calculations,
 * no storage or I/O. A different list cannot supply rows for the current one.
 */
package app.lumoremote

import java.util.TreeMap

internal const val LIBRARY_ROWS = 200
private const val AHEAD = 3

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
) {
    constructor(bookmark: LibraryBookmark) :
        this("", emptyMap(), 0, true, false, bookmark.offsets, bookmark.high, emptySet())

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

    private fun endOf(page: LibraryPage, cursor: LibraryCursor) =
        minOf(LIBRARY_MAX_OFFSET, cursor.index + page.rows.size)

    /** Only genuinely new rows extend the announced range. Rereads never repeat it. */
    fun added(page: LibraryPage, cursor: LibraryCursor) =
        (endOf(page, cursor) - maxOf(high, cursor.index)).coerceAtLeast(0)

    fun receive(cursor: LibraryCursor, incoming: LibraryPage, view: LibraryViewport): LibraryWindow {
        require(list.isEmpty() || list == incoming.list)
        require(incoming.nextOffset == null || incoming.rows.isNotEmpty())
        val start = cursor.index
        val end = endOf(incoming, cursor)
        // A natural end at exactly 5,000 has no continuation. Only promise more if the
        // server offered another page or this response itself crossed the boundary.
        val atLimit = end == LIBRARY_MAX_OFFSET && (incoming.nextOffset != null || start + incoming.rows.size > end)
        val terminal = incoming.nextOffset == null || atLimit
        val data = TreeMap(rows)
        val reads = LinkedHashSet(recent)
        val marks = offsets.toMutableMap()
        marks[start] = cursor.offset
        for (position in start until end) {
            data[position] = incoming.rows[position - start]
            reads.remove(position)
            reads.add(position)
        }
        if (terminal) {
            data.tailMap(end).clear()
            marks.keys.removeAll { it >= end && it != 0 }
        } else {
            marks[end] = requireNotNull(incoming.nextOffset)
        }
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
        val length = if (terminal) end else maxOf(end, count, if (list.isEmpty()) high else 0)
        val continues = !terminal && (end > count || more)
        return LibraryWindow(
            incoming.list, data, length, continues, if (terminal) atLimit else limited, marks, maxOf(high, end), reads,
        )
    }
}
