/**
 * Guides one wizard through TV pairing or soundbar adoption. Each wizard owns its expiring sessions
 * on a serial worker. The device domain verifies and stores credentials. Failures leave the current
 * step available for retry and closing the wizard releases pending sessions.
 *
 * For a device not yet on home Wi-Fi, the wizard asks Android to join the device's setup Wi-Fi
 * (see `DeviceNetwork.requestSetupWifi`) and holds that network until the device accepts home
 * Wi-Fi. Releasing it lets Android return the phone to home Wi-Fi, and the screen then retries
 * [finishOnHomeWifi] until the device is verified and saved. If the user joined the setup Wi-Fi in
 * Android settings instead, a watcher notices the join and the user rejoins home Wi-Fi themselves.
 */
package app.lumoremote

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal enum class SetupStep {
    DEVICES,
    TV,
    PIN,
    BAR,
    TV_HOTSPOT,
    BAR_HOTSPOT,
    DEVICE_DETAILS,
    NETWORK,
    RECONNECT,
}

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
    private var wifiWatch: AutoCloseable? = null // Open and close on the setup worker.
    private var wifiLease: AutoCloseable? = null // Held setup Wi-Fi; open and close on the worker.
    private val main = Handler(Looper.getMainLooper())
    private var selection = 0L
    private var watchTimeout: Runnable? = null
    private var homeChecks: Runnable? = null

    private fun domain() = session ?: backend.newSetup().also { session = it }

    var step by mutableStateOf(SetupStep.DEVICES)
        private set

    var roster by mutableStateOf<DeviceRoster?>(null)
        private set

    var found by mutableStateOf<List<DiscoveredDevice>?>(null)
        private set

    var tv by mutableStateOf<PairingPrompt?>(null)
        private set

    var bar by mutableStateOf<SoundbarPrompt?>(null)
        private set

    /** True while Android's setup Wi-Fi prompt is open or joining. */
    var joiningWifi by mutableStateOf(false)
        private set

    /** True after Lumo released the setup Wi-Fi it joined, so Android reconnects home Wi-Fi itself. */
    var releasedWifi by mutableStateOf(false)
        private set

    var networks by mutableStateOf(emptyList<String>())
        private set

    var joined by mutableStateOf("")
        private set

    fun enter(route: String) =
        enterPage("setup") {
            work({ backend.roster() }) {
                roster = it
                when (route) {
                    "tv-setup" -> move(SetupStep.TV)
                    "setup" -> move(SetupStep.BAR)
                    else -> move(SetupStep.DEVICES)
                }
            }
        }

    fun move(next: SetupStep) {
        step = next
        status = ""
    }

    fun find() {
        val kind = if (step == SetupStep.TV) "tv" else "soundbar"
        found = null
        work({ domain().discover(kind) }) { found = it }
    }

    fun startTv(address: String) {
        val hint = found.orEmpty().find { it.host == address }?.name.orEmpty()
        requestPin { startTv(address, hint) }
    }

    fun startHotspotTv(wifi: SetupHotspot? = null) {
        stopWatchingWifi()
        requestPin { if (wifi == null) startHotspotTv() else startHotspotTv(wifi) }
    }

    /**
     * Ask Android to join the setup Wi-Fi of the device this step is adding, then continue with
     * its PIN (TV) or its home-Wi-Fi list (soundbar).
     */
    fun connectSetupWifi() {
        if (busy || joiningWifi) return
        stopWatchingWifi()
        val current = selection
        val tvSetup = step == SetupStep.TV_HOTSPOT
        val name = if (tvSetup) "TV" else "soundbar"
        joiningWifi = true
        status = ""
        worker.execute {
            releaseWifi()
            val opened =
                try {
                    backend.requestSetupWifi(
                        { wifi ->
                            main.post {
                                if (current != selection) return@post
                                joiningWifi = false
                                if (tvSetup) startHotspotTv(wifi) else openBar("", true, wifi)
                            }
                        },
                        {
                            main.post {
                                if (current != selection) return@post
                                joiningWifi = false
                                status =
                                    "The phone did not join the $name’s Wi-Fi. Check that the $name " +
                                        "is on its setup screen, then try again or use Wi-Fi settings."
                            }
                        },
                    )
                } catch (e: Exception) {
                    main.post {
                        if (current != selection) return@post
                        joiningWifi = false
                        status = e.localizedMessage ?: "Wi-Fi setup unavailable."
                    }
                    null
                }
            // A later reset queues its release behind this task on the same serial worker.
            wifiLease = opened
        }
    }

    /** Close the held setup Wi-Fi. Call only on the setup worker. */
    private fun releaseWifi() {
        wifiLease?.close()
        wifiLease = null
    }

    private fun requestPin(start: DeviceSetup.() -> PairingPrompt) {
        work({ domain().start() }) {
            tv = it
            move(SetupStep.PIN)
        }
    }

    fun retryPin() {
        val token = tv?.session ?: return
        requestPin { requestNewPin(token) }
    }

    fun chooseTvWifi(openSettings: () -> Unit) {
        stopWatchingWifi()
        val current = selection
        work({
            wifiWatch =
                backend.watchForSetupWifi { wifi ->
                    main.post {
                        if (current == selection && step == SetupStep.TV_HOTSPOT && !busy)
                            startHotspotTv(wifi)
                    }
                }
        }) {
            watchTimeout =
                Runnable { stopWatchingWifi() }.also { timer -> main.postDelayed(timer, 120_000) }
            openSettings()
        }
    }

    private fun stopWatchingWifi() {
        selection++
        joiningWifi = false
        watchTimeout?.let(main::removeCallbacks)
        watchTimeout = null
        worker.execute {
            wifiWatch?.close()
            wifiWatch = null
        }
    }

    fun saveTv(pin: String) {
        val token = tv?.session ?: return
        if (tv?.hotspot == true) {
            work({ domain().pairTvForWifi(token, pin) }) {
                move(SetupStep.NETWORK)
                scan()
            }
            return
        }
        work(
            {
                backend.finishTv(domain(), token, pin)
                backend.roster()
            },
            ::saved,
        )
    }

    fun openBar(address: String, hotspot: Boolean, wifi: SetupHotspot? = null) {
        val hint = found.orEmpty().find { it.host == address }?.name.orEmpty()
        work({ domain().openBar(address, hint, hotspot, wifi) }) {
            bar = it
            // A soundbar on its setup Wi-Fi has nothing to save yet, so go straight to home Wi-Fi.
            if (it.hotspot) scan() else move(SetupStep.DEVICE_DETAILS)
        }
    }

    private val wifiToken
        get() = tv?.takeIf { it.hotspot }?.session ?: bar?.session

    fun scan() {
        val token = wifiToken ?: return
        work({ domain().scanNetworks(token) }) {
            networks = it
            move(SetupStep.NETWORK)
        }
    }

    fun join(ssid: String, password: String) {
        val token = wifiToken ?: return
        if (ssid !in networks || ssid.toByteArray().size !in 1..32) {
            status = "Scan again and choose a network from the list."
            return
        }
        if (password.toByteArray().size > 128) {
            status = "The Wi-Fi password is too long."
            return
        }
        work(
            {
                domain().joinNetwork(token, ssid, password)
                // The device is leaving its setup Wi-Fi, so let Android take the phone home too.
                val leased = wifiLease != null
                releaseWifi()
                leased
            }
        ) { leased ->
            joined = ssid
            releasedWifi = leased
            move(SetupStep.RECONNECT)
        }
    }

    /**
     * Verify the device on home Wi-Fi and save it in one step. [address] is optional; without it
     * the domain finds the device by discovery. The screen calls this repeatedly while visible.
     */
    fun finishOnHomeWifi(address: String = "") {
        val token = wifiToken ?: return
        work(
            {
                domain().verifyDevice(token, address, true)
                backend.roster()
            },
            ::saved,
        )
    }

    /**
     * Retry [finishOnHomeWifi] every [HOME_CHECK_MS] on the main thread, up to [HOME_CHECKS] times,
     * while the finish step stays open. [address] supplies the optional typed address.
     */
    fun checkHomeWifi(address: () -> String) {
        stopHomeWifiChecks()
        var left = HOME_CHECKS
        val check =
            object : Runnable {
                override fun run() {
                    if (step != SetupStep.RECONNECT) return
                    if (!busy) finishOnHomeWifi(address())
                    if (--left > 0) main.postDelayed(this, HOME_CHECK_MS)
                }
            }
        homeChecks = check
        main.post(check)
    }

    fun stopHomeWifiChecks() {
        homeChecks?.let(main::removeCallbacks)
        homeChecks = null
    }

    private fun saved(updated: DeviceRoster) {
        reset(SetupStep.DEVICES)
        roster = updated
    }

    fun remove(id: String) = work({ backend.remove(id) }) { roster = it }

    fun finish(done: () -> Unit) = work({ backend.finishSetup() }) { done() }

    fun reset(next: SetupStep) {
        leave()
        enterPage("setup") { move(next) }
    }

    override fun clearDraft() {
        stopWatchingWifi()
        stopHomeWifiChecks()
        worker.execute {
            releaseWifi()
            session?.close()
            session = null
        }
        tv = null
        bar = null
        releasedWifi = false
        found = null
        joined = ""
        networks = emptyList()
    }
}
