/**
 * Owns the phone's in-memory library visit, page positions, polls and thumbnail eligibility.
 * Runs on the UI thread without blocking. Invalid or superseded actions cannot use a new grant.
 * No server text, search history or artwork is saved.
 */
package app.lumoremote

internal const val LIBRARY_RECHECK_MS = 5_000L
internal const val LIBRARY_ART_MS = 300L
internal const val LIBRARY_RESULT_MS = 30_000L
internal enum class LibraryRead { RESULT, PROBE, PLAYBACK }

/** Each parent retains only its place. No page of titles is kept behind another folder. */
internal data class LibraryLocation(
    val ref: String = "ROOT",
    val label: String = "",
    val searchable: Boolean = false,
    val query: String = "",
    val bookmark: LibraryBookmark = LibraryBookmark(),
) {
    fun fromStart(term: String = query) = copy(query = term, bookmark = LibraryBookmark())
}

internal data class LibraryJob(
    val request: LibraryRequest,
    val started: Long,
    val destination: List<LibraryLocation>,
    val refreshed: Boolean,
    val continuation: LibraryCursor? = null,
    val polls: Int = 0,
    val lost: Boolean = false,
    val busyAtSubmit: Boolean = false,
    val play: LibraryPlayReceipt? = null,
) {
    val op get() = request.op
    val poll get() = polls > 0
    val art get() = op == LibraryOp.ART
    val listing get() = op == LibraryOp.LIST || op == LibraryOp.SEARCH
    val wide get() = listing && request.limit == 20
    val replaceable get() = op != LibraryOp.PLAY && op != LibraryOp.ASK

    /** Only the first read after a BUSY error can prove that PLAY never got a slot.
     * Once the TV has said PENDING, a later STALE is an ordinary expired result. */
    fun outcome(reply: LibraryReply): LibraryReply =
        if (busyAtSubmit && polls == 1 && reply == LibraryState.STALE) LibraryPlayFailure.BUSY else reply

    /** Never poll an expired sequence. After a loss, check reachability afresh before
     * spending the single playback comparison. A cached power reading may predate the cut. */
    fun nextRead(now: Long) = when {
        play == null || play.remaining(now) > 0 -> LibraryRead.RESULT
        lost -> LibraryRead.PROBE
        else -> LibraryRead.PLAYBACK
    }

    fun needsPlayback(reply: LibraryReply) =
        play != null && (reply == LibraryState.CLOSED || reply == LibraryState.STALE)

    fun needsNewVisit(reply: LibraryReply) =
        lost && play == null && !(reply is LibraryPage && destination.isNotEmpty())

    /** A row belongs to the current list. A folder reference came from its parent. Search
     * and the source it searches use the same reference. Try only one ancestor, never PLAY. */
    fun restore(): List<LibraryLocation>? {
        if (refreshed || lost || op == LibraryOp.ASK) return null
        if (!listing || request.ref == "ROOT") return destination
        return destination.dropLastWhile { it.ref == request.ref }.ifEmpty { null }
    }

    fun waitMs(now: Long): Long? {
        // Player starts independently. Read a quick result without speeding up slow operations.
        val delay = when {
            op == LibraryOp.PLAY && polls < 2 -> 250L
            !poll -> 500L
            else -> 1_000L
        }
        return delay.takeIf { now - started + delay <= LIBRARY_RESULT_MS }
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
        continuation: LibraryCursor? = null,
        bluetooth: Boolean = false,
    ): LibraryJob? {
        val current = access ?: return null
        if (job?.replaceable == false || job != null && (op == LibraryOp.ART || op == LibraryOp.ASK)) return null
        if (op == LibraryOp.ASK) {
            if (current.state != LibraryState.ALLOW_ON_TV) return null
        } else if (current.state != LibraryState.READY) return null
        val location = destination.lastOrNull() ?: return null
        if (op == LibraryOp.SEARCH && (!location.searchable || !validLibraryQuery(location.query))) return null
        if (op == LibraryOp.ART || op == LibraryOp.PLAY || op == LibraryOp.TITLE) {
            if (row == null || op.name !in row.flags || page?.rows?.none { it.ref == row.ref } != false) return null
            if (resume && "RESUME" !in row.flags) return null
        }
        if (current.next !in 1..0xffff_ffffL) return null
        val request = LibraryRequest(
            current.visit, current.next, op, row?.ref ?: location.ref,
            offset = (continuation ?: location.bookmark.cursor()).offset,
            query = if (op == LibraryOp.SEARCH) location.query else "",
            limit = if (!bluetooth && (op == LibraryOp.LIST || op == LibraryOp.SEARCH)) 20 else 8,
            list = if (op == LibraryOp.PLAY) requireNotNull(page).list else "", resume = resume,
        )
        access = current.copy(next = current.next + 1)
        val play = if (op == LibraryOp.PLAY) LibraryPlayReceipt(requireNotNull(row), now) else null
        // PLAY can outlive this page. Never keep the parent names or search behind it.
        val path = if (play == null) destination else emptyList()
        return LibraryJob(request, now, path, refreshed, continuation, play = play).also { job = it }
    }

    fun poll(current: LibraryJob): LibraryJob {
        check(job === current)
        return current.copy(polls = current.polls + 1).also { job = it }
    }

    /** An older TV could accept PLAY even when its status said BUSY. Keep the title while checking. */
    fun checkBusy(current: LibraryJob): LibraryJob {
        check(job === current && current.op == LibraryOp.PLAY && !current.poll)
        return current.copy(busyAtSubmit = true).also { job = it }
    }

    fun disconnect(current: LibraryJob): LibraryJob {
        check(job === current)
        return current.copy(
            lost = true,
            request = current.request.copy(query = ""),
            destination = if (current.op == LibraryOp.LIST)
                current.destination.filter { it.query.isEmpty() }.map { it.copy(label = "") } else emptyList(),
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

    fun retain(refs: Set<String>) {
        since.keys.retainAll(refs)
        tried.retainAll(refs)
    }

    fun clear() {
        since.clear()
        tried.clear()
    }
}
