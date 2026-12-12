/**
 * Coordinates one visible remote on independent device workers. Keys and typing stay serialized. TV
 * controls wait for confirmed power. TV pages share foreground power polling. Remote-only reads
 * stop on other pages. Errors reach the originating screen. DeviceStore owns saved state.
 */
package app.lumoremote

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.*
import java.io.IOException
import javax.net.ssl.SSLException

internal class DeviceRemoteModel(app: Application) : RemoteScreenModel(app) {
    var target by mutableStateOf("")
        private set

    private var kind = ""
    var power by mutableStateOf(DevicePower.UNKNOWN)
        private set

    var changingPower by mutableStateOf(false)
        private set

    var tvPowerUnreachable by mutableStateOf(false)
        private set

    fun dismissPowerNotice() {
        tvPowerUnreachable = false
    }

    var tv by mutableStateOf<TvState?>(null)
        private set

    var inputOptions by mutableStateOf<List<TvInputOption>?>(null)
        private set

    var changingInput by mutableStateOf(false)
        private set

    private var inputRequest = 0

    var bar by mutableStateOf<BarStatus?>(null)
        private set

    var barOffline by mutableStateOf(false)
        private set

    var buttons by mutableStateOf(ShortcutList(emptyList(), emptyList()))
        private set

    var sleep by mutableStateOf<MenuEntry?>(null)
        private set

    var mode by mutableStateOf<MenuEntry?>(null)
        private set

    var deliveries by mutableStateOf(emptyList<Delivery>())
        private set

    var groupBusy by mutableStateOf(false)
        private set

    var share by mutableIntStateOf(50)
        private set

    var speakers by mutableStateOf("unknown")
        private set

    var audio by mutableStateOf<VolumeReading?>(null)
        private set

    var playing by mutableStateOf<PlayingSession?>(null)
        private set

    var observedAt by mutableLongStateOf(0)
        private set

    private var playbackBusy = false
    private var pollRevision = 0
    private val blanked = mutableStateMapOf<String, Boolean>()
    val blank
        get() = blanked[target] == true

    var text by mutableStateOf("")
        private set

    private var typed = ""
    private var extra = 0
    private var typing = false

    private var powerOnly = false

    val tvControlsLocked
        get() = kind == "tv" && power != DevicePower.ON

    fun enter(id: String, device: String, powerOnly: Boolean) {
        val sameDevice = id == target && device == kind
        if (sameDevice && this.powerOnly == powerOnly) return
        val lastPower = if (sameDevice) power else DevicePower.UNKNOWN
        leave()
        target = id
        kind = device
        power = lastPower
        this.powerOnly = powerOnly
        if (id.isEmpty()) return
        if (id != "all") readPower()
        if (powerOnly) return
        if (device == "tv") {
            run(RemoteWorker.READ, { shortcuts() }) { buttons = it }
            if (!tvControlsLocked) loadOptions()
        } else if (device == "soundbar") loadOptions()
        refresh()
        if (device == "tv") pollPlayback()
    }

    override fun leave() {
        super.leave()
        target = ""
        kind = ""
        power = DevicePower.UNKNOWN
        changingPower = false
        tvPowerUnreachable = false
        tv = null
        inputOptions = null
        changingInput = false
        bar = null
        barOffline = false
        buttons = ShortcutList(emptyList(), emptyList())
        mode = null
        sleep = null
        deliveries = emptyList()
        groupBusy = false
        audio = null
        playing = null
        playbackBusy = false
        text = ""
        typed = ""
        extra = 0
        typing = false
        speakers = "unknown"
        resetAfterTyping = false
    }

    private val powerPoll = Runnable { readPower() }
    private var powerRevision = 0

    private fun readPower() {
        if (changingPower) return
        main.removeCallbacks(powerPoll)
        val revision = ++powerRevision
        val id = target
        val deviceKind = kind
        run(
            RemoteWorker.READ,
            { runCatching { device(id, deviceKind).power() }.getOrDefault(DevicePower.UNKNOWN) },
        ) {
            if (changingPower || revision != powerRevision) return@run
            val wasLocked = tvControlsLocked
            power = it
            if (wasLocked && !tvControlsLocked && !powerOnly) {
                loadOptions()
                refresh()
            }
            main.postDelayed(powerPoll, 4000)
        }
    }

    fun refresh() {
        if (powerOnly) return
        val id = target
        val deviceKind = kind
        val revision = ++pollRevision
        main.removeCallbacks(poll)
        fun next() {
            if (revision == pollRevision) main.postDelayed(poll, 4000)
        }
        if (id.isEmpty()) return
        if (id == "all") {
            run(
                RemoteWorker.READ,
                {
                    balance() to
                        runCatching { device(id, "tv").value(TV_AUDIO + "tv_speakers").toString() }
                            .getOrDefault("unknown")
                },
                { next() },
            ) { (amount, state) ->
                share = amount
                speakers = state
                next()
            }
            return
        }
        if (kind == "tv") {
            val locked = tvControlsLocked
            if (locked) {
                tv = null
                next()
            } else {
                run(
                    RemoteWorker.READ,
                    { tvState(id) },
                    {
                        if (revision == pollRevision) tv = null
                        next()
                    },
                ) {
                    if (revision == pollRevision) tv = it
                    next()
                }
            }
            run(
                RemoteWorker.READ,
                { tvRemoteVolume(id, locked) },
                { if (revision == pollRevision) audio = null },
            ) {
                if (revision == pollRevision) audio = it
            }
        } else {
            run(
                RemoteWorker.READ,
                { Soundbar(device(id, "soundbar")).status() },
                {
                    if (revision == pollRevision) barOffline = true
                    next()
                },
            ) {
                if (revision == pollRevision) {
                    bar = it
                    barOffline = false
                }
                next()
            }
        }
    }

    private val poll = Runnable { refresh() }

    fun loadOptions() {
        val id = target
        val deviceKind = kind
        if (kind == "tv")
            run(
                RemoteWorker.READ,
                { browse(id, "tv", "picture").find { it.name == "picture_mode" } },
                {},
            ) {
                mode = it
            }
        run(
            RemoteWorker.READ,
            {
                browse(id, deviceKind, if (deviceKind == "tv") "timers" else "system").find {
                    it.name == "sleep_timer"
                }
            },
            {},
        ) {
            sleep = it
        }
    }

    fun togglePower() {
        if (changingPower) return
        if (power == DevicePower.UNKNOWN && kind != "tv") {
            readPower()
            return
        }
        val id = target
        val deviceKind = kind
        val wanted = if (power == DevicePower.ON) DevicePower.OFF else DevicePower.ON
        changingPower = true
        power = DevicePower.UNKNOWN
        ++powerRevision
        main.removeCallbacks(powerPoll)
        run(
            RemoteWorker.KEY,
            { press(id, deviceKind, if (wanted == DevicePower.ON) "power-on" else "power-off") },
            {
                changingPower = false
                if (deviceKind == "tv" && it is IOException && it !is SSLException)
                    tvPowerUnreachable = true
                else message = it.localizedMessage.orEmpty()
                readPower()
            },
        ) {
            fun verify(attempt: Int) {
                run(
                    RemoteWorker.READ,
                    { runCatching { device(id, deviceKind).power() }.getOrDefault(DevicePower.UNKNOWN) },
                ) { read ->
                    if (read == wanted || attempt == 9) {
                        changingPower = false
                        power = read
                        if (read != wanted)
                            message =
                                "Could not verify the new power state for " +
                                    (if (deviceKind == "tv") "TV." else "Soundbar.")
                        if (read == DevicePower.ON && deviceKind == "tv" && !powerOnly) loadOptions()
                        readPower()
                        refresh()
                    } else main.postDelayed({ verify(attempt + 1) }, 1200)
                }
            }
            verify(0)
        }
    }

    fun key(name: String) {
        if (tvControlsLocked) return
        val id = target
        val deviceKind = kind
        run(RemoteWorker.KEY, { press(id, deviceKind, name) }) {
            if (deviceKind == "soundbar") refresh()
        }
    }

    fun group(name: String) {
        if (groupBusy) return
        groupBusy = true
        run(
            RemoteWorker.KEY,
            { sendGroup(name) },
            {
                groupBusy = false
                message = it.localizedMessage.orEmpty()
            },
        ) {
            deliveries = it
            groupBusy = false
        }
    }

    fun volume(action: String) {
        val id = target
        val locked = tvControlsLocked
        run(RemoteWorker.VOLUME, { volume(id, action, locked) }) { result ->
            message =
                listOfNotNull(
                        result.soundbarError?.let { "Soundbar: $it" },
                        result.televisionError?.let { "TV: $it" },
                    )
                    .joinToString(" · ")
            refresh()
        }
    }

    fun changeShare(value: Int) =
        run(RemoteWorker.VOLUME, { balance(value.coerceIn(0, 100)) }) { refresh() }

    fun loadInputOptions() {
        if (tvControlsLocked) return
        val id = target
        val request = ++inputRequest
        inputOptions = null
        run(
            RemoteWorker.READ,
            { device(id, "tv").inputOptions() },
            {
                if (request == inputRequest) {
                    inputOptions = emptyList()
                    message = it.localizedMessage.orEmpty()
                }
            },
        ) {
            if (request == inputRequest) inputOptions = it
        }
    }

    fun selectInput(name: String, uhd: UhdColor? = null) {
        if (tvControlsLocked) return
        val id = target
        val deviceKind = kind
        if (deviceKind == "tv") {
            if (changingInput || inputOptions.orEmpty().none { it.id == name && it.uhd == uhd })
                return
            changingInput = true
        }
        if (deviceKind == "soundbar" && name !in bar?.inputs.orEmpty()) return
        run(
            RemoteWorker.MUTATION,
            {
                if (deviceKind == "tv") input(id, name, uhd)
                else Soundbar(device(id, deviceKind)).input(name)
            },
            {
                changingInput = false
                message = it.localizedMessage.orEmpty()
                refresh()
            },
        ) {
            changingInput = false
            if (!it) message = "The device did not confirm the selected input."
            refresh()
        }
    }

    fun selectMode(name: String) {
        if (tvControlsLocked) return
        val id = target
        run(RemoteWorker.MUTATION, { picture(id, true) { select(name) } }) { loadOptions() }
    }

    fun changeSetting(folder: String, name: String, value: String) {
        if (tvControlsLocked) return
        val id = target
        val deviceKind = kind
        run(RemoteWorker.MUTATION, { change(id, deviceKind, folder, name, value, null) }) {
            refresh()
            loadOptions()
        }
    }

    fun screen() {
        if (tvControlsLocked) return
        val id = target
        val wake = blank
        run(
            if (wake) RemoteWorker.KEY else RemoteWorker.MUTATION,
            {
                if (wake) press(id, "tv", "exit")
                else action(id, "tv", "timers", "blank_screen", "", "")
            },
        ) {
            blanked[id] = !wake
        }
    }

    fun openApp(id: String, phone: (String) -> Unit) {
        val device = target
        val url = buttons.phoneUrl(id)
        if (url != null) phone(url)
        else if (!tvControlsLocked) run(RemoteWorker.LAUNCH, { launch(device, id) }) { refresh() }
    }

    fun edit(value: String) {
        if (tvControlsLocked) return
        val plain = value.filter { it.code in 32..126 }.take(200)
        if (value != plain) message = "Type up to 200 plain keyboard characters at a time."
        text = plain
        flush()
    }

    fun erase() {
        if (tvControlsLocked) return
        if (text.isNotEmpty()) edit(text.dropLast(1))
        else {
            extra++
            flush()
        }
    }

    private var resetAfterTyping = false

    fun finishTyping() {
        if (typing || text != typed || extra != 0) resetAfterTyping = true
        else {
            text = ""
            typed = ""
        }
    }

    private fun flush() {
        if (typing || text == typed && extra == 0) return
        val id = target
        val wanted = text
        val same = wanted.commonPrefixWith(typed).length
        val extraSent = extra.coerceAtMost(200 - (typed.length - same))
        val back = typed.length - same + extraSent
        typing = true
        run(
            RemoteWorker.KEY,
            {
                val tv = device(id, "tv")
                tv.requirePower()
                tv.type(wanted.drop(same), back)
            },
            {
                typing = false
                text = ""
                typed = ""
                extra = 0
                resetAfterTyping = false
                message = it.localizedMessage.orEmpty()
            },
        ) {
            typed = wanted
            extra -= extraSent
            typing = false
            if (typed != text || extra != 0) flush()
            else if (resetAfterTyping) {
                resetAfterTyping = false
                finishTyping()
            }
        }
    }

    private fun pollPlayback() {
        val id = target
        if (id.isEmpty() || kind != "tv") return
        fun next() {
            main.postDelayed({ pollPlayback() }, 2000)
        }
        if (tvControlsLocked || playbackBusy) {
            next()
            return
        }
        run(
            RemoteWorker.READ,
            { playing(id) },
            {
                if (!playbackBusy) playing = null
                next()
            },
        ) {
            if (!playbackBusy) {
                playing = it
                observedAt = SystemClock.elapsedRealtime()
            }
            next()
        }
    }

    fun position() =
        playing?.let {
            (it.position +
                    if (it.paused) 0.0 else (SystemClock.elapsedRealtime() - observedAt) / 1000.0)
                .coerceAtMost(if (it.duration > 0) it.duration else Double.MAX_VALUE)
        } ?: 0.0

    fun play(action: String, at: Double? = null) {
        if (tvControlsLocked) return
        val session = playing
        if (session == null) {
            key(
                when (action) {
                    "back" -> "seek-back"
                    "forward" -> "seek-forward"
                    else -> action
                }
            )
            return
        }
        if (playbackBusy) return
        val id = target
        val command = if (action in listOf("forward", "back")) "seek" else action
        val seconds = at ?: if (action == "forward") position() + 10 else position() - 10
        playbackBusy = true
        run(
            RemoteWorker.MUTATION,
            { playback(id, command, seconds, session) },
            {
                playbackBusy = false
                message = it.localizedMessage.orEmpty()
            },
        ) {
            playing =
                when (command) {
                    "seek" ->
                        it.copy(
                            position =
                                seconds.coerceIn(
                                    0.0,
                                    if (it.duration > 0) it.duration else Double.MAX_VALUE,
                                )
                        )
                    else -> it.copy(paused = command == "pause")
                }
            observedAt = SystemClock.elapsedRealtime()
            playbackBusy = false
        }
    }
}
