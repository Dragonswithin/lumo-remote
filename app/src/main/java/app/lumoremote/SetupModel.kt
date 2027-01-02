/**
 * Guides TV pairing, soundbar adoption and paired Wi-Fi changes. Each wizard owns expiring sessions
 * on a serial worker. The domain stores pairings and refreshes terms status. Failures leave the
 * current step available for retry and closing the wizard releases pending sessions. The selected
 * network, current PIN's setup choice and password draft live only in memory across rotations.
 * A change of network, submission or exit clears the password. A new PIN resets the setup choice.
 * Optional feedback includes only fixed discovery and pairing results, never entered values.
 *
 * For a device not yet on home Wi-Fi, the wizard asks Android to join the device's setup Wi-Fi (see
 * `DeviceNetwork.requestSetupWifi`) and holds that network until the device accepts home Wi-Fi.
 * Releasing it lets Android return the phone to home Wi-Fi, and the screen then retries
 * [finishOnHomeWifi] until the device is verified and saved. If the user joined the setup Wi-Fi in
 * Android settings instead, a watcher notices the join and the user rejoins home Wi-Fi themselves.
 * A phone already on the TV's setup network can request a PIN without another Wi-Fi change.
 *
 * A Samsung TV has no PIN. The wizard opens the Allow step and then waits on its worker for the
 * owner's answer on the TV. Leaving the step ends that wait at once. Pair again starts with the
 * saved Samsung TV's address and still checks the original pairing before asking for approval.
 */
package app.lumoremote

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class SetupModel(app: Application) : ScreenWorkerModel(app, worker) {
    companion object {
        private val worker = RemoteWorker.SETUP.executor
        private const val HOME_CHECK_MS = 5_000L
        private const val HOME_CHECKS = 36 // Three minutes of automatic checks per visit.
    }

    private val backend
        get() = RemoteBackend.get(getApplication())

    // Only the wizard worker accesses sessions, including when the user leaves during a request.
    private var session: DeviceSetup? = null
    private val main = Handler(Looper.getMainLooper())
    val connection =
        SetupWifiRequest({ backend }) { message ->
            val previous =
                if (tv?.hotspot == true || step == SetupStep.TV_HOTSPOT) SetupStep.TV_HOTSPOT
                else SetupStep.BAR_HOTSPOT
            reset(previous)
            status = display(message)
        }
    private var homeChecks: Runnable? = null
    private val verification = RequestLifetime()
    private var diagnostics = RemoteDiagnostics()

    fun diagnosticSnapshot() = diagnostics.snapshot()

    private fun domain() = session ?: backend.newSetup().also { session = it }

    var step by mutableStateOf(SetupStep.DEVICES)
        private set

    var roster by mutableStateOf<DeviceRoster?>(null)
        private set

    var found by mutableStateOf<List<SetupCandidate>?>(null)
        private set

    private var discovery: java.util.concurrent.Future<*>? = null
    private var searchId = 0
    var searching by mutableStateOf(false)
        private set

    /** False after a search that was stopped or failed, so its partial list never counts as complete. */
    var searched by mutableStateOf(false)
        private set

    var addressError by mutableStateOf("")
        private set

    var destination by mutableStateOf<String?>(null)
        private set

    var pinExpired by mutableStateOf(false)
        private set

    var accepted by mutableStateOf(false)
        private set

    var adjustSettings by mutableStateOf(false)
        private set

    fun chooseAdjustment(adjust: Boolean) {
        if (step == SetupStep.PIN && tv?.offerDefaults == true && !busy && !pinExpired && !accepted)
            adjustSettings = adjust
    }

    private val expirePin = Runnable {
        pinExpired = true
        accepted = false
        status = uiString(R.string.pin_expired)
    }
    var homeNetwork by mutableStateOf<HomeNetwork?>(null)
        private set

    val wifiPassword = TextFieldState()
    var passwordRetry by mutableStateOf(false)
        private set

    var homeStopped by mutableStateOf(false)
        private set

    private var homeDeadline = 0L

    var tv by mutableStateOf<PairingPrompt?>(null)
        private set

    var bar by mutableStateOf<SoundbarPrompt?>(null)
        private set

    /**
     * True after Lumo released the setup Wi-Fi it joined, so Android reconnects home Wi-Fi itself.
     */
    var releasedWifi by mutableStateOf(false)
        private set

    var networks by mutableStateOf(emptyList<HomeNetwork>())
        private set

    var joined by mutableStateOf("")
        private set

    private var savedTvToken: String? = null
    private var savedTvId by mutableStateOf<String?>(null)

    val changingTvWifi
        get() = savedTvId != null

    val tvWifi
        get() = tv?.hotspot == true || step == SetupStep.TV_HOTSPOT

    val isTv
        get() = changingTvWifi || tvWifi || step == SetupStep.TV || step == SetupStep.PIN ||
                step == SetupStep.ALLOW || step == SetupStep.CODE

    val deviceName
        get() = uiString(if (isTv) R.string.device_tv else R.string.nearby_soundbar)

    val previous
        get() = if (changingTvWifi) SetupStep.DEVICES else step.previous(tvWifi, bar?.hotspot == true)

    val confirmExit
        get() =
            connection.handoff ||
                step == SetupStep.PIN ||
                step == SetupStep.ALLOW && busy ||
                step == SetupStep.RECONNECT ||
                step == SetupStep.NETWORK && !changingTvWifi && previous != SetupStep.DEVICE_DETAILS

    fun enter(route: String, resume: String?, interrupted: Boolean) =
        enterPage("setup") {
            work({ backend.roster() }) {
                roster = it
                val restored = SetupStep.entries.find { entry -> entry.name == resume }
                move(
                    restored
                        ?: when (route) {
                            "setup/change" -> SetupStep.BAR
                            PAIR_TV -> SetupStep.TV
                            else -> SetupStep.DEVICES
                        }
                )
                if (route == PAIR_TV && restored == null) {
                    val target = it.current
                    if (target?.maker == DeviceMaker.SAMSUNG && isLanIpv4(target.host)) requestAllow(target.host)
                }
                if (route == CHANGE_TV_WIFI && restored == null) {
                    val target = it.current
                    if (target?.kind == "tv" && target.smartCast) {
                        savedTvId = target.id
                        move(SetupStep.NETWORK)
                        scan()
                    } else status = uiString(R.string.issue_active_pairing_changed)
                }
                if (route == "setup/change" && restored == null) {
                    val soundbar = it.current?.takeIf { row -> row.kind == "soundbar" }
                    if (soundbar != null) openBar(soundbar.host, false, expectedId = soundbar.id)
                }
                if (interrupted) status = uiString(R.string.setup_interrupted)
            }
        }

    fun back() {
        if (previous == SetupStep.DEVICE_DETAILS) move(previous) else reset(previous)
    }

    fun move(next: SetupStep) {
        stopSearch()
        main.removeCallbacks(expirePin)
        step = next
        status = ""
        addressError = ""
        selectNetwork(null)
    }

    fun find() {
        if (busy || searching || step != SetupStep.TV && step != SetupStep.BAR) return
        val kind = if (step == SetupStep.TV) "tv" else "soundbar"
        val ticket = ++searchId
        searching = true
        searched = false
        found = null
        discovery =
            RemoteWorker.READ.executor.submit {
                val result = runCatching {
                    backend.nearby(kind) { soFar -> main.post { if (ticket == searchId) found = soFar } }
                }
                main.post {
                    if (ticket != searchId) return@post
                    searching = false
                    result.fold({
                        if (kind == "tv") diagnostics.record(RemoteCheck.DISCOVERY, it.isNotEmpty())
                        found = it
                        searched = true
                    }, {
                        if (kind == "tv") diagnostics.failed(RemoteCheck.DISCOVERY, it)
                        status = display(it.userMessage())
                    })
                }
            }
    }

    fun stopSearch() {
        searchId++
        discovery?.cancel(true)
        discovery = null
        searching = false
    }

    fun clearAddressError() {
        addressError = ""
    }

    fun connectAddress(input: String, listing: SetupCandidate? = null) {
        if (busy) return
        val address = input.trim()
        if (!isLanIpv4(address)) {
            addressError = uiString(R.string.manual_ip_help)
            return
        }
        addressError = ""
        val candidate = found.orEmpty().singleOrNull { it.host == address && (listing == null || listing == it) }
        if (listing != null && candidate == null) return
        stopSearch()
        when (step) {
            SetupStep.TV -> requestPin {
                // A typed address can also have one unambiguous listing. Use the same protocol as a tap.
                startTv(address, candidate?.tvModel.orEmpty(), candidate?.name.orEmpty(), candidate?.maker)
            }
            SetupStep.BAR -> openBar(address, false)
            SetupStep.RECONNECT -> finishOnHomeWifi(address)
            else -> Unit
        }
    }

    val canRequestSetupPin
        get() = step.canRequestSetupPin(busy, connection.automatic)

    fun requestSetupPin() {
        if (!canRequestSetupPin) return
        // Invalidate queued Settings callbacks before they can request the same PIN a second time.
        connection.close()
        requestPin { startHotspotTv() }
    }

    /**
     * Ask Android to join the setup Wi-Fi of the device this step is adding, then continue with its
     * PIN (TV) or its home-Wi-Fi list (soundbar).
     */
    fun connectSetupWifi(manual: Boolean = false) {
        if (busy || connection.waiting || step != SetupStep.TV_HOTSPOT && step != SetupStep.BAR_HOTSPOT) return
        val tvSetup = step == SetupStep.TV_HOTSPOT
        status = ""
        connection.start(manual) { wifi ->
            if (tvSetup) requestPin { startHotspotTv(wifi) } else openBar("", true, wifi)
        }
    }

    private fun requestPin(start: DeviceSetup.() -> PairingPrompt) {
        work(
            { domain().start() },
            { error ->
                diagnostics.failed(RemoteCheck.PIN_REQUEST, error)
                if (step == SetupStep.PIN) pinExpired = true else connection.close()
                status = display(error.userMessage())
            },
        ) {
            diagnostics.record(RemoteCheck.PIN_REQUEST)
            tv = it
            adjustSettings = false
            accepted = false
            if (it.confirmOnTv) return@work awaitAllow(it.session)
            move(SetupStep.PIN)
            pinExpired = false
            main.postDelayed(
                expirePin,
                (it.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(0),
            )
        }
    }

    /** The TV shows its prompt as soon as Lumo connects, so the step opens before the wait. */
    private fun awaitAllow(token: String) {
        move(SetupStep.ALLOW)
        work(
            {
                backend.finishSamsung(domain(), token)
                backend.roster()
            },
            failed = {
                diagnostics.failed(RemoteCheck.PAIRING, it)
                status = display(it.userMessage())
            },
            receive = ::saved,
        )
    }

    /** Asks the TV again after Deny or no answer. */
    fun retryAllow() {
        if (busy || step != SetupStep.ALLOW) return
        val host = tv?.host ?: return
        requestAllow(host)
    }

    private fun requestAllow(host: String) = requestPin { startTv(host, "", maker = DeviceMaker.SAMSUNG) }

    fun retryPin() {
        if (busy || step != SetupStep.PIN || accepted && !pinExpired) return
        val token = tv?.session ?: return
        pinExpired = true
        requestPin { requestNewPin(token) }
    }

    fun saveTv(pin: String) {
        if (busy || pinExpired || step != SetupStep.PIN) return
        if (accepted && pin.isNotEmpty() || !accepted && !SmartCastProtocol.isValidPin(pin)) return
        val prompt = tv ?: return
        val token = prompt.session
        val adjust = prompt.offerDefaults && adjustSettings
        if (prompt.hotspot) {
            work({ domain().pairTvForWifi(token, pin, adjust) }) {
                move(SetupStep.NETWORK)
                scan()
            }
            return
        }
        var retry = false
        work(
            {
                val wizard = domain()
                try {
                    backend.finishTv(wizard, token, pin, adjust)
                    backend.roster()
                } catch (failure: Exception) {
                    retry = wizard.canRetrySave(token)
                    throw failure
                }
            },
            failed = {
                diagnostics.failed(RemoteCheck.PAIRING, it)
                accepted = retry && !pinExpired
                status = if (pinExpired) uiString(R.string.pin_expired) else display(it.userMessage())
            },
            receive = ::saved,
        )
    }

    fun openBar(
        address: String,
        hotspot: Boolean,
        wifi: SetupHotspot? = null,
        expectedId: String? = null,
    ) {
        if (wifi == null) connection.close()
        val hint = found.orEmpty().find { it.host == address }?.name.orEmpty()
        work(
            { domain().openBar(address, hint, hotspot, wifi, expectedId) },
            { error ->
                connection.close()
                status = display(error.userMessage())
            },
        ) {
            bar = it
            // A soundbar on its setup Wi-Fi has nothing to save yet, so go straight to home Wi-Fi.
            if (it.hotspot || expectedId != null) {
                move(SetupStep.NETWORK)
                scan()
            } else move(SetupStep.DEVICE_DETAILS)
        }
    }

    private val wifiToken
        get() = savedTvToken ?: tv?.takeIf { it.hotspot }?.session ?: bar?.session

    fun scan() {
        val id = savedTvId
        if (id != null && savedTvToken == null) {
            work({ domain().openSavedTvWifi(id) }) { token ->
                savedTvToken = token
                scan()
            }
            return
        }
        val token = wifiToken ?: return
        passwordRetry = false
        work(
            { domain().scanNetworks(token) },
            { error ->
                status = uiString(R.string.scan_failed, deviceName, display(error.userMessage()))
            },
        ) {
            networks = it
            move(SetupStep.NETWORK)
        }
    }

    fun selectNetwork(network: HomeNetwork?) {
        if (network != null && (busy || network !in networks || homeNetwork == network)) return
        homeNetwork = network
        wifiPassword.clearText()
        passwordRetry = false
        status = ""
    }

    fun join() {
        val token = wifiToken ?: return
        if (busy) return
        val network = homeNetwork ?: return
        val ssid = network.name
        val password = wifiPassword.text.toString()
        if (network !in networks || ssid.toByteArray().size !in 1..32) {
            status = uiString(R.string.scan_again_hint)
            return
        }
        try {
            network.checkPassword(password)
        } catch (error: IllegalArgumentException) {
            status = display(error.userMessage())
            return
        }
        wifiPassword.clearText()
        passwordRetry = false
        val leased = connection.automatic
        connection.handoff = true
        work(
            { domain().joinNetwork(token, ssid, password) },
            { error ->
                status = display(error.userMessage())
                passwordRetry = network.security != WifiSecurity.OPEN
                connection.failedHandoff()
            },
        ) {
            connection.close()
            joined = ssid
            releasedWifi = leased
            homeDeadline = SystemClock.elapsedRealtime() + HOME_CHECKS * HOME_CHECK_MS
            move(SetupStep.RECONNECT)
        }
    }

    /**
     * Verify the device on home Wi-Fi and save it in one step. [address] is optional; without it
     * the domain finds the device by discovery. The screen calls this repeatedly while visible.
     */
    fun finishOnHomeWifi(address: String = "") {
        val token = wifiToken ?: return
        val active = verification.capture()
        work(
            {
                domain().verifyDevice(token, address, true, DiscoveryBudget(active = active))
                backend.roster()
            },
            receive = ::saved,
        )
    }

    /**
     * Never poll an address draft. Leaving the automatic step pauses polling without rewriting its
     * deadline.
     */
    fun checkHomeWifi() {
        stopHomeWifiChecks()
        val check =
            object : Runnable {
                override fun run() {
                    if (step != SetupStep.RECONNECT) return
                    if (SystemClock.elapsedRealtime() >= homeDeadline) {
                        homeStopped = true
                        return
                    }
                    if (!busy) finishOnHomeWifi()
                    main.postDelayed(this, HOME_CHECK_MS)
                }
            }
        homeChecks = check
        main.post(check)
    }

    fun stopHomeWifiChecks() {
        verification.end()
        homeChecks?.let(main::removeCallbacks)
        homeChecks = null
    }

    /** Also called by Scan Code, whose own model ran the exchange. */
    fun saved(updated: DeviceRoster) {
        reset(SetupStep.CONNECTED)
        roster = updated
    }

    fun retryDefaults(id: String) {
        if (busy || roster?.current?.id != id || roster?.current?.privacy?.deferred != true) return
        val active = operationActive()
        work({ backend.retryDefaults(id, active) }) { roster = it }
    }

    fun checkTerms(id: String) {
        if (roster?.devices?.none { it.id == id && it.kind == "tv" && it.smartCast } != false) return
        work(
            {
                backend.tvApps.check(id)
                backend.roster()
            },
            receive = ::updateTerms,
        )
    }

    fun updateTerms(saved: DeviceRoster) {
        roster = saved
    }

    fun remove(id: String) = work({ backend.remove(id) }) { roster = it }

    fun finish(id: String? = null) {
        if (id != null && roster?.devices?.none { it.id == id } != false) return
        work({ backend.finishSetup(id) }) {
            roster = it
            destination = "remote"
        }
    }

    fun resumedStep() =
        if (changingTvWifi) SetupStep.DEVICES else step.resumeStep(tvWifi, bar?.hotspot == true)

    fun reset(next: SetupStep) {
        leave()
        enterPage("setup") { move(next) }
    }

    override fun clearDraft() {
        diagnostics = RemoteDiagnostics()
        stopSearch()
        main.removeCallbacks(expirePin)
        connection.close()
        stopHomeWifiChecks()
        // A wait for Allow on a Samsung TV holds the setup worker. End it before queuing the close.
        session?.cancelSamsung()
        pinExpired = false
        accepted = false
        selectNetwork(null)
        homeStopped = false
        destination = null
        worker.execute {
            session?.close()
            session = null
        }
        tv = null
        adjustSettings = false
        bar = null
        savedTvToken = null
        savedTvId = null
        releasedWifi = false
        found = null
        searched = false
        joined = ""
        networks = emptyList()
    }
}
