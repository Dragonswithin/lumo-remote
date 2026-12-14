/**
 * Coordinates one visible remote on independent device workers. Keys and typing stay serialized.
 * Home input changes use the mutation queue. TV controls wait for confirmed power. TV pages share
 * foreground power polling. TV keys, power and source changes update playback. A screen-off request
 * lives only on the current handset because firmware cannot confirm it. Slow replies suppress extra
 * seek repeats. Errors reach the originating screen. DeviceStore owns saved state.
 */
package app.lumoremote

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.*
import java.io.IOException
import javax.net.ssl.SSLException

internal class DeviceRemoteModel(app: Application) : PlaybackModel(app) {
    override var target by mutableStateOf("")
        private set

    private var kind = ""
    var power by mutableStateOf(DevicePower.UNKNOWN)
        private set

    var changingPower by mutableStateOf(false)
        private set

    var checkingPower by mutableStateOf(true)
        private set

    var failedPower by mutableStateOf<DevicePower?>(null)
        private set

    fun dismissPowerNotice() {
        failedPower = null
    }

    var inputResult by mutableStateOf("")
        private set

    private val clearInputResult = Runnable { inputResult = "" }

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

    private val recent = RecentReadings(SystemClock::elapsedRealtime)

    var members by mutableStateOf(emptyMap<String, MemberStatus>())
        private set

    private val expireReadings =
        object : Runnable {
            override fun run() {
                members = recent.snapshot()
                if (members.isNotEmpty()) main.postDelayed(this, 1000)
            }
        }

    var groupResult by mutableStateOf(GroupResult())
        private set

    var audio by mutableStateOf<VolumeReading?>(null)
        private set

    private var pollRevision = 0
    var blank by mutableStateOf(false)
        private set

    val keyboard =
        RemoteTyping({ kind == "tv" && !powerOnly && !tvControlsLocked }) { text, back, done ->
            val id = target
            run(
                RemoteWorker.KEY,
                { device(id, "tv").type(text, back) },
                { done(it.userMessage()) },
            ) {
                done(null)
            }
        }

    private var powerOnly = false

    override val tvControlsLocked
        get() = kind == "tv" && power != DevicePower.ON

    fun enter(id: String, device: String, powerOnly: Boolean) {
        val sameDevice = id == target && device == kind
        if (sameDevice && this.powerOnly == powerOnly) return
        val lastPower = if (sameDevice) power else DevicePower.UNKNOWN
        leave()
        target = id
        kind = device
        power = lastPower
        checkingPower = power == DevicePower.UNKNOWN
        this.powerOnly = powerOnly
        if (id.isEmpty()) return
        if (id == "all") {
            expireReadings.run()
            return
        }
        readPower()
        if (powerOnly) return
        if (device == "tv") {
            run(RemoteWorker.READ, { shortcuts() }) { buttons = it }
            if (!tvControlsLocked) loadOptions()
        } else if (device == "soundbar") loadOptions()
        refresh()
    }

    override fun leave() {
        super.leave()
        target = ""
        kind = ""
        power = DevicePower.UNKNOWN
        changingPower = false
        failedPower = null
        inputResult = ""
        blank = false
        inputOptions = null
        changingInput = false
        bar = null
        barOffline = false
        buttons = ShortcutList(emptyList(), emptyList())
        mode = null
        sleep = null
        groupResult = GroupResult()
        members = emptyMap()
        audio = null
        keyboard.clear()
    }

    private val powerPoll = Runnable { readPower() }
    private var powerRevision = 0

    private fun readPower() {
        if (changingPower) return
        main.removeCallbacks(powerPoll)
        val revision = ++powerRevision
        val id = target
        val deviceKind = kind
        run(RemoteWorker.READ, { readPower(id, deviceKind) }) {
            if (changingPower || revision != powerRevision) return@run
            checkingPower = false
            val wasLocked = tvControlsLocked
            power = it
            if (!wasLocked && tvControlsLocked) keyboard.clear()
            recent.recordPower(id, it)
            if (power != DevicePower.ON) blank = false
            if (tvControlsLocked) updateTv(null)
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
        if (id == "all") return
        if (kind == "tv") {
            val locked = tvControlsLocked
            if (locked) {
                updateTv(null)
                next()
            } else {
                run(
                    RemoteWorker.READ,
                    { tvState(id) },
                    {
                        if (revision == pollRevision) updateTv(null)
                        next()
                    },
                ) {
                    if (revision == pollRevision) {
                        if (tv?.selected?.id != it.selected?.id) blank = false
                        if (!changingInput && !tvControlsLocked) updateTv(it)
                    }
                    next()
                }
            }
            run(
                RemoteWorker.READ,
                { tvRemoteVolume(id, locked) },
                {
                    if (revision == pollRevision) {
                        audio = null
                        recent.invalidate(power = false)
                    }
                },
            ) {
                if (revision == pollRevision) {
                    audio = it?.reading
                    if (it != null) recent.recordLevel(it.id, it.reading.level, it.reading.muted)
                }
            }
        } else {
            run(
                RemoteWorker.READ,
                { Soundbar(device(id, "soundbar")).status() },
                {
                    if (revision == pollRevision) {
                        barOffline = true
                        recent.recordPower(id, DevicePower.UNKNOWN)
                    }
                    next()
                },
            ) {
                if (revision == pollRevision) {
                    bar = it
                    recent.recordLevel(
                        id,
                        it.controls["volume"]?.value?.toIntOrNull(),
                        it.controls["mute"]?.value == "On",
                    )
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
            checkingPower = true
            readPower()
            return
        }
        val id = target
        val deviceKind = kind
        val wanted = if (power == DevicePower.ON) DevicePower.OFF else DevicePower.ON
        changingPower = true
        updateTv(null)
        recent.recordPower(id, DevicePower.UNKNOWN)
        power = DevicePower.UNKNOWN
        keyboard.clear()
        ++powerRevision
        main.removeCallbacks(powerPoll)
        run(
            RemoteWorker.KEY,
            { press(id, deviceKind, if (wanted == DevicePower.ON) "power-on" else "power-off") },
            {
                changingPower = false
                if (deviceKind == "tv" && it is IOException && it !is SSLException)
                    failedPower = wanted
                else message = display(it.userMessage())
                readPower()
            },
        ) {
            fun verify(attempt: Int) {
                run(RemoteWorker.READ, { readPower(id, deviceKind) }) { read ->
                    if (read == wanted || attempt == 9) {
                        changingPower = false
                        power = read
                        if (read != wanted)
                            message =
                                uiString(
                                    if (deviceKind == "tv") R.string.check_tv_power
                                    else R.string.check_bar_power
                                )
                        if (read == DevicePower.ON && deviceKind == "tv" && !powerOnly)
                            loadOptions()
                        readPower()
                        refresh()
                    } else main.postDelayed({ verify(attempt + 1) }, 1200)
                }
            }
            verify(0)
        }
    }

    override fun key(name: String, hold: SeekHold?) {
        if (tvControlsLocked || kind == "soundbar" && barOffline || hold?.begin() == false) return
        val id = target
        val deviceKind = kind
        if (name.startsWith("volume-")) recent.recordLevel(id, null, false)
        run(
            RemoteWorker.KEY,
            { if (hold?.active != false) press(id, deviceKind, name) },
            trackKey(name, hold),
        ) {
            hold?.complete()
            if (deviceKind == "tv" && !name.startsWith("volume-")) blank = false
            if (deviceKind == "soundbar") refresh()
        }
    }

    fun group(name: String) {
        if (target != "all" || groupResult.busy || name !in groupKeys) return
        groupResult = GroupResult(name, busy = true)
        recent.invalidate(power = name.startsWith("power-"))
        members = recent.snapshot()
        dismiss()
        run(
            RemoteWorker.GROUP,
            { sendGroup(name) },
            {
                groupResult = GroupResult()
                message = display(it.userMessage())
            },
        ) {
            groupResult = GroupResult(name, deliveries = it)
        }
    }

    fun volume(action: String) {
        val id = target
        val locked = tvControlsLocked
        recent.invalidate(power = false)
        run(RemoteWorker.VOLUME, { volume(id, action, locked) }) { result ->
            message =
                listOfNotNull(
                        result.soundbarError?.let {
                            uiString(R.string.bar_volume_error, display(it))
                        },
                        result.televisionError?.let {
                            uiString(R.string.tv_volume_error, display(it))
                        },
                    )
                    .joinToString(" · ")
            refresh()
        }
    }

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
                    message = display(it.userMessage())
                }
            },
        ) {
            if (request == inputRequest) inputOptions = it
        }
    }

    fun home(row: RemoteDevice, choose: () -> Unit) {
        if (tvControlsLocked || changingInput || row.id != target || row.kind != "tv") return
        val choice = row.returnInput
        if (choice != null) return changeInput(choice, null, row)
        if (row.appsAllowed || row.homeInput == "") return key("home")
        choose()
    }

    fun selectInput(name: String, uhd: UhdColor? = null) = changeInput(name, uhd, null)

    private fun changeInput(name: String, uhd: UhdColor?, home: RemoteDevice?) {
        if (tvControlsLocked) return
        val id = target
        val deviceKind = kind
        if (deviceKind == "tv") {
            if (
                changingInput ||
                    home == null && inputOptions.orEmpty().none { it.id == name && it.uhd == uhd }
            )
                return
            changingInput = true
            if (tv?.selected?.id != name) updateTv(null)
            inputResult = ""
        }
        if (
            deviceKind == "soundbar" &&
                (power != DevicePower.ON || barOffline || name !in bar?.inputs.orEmpty())
        )
            return
        run(
            RemoteWorker.MUTATION,
            {
                if (home != null) tvHome.go(home, automatic = false) { true }
                else if (deviceKind == "tv") input(id, name, uhd)
                else Soundbar(device(id, deviceKind)).input(name)
            },
            {
                changingInput = false
                message = display(it.userMessage())
                refresh()
            },
        ) {
            changingInput = false
            if (!it) message = uiString(R.string.input_unconfirmed)
            else if (deviceKind == "tv") {
                blank = false
                if (uhd != null) {
                    val label = inputOptions?.find { it.id == name }?.label.orEmpty()
                    val state =
                        if (uhd == UhdColor.ON) R.string.device_power_on
                        else R.string.device_power_off
                    inputResult = uiString(R.string.input_applied, label, uiString(state))
                    main.removeCallbacks(clearInputResult)
                    main.postDelayed(clearInputResult, 3500)
                }
            }
            refresh()
        }
    }

    fun selectMode(name: String) {
        if (tvControlsLocked) return
        val id = target
        run(RemoteWorker.MUTATION, { picture(id, true) { select(name) } }) { loadOptions() }
    }

    fun changeSetting(folder: String, name: String, value: String) {
        if (tvControlsLocked || (kind == "soundbar" && (barOffline || power != DevicePower.ON)))
            return
        val id = target
        val deviceKind = kind
        if (folder == "audio" && name == "mute") recent.recordLevel(id, null, false)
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
            blank = !wake && !tvControlsLocked
        }
    }

    fun openApp(id: String, web: WebsiteActions) {
        if (!web.open(buttons, id) && !tvControlsLocked) {
            val name = buttons.pins.find { it.app == id }?.label ?: return
            launchApp(target, id, name, ::refresh)
        }
    }
}
