/**
 * Owns the phone's in-memory library visit, page positions, polls and thumbnail eligibility.
 * Runs on the UI thread without blocking. Invalid or superseded actions cannot use a new grant.
 * No server text, search history or artwork is saved.
 */
package app.lumoremote

internal const val LIBRARY_RECHECK_MS = 5_000L
internal const val LIBRARY_ART_MS = 300L

/** The server can end a page early even before LIMIT. Never infer an offset from the page size. */
internal data class LibraryLocation(
    val ref: String = "ROOT",
    val label: String = "",
    val searchable: Boolean = false,
    val query: String = "",
    val offset: Int = 0,
    private val earlier: List<Int> = emptyList(),
) {
    val previous get() = earlier.isNotEmpty()

    fun advance(next: Int) = copy(offset = next, earlier = earlier + offset)

    fun back() = copy(offset = earlier.last(), earlier = earlier.dropLast(1))

    fun search(term: String) = copy(query = term, offset = 0, earlier = emptyList())
}

internal data class LibraryJob(
    val request: LibraryRequest,
    val started: Long,
    val destination: List<LibraryLocation>,
    val refreshed: Boolean,
    val poll: Boolean = false,
    val lost: Boolean = false,
) {
    val op get() = request.op
    val art get() = op == LibraryOp.ART
    val replaceable get() = op != LibraryOp.PLAY && op != LibraryOp.ASK

    fun waitMs(now: Long): Long? {
        val delay = if (poll) 1_000L else 500L
        return delay.takeIf { now - started + delay <= 30_000L }
    }
}

/** A lost answer can be queried by number. There is never a second submission of a tap. */
internal class LibraryVisit {
    var access: LibraryAccess? = null
        private set
    var job: LibraryJob? = null
        private set

    fun reset(value: LibraryAccess? = null) {
        job = null
        access = value
    }

    fun begin(
        op: LibraryOp,
        now: Long,
        destination: List<LibraryLocation>,
        row: LibraryRow? = null,
        page: LibraryPage? = null,
        resume: Boolean = false,
        refreshed: Boolean = false,
    ): LibraryJob? {
        val current = access ?: return null
        if (job?.replaceable == false || job != null && (op == LibraryOp.ART || op == LibraryOp.ASK)) return null
        if (op == LibraryOp.ASK) {
            if (current.state != LibraryState.ALLOW_ON_TV) return null
        } else if (current.state != LibraryState.READY) return null
        val location = destination.last()
        if (op == LibraryOp.SEARCH && (!location.searchable || !validLibraryQuery(location.query))) return null
        if (op == LibraryOp.ART || op == LibraryOp.PLAY || op == LibraryOp.TITLE) {
            if (row == null || op.name !in row.flags || page?.rows?.none { it.ref == row.ref } != false) return null
            if (resume && "RESUME" !in row.flags) return null
        }
        if (current.next !in 1..0xffff_ffffL) return null
        val request = LibraryRequest(
            current.visit, current.next, op, row?.ref ?: location.ref,
            offset = location.offset, query = location.query,
            list = if (op == LibraryOp.PLAY) requireNotNull(page).list else "", resume = resume,
        )
        // Eight is legal on either link even if Wi-Fi disappears while the request waits.
        access = current.copy(next = current.next + 1)
        return LibraryJob(request, now, destination, refreshed).also { job = it }
    }

    fun poll(current: LibraryJob): LibraryJob {
        check(job === current)
        return current.copy(poll = true).also { job = it }
    }

    fun disconnect(current: LibraryJob): LibraryJob {
        check(job === current)
        return current.copy(
            lost = true,
            request = current.request.copy(query = ""),
            destination = emptyList(),
        ).also { job = it }
    }

    fun finish() {
        job = null
    }
}

/** Measure continuous visibility, not time in the composition's prefetch window. */
internal class LibraryPictures {
    private val since = mutableMapOf<String, Long>()
    private val tried = mutableSetOf<String>()

    fun visible(refs: Set<String>, now: Long) {
        since.keys.retainAll(refs)
        for (ref in refs) since.putIfAbsent(ref, now)
    }

    fun firstReady(now: Long) = since.keys.firstOrNull { it !in tried && now - since.getValue(it) >= LIBRARY_ART_MS }

    fun attempted(ref: String) {
        tried += ref
    }

    fun clear() {
        since.clear()
        tried.clear()
    }
}
