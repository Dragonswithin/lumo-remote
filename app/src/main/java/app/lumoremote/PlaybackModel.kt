/**
 * Shows playback only for a confirmed SmartCast input while the remote is visible. Polls and
 * commands run on workers. All UI state is transient. A lost or replaced session blocks transport
 * keys until a fresh check, a switch to TV keys or departure from that Jellyfin page. Acknowledged
 * stops settle on the read queue. Each TV seek sends just the requested direction on the key queue.
 */
package app.lumoremote

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.*

internal data class PlayerRead(
    val server: String,
    val session: PlayingSession?,
    val failed: Boolean = false,
)

internal fun samePlayer(previous: PlayingSession?, next: PlayingSession?): Boolean =
    previous != null && previous.id == next?.id && previous.profileId == next.profileId

internal fun playbackProblem(
    previous: PlayingSession?,
    read: PlayerRead,
    retry: Boolean = false,
): Guidance? {
    if (read.failed) return guidance(R.string.server_unreachable, read.server)
    if (previous == null || samePlayer(previous, read.session) || retry && read.session != null)
        return null
    if (read.session != null) return Guidance(R.string.player_changed)
    return guidance(R.string.player_lost, previous.serverName)
}

/** An unresolved Jellyfin page may only fall back to TV transport after an explicit choice. */
internal fun playbackReady(
    tv: TvState?,
    profile: String?,
    session: PlayingSession?,
    preferTv: Boolean,
    checking: Boolean,
    issue: String?,
): Boolean {
    if (tv?.smartCast != true || !tv.playbackKnown || checking || issue != null) return false
    if (profile == null) return tv.playbackProfileId == null && (!tv.ambiguousPlayer || preferTv)
    return profile == tv.playbackProfileId && (preferTv || session?.profileId == profile)
}

/** A Stop response can arrive before the browser reports that the item is gone. */
internal class StoppingVideo(private val video: PlayingSession, private val started: Long) {
    fun waitingFor(next: PlayingSession?, now: Long) =
        now - started < 4000 && samePlayer(video, next) && video.itemId == next?.itemId
}

internal abstract class PlaybackModel(app: Application) : RemoteScreenModel(app) {
    abstract val target: String
    abstract val tvControlsLocked: Boolean
    var tv by mutableStateOf<TvState?>(null)
        private set

    val showPlayback
        get() = !tvControlsLocked && tv?.smartCast == true

    abstract fun key(name: String, hold: SeekHold? = null)

    var playing by mutableStateOf<PlayingSession?>(null)
        private set

    var observedAt by mutableLongStateOf(0)
        private set

    var playbackIssue by mutableStateOf<String?>(null)
        private set

    var playbackNote by mutableStateOf("")
        private set

    var checkingPlayer by mutableStateOf(false)
        private set

    private var showTvPause by mutableStateOf(false)
    private var keyRevision = 0
    val showPause
        get() = playing?.paused?.not() ?: showTvPause

    protected fun trackKey(name: String, hold: SeekHold?): (Throwable) -> Unit {
        val before = showTvPause
        showTvPause = showPauseAfterKey(before, name)
        val revision = if (showTvPause != before) ++keyRevision else null
        return {
            hold?.cancel()
            if (revision == keyRevision) showTvPause = before
            message = display(it.userMessage())
        }
    }

    private fun resetTvPlayback() {
        keyRevision++
        showTvPause = false
    }

    private var busy = false
    private var stopping: StoppingVideo? = null
    private var version = 0
    private var previous: PlayingSession? = null
    private var previousTarget = ""
    private var profileId: String? = null
    private var sharedPage = false
    private var observing = false
    private var preferTv = false
    private var rechecking = false
    private val poll = Runnable { pollPlayback() }

    override fun leave() {
        super.leave()
        tv = null
        stopPlayback()
    }

    private fun stopPlayback() {
        resetTvPlayback()
        main.removeCallbacks(poll)
        version++
        observing = false
        busy = false
        playing = null
        playbackIssue = null
        playbackNote = ""
        checkingPlayer = false
    }

    val transportAvailable
        get() = playbackReady(tv, profileId, playing, preferTv, checkingPlayer, playbackIssue)

    // TV state keeps updating even while an error or a manual override stops the player poll.
    protected fun updateTv(now: TvState?) {
        val before = tv
        tv = now
        if (now?.playbackKnown == false || now == null && profileId != null && target == previousTarget) {
            stopPlayback()
            checkingPlayer = true
            return
        }
        if (
            before?.selected?.id != now?.selected?.id ||
                before?.app != now?.app ||
                before?.foregroundApp != now?.foregroundApp
        )
            resetTvPlayback()
        watchProfile(if (showPlayback) now?.playbackProfileId else null, showPlayback && now?.ambiguousPlayer == true)
    }

    private fun watchProfile(profile: String?, shared: Boolean) {
        if (target != previousTarget || profile != profileId || shared != sharedPage) {
            stopPlayback()
            previous = null
            stopping = null
            preferTv = false
            rechecking = false
            previousTarget = target
            profileId = profile
            sharedPage = shared
        }
        if (profile == null) {
            if (shared) playbackNote = uiString(
                if (preferTv) R.string.label_using_tv_playback_keys else R.string.shared_player_page
            )
            checkingPlayer = false
            return
        }
        if (observing) return
        observing = true
        if (preferTv) {
            useTvKeys()
            return
        }
        checkingPlayer = true
        pollPlayback()
    }

    fun useTvKeys() {
        version++
        previous = null
        stopping = null
        preferTv = true
        resetTvPlayback()
        rechecking = false
        playing = null
        playbackIssue = null
        checkingPlayer = false
        playbackNote = uiString(R.string.label_using_tv_playback_keys)
        main.removeCallbacks(poll)
    }

    fun retryPlayer() {
        if (sharedPage) {
            preferTv = false
            playbackNote = uiString(R.string.shared_player_page)
            return
        }
        if (!observing || !showPlayback || busy || checkingPlayer) return
        preferTv = false
        checkingPlayer = true
        playbackNote = ""
        playbackIssue = null
        rechecking = true
        pollPlayback()
    }

    private fun pollPlayback() {
        val id = target
        main.removeCallbacks(poll)
        val profile = profileId ?: return
        if (!observing || preferTv || playbackIssue != null) return
        if (!showPlayback || busy) {
            main.postDelayed(poll, 1200)
            return
        }
        val revision = ++version
        fun complete(read: PlayerRead?) {
            if (revision != version) return
            if (read == null) {
                checkingPlayer = false
                playing = null
                playbackIssue = uiString(R.string.player_changed)
                return
            }
            if (stopping?.waitingFor(read.session, SystemClock.elapsedRealtime()) == true) {
                main.postDelayed(poll, 500)
                return
            }
            stopping = null
            checkingPlayer = false
            playbackIssue = playbackProblem(previous, read, rechecking)?.let(::display)
            rechecking = playbackIssue != null && previous == null
            playing = read.session.takeIf { playbackIssue == null }
            if (playbackIssue != null) return
            previous = playing
            playbackNote = if (playing == null) uiString(R.string.no_active_player) else ""
            if (playing != null) resetTvPlayback()
            observedAt = SystemClock.elapsedRealtime()
            main.postDelayed(poll, 2000)
        }
        val active = operationActive()
        run(
            RemoteWorker.READ,
            { player(id, profile, active) },
            { complete(PlayerRead(previous?.serverName ?: "Jellyfin", null, failed = true)) },
            ::complete,
        )
    }

    fun position() =
        playing?.let {
            (it.position +
                    if (it.paused || playbackIssue != null) 0.0
                    else (SystemClock.elapsedRealtime() - observedAt) / 1000.0)
                .coerceAtMost(if (it.duration > 0) it.duration else Double.MAX_VALUE)
        } ?: 0.0

    fun togglePlayback() {
        if (!canControl()) return
        if (playing == null) key(if (showPause) "pause" else "play") else send(PlayerCommand.Toggle)
    }

    fun stopVideo() {
        if (!canControl()) return
        if (playing == null) key("back") else send(PlayerCommand.Stop)
    }

    fun skip(forward: Boolean, hold: SeekHold? = null) {
        if (!canControl()) return
        if (playing != null) return seek(position() + if (forward) 10 else -10)
        key(if (forward) "seek-forward" else "seek-back", hold)
    }

    fun seek(seconds: Double) {
        if (canControl() && playing?.canSeek == true && seconds.isFinite())
            send(PlayerCommand.Seek(seconds))
    }

    private fun canControl() = showPlayback && !busy && transportAvailable

    private fun send(command: PlayerCommand) {
        val session = playing ?: return
        val id = target
        busy = true
        main.removeCallbacks(poll)
        val revision = ++version
        run(
            RemoteWorker.PLAYBACK,
            { playback(id, command, session) },
            {
                if (revision != version) return@run
                busy = false
                playbackIssue = uiString(R.string.playback_unconfirmed, session.serverName)
                playing = null
            },
        ) {
            if (revision != version) return@run
            // Do not turn another tap into TV Back while the browser is processing Stop.
            observedAt = SystemClock.elapsedRealtime()
            if (command == PlayerCommand.Stop) {
                stopping = StoppingVideo(session, observedAt)
                checkingPlayer = true
            }
            previous = it
            playing = it
            busy = false
            main.postDelayed(poll, if (stopping != null) 350 else 1000)
        }
    }
}
