/**
 * Coordinates one visible remote on independent device workers. Keys and typing stay serialized.
 * Polls end when the page leaves the foreground. DeviceStore owns saved state. Errors and partial
 * group acknowledgments are posted only to the remote that originated the request.
 */
package app.lumoremote

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.*

internal class DeviceRemoteModel(app: Application) : RemoteScreenModel(app) {
    var target by mutableStateOf("")
        private set

    private var kind = ""
    var power by mutableStateOf("unknown")
        private set

    var changingPower by mutableStateOf(false)
        private set

    var tv by mutableStateOf<TvState?>(null)
        private set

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

    var audio by mutableStateOf(emptyList<MenuEntry>())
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

    fun enter(id: String, device: String) {
        if (id == target && device == kind) return
        leave()
        target = id
        kind = device
        if (id.isEmpty()) return
        if (device == "tv") {
            run(RemoteWorker.READ, { shortcuts() }) { buttons = it }
            loadOptions()
        } else if (device == "soundbar") loadOptions()
        refresh()
        if (device == "tv") pollPlayback()
    }

    override fun leave() {
        super.leave()
        target = ""
        kind = ""
        power = "unknown"
        changingPower = false
        tv = null
        bar = null
        barOffline = false
        buttons = ShortcutList(emptyList(), emptyList())
        mode = null
        sleep = null
        deliveries = emptyList()
        groupBusy = false
        audio = emptyList()
        playing = null
        playbackBusy = false
        text = ""
        typed = ""
        extra = 0
        typing = false
        speakers = "unknown"
        resetAfterTyping = false
    }

    fun refresh() {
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
        if (!changingPower)
            run(
                RemoteWorker.READ,
                { device(id, deviceKind).power() },
                { if (!changingPower && revision == pollRevision) power = "unknown" },
            ) {
                if (!changingPower && revision == pollRevision) power = it
            }
        if (kind == "tv") {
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
            run(RemoteWorker.READ, { browse(id, "tv", "audio") }, {}) {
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
        if (power == "unknown") {
            refresh()
            return
        }
        val id = target
        val deviceKind = kind
        val wanted = if (power == "on") "off" else "on"
        changingPower = true
        run(
            RemoteWorker.KEY,
            { press(id, deviceKind, "power-$wanted") },
            {
                changingPower = false
                message = it.localizedMessage.orEmpty()
                refresh()
            },
        ) {
            fun verify(attempt: Int) {
                run(
                    RemoteWorker.READ,
                    { runCatching { device(id, deviceKind).power() }.getOrDefault("unknown") },
                ) { read ->
                    if (read == wanted || attempt == 9) {
                        changingPower = false
                        power = read
                        if (read != wanted)
                            message =
                                "Could not verify the new power state for " +
                                    (if (deviceKind == "tv") "TV." else "Soundbar.")
                        refresh()
                    } else main.postDelayed({ verify(attempt + 1) }, 1200)
                }
            }
            verify(0)
        }
    }

    fun key(name: String) {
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

    fun volume(action: String, complete: () -> Unit = {}) {
        val id = target
        run(RemoteWorker.VOLUME, { volume(id, action) }) {
            refresh()
            complete()
        }
    }

    fun changeShare(value: Int) =
        run(RemoteWorker.VOLUME, { balance(value.coerceIn(0, 100)) }) { refresh() }

    fun selectInput(name: String) {
        val id = target
        val deviceKind = kind
        run(
            RemoteWorker.MUTATION,
            {
                if (deviceKind == "tv") input(id, name)
                else Soundbar(device(id, deviceKind)).input(name)
            },
        ) {
            if (!it) message = "The device did not confirm the selected input."
            refresh()
        }
    }

    fun selectMode(name: String) {
        val id = target
        run(RemoteWorker.MUTATION, { picture(id, true) { select(name) } }) { loadOptions() }
    }

    fun changeSetting(folder: String, name: String, value: String) {
        val id = target
        val deviceKind = kind
        run(RemoteWorker.MUTATION, { change(id, deviceKind, folder, name, value, null) }) {
            refresh()
            loadOptions()
        }
    }

    fun screen() {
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
        if (buttons.custom.any { it.id == id && it.opens == "phone" })
            run(RemoteWorker.READ, { phoneShortcut(id) }) { it?.let(phone) }
        else run(RemoteWorker.LAUNCH, { launch(device, id) }) { refresh() }
    }

    fun edit(value: String) {
        val plain = value.filter { it.code in 32..126 }.take(200)
        if (value != plain) message = "Type up to 200 plain keyboard characters at a time."
        text = plain
        flush()
    }

    fun erase() {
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
        if (power == "off" || playbackBusy) {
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
            { playback(id, command, seconds) },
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
