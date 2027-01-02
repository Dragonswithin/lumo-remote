/**
 * Holds the state of one Samsung TV's remote and Apps page: whether the TV is on, its apps, and the
 * taps, holds, typed text, power and app requests the handset sends. Runs on the main thread. Keys and
 * typing stay in order on the key worker, while power readings, the app list and launches use
 * others. It polls the TV's power while either page is open and closes the TV's channel when both
 * are closed. If the TV omits power, ask which action to send. Only the apps pinned to this TV
 * are saved by DeviceStore on the mutation worker.
 * A refused saved token offers pairing again. Other failures appear as the screen's message.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class SamsungRemoteModel(app: Application) : RemoteScreenModel(app) {
    var target by mutableStateOf("")
        private set

    var power by mutableStateOf<DevicePower?>(DevicePower.UNKNOWN)
        private set

    var choosingPower by mutableStateOf(false)
        private set

    var unreachable by mutableStateOf(false)
        private set

    var changingPower by mutableStateOf(false)
        private set

    var removedByTv by mutableStateOf(false)
        private set

    val controlsEnabled
        get() = target.isNotEmpty() && (power == DevicePower.ON || power == null) && !changingPower && !removedByTv

    // The public power reading can still say On after the TV forgets this phone.
    private fun checkApproval(error: Throwable) {
        if (error is RemoteException && error.needsPairing) {
            removedByTv = true
            dismiss()
        }
    }

    override fun showFailure(error: Throwable) {
        checkApproval(error)
        if (!removedByTv) super.showFailure(error)
    }

    /** Null until the TV has sent its list or Lumo has asked it about the common apps. */
    var apps by mutableStateOf<SamsungAppList?>(null)
        private set

    var pins by mutableStateOf(emptyList<SamsungApp>())
        private set

    var savingPins by mutableStateOf(false)
        private set

    private val poll = Runnable { readPower() }

    /**
     * The TV replaces its whole text field, so each change sends everything typed since the
     * keyboard opened. The TV's field then always holds what the phone shows.
     */
    val keyboard =
        RemoteTyping(
            { controlsEnabled },
            SamsungProtocol::typingError,
            endInput = {
                val id = target
                val active = operationActive()
                run(RemoteWorker.KEY, { if (active()) samsungEndInput(id) })
            },
        ) { edit, done ->
            val id = target
            val active = operationActive()
            run(
                RemoteWorker.KEY,
                { if (active()) samsungType(id, edit.field) },
                {
                    checkApproval(it)
                    done(TypingFailure(it.userMessage()))
                },
            ) {
                done(null)
            }
        }

    fun enter(id: String) {
        if (id == target) return
        leave()
        target = id
        if (id.isEmpty()) return
        readPower()
        updatePins { samsungPins(id) }
    }

    override fun leave() {
        val id = target
        super.leave()
        target = ""
        apps = null
        pins = emptyList()
        savingPins = false
        keyboard.clear()
        power = DevicePower.UNKNOWN
        choosingPower = false
        unreachable = false
        changingPower = false
        removedByTv = false
        if (id.isNotEmpty()) run(RemoteWorker.KEY, { samsungLeave(id) })
    }

    private fun readPower() {
        if (removedByTv) return
        val id = target
        main.removeCallbacks(poll)
        run(RemoteWorker.READ, { samsungPower(id) }, { main.postDelayed(poll, POLL_MS) }) {
            if (!changingPower) {
                power = it
                if (it != null) choosingPower = false
                unreachable = it == DevicePower.UNKNOWN
            }
            main.postDelayed(poll, POLL_MS)
        }
    }

    private fun canPress(name: String) =
        controlsEnabled && name != "power-off" && SamsungProtocol.keyName(name) != null

    fun key(name: String) {
        if (!canPress(name)) return
        val id = target
        val active = operationActive()
        dismiss()
        run(RemoteWorker.KEY, { if (active()) samsungKey(id, name) })
    }

    /** Bound a physical hold too, in case Android never delivers the release. */
    fun hold(name: String, continuous: Boolean): () -> Unit {
        if (!canPress(name)) return {}
        val id = target
        val active = operationActive()
        val press = SamsungHold(name)
        dismiss()
        run(RemoteWorker.KEY, { if (active()) samsungHold(id, press) })
        var held = true
        val lift = Runnable {
            if (held && active()) run(RemoteWorker.KEY, { samsungLift(id, press) })
            held = false
        }
        main.postDelayed(lift, if (continuous) MAX_HOLD_MS else ACCESSIBLE_HOLD_MS)
        return {
            main.removeCallbacks(lift)
            lift.run()
        }
    }

    /** A silent TV takes seconds to give up on, so this must not hold up keys or launches. */
    fun loadApps() {
        if (!controlsEnabled) return
        val id = target
        val active = operationActive()
        dismiss()
        run(RemoteWorker.READ, { samsungApps(id, active) }) { apps = it }
    }

    fun open(app: SamsungApp) {
        if (!controlsEnabled || app !in apps?.apps.orEmpty() && app !in pins) return
        val id = target
        val active = operationActive()
        launchApp(id, app.id, app.name) { samsungOpen(id, app, active) }
    }

    fun pin(app: SamsungApp, value: Boolean) {
        if (savingPins || target.isEmpty() || !SamsungProtocol.validApp(app)) return
        if (value && app !in apps?.apps.orEmpty() || !value && pins.none { it.id == app.id }) return
        val id = target
        dismiss()
        updatePins { saveSamsungPin(id, app, value) }
    }

    private fun updatePins(change: RemoteBackend.() -> List<SamsungApp>) {
        savingPins = true
        run(RemoteWorker.MUTATION, change, {
            savingPins = false
            message = display(it.userMessage())
        }) {
            savingPins = false
            pins = it
        }
    }

    /** On TVs without a reading even standby can answer HTTPS. Don't guess which command to send. */
    fun togglePower() {
        if (target.isEmpty() || changingPower || removedByTv) return
        if (power == null) {
            choosingPower = true
            return
        }
        changePower(if (power == DevicePower.ON) DevicePower.OFF else DevicePower.ON)
    }

    fun choosePower(wanted: DevicePower?) {
        if (!choosingPower) return
        choosingPower = false
        if (controlsEnabled && power == null && (wanted == DevicePower.ON || wanted == DevicePower.OFF))
            changePower(wanted)
    }

    private fun changePower(wanted: DevicePower) {
        val id = target
        val active = operationActive()
        dismiss()
        changingPower = true
        val linkFailed = linkedPowerFailed()
        run(
            RemoteWorker.KEY,
            { if (active()) requestSamsungPower(id, wanted, linkFailed) },
            { showFailure(it); changingPower = false },
        ) {
            main.postDelayed({
                if (active()) {
                    changingPower = false
                    readPower()
                }
            }, SETTLE_MS)
        }
    }

    private companion object {
        const val MAX_HOLD_MS = 8000L
        const val ACCESSIBLE_HOLD_MS = 700L
        const val POLL_MS = 4000L
        // A TV takes a few seconds to answer again after it wakes, and to stop answering after it sleeps.
        const val SETTLE_MS = 5000L
    }
}
