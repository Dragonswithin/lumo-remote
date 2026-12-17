/**
 * Coordinates one visible remote on independent device workers. Keys and typing stay serialized.
 * Home input changes use the mutation queue. TV controls wait for confirmed power. TV pages share
 * foreground power polling. TV keys, power and source changes update playback. Screen requests
 * follow the saved TV across restarts. Input buttons reuse names and per-TV HDMI readings. Picture and
 * timer readings refresh on input changes, edits and opening their menus.
 * Linked soundbar power runs separately from keys and is canceled on a new choice or page change.
 * Errors reach the originating screen. DeviceStore owns saved state.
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

    private var desiredPower by mutableStateOf<DevicePower?>(null)
    @Volatile private var linkedPower: LinkedPower? = null
    val changingPower get() = desiredPower != null
    val enteringStandby get() = kind == "soundbar" && desiredPower == DevicePower.OFF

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

    private val inputs = HandsetInputs()
    val inputOptions get() = inputs.options

    var changingInput by mutableStateOf(false)
        private set

    var bar by mutableStateOf<BarStatus?>(null)
        private set
    private var readingBarInputs = false

    var barOffline by mutableStateOf(false)
        private set

    var buttons by mutableStateOf(ShortcutList(emptyList(), emptyList()))
        private set

    val sleep = HandsetOption()
    val mode = HandsetOption()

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

    var volumeOffline by mutableStateOf(false)
        private set

    private var pollRevision = 0
    private var volumeRevision = 0
    val screenButton = ScreenButton(main)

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
        if (device == "tv") run(RemoteWorker.READ, { shortcuts() }) { buttons = it }
        else if (device == "soundbar") loadOptions()
        refresh()
    }

    override fun leave() {
        super.leave()
        target = ""
        kind = ""
        power = DevicePower.UNKNOWN
        desiredPower = null
        linkedPower = null
        failedPower = null
        inputResult = ""
        inputs.leave()
        changingInput = false
        screenButton.reset()
        bar = null
        readingBarInputs = false
        barOffline = false
        buttons = ShortcutList(emptyList(), emptyList())
        mode.clear()
        sleep.clear()
        groupResult = GroupResult()
        members = emptyMap()
        audio = null
        volumeOffline = false
        keyboard.clear()
    }

    private val powerPoll = Runnable { readPower() }
    private var powerRevision = 0

    fun addressChanged(selected: String, moved: String) {
        if (target != selected) return
        if (moved != selected) {
            volumeRevision = pollRevision
            volumeOffline = false
            refresh()
            return
        }
        if (changingPower) return
        failedPower = null
        checkingPower = true
        readPower()
        if (kind == "soundbar") {
            loadOptions(fresh = true)
            refresh()
        }
    }

    private fun readPower() {
        if (changingPower) return
        main.removeCallbacks(powerPoll)
        val revision = ++powerRevision
        val id = target
        val deviceKind = kind
        run(RemoteWorker.READ, { readPower(id, deviceKind) to screens.read(id) }) { (reading, screen) ->
            if (changingPower || revision != powerRevision) return@run
            checkingPower = false
            if (reading.enteringStandby) {
                desiredPower = DevicePower.OFF
                power = DevicePower.UNKNOWN
                verifyPower()
                return@run
            }
            val value = reading.state
            val wasLocked = tvControlsLocked
            power = value
            screenButton.update(screen)
            if (!wasLocked && tvControlsLocked) keyboard.clear()
            recent.recordPower(id, value)
            if (tvControlsLocked) updateTv(null)
            if (wasLocked && !tvControlsLocked && !powerOnly) refresh()
            main.postDelayed(powerPoll, 4000)
        }
    }

    fun refresh() = refresh(checkInputs = false)

    private fun refresh(checkInputs: Boolean) {
        if (powerOnly) return
        val id = target
        val deviceKind = kind
        val revision = ++pollRevision
        main.removeCallbacks(poll)
        fun next() {
            if (revision == pollRevision) main.postDelayed(poll, 4000)
        }
        if (id.isEmpty() || id == "all") return
        if (kind == "tv") {
            val locked = tvControlsLocked
            if (locked) {
                updateTv(null)
                next()
            } else {
                val cached = if (checkInputs) null else tv?.inputs
                run(
                    RemoteWorker.READ,
                    {
                        val before = screens.read(id)
                        val state = tvState(id, cached)
                        state to screens.observeInput(id, state.selected?.id, before)
                    },
                    {
                        if (revision == pollRevision && !checkInputs) updateTv(null)
                        next()
                    },
                ) { (state, screen) ->
                    if (revision == pollRevision && !changingInput && !tvControlsLocked) {
                        screenButton.update(screen)
                        if (tv == null || tv?.selected?.id != state.selected?.id) loadOptions(fresh = true)
                        updateTv(state)
                        val scan = inputs.observe(id, state.inputs) ?: if (checkInputs) inputs.request() else null
                        scan?.let(::readInputColors)
                    }
                    next()
                }
            }
            if (checkInputs) return
            // A soundbar timeout can take longer than a TV poll. Only a newer completed
            // volume read supersedes it, otherwise an unreachable bar would never be found.
            fun volumeResult(value: DeviceVolume?, failed: Boolean) {
                if (revision <= volumeRevision) return
                volumeRevision = revision
                volumeOffline = failed
                audio = value?.reading
                if (failed) recent.invalidate(power = false)
                if (value != null) recent.recordLevel(value.id, value.reading.level, value.reading.muted)
            }
            run(
                RemoteWorker.READ,
                { tvRemoteVolume(id, locked) },
                { volumeResult(null, failed = true) },
            ) { volumeResult(it, failed = false) }
        } else {
            val cached = bar?.inputs?.takeIf { it.isNotEmpty() }
            run(
                RemoteWorker.READ,
                { Soundbar(device(id, "soundbar")).status(cached) },
                {
                    if (revision == pollRevision) {
                        barOffline = true
                        recent.recordPower(id, DevicePower.UNKNOWN)
                    }
                    next()
                },
            ) {
                if (revision == pollRevision) {
                    // Keep names refreshed by the picker while this status was in flight.
                    val latest = bar?.inputs
                    bar =
                        if (cached != null && latest != null && latest !== cached) it.copy(inputs = latest)
                        else it
                    if (barOffline && !sleep.reading) loadOptions()
                    recent.recordLevel(
                        id,
                        it.controls["volume"]?.value?.toIntOrNull(),
                        it.controls["mute"]?.value.equals("On", true),
                    )
                    barOffline = false
                }
                next()
            }
        }
    }

    private val poll = Runnable { refresh() }

    private fun loadOptions(fresh: Boolean = false) {
        if (powerOnly || tvControlsLocked) return
        if (kind == "tv") readOption(mode, fresh)
        readOption(sleep, fresh)
    }

    fun openPicker(picture: Boolean) {
        val option = if (picture) mode else sleep
        if (powerOnly || tvControlsLocked || option.reading) return
        if (kind == "tv" || kind == "soundbar" && !picture && !barOffline)
            readOption(option, fresh = false)
    }

    private fun readOption(option: HandsetOption, fresh: Boolean) {
        val id = target
        val deviceKind = kind
        val folder = if (option === mode) "picture" else if (deviceKind == "tv") "timers" else "system"
        val name = if (option === mode) "picture_mode" else "sleep_timer"
        val receive = option.request(fresh)
        run(
            RemoteWorker.READ,
            { browse(id, deviceKind, folder).find { it.name == name } },
            { receive(option.entry) },
            receive,
        )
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
        desiredPower = wanted
        linkedPower = null
        updateTv(null)
        recent.recordPower(id, DevicePower.UNKNOWN)
        power = DevicePower.UNKNOWN
        keyboard.clear()
        ++powerRevision
        main.removeCallbacks(powerPoll)
        run(
            RemoteWorker.KEY,
            { requestPower(id, deviceKind, wanted) },
            {
                desiredPower = null
                if (deviceKind == "tv" && it is IOException && it !is SSLException)
                    failedPower = wanted
                else message = display(it.userMessage())
                readPower()
            },
        ) { link ->
            verifyPower()
            if (link != null) {
                linkedPower = link
                followPowerChange(link)
            }
        }
    }

    private fun followPowerChange(link: LinkedPower) {
        if (linkedPower !== link) return
        run(
            RemoteWorker.LINKED_POWER,
            { followPower(link) { linkedPower === link } },
            {
                if (linkedPower === link) {
                    linkedPower = null
                    message = uiString(R.string.bar_volume_error, display(it.userMessage()))
                }
            },
        ) { done ->
            if (linkedPower !== link) return@run
            if (done) linkedPower = null
            else main.postDelayed({ followPowerChange(link) }, 2000)
        }
    }

    private fun verifyPower(attempt: Int = 0) {
        val wanted = desiredPower ?: return
        val id = target
        val deviceKind = kind
        run(RemoteWorker.READ, { readPower(id, deviceKind) }) { reading ->
            if (reading.enteringStandby || reading.state != wanted && attempt < 9) {
                main.postDelayed({ verifyPower(attempt + 1) }, if (reading.enteringStandby) 2000 else 1200)
                return@run
            }
            desiredPower = null
            power = reading.state
            if (power != wanted)
                message = uiString(if (deviceKind == "tv") R.string.check_tv_power else R.string.check_bar_power)
            readPower()
            refresh()
        }
    }

    override fun key(name: String, hold: SeekHold?) {
        if (tvControlsLocked || kind == "soundbar" && barOffline || hold?.begin() == false) return
        val id = target
        val deviceKind = kind
        if (name.startsWith("volume-")) recent.recordLevel(id, null, false)
        run(
            RemoteWorker.KEY,
            { if (hold?.active != false) press(id, deviceKind, name) else null },
            trackKey(name, hold),
        ) {
            hold?.complete()
            it?.let(screenButton::update)
            if (deviceKind == "soundbar") refresh()
        }
    }

    fun group(name: String, devices: DeviceGroup) {
        if (target != "all" || groupResult.busy || name !in groupKeys) return
        groupResult = GroupResult(name, busy = true, target = devices)
        recent.invalidate(power = name.startsWith("power-"))
        members = recent.snapshot()
        dismiss()
        run(
            RemoteWorker.GROUP,
            { sendGroup(name, devices) },
            {
                groupResult = GroupResult()
                message = display(it.userMessage())
            },
        ) {
            groupResult = GroupResult(name, deliveries = it, target = devices)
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
        if (powerOnly || changingInput || power != DevicePower.ON) return
        if (kind == "tv") return refresh(checkInputs = true)
        if (kind != "soundbar" || barOffline || readingBarInputs) return
        val id = target
        readingBarInputs = true
        run(
            RemoteWorker.READ,
            { Soundbar(device(id, "soundbar")).inputs() },
            { readingBarInputs = false },
        ) { names ->
            readingBarInputs = false
            if (names != bar?.inputs) bar = bar?.copy(inputs = names)
        }
    }

    private fun readInputColors(read: HandsetInputs.Read) {
        val id = target
        run(
            RemoteWorker.READ,
            { device(id, "tv").inputColors(read.sources, read.previous) },
            { inputs.finish(read, null) },
        ) { inputs.finish(read, it) }
    }

    fun home(row: RemoteDevice) {
        if (tvControlsLocked || changingInput || row.id != target || row.kind != "tv") return
        val choice = row.returnInput
        if (choice != null) return changeInput(choice, null, row)
        if (row.appsAllowed || row.homeInput == "") return key("home")
        message = uiString(R.string.choose_home_in_apps)
    }

    fun selectInput(name: String, uhd: UhdColor? = null, wallpaper: Boolean = false) {
        if (wallpaper && (kind != "tv" || uhd != null ||
                tv?.inputs?.none { it.id == name && it.smartCast && it.availableOnRemote } != false)) return
        changeInput(name, uhd, null, wallpaper)
    }

    private fun changeInput(name: String, uhd: UhdColor?, home: RemoteDevice?, wallpaper: Boolean = false) {
        if (tvControlsLocked) return
        val id = target
        val deviceKind = kind
        if (deviceKind == "tv") {
            if (
                changingInput ||
                    home == null && inputOptions.none { it.id == name && it.uhd == uhd }
            )
                return
            changingInput = true
            inputs.changing()
            if (tv?.selected?.id != name) updateTv(null)
            main.removeCallbacks(clearInputResult)
            inputResult = if (wallpaper) uiString(R.string.chromecast_opening) else ""
        }
        if (
            deviceKind == "soundbar" &&
                (power != DevicePower.ON || barOffline || bar?.inputs.orEmpty().none { it.id == name })
        )
            return
        run(
            if (wallpaper) RemoteWorker.LAUNCH else RemoteWorker.MUTATION,
            {
                val changed =
                    if (home != null) tvHome.go(home, automatic = false) { true }
                    else if (wallpaper) openWallpaper(id, name)
                    else if (deviceKind == "tv") input(id, name, uhd)
                    else Soundbar(device(id, deviceKind)).input(name)
                if (changed && deviceKind == "tv") screens.restored(id)
                changed
            },
            {
                changingInput = false
                inputResult = ""
                message = display(it.userMessage())
                refresh()
            },
        ) {
            changingInput = false
            inputResult = ""
            if (!it) message = uiString(if (wallpaper) R.string.chromecast_unconfirmed else R.string.input_unconfirmed)
            else if (deviceKind == "tv") {
                if (uhd != null) {
                    inputs.confirmed(name, uhd)
                    val label = inputOptions.find { it.id == name }?.label.orEmpty()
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
        run(RemoteWorker.MUTATION, { picture(id, true) { select(name) } }) {
            if (!tvControlsLocked) readOption(mode, fresh = false)
        }
    }

    fun changeSetting(folder: String, name: String, value: String) {
        if (tvControlsLocked || (kind == "soundbar" && (barOffline || power != DevicePower.ON)))
            return
        val option = when {
            kind == "soundbar" && folder == "audio" -> bar?.controls?.get(name)
            name == "sleep_timer" && folder == (if (kind == "tv") "timers" else "system") -> sleep.entry
            else -> null
        } ?: return
        if (option.inputError(value) != null) return
        val id = target
        val deviceKind = kind
        if (folder == "audio" && name == "mute") recent.recordLevel(id, null, false)
        run(RemoteWorker.MUTATION, { change(id, deviceKind, folder, name, value, null) }) {
            refresh()
            if (name == "sleep_timer" && !tvControlsLocked) readOption(sleep, fresh = false)
        }
    }

    fun screen() {
        if (kind != "tv" || tvControlsLocked || screenButton.busy) return
        val id = target
        val input = tv?.selected?.id
        val wake = screenButton.off
        screenButton.begin()
        run(
            if (wake) RemoteWorker.KEY else RemoteWorker.MUTATION,
            { toggleScreen(id, input, wake) },
            { screenButton.complete(null) },
            screenButton::complete,
        )
    }

    fun openApp(id: String, web: WebsiteActions) {
        if (!web.open(buttons, id) && !tvControlsLocked) {
            val name = buttons.pins.find { it.app == id }?.label ?: return
            launchApp(target, id, name, ::refresh)
        }
    }
}
