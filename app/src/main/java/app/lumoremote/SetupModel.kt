/**
 * Guides one wizard through TV pairing or soundbar adoption. Each wizard owns its expiring sessions
 * on a serial worker. The device domain verifies and stores credentials. Failures leave the current
 * step available for retry and closing the wizard releases pending sessions.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal enum class SetupStep {
    DEVICES,
    TV,
    PIN,
    BAR,
    HOTSPOT,
    FIND_BAR,
    BAR_DETAILS,
    NETWORK,
    RECONNECT,
}

internal class SetupModel(app: Application) : ScreenWorkerModel(app, worker) {
    companion object {
        private val worker = RemoteWorker.SETUP.executor
    }

    private val backend
        get() = RemoteBackend.get(getApplication())

    // Only the wizard worker accesses sessions, including when the user leaves during a request.
    private var session: DeviceSetup? = null

    private fun domain() = session ?: backend.newSetup().also { session = it }

    var step by mutableStateOf(SetupStep.DEVICES)
        private set

    var roster by mutableStateOf<DeviceRoster?>(null)
        private set

    var found by mutableStateOf(emptyList<DiscoveredDevice>())
        private set

    var tv by mutableStateOf<PairingPrompt?>(null)
        private set

    var bar by mutableStateOf<SoundbarPrompt?>(null)
        private set

    var verified by mutableStateOf<VerifiedSoundbar?>(null)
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
                    "tv-setup" -> find(true)
                    "setup" -> move(SetupStep.BAR)
                    else -> move(SetupStep.DEVICES)
                }
            }
        }

    fun move(next: SetupStep) {
        step = next
        status = ""
    }

    fun find(television: Boolean) {
        move(if (television) SetupStep.TV else SetupStep.FIND_BAR)
        found = emptyList()
        work({ domain().discover(if (television) "tv" else "soundbar") }) { found = it }
    }

    fun startTv(address: String) {
        val hint = found.find { it.host == address }?.name.orEmpty()
        work({ domain().startTv(address, hint) }) {
            tv = it
            move(SetupStep.PIN)
        }
    }

    fun saveTv(pin: String) {
        val token = tv?.session ?: return
        work(
            {
                backend.finishTv(domain(), token, pin)
                backend.roster()
            },
            ::saved,
        )
    }

    fun openBar(address: String, hotspot: Boolean) {
        val hint = found.find { it.host == address }?.name.orEmpty()
        work({ domain().openBar(address, hint, hotspot) }) {
            bar = it
            move(SetupStep.BAR_DETAILS)
        }
    }

    fun scan() {
        val token = bar?.session ?: return
        work({ domain().scanBar(token) }) {
            networks = it
            move(SetupStep.NETWORK)
        }
    }

    fun join(ssid: String, password: String) {
        val token = bar?.session ?: return
        work({ domain().joinBar(token, ssid, password) }) {
            joined = ssid
            move(SetupStep.RECONNECT)
        }
    }

    fun verify(address: String) {
        val token = bar?.session ?: return
        work({ domain().verifyBar(token, address, false) }) {
            verified = it
            move(SetupStep.BAR_DETAILS)
        }
    }

    fun saveBar() {
        val token = bar?.session ?: return
        val address = verified?.host.orEmpty()
        work(
            {
                domain().verifyBar(token, address, true)
                backend.roster()
            },
            ::saved,
        )
    }

    private fun saved(updated: DeviceRoster) {
        reset(SetupStep.DEVICES)
        roster = updated
    }

    fun remove(id: String) = work({ backend.remove(id) }) { roster = it }

    fun finish(done: () -> Unit) = work({ backend.finishSetup() }) { done() }

    fun reset(next: SetupStep) {
        leave()
        enterPage("setup") { if (next == SetupStep.TV) find(true) else move(next) }
    }

    override fun clearDraft() {
        worker.execute {
            session?.close()
            session = null
        }
        tv = null
        bar = null
        verified = null
        found = emptyList()
        joined = ""
        networks = emptyList()
    }
}
