/**
 * Shows SmartCast or the foreground Lumo Player only while the remote is visible. Polls and
 * commands run on workers. All UI state is transient. A lost or replaced Jellyfin session blocks transport
 * keys until a fresh check, a switch to TV keys or departure from that Jellyfin page. Acknowledged
 * stops settle on the read queue. Native seeks hold their target until the TV replies. Native
 * controls lock before the clock disappears on silence. Only idle clears it immediately.
 * Stock TV seeks send only the requested direction on the key queue.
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

internal fun PlayingSession.positionAfter(elapsedMs: Long, waiting: Boolean): Double {
    val progress = if (paused || waiting) 0.0 else elapsedMs.coerceAtLeast(0) / 1000.0
    return (position + progress).coerceAtMost(if (duration > 0) duration else Double.MAX_VALUE)
}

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

    private val watch = LumoWatch()
    private var frame by mutableStateOf<LumoFrame?>(null)
    val lumo get() = frame?.item

    val showPlayback
        get() = lumo != null || !tvControlsLocked && tv?.smartCast == true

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

    private var busy by mutableStateOf(false)
    private var stopping: StoppingVideo? = null
    private var version = 0
    private var previous: PlayingSession? = null
    private var previousTarget = ""
    private var profileId: String? = null
    private var sharedPage = false
    private var observing = false
    private var watchingLumo = false
    private var lumoUnsupported = false
    private var preferTv = false
    private var rechecking = false
    private val poll = Runnable { if (watchingLumo) pollLumo() else pollPlayback() }
    private val ageLumo = Runnable { displayLumo() }

    override fun leave() {
        super.leave()
        tv = null
        lumoUnsupported = false
        stopPlayback()
    }

    private fun stopPlayback() {
        resetTvPlayback()
        main.removeCallbacks(poll)
        main.removeCallbacks(ageLumo)
        version++
        observing = false
        watchingLumo = false
        watch.answer(null, 0)
        frame = null
        busy = false
        playing = null
        playbackIssue = null
        playbackNote = ""
        checkingPlayer = false
    }

    val transportAvailable
        get() = if (watchingLumo) !busy && !tvControlsLocked && frame?.enabled == true
            else playbackReady(tv, profileId, playing, preferTv, checkingPlayer, playbackIssue)

    // TV state keeps updating even while an error or a manual override stops the player poll.
    protected fun updateTv(now: TvState?, unavailable: Boolean) {
        val before = tv
        tv = now
        // Power and input reads can fail during the same outage. Only a confirmed source
        // change, power off or departure should preempt the player's own deadlines.
        if (unavailable && watchingLumo) return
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
        val native = !tvControlsLocked && !lumoUnsupported && now.pollLumoPlayer
        val page = now?.takeIf { !tvControlsLocked && it.smartCast }
        watchProfile(page?.playbackProfileId, page?.ambiguousPlayer == true, native)
    }

    private fun watchProfile(profile: String?, shared: Boolean, native: Boolean) {
        if (target != previousTarget || profile != profileId || shared != sharedPage || native != watchingLumo) {
            stopPlayback()
            previous = null
            stopping = null
            preferTv = false
            rechecking = false
            previousTarget = target
            profileId = profile
            sharedPage = shared
            watchingLumo = native
        }
        if (native) {
            if (!observing) {
                observing = true
                pollLumo()
            }
            return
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

    private fun displayLumo() {
        main.removeCallbacks(ageLumo)
        val current = watch.frame(SystemClock.elapsedRealtime())
        frame = current
        playing = current?.item?.session
        if (current != null) {
            observedAt = current.observedAt
            main.postDelayed(ageLumo, current.delay)
        }
    }

    private fun lumoReply(item: LumoPlayback?, delay: Long) {
        busy = false
        watch.answer(item, SystemClock.elapsedRealtime())
        displayLumo()
        main.postDelayed(poll, delay)
    }

    // Keep one read outstanding, including while idle. The four-second source label can lag
    // behind the TV or go blank while the first picture loads.
    private fun pollLumo() {
        if (!watchingLumo || lumoUnsupported) return
        val id = target
        val active = operationActive()
        val revision = ++version
        val started = SystemClock.elapsedRealtime()
        run(
            RemoteWorker.READ,
            { LumoPlayback.read(device(id, "tv").whileActive(active)) },
            {
                if (revision != version) return@run
                if (it.endsLumoWatch()) {
                    lumoUnsupported = true
                    stopPlayback()
                } else main.postDelayed(poll, watch.failed())
            },
            {
                if (revision == version)
                    lumoReply(it, nextLumoRead(SystemClock.elapsedRealtime() - started))
            },
        )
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

    fun position() = playing?.positionAfter(
        SystemClock.elapsedRealtime() - observedAt,
        lumo?.waiting == true || playbackIssue != null,
    ) ?: 0.0

    fun togglePlayback() {
        if (!canControl() || lumo?.waiting == true) return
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

    fun changeTrack(forward: Boolean) {
        val item = lumo ?: return
        if (canControl() && (if (forward) item.next else item.previous))
            sendLumo(item, if (forward) LumoAction.NEXT else LumoAction.PREVIOUS)
    }

    private fun sendLumo(item: LumoPlayback, action: LumoAction, seconds: Double? = null) {
        val id = target
        val active = operationActive()
        busy = true
        main.removeCallbacks(poll)
        val revision = ++version
        if (seconds != null) {
            watch.seek(seconds)
            displayLumo()
        }
        // The PUT returns the TV's new state. A follow-up read also covers a lost reply.
        // Never repeat the command or send it to Jellyfin or a TV key.
        run(
            RemoteWorker.PLAYBACK,
            { item.send(device(id, "tv").whileActive(active), action, seconds) },
            {
                if (revision != version) return@run
                message = uiString(R.string.playback_unconfirmed, item.session.serverName)
                main.postDelayed(poll, watch.failed())
            },
            { if (revision == version) lumoReply(it, 150) },
        )
    }

    private fun send(command: PlayerCommand) {
        val session = playing ?: return
        lumo?.let {
            return when (command) {
                PlayerCommand.Toggle -> sendLumo(it, if (session.paused) LumoAction.PLAY else LumoAction.PAUSE)
                PlayerCommand.Stop -> sendLumo(it, LumoAction.STOP)
                is PlayerCommand.Seek -> sendLumo(it, LumoAction.SEEK, command.seconds)
            }
        }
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
