/**
 * Watches a paired TV's Player library while its page is visible. All presentation state belongs
 * to the main thread and stays in RAM. One worker serializes small exchanges. A lost PUT is only
 * polled, never repeated. Leaving, loss of permission or a change of visit clears private data.
 */
package app.lumoremote

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.runtime.*
import java.io.IOException
import java.util.concurrent.CancellationException

internal class LibraryModel(app: Application) : RemoteScreenModel(app) {
    private var target = ""
    private val visit = LibraryVisit()
    private var sending = false
    private var queued: (() -> Unit)? = null
    private var path by mutableStateOf(listOf(LibraryLocation()))
    private var viewport = LibraryViewport()
    private val pictures = LibraryPictures()
    private val covers = mutableStateMapOf<String, Bitmap>()
    private var radio = false
    private var barrier = false
    private var recheckAt = 0L
    private val refresh = Runnable { checkAccess() }
    private val paint = Runnable { nextCover() }
    private val poll = Runnable { visit.job?.let { send(visit.poll(it)) } }

    var available by mutableStateOf(false)
        private set
    var opened by mutableStateOf(false)
        private set
    var access by mutableStateOf<LibraryState?>(null)
        private set
    var working by mutableStateOf<LibraryOp?>(null)
        private set
    var window by mutableStateOf<LibraryWindow?>(null)
        private set
    var generation by mutableIntStateOf(0)
        private set
    var loaded by mutableIntStateOf(0)
        private set
    var detail by mutableStateOf<LibraryTitle?>(null)
        private set
    var playProblem by mutableStateOf("")
        private set
    var query by mutableStateOf("")
        private set
    var started by mutableStateOf(false)
        private set

    val location get() = path.last()
    val playing get() = working == LibraryOp.PLAY
    val replacement = LibraryPlay { row, resume -> submit(LibraryOp.PLAY, row = row, resume = resume) }
    val position get() = viewport

    fun forTv(id: String) = available && target == id

    fun enter(tv: String) {
        leave()
        target = tv
        checkAccess()
    }

    fun open() {
        if (!available || opened || sending) return
        opened = true
        dismiss()
        checkAccess(ask = true)
    }

    fun retry() {
        if (!opened || sending || visit.job != null) return
        dismiss()
        checkAccess(ask = access == LibraryState.ALLOW_ON_TV)
    }

    fun openPlayer() {
        if (!opened || access != LibraryState.CLOSED || launching != null) return
        launchApp(target, "lumo:lumoplayer", "Lumo Player", ::checkAfterLaunch)
    }

    private fun checkAfterLaunch() {
        if (opened && access == LibraryState.CLOSED) checkAccess()
    }

    private fun clearTitles() {
        replacement.cancel()
        playProblem = ""
        window = null
        viewport = LibraryViewport()
        loaded = 0
        path = listOf(LibraryLocation())
        query = ""
        detail = null
        clearCovers()
    }

    private fun clearCovers() {
        pictures.clear()
        covers.clear()
        main.removeCallbacks(paint)
    }

    private fun schedule() {
        main.removeCallbacks(refresh)
        if (opened && visit.job == null) {
            val delay = (recheckAt - now()).coerceAtLeast(0)
            main.postDelayed(refresh, delay)
            if (delay > 0) nextCover()
        }
    }

    private fun checkAccess(
        ask: Boolean = false,
        restore: List<LibraryLocation>? = null,
        handover: LibraryJob? = null,
    ) {
        if (target.isEmpty() || sending || visit.job != null) return
        main.removeCallbacks(refresh)
        sending = true
        val id = target
        val active = operationActive()
        run(RemoteWorker.LIBRARY, { libraryDevice(id, false, active).libraryAccess() }, ::failedAccess) { answer ->
            sending = false
            recheckAt = now() + LIBRARY_RECHECK_MS
            available = true
            val same = visit.access?.visit == answer.visit && answer.state == LibraryState.READY
            if (!same) {
                clearTitles()
                queued = null
                dismiss()
            }
            visit.reset(answer)
            access = answer.state
            if (!opened) return@run
            when {
                answer.state == LibraryState.ALLOW_ON_TV && ask -> submit(LibraryOp.ASK)
                same && queued != null -> complete()
                same && handover != null && handover.destination.isNotEmpty() -> submit(
                    handover.op, handover.destination, refreshed = handover.refreshed,
                    continuation = handover.continuation, small = true,
                )
                same && restore != null -> load(restore, refreshed = true)
                answer.state == LibraryState.READY && window == null && message.isEmpty() -> load(path)
                else -> complete()
            }
        }
    }

    private fun failedAccess(error: Throwable) {
        sending = false
        recheckAt = now() + LIBRARY_RECHECK_MS
        queued = null
        clearTitles()
        access = null
        visit.reset()
        working = null
        if (error is UnsupportedLibrary || error is RemoteException && error.result == "URI_NOT_FOUND") {
            leave()
        } else {
            if (error is RemoteException && error.result == "BUSY") available = true
            message = display(error.userMessage())
            schedule()
        }
    }

    fun changeQuery(value: String) {
        if (value.isEmpty() || value.isBlank() && value.length <= 128 || validLibraryQuery(value)) query = value
    }

    fun search() {
        val term = query.trim()
        if (!location.searchable || !validLibraryQuery(term)) return
        val parent = if (location.query.isEmpty()) savedPath() else path.dropLast(1)
        load(parent + location.fromStart(term))
    }

    fun reload() {
        if (window == null || detail != null || working != null) return
        // Repeat the submitted search, never a draft in the search field.
        load(path.dropLast(1) + location.fromStart())
    }

    private fun savedPath(): List<LibraryLocation> {
        val bookmark = window?.remember(viewport) ?: return path
        return path.dropLast(1) + location.copy(bookmark = bookmark)
    }

    fun select(row: LibraryRow) {
        if (window?.rows?.containsValue(row) != true || detail != null || playing) return
        when {
            "LIST" in row.flags -> load(savedPath() + LibraryLocation(row.ref, row.name, "SEARCH" in row.flags))
            "TITLE" in row.flags -> submit(LibraryOp.TITLE, row = row)
            "PLAY" in row.flags -> detail = LibraryTitle(row, "")
        }
    }

    fun play(resume: Boolean) {
        if (!opened || playing) return
        val tap = replacement.begin(detail?.row ?: return, resume) ?: return
        playProblem = ""
        val id = target
        val active = operationActive()
        run(
            RemoteWorker.LIBRARY,
            { LumoPlayback.replacementWarning(device(id, "tv").whileActive(active)) },
            { replacement.checked(tap, PlaybackWarning()) },
        ) { warning -> replacement.checked(tap, warning) }
    }

    fun back() {
        queued = null
        when {
            playing -> close()
            detail != null -> {
                replacement.cancel()
                playProblem = ""
                detail = null
                dismiss()
            }
            path.size > 1 -> load(path.dropLast(1))
            else -> close()
        }
    }

    private fun close() {
        val id = target
        leave()
        target = id
        available = true
    }

    private fun load(destination: List<LibraryLocation>, refreshed: Boolean = false) {
        val op = if (destination.last().query.isEmpty()) LibraryOp.LIST else LibraryOp.SEARCH
        submit(op, destination, refreshed = refreshed)
    }

    /** A PUT gets a number only when the previous exchange has returned. During a PENDING wait
     * a new user action takes the next number immediately, without waiting for another poll. */
    private fun submit(
        op: LibraryOp,
        destination: List<LibraryLocation> = savedPath(),
        row: LibraryRow? = null,
        resume: Boolean = false,
        refreshed: Boolean = false,
        continuation: LibraryCursor? = null,
        small: Boolean = radio,
    ) {
        if (!opened || playing || working == LibraryOp.ASK) return
        if (sending) {
            if (op != LibraryOp.ART) queued = { submit(op, destination, row, resume, refreshed) }
            return
        }
        val job = visit.begin(op, now(), destination, row, window?.page, resume, refreshed, continuation, small)
            ?: return
        main.removeCallbacks(poll)
        main.removeCallbacks(refresh)
        if (!job.art && continuation == null) {
            dismiss()
            working = op
        }
        send(job)
    }

    private fun send(job: LibraryJob) {
        val id = target
        val active = operationActive()
        sending = true
        run(
            RemoteWorker.LIBRARY,
            {
                val tv = libraryDevice(id, job.art, active, job.wide)
                val reply = job.outcome(tv.libraryExchange(job.request, job.poll))
                reply to (reply as? LibraryArt)?.decode()
            },
            { failed(job, it) },
        ) { (answer, bitmap) ->
            sending = false
            if (answer == LibraryState.PENDING) {
                waitFor(job)
                return@run
            }
            visit.finish()
            working = null
            if (job.unresolvedAfterLoss(answer)) {
                if (job.op == LibraryOp.PLAY) uncertainPlay() else checkAccess()
                return@run
            }
            when (answer) {
                is LibraryPage -> {
                    showPage(job, answer)
                }
                is LibraryTitle -> {
                    detail = answer
                }
                is LibraryArt -> if (bitmap != null && !radio) covers[job.request.ref] = bitmap
                is LibraryStarted -> {
                    started = true
                    return@run
                }
                is LibraryPlayFailure -> {
                    queued = null
                    val reason = when (answer) {
                        LibraryPlayFailure.BUSY -> R.string.library_play_busy
                        LibraryPlayFailure.UNAVAILABLE -> R.string.library_play_unavailable
                    }
                    // A refused submission may not have consumed SEQ. Refresh NEXT, never resubmit PLAY.
                    if (detail == null) message = uiString(reason) else playProblem = uiString(reason)
                    checkAccess()
                    return@run
                }
                LibraryState.CLOSED, LibraryState.ALLOW_ON_TV, LibraryState.READY -> {
                    clearTitles()
                    queued = null
                    access = answer as LibraryState
                    visit.reset()
                    if (answer == LibraryState.READY) {
                        checkAccess()
                        return@run
                    }
                }
                LibraryState.STALE -> {
                    // Reconcile the visit first. A repeated stale reference must not loop forever.
                    queued = null
                    detail = null
                    window = null
                    clearCovers()
                    if (job.refreshed) {
                        clearTitles()
                        message = uiString(R.string.library_unavailable)
                    }
                    checkAccess(restore = job.restore())
                    return@run
                }
                LibraryState.UNAVAILABLE -> if (!job.art) {
                    queued = null
                    clearTitles()
                    message = uiString(R.string.library_unavailable)
                }
                LibraryState.PENDING -> return@run
            }
            complete()
        }
    }

    private fun showPage(job: LibraryJob, answer: LibraryPage) {
        val current = window
        val bookmark = job.destination.last().bookmark
        val continuation = job.continuation
        val append = continuation != null && current != null && current.list == answer.list
        val start = continuation ?: bookmark.cursor()
        if (answer.rows.isEmpty() && answer.nextOffset != null) {
            failedAccess(IllegalArgumentException())
            return
        }
        val previous = if (append) requireNotNull(current) else LibraryWindow(bookmark)
        if (!append) {
            clearCovers()
            path = job.destination
            query = location.query
            detail = null
            viewport = bookmark.view
            loaded = bookmark.high
            generation++
        }
        val updated = previous.receive(start, answer, viewport, now())
        if (previous.added(answer, start) > 0) loaded = updated.count
        else if (loaded > updated.count) loaded = 0
        val kept = updated.rows.values.mapTo(mutableSetOf()) { it.ref }
        covers.keys.retainAll(kept)
        pictures.retain(kept)
        window = updated
    }

    private fun fill() {
        if (!opened || detail != null || sending || queued != null || message.isNotEmpty()) return
        val job = visit.job
        if (job != null && !job.art) return
        val cursor = window?.missing(viewport) ?: return
        submit(if (location.query.isEmpty()) LibraryOp.LIST else LibraryOp.SEARCH, continuation = cursor)
    }

    private fun complete() {
        val next = queued
        queued = null
        if (next != null) next() else fill()
        if (!sending) schedule()
    }

    private fun waitFor(job: LibraryJob) {
        if (queued != null && job.replaceable) {
            complete()
            if (visit.job !== job) return
        }
        val delay = job.waitMs(now())
        if (delay != null) main.postDelayed(poll, delay)
        else {
            visit.finish()
            working = null
            if (job.op == LibraryOp.PLAY) uncertainPlay()
            else {
                if (!job.art) message = uiString(R.string.library_timeout)
                checkAccess()
            }
        }
    }

    private fun failed(job: LibraryJob, error: Throwable) {
        sending = false
        if (job.op == LibraryOp.PLAY && error is RemoteException && error.result == "BUSY") {
            if (!job.poll) {
                waitFor(visit.checkBusy(job))
            } else {
                // A second status error is not proof either way. Do not loop or repeat PLAY.
                visit.finish()
                working = null
                uncertainPlay()
            }
            return
        }
        if (error is LibraryHandover && job.wide) {
            visit.finish()
            working = null
            checkAccess(handover = job)
            return
        }
        if (job.art && error is CancellationException) {
            visit.finish()
            // A handover can cancel before submission. Reconcile NEXT before taking a new action.
            checkAccess()
            return
        }
        if (error is IOException) {
            // A dropped page reply alone need not reset the list or its live region. Ask
            // once for that result by number. A failed poll clears the view immediately.
            if (job.listing && !job.poll) {
                waitFor(job)
                return
            }
            // Drop display data. Only opaque handles and numeric positions can recover a list.
            clearTitles()
            queued = null
            waitFor(visit.disconnect(job))
            return
        }
        if (job.art && error is IllegalArgumentException) {
            visit.finish()
            complete()
            return
        }
        failedAccess(error)
    }

    private fun uncertainPlay() {
        clearTitles()
        val id = target
        val active = operationActive()
        message = uiString(R.string.library_check_tv)
        run(RemoteWorker.LIBRARY, { LumoPlayback.read(device(id, "tv").whileActive(active)) }, {}) {
            if (it != null) message = uiString(R.string.library_check_playing)
        }
        schedule()
    }

    fun onRadio(value: Boolean) {
        radio = value
        if (value) clearCovers()
    }

    fun visible(current: LibraryWindow, view: LibraryViewport) {
        if (window !== current || !opened || detail != null) return
        viewport = view
        fill()
        if (radio) return
        val refs = (view.first..view.last).mapNotNull { index ->
            current.rows[index]?.takeIf { "ART" in it.flags }?.ref
        }.toSet()
        pictures.visible(refs, now())
        main.removeCallbacks(paint)
        if (refs.isNotEmpty()) {
            nextCover()
            main.postDelayed(paint, LIBRARY_ART_MS)
        }
    }

    fun cover(row: LibraryRow) = covers[row.ref]

    private fun nextCover() {
        if (!opened || radio || detail != null || sending || barrier || visit.job != null ||
            pictures.firstReady(now()) == null
        ) return
        // Only a marker joins the key queue. The fetch and image decoding run on the library worker.
        val active = operationActive()
        barrier = true
        RemoteWorker.KEY.executor.execute {
            main.post {
                if (!active()) return@post
                barrier = false
                if (sending || visit.job != null || radio || detail != null) return@post
                val ref = pictures.firstReady(now()) ?: return@post
                val row = window?.rows?.values?.firstOrNull { it.ref == ref } ?: return@post
                pictures.attempted(ref)
                submit(LibraryOp.ART, row = row)
            }
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    override fun leave() {
        super.leave()
        visit.reset()
        sending = false
        queued = null
        barrier = false
        available = false
        opened = false
        access = null
        working = null
        started = false
        target = ""
        clearTitles()
    }
}

private fun LibraryArt.decode(): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
    if (options.outMimeType != "image/jpeg" || options.outWidth !in 1..160 || options.outHeight !in 1..160) return null
    return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
}
