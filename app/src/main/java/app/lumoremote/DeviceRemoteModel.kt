/**
 * Coordinates one visible remote on independent device workers. Keys and typing stay serialized.
 * An optional touchpad is discovered after power-on. Desktop typing requires a foreground
 * desktop reported by that TV. Both sessions end on leaving the remote.
 * Home input changes use the mutation queue. TV controls wait for confirmed power. TV pages share
 * foreground power polling. Unavailable devices are checked less often until a read succeeds.
 * Confirmed power and source changes update playback. A missed read leaves Lumo Player's
 * timeline on its own timeout. Screen requests
 * follow the saved TV across restarts. The TV's live picture and timer menus determine optional
 * keys for that input. A separate read detects the HDMI signal without delaying
 * the input picker or changing any port settings. Failed signal reads clear only the caption.
 * RemovedPhone tells a TV that no longer knows this phone from one that gives no answer.
 * EcoWarning can hold a TV power off until the user confirms it.
 * PowerLinks switches linked devices without waiting for this screen, which only shows their errors.
 * Volume steps update the handset immediately. Only a settled meter or soundbar read replaces
 * that estimate. The active phone volume panel shares the matching handset's level.
 * Errors reach the originating screen. A fixed set of recent results stays in memory. A TV
 * control attempt can advance the one-time feedback prompt on a worker. DeviceStore owns saved state.
 */
package app.lumoremote

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.*
import java.io.IOException
import java.time.LocalDate
import javax.net.ssl.SSLException

/** The longest a power off tap waits for the TV's Power Mode. */
private const val ECO_WAIT_MS = 1500L

internal class DeviceRemoteModel(app: Application) : PlaybackModel(app) {
    override var target by mutableStateOf("")
        private set

    private var kind = ""
    private val diagnostics = RemoteDiagnostics()
    private var useDay: Long? = null
    var feedbackQuestion by mutableStateOf<String?>(null)
        private set

    fun diagnosticSnapshot(id: String?) = diagnostics.snapshot(id)

    // Called from the handset's user actions only. Refreshes, background work and setup never count.
    private fun usedRemote() {
        if (kind != "tv" || powerOnly) return
        val today = LocalDate.now().toEpochDay()
        if (useDay == today) return
        useDay = today
        val id = target
        run(RemoteWorker.MUTATION, { recordTvUse(id, today) }, failed = {}) {
            feedbackQuestion = it
        }
    }

    fun markFeedbackShown(number: String) {
        // A preference write must not interrupt a remote command or display a device error.
        run(RemoteWorker.MUTATION, { finishTvPrompt(number) }, failed = {})
    }

    // A report opened through the guide can also answer the current question.
    fun dismissFeedback(number: String) {
        if (feedbackQuestion == number) feedbackQuestion = null
        markFeedbackShown(number)
    }

    var power by mutableStateOf(DevicePower.UNKNOWN)
        private set

    private val removal = RemovedPhone()
    val removedByTv get() = removal.confirmed

    private var desiredPower by mutableStateOf<DevicePower?>(null)
    val changingPower get() = desiredPower != null
    val enteringStandby get() = kind == "soundbar" && desiredPower == DevicePower.OFF

    var checkingPower by mutableStateOf(true)
        private set

    val eco = EcoWarning()

    var failedPower by mutableStateOf<DevicePower?>(null)
        private set

    fun dismissPowerNotice() {
        failedPower = null
    }

    var inputResult by mutableStateOf("")
        private set

    private val signal = HandsetSignal(SystemClock::elapsedRealtime)
    val inputSignal get() = signal.value

    var changingInput by mutableStateOf(false)
        private set

    var bar by mutableStateOf<BarStatus?>(null)
        private set
    private var readingBarInputs = false

    var barOffline by mutableStateOf(false)
        private set

    val sleep = HandsetOption()
    val mode = HandsetOption()
    private val blank = HandsetOption()
    val tvFeatures by derivedStateOf {
        TvHandsetFeatures.from(
            mode.entry, sleep.entry, blank.entry, screenButton.off, mode.answered, sleep.answered, blank.answered
        )
    }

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

    var groupEco by mutableStateOf<GroupEcoWarning?>(null)
        private set

    fun dismissGroupEco() {
        groupEco = null
    }

    var groupResult by mutableStateOf(GroupResult())
        private set

    private var meter: DeviceVolume? = null
    private var route by mutableStateOf<VolumeRoute?>(null)
    private var panel: AutoCloseable? = null
    val volumeDisplay get() = levels.display

    fun volumeDisplayFor(expected: VolumeRoute) =
        if (route == expected && expected.adjustable) volumeDisplay else VolumeDisplay()

    var volumeOffline by mutableStateOf(false)
        private set

    private var pollRevision = 0
    private val powerInterval = PollInterval(4_000)
    private val statusInterval = PollInterval(4_000)
    private val meterInterval = PollInterval(4_000)
    private val levels = VolumeFeedback(main::postDelayed, ::readLevels)
    val screenButton = ScreenButton(main)
    val pointer: PointerModel = PointerModel { desktop.pad(it) }
    private var pointerChecked = false
    private var pointerRevision = 0

    private fun checkPointer(id: String) {
        if (pointerChecked || powerOnly || kind != "tv") return
        pointerChecked = true
        val revision = ++pointerRevision
        run(RemoteWorker.READ, {
            val tv = device(id, "tv")
            if (tv.pointerStatus() == PointerStatus.UNSUPPORTED) null else PointerTarget(tv, bluetooth)
        }, failed = {
            // A transient failure can recover at the next power poll. Missing is definitive for this visit.
            if (revision == pointerRevision) pointerChecked = false
        }) {
            if (revision == pointerRevision) pointer.offer(it)
        }
    }

    private fun forgetPointer() {
        desktop.leave()
        ++pointerRevision
        pointerChecked = false
        pointer.offer(null)
    }

    val keyboard =
        RemoteTyping({ kind == "tv" && !powerOnly && !tvControlsLocked }) { (text, back), done ->
            val id = target
            usedRemote()
            run(
                RemoteWorker.KEY,
                { device(id, "tv").type(text, back) },
                { failure ->
                    if (failure is InterruptedTyping) {
                        val reason = checkNotNull(failure.cause).userMessage()
                        val notice = if (reason.id == R.string.no_device_response)
                            Guidance(R.string.typing_interrupted) else reason
                        done(TypingFailure(notice, failure.remaining))
                    } else done(TypingFailure(failure.userMessage()))
                },
            ) {
                done(null)
            }
        }

    val desktop: DesktopKeyboard = DesktopKeyboard(
        RemoteDesktopLink(main, { target }, { RemoteBackend.get(app) }),
        enter = keyboard::clear,
        gone = { message = uiString(R.string.desktop_gone) },
    )

    private fun refreshInput() {
        pointer.refresh()
        desktop.refresh()
    }

    private var powerOnly = false

    override val tvControlsLocked
        get() = kind == "tv" && power != DevicePower.ON

    fun enter(id: String, device: String, volumeRoute: VolumeRoute?, powerOnly: Boolean) {
        val sameDevice = id == target && device == kind
        if (sameDevice && this.powerOnly == powerOnly) {
            if (route == volumeRoute) return
            // A new output changes the meter, never the rest of the remote or its in-flight keys.
            clearVolume()
            route = volumeRoute
            if (!powerOnly && device == "tv") {
                panel = RemoteMonitor.volumePanel(getApplication()).attach(id, checkNotNull(volumeRoute), levels)
                if (tvControlsLocked) refresh() else levels.refresh()
            }
            return
        }
        val lastPower = if (sameDevice) power else DevicePower.UNKNOWN
        leave()
        target = id
        diagnostics.select(id)
        kind = device
        route = volumeRoute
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
            panel = RemoteMonitor.volumePanel(getApplication()).attach(id, checkNotNull(volumeRoute), levels)
        } else if (device == "soundbar") loadOptions()
        refresh()
    }

    override fun leave() {
        forgetPointer()
        super.leave()
        if (target == "all") run(RemoteWorker.GROUP, { endGroup() })
        useDay = null
        feedbackQuestion = null
        target = ""
        kind = ""
        power = DevicePower.UNKNOWN
        removal.clear()
        desiredPower = null
        failedPower = null
        eco.clear()
        inputResult = ""
        signal.observe(null)
        changingInput = false
        screenButton.reset()
        bar = null
        readingBarInputs = false
        barOffline = false
        mode.clear()
        sleep.clear()
        blank.clear()
        groupResult = GroupResult()
        groupEco = null
        members = emptyMap()
        clearVolume()
        powerInterval.reset()
        statusInterval.reset()
        keyboard.clear()
    }

    private fun clearVolume() {
        panel?.close()
        panel = null
        route = null
        meterInterval.reset()
        levels.clear()
        meter = null
        volumeOffline = false
    }

    private val powerPoll = Runnable { readPower() }
    private var powerRevision = 0

    fun addressChanged(selected: String, moved: String) {
        if (target != selected) return
        if (moved == selected) forgetPointer()
        meterInterval.reset()
        if (moved != selected) {
            meter = null
            volumeOffline = false
            if (!powerOnly) levels.refresh(fresh = true)
            return
        }
        if (changingPower) return
        powerInterval.reset()
        statusInterval.reset()
        failedPower = null
        checkingPower = true
        readPower()
        if (kind == "soundbar") {
            loadOptions(fresh = true)
            levels.refresh(fresh = true)
        }
    }

    private fun readPower() {
        if (changingPower) return
        main.removeCallbacks(powerPoll)
        val revision = ++powerRevision
        val id = target
        val deviceKind = kind
        val active = operationActive()
        run(
            RemoteWorker.READ,
            { readPower(id, deviceKind, active) to screens.read(id) },
            failed = {
                if (!changingPower && revision == powerRevision) {
                    diagnostics.failed(RemoteCheck.POWER_READ, it)
                    checkingPower = false
                    power = DevicePower.UNKNOWN
                    if (tvControlsLocked) showTv(null, unavailable = true)
                    schedulePowerRead(false)
                }
            },
        ) { (reading, screen) ->
            if (changingPower || revision != powerRevision) return@run
            diagnostics.record(RemoteCheck.POWER_READ, reading.state != DevicePower.UNKNOWN)
            checkingPower = false
            removal.read(reading)
            if (!reading.memorySaved) message = uiString(R.string.power_memory_warning)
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
            if (value == DevicePower.ON) checkPointer(id)
            if (!wasLocked && tvControlsLocked) keyboard.clear()
            recent.recordPower(id, value)
            if (value != DevicePower.ON) eco.clear()
            else if (deviceKind == "tv" && !powerOnly && !eco.asked) readEcoMode(id)
            if (tvControlsLocked) showTv(null, unavailable = value == DevicePower.UNKNOWN)
            if (wasLocked && !tvControlsLocked && !powerOnly) refresh()
            // The first refusal is an answer too. Ask again soon, before telling the viewer to pair again.
            schedulePowerRead(value != DevicePower.UNKNOWN || reading.refused && !removedByTv)
        }
    }

    private fun schedulePowerRead(reachable: Boolean) {
        val delay = if (!reachable && lumo != null) 1000L else powerInterval.next(reachable)
        main.postDelayed(powerPoll, delay)
    }

    fun refresh() = refresh(checkInputs = false)

    private fun refresh(checkInputs: Boolean) {
        if (powerOnly) return
        val id = target
        if (id.isEmpty() || id == "all") return
        if (kind == "soundbar") return levels.refresh(fresh = true)
        val revision = ++pollRevision
        main.removeCallbacks(poll)
        fun next(reachable: Boolean) {
            if (revision == pollRevision) main.postDelayed(poll, statusInterval.next(reachable))
        }
        val locked = tvControlsLocked
        if (locked) {
            showTv(null, unavailable = power == DevicePower.UNKNOWN && !changingPower)
            // A successful power check restarts TV reads. An independent bar still needs its meter.
            if (route?.activeBarId != null) next(true)
        } else {
            val cached = if (checkInputs) null else tv?.inputs
            val active = operationActive()
            run(
                RemoteWorker.READ,
                {
                    val before = screens.read(id)
                    val state = tvState(id, cached, active)
                    state to screens.observeInput(id, state.selected?.id, before)
                },
                {
                    if (revision == pollRevision) diagnostics.failed(RemoteCheck.INPUTS, it)
                    if (revision == pollRevision && !checkInputs) showTv(null, unavailable = true)
                    next(false)
                },
            ) { (state, screen) ->
                if (revision == pollRevision && !changingInput && !tvControlsLocked) {
                    diagnostics.record(RemoteCheck.INPUTS, state.inputs.isNotEmpty())
                    screenButton.update(screen)
                    if (tv == null || tv?.selected?.id != state.selected?.id) {
                        loadOptions(fresh = true)
                    } else {
                        if (mode.retryOnPoll) readOption(mode, fresh = false)
                        if (sleep.retryOnPoll) readOption(sleep, fresh = false)
                    }
                    showTv(state, checkInputs)
                }
                next(true)
            }
        }
        if (!checkInputs && SystemClock.elapsedRealtime() >= meterInterval.retryAt) levels.refresh()
    }

    private val poll = Runnable {
        if (kind == "soundbar") levels.refresh() else refresh()
    }

    private fun readLevels(read: VolumeReadback.Read) {
        val id = target
        if (kind == "soundbar") return readBar(id, read)
        val expected = route
        if (expected?.adjustable != true) {
            levels.receive(read, null)
            return
        }
        val locked = tvControlsLocked
        val previous = meter
        val active = operationActive()
        run(
            RemoteWorker.READ,
            {
                if (read.obsolete) null
                else tvRemoteVolume(id, locked, previous, expected) { active() && !read.obsolete }
            },
            {
                if (levels.receive(read, null, it)) {
                    diagnostics.failed(RemoteCheck.AUDIO_READ, it)
                    volumeOffline = true
                    meterInterval.record(SystemClock.elapsedRealtime(), false)
                    meter = null
                    recent.invalidate(power = false)
                }
            },
        ) { value ->
            if (!levels.receive(read, value?.reading)) return@run
            meterInterval.reset()
            if (value != null) diagnostics.record(RemoteCheck.AUDIO_READ)
            volumeOffline = false
            meter = value
            if (value != null) recent.recordLevel(value.id, value.reading.level, value.reading.muted)
            else if (locked && !tvControlsLocked) levels.refresh()
        }
    }

    private fun readBar(id: String, read: VolumeReadback.Read) {
        main.removeCallbacks(poll)
        val cached = bar?.inputs?.takeIf { it.isNotEmpty() }
        val active = operationActive()
        run(
            RemoteWorker.READ,
            {
                if (read.obsolete) null
                else Soundbar(device(id, "soundbar").whileActive { active() && !read.obsolete }).status(cached)
            },
            {
                if (levels.receive(read, null, it)) {
                    diagnostics.failed(RemoteCheck.AUDIO_READ, it)
                    barOffline = true
                    recent.recordPower(id, DevicePower.UNKNOWN)
                    main.postDelayed(poll, statusInterval.next(false))
                }
            },
        ) {
            if (!levels.receive(read, it?.volume) || it == null) return@run
            diagnostics.record(RemoteCheck.AUDIO_READ)
            // Keep names refreshed by the picker while this status was in flight.
            val latest = bar?.inputs
            bar = if (cached != null && latest != null && latest !== cached) it.copy(inputs = latest) else it
            if (barOffline && !sleep.reading) loadOptions()
            recent.recordLevel(id, it.volume.level, it.volume.muted)
            barOffline = false
            main.postDelayed(poll, statusInterval.next(true))
        }
    }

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
        val screen = if (deviceKind == "tv" && option === sleep) blank.request(fresh) else null
        val active = operationActive()
        run(
            RemoteWorker.READ,
            { browse(id, deviceKind, folder, active) },
            {
                receive.failed(it)
                screen?.failed(it)
            },
        ) { rows ->
            receive(rows.singleOrNull { it.name == name })
            screen?.invoke(rows.singleOrNull { it.name == "blank_screen" })
        }
    }

    private fun readEcoMode(id: String) {
        val receive = eco.read()
        val active = operationActive()
        run(RemoteWorker.READ, { browse(id, "tv", "system", active).ecoReading() }, { receive(null) }, receive)
    }

    /** Changes the TV's Power Mode from the warning, then reads back what the TV kept. */
    fun changeEcoMode(on: Boolean) {
        val value = eco.value(on) ?: return
        if (eco.changing) return
        val id = target
        val receive = eco.change(on)
        val active = operationActive()
        run(
            RemoteWorker.MUTATION,
            {
                settings.change(id, "tv", "system", "power_mode", value, null, active)
                browse(id, "tv", "system", active).ecoReading()
            },
            { receive(null) },
            receive,
        )
    }

    fun togglePower() {
        if (changingPower) return
        if (kind != "tv" || power != DevicePower.ON) return changePower()
        val held = eco.beforePowerOff { if (power == DevicePower.ON) changePower() }
        if (held) main.postDelayed(eco::resume, ECO_WAIT_MS)
    }

    private fun changePower() {
        if (changingPower) return
        if (power == DevicePower.UNKNOWN && kind != "tv") {
            checkingPower = true
            readPower()
            return
        }
        val id = target
        val deviceKind = kind
        val wanted = if (power == DevicePower.ON) DevicePower.OFF else DevicePower.ON
        usedRemote()
        val shown = tv?.selected
        desiredPower = wanted
        showTv(null)
        recent.recordPower(id, DevicePower.UNKNOWN)
        power = DevicePower.UNKNOWN
        keyboard.clear()
        ++powerRevision
        main.removeCallbacks(powerPoll)
        val linkFailed = linkedPowerFailed()
        run(
            RemoteWorker.KEY,
            { requestPower(id, deviceKind, wanted, shown, linkFailed) },
            {
                diagnostics.failed(RemoteCheck.POWER, it)
                desiredPower = null
                if (deviceKind == "tv" && it is IOException && it !is SSLException)
                    failedPower = wanted
                else message = display(it.userMessage())
                readPower()
            },
        ) { memorySaved ->
            if (!memorySaved) message = uiString(R.string.power_memory_warning)
            verifyPower()
        }
    }

    private fun verifyPower(attempt: Int = 0) {
        val wanted = desiredPower ?: return
        val id = target
        val deviceKind = kind
        fun complete(reading: PowerReading) {
            if (!reading.memorySaved) message = uiString(R.string.power_memory_warning)
            if (reading.enteringStandby && attempt < 26 || reading.state != wanted && attempt < 9) {
                main.postDelayed({ verifyPower(attempt + 1) }, if (reading.enteringStandby) 2000 else 1200)
                return
            }
            desiredPower = null
            power = reading.state
            diagnostics.record(RemoteCheck.POWER, power == wanted)
            if (power != wanted)
                message = uiString(if (deviceKind == "tv") R.string.check_tv_power else R.string.check_bar_power)
            checkingPower = false
            readPower()
            refresh()
        }
        val active = operationActive()
        run(
            RemoteWorker.READ,
            { readPower(id, deviceKind, active) },
            failed = { complete(PowerReading(DevicePower.UNKNOWN)) },
            receive = ::complete,
        )
    }

    override fun key(name: String, hold: SeekHold?) {
        if (tvControlsLocked || kind == "soundbar" && barOffline || hold?.begin() == false) return
        usedRemote()
        val id = target
        val deviceKind = kind
        val barKey = deviceKind == "soundbar"
        val volumeKey = name == "volume-up" || name == "volume-down"
        if (volumeKey) recent.recordLevel(id, null, false)
        val feedback = if (barKey && volumeKey) levels.press(name) else null
        val active = operationActive()
        val failed = trackKey(name, hold)
        run(
            RemoteWorker.KEY,
            { if (hold?.active != false && (!barKey || active())) press(id, deviceKind, name) else null },
            {
                diagnostics.failed(RemoteCheck.KEYS, it)
                feedback?.invoke(false)
                failed(it)
                pointer.refresh()
            },
        ) {
            if (hold == null) diagnostics.record(RemoteCheck.KEYS)
            hold?.complete()
            it?.let(screenButton::update)
            feedback?.invoke(true)
            pointer.refresh()
        }
    }

    fun group(name: String, devices: DeviceGroup) {
        if (target != "all" || groupResult.busy || name !in groupKeys) return
        if (name != "power-off") return sendToGroup(name, devices)
        groupResult = GroupResult(name, busy = true, target = devices)
        // A failed check never blocks power off. Sending checks the group again.
        run(RemoteWorker.GROUP, { groupInEcoMode(devices) }, { sendToGroup(name, devices) }) { tvs ->
            if (tvs.isEmpty()) return@run sendToGroup(name, devices)
            groupResult = GroupResult()
            groupEco = GroupEcoWarning(devices, tvs)
        }
    }

    fun confirmGroupOff() {
        val warning = groupEco ?: return
        groupEco = null
        sendToGroup("power-off", warning.target)
    }

    private fun sendToGroup(name: String, devices: DeviceGroup) {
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
            if (it.any { delivery -> !delivery.memorySaved }) message = uiString(R.string.power_memory_warning)
            groupResult = GroupResult(name, deliveries = it, target = devices)
        }
    }

    fun volume(action: String) {
        val id = target
        val output = route ?: return
        if (kind != "tv" || powerOnly || !output.adjustable || action !in volumeActions) return
        val locked = tvControlsLocked
        if (locked && output.output == VolumeOutput.TV) return
        usedRemote()
        val active = operationActive()
        recent.invalidate(power = false)
        val feedback = levels.press(action)
        run(
            RemoteWorker.VOLUME,
            { if (active()) volume(id, action, locked, output) else null },
            {
                if (route != output) return@run
                diagnostics.failed(RemoteCheck.VOLUME, it)
                feedback(false)
                message = display(it.userMessage())
            },
        ) { result ->
            feedback(result?.meterDelivered(output) == true)
            if (result == null || route != output) return@run
            diagnostics.record(RemoteCheck.VOLUME, result.televisionError == null && result.soundbarError == null)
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

    private fun showTv(state: TvState?, refreshSignal: Boolean = false, unavailable: Boolean = false) {
        if (tvControlsLocked) desktop.leave()
        if (state != null && tv != null && state.selected?.id != tv?.selected?.id) refreshInput()
        updateTv(state, unavailable)
        val read = signal.observe(state?.selected, refreshSignal) ?: return
        val id = target
        val active = operationActive()
        run(
            RemoteWorker.READ,
            { device(id, "tv").whileActive(active).hdmiSignal() },
            { signal.finish(read, null) },
        ) { signal.finish(read, it) }
    }

    fun home(row: RemoteDevice) {
        if (tvControlsLocked || changingInput || row.id != target || row.kind != "tv") return
        val choice = row.returnInput
        if (choice != null) return changeInput(choice, row)
        if (row.appsAllowed || row.homeInput == "") return key("home")
        message = uiString(R.string.choose_home_by_holding)
    }

    fun selectInput(name: String, wallpaper: Boolean = false) {
        if (kind == "tv") {
            val port = tv?.inputs?.singleOrNull { it.id == name && it.availableOnRemote } ?: return
            if (wallpaper && !port.smartCast) return
        } else if (kind != "soundbar" || wallpaper) return
        changeInput(name, null, wallpaper)
    }

    private fun changeInput(name: String, home: RemoteDevice?, wallpaper: Boolean = false) {
        if (tvControlsLocked) return
        val id = target
        val deviceKind = kind
        if (deviceKind == "tv") {
            if (changingInput) return
            usedRemote()
            dismiss()
            changingInput = true
            if (tv?.selected?.id != name) showTv(null)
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
                val result = when {
                    home != null -> tvHome.go(home, automatic = false) { true }
                    wallpaper -> openWallpaper(id, name)
                    deviceKind == "tv" -> input(id, name)
                    else -> Soundbar(device(id, deviceKind)).input(name)
                }
                if (result && deviceKind == "tv") screens.restored(id)
                result
            },
            {
                diagnostics.failed(RemoteCheck.INPUT, it)
                refreshInput()
                changingInput = false
                inputResult = ""
                message = display(it.userMessage())
                refresh()
            },
        ) {
            diagnostics.record(RemoteCheck.INPUT, it)
            refreshInput()
            changingInput = false
            inputResult = ""
            if (!it) message = uiString(if (wallpaper) R.string.chromecast_unconfirmed else R.string.input_unconfirmed)
            refresh()
        }
    }

    fun selectMode(name: String) {
        if (kind != "tv" || tvControlsLocked || !tvFeatures.picture || mode.entry?.inputError(name) != null) return
        usedRemote()
        val id = target
        val active = operationActive()
        run(RemoteWorker.MUTATION, { settings.picture(id, active, true) { select(name) } }) {
            if (!tvControlsLocked) readOption(mode, fresh = false)
        }
    }

    fun changeSetting(folder: String, name: String, value: String) {
        if (tvControlsLocked || (kind == "soundbar" && (barOffline || power != DevicePower.ON)))
            return
        val option = when {
            kind == "soundbar" && folder == "audio" -> bar?.controls?.get(name)
            kind == "soundbar" && folder == "system" && name == "sleep_timer" -> sleep.entry
            kind == "tv" && folder == "timers" && name == "sleep_timer" && tvFeatures.sleep -> sleep.entry
            else -> null
        } ?: return
        if (option.inputError(value) != null) return
        usedRemote()
        val id = target
        val deviceKind = kind
        if (folder == "audio" && name == "mute") recent.recordLevel(id, null, false)
        val active = operationActive()
        run(RemoteWorker.MUTATION, { settings.change(id, deviceKind, folder, name, value, null, active) }) {
            refresh()
            if (name == "sleep_timer" && !tvControlsLocked) readOption(sleep, fresh = false)
        }
    }

    fun screen() {
        if (kind != "tv" || tvControlsLocked || screenButton.busy || !tvFeatures.screen) return
        usedRemote()
        val id = target
        val input = tv?.selected?.id
        val wake = screenButton.off
        screenButton.begin()
        run(
            if (wake) RemoteWorker.KEY else RemoteWorker.MUTATION,
            { toggleScreen(id, input, wake) },
            {
                diagnostics.failed(RemoteCheck.SCREEN, it)
                screenButton.complete(null)
            },
            {
                diagnostics.record(RemoteCheck.SCREEN, it != null)
                screenButton.complete(it)
            },
        )
    }

    fun openApp(pin: PinnedShortcut, pins: RemotePinsModel, web: WebsiteActions, lumo: Boolean) {
        if (!web.open(pins.buttons, pin.app) && !tvControlsLocked) {
            usedRemote()
            val tvId = target
            val saved = isLumoAppId(pin.app)
            if (saved && pins.programProblem(pin.app) != null) return
            launchApp(tvId, pin.app, pin.label, {
                refreshInput()
                refresh()
            }, diagnostics, refused = {
                val original = message
                if (!tvControlsLocked && tvId == target) pins.launchRefused(pin.app) {
                    if (message == original && tvId == target) message = display(it)
                }
            }) { launch(tvId, pin.app, savedLumoButton = saved, knownLumo = lumo) }
        }
    }
}
