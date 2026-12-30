/**
 * Holds the state of one Samsung TV's remote and Apps page: whether the TV is on, its apps, and the
 * keys, typed text, power and app requests the handset sends. Runs on the main thread. Keys and
 * typing stay in order on the key worker, while power readings, the app list and launches use
 * others. It polls the TV's power while either page is open and closes the TV's channel when both
 * are closed. App lists stay in memory only. Failures appear as the screen's message.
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

    /** Null until the TV has sent its list or Lumo has asked it about the common apps. */
    var apps by mutableStateOf<SamsungAppList?>(null)
        private set

    // Each TV's last list, so that its Apps page does not start with a wait every time.
    private val lists = mutableMapOf<String, SamsungAppList>()

    private val poll = Runnable { readPower() }

    /**
     * The TV replaces its whole text field, so each change sends everything typed since the
     * keyboard opened. The TV's field then always holds what the phone shows.
     */
    val keyboard =
        RemoteTyping({ power == DevicePower.ON }) { edit, done ->
            val id = target
            run(RemoteWorker.KEY, { samsungType(id, edit.field) }, { done(TypingFailure(it.userMessage())) }) {
                done(null)
            }
        }

    fun enter(id: String) {
        if (id == target) return
        leave()
        target = id
        apps = lists[id]
        if (id.isNotEmpty()) readPower()
    }

    override fun leave() {
        val id = target
        super.leave()
        target = ""
        apps = null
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

    /** A silent TV takes seconds to give up on, so this must not hold up keys or launches. */
    fun loadApps() {
        val id = target
        dismiss()
        run(RemoteWorker.READ, { samsungApps(id) }) {
            lists[id] = it
            apps = it
        }
    }

    fun open(app: SamsungApp) {
        if (power != DevicePower.ON) return
        val id = target
        launchApp(id, app.id, app.name) { samsungOpen(id, app) }
    }

    /** The TV confirms neither request, so the next power readings show whether it worked. */
    fun togglePower() {
        if (changingPower) return
        val id = target
        val wanted = if (power == DevicePower.ON) DevicePower.OFF else DevicePower.ON
        dismiss()
        changingPower = true
        val settle = { main.postDelayed({ changingPower = false; readPower() }, SETTLE_MS); Unit }
        val linkFailed = linkedPowerFailed()
        run(
            RemoteWorker.KEY,
            { requestSamsungPower(id, wanted, linkFailed) },
            { message = display(it.userMessage()); changingPower = false },
        ) {
            settle()
        }
    }

    private companion object {
        const val POLL_MS = 4000L
        // A TV takes a few seconds to answer again after it wakes, and to stop answering after it sleeps.
        const val SETTLE_MS = 5000L
    }
}
