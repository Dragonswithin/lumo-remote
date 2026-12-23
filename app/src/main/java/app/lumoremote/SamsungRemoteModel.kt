/**
 * Holds the state of one Samsung TV's remote: whether the TV is on, and the keys, typed text and
 * power requests the handset sends. Runs on the main thread and queues device work on the key and
 * read workers, so presses stay in order. It polls the TV's power while the remote is open and
 * closes the TV's channel when the remote closes. Nothing is persisted. Failures appear as the
 * screen's message.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class SamsungRemoteModel(app: Application) : RemoteScreenModel(app) {
    var target by mutableStateOf("")
        private set

    var power by mutableStateOf(DevicePower.UNKNOWN)
        private set

    var changingPower by mutableStateOf(false)
        private set

    private val poll = Runnable { readPower() }

    /**
     * The TV replaces its whole text field, so each change sends everything typed since the
     * keyboard opened. The TV's field then always holds what the phone shows.
     */
    val keyboard =
        RemoteTyping({ power == DevicePower.ON }) { edit, done ->
            val id = target
            run(RemoteWorker.KEY, { samsungType(id, edit.field) }, { done(it.userMessage()) }) { done(null) }
        }

    fun enter(id: String) {
        if (id == target) return
        leave()
        target = id
        if (id.isNotEmpty()) readPower()
    }

    override fun leave() {
        val id = target
        super.leave()
        target = ""
        keyboard.clear()
        power = DevicePower.UNKNOWN
        changingPower = false
        if (id.isNotEmpty()) run(RemoteWorker.KEY, { samsungLeave(id) })
    }

    private fun readPower() {
        val id = target
        main.removeCallbacks(poll)
        run(RemoteWorker.READ, { samsungPower(id) }, { main.postDelayed(poll, POLL_MS) }) {
            if (!changingPower) power = it
            main.postDelayed(poll, POLL_MS)
        }
    }

    fun key(name: String) {
        if (power != DevicePower.ON) return
        val id = target
        dismiss()
        run(RemoteWorker.KEY, { samsungKey(id, name) })
    }

    /** The TV confirms neither request, so the next power readings show whether it worked. */
    fun togglePower() {
        if (changingPower) return
        val id = target
        val key = if (power == DevicePower.ON) "power-off" else "power-on"
        dismiss()
        changingPower = true
        val settle = { main.postDelayed({ changingPower = false; readPower() }, SETTLE_MS); Unit }
        run(RemoteWorker.KEY, { samsungKey(id, key) }, { message = display(it.userMessage()); changingPower = false }) {
            settle()
        }
    }

    private companion object {
        const val POLL_MS = 4000L
        // A TV takes a few seconds to answer again after it wakes, and to stop answering after it sleeps.
        const val SETTLE_MS = 5000L
    }
}
