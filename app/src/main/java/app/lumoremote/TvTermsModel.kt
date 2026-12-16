/**
 * Guides the user through the TV's own consent screen. Only deliberate button presses send keys, in
 * order on the key worker. Checks run separately and refresh the paired TV's saved block. Results
 * and errors are shown in the open guide. The guide pauses Home for this TV until dismissed.
 * Checking a status in the guide never submits a choice.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.*

internal class TvTermsModel(app: Application) : RemoteScreenModel(app) {
    var checking by mutableStateOf(false)
        private set

    fun open(id: String) {
        HomePause.review = id
    }

    fun key(tv: String, name: String) {
        if (name !in setOf("home", "menu", "up", "down", "left", "right", "ok", "back")) return
        dismiss()
        run(RemoteWorker.KEY, { tvApps.device(tv).key(name, "tv") }) {}
    }

    fun check(tv: String, update: (DeviceRoster) -> Unit, cast: Boolean) {
        if (checking) return
        checking = true
        dismiss()
        run(
            RemoteWorker.READ,
            {
                val terms = tvApps.check(tv)
                val setup = if (cast) castSetup(tv, terms) else TvCastSetup(terms, null)
                setup to roster()
            },
            {
                checking = false
                message = display(it.userMessage())
            },
        ) { (setup, saved) ->
            checking = false
            message = if (cast) {
                uiString(setup.terms.label) + "\n" + uiString(setup.label)
            } else {
                uiString(
                    when (setup.terms) {
                        TvTerms.PENDING -> R.string.tv_terms_still_pending
                        TvTerms.ACCEPTED ->
                            if (saved.devices.find { it.id == tv }?.appsEnabled == false)
                                R.string.tv_terms_accepted
                            else R.string.tv_terms_ready
                        TvTerms.UNKNOWN -> R.string.tv_terms_unknown
                    }
                )
            }
            update(saved)
        }
    }

    override fun leave() {
        super.leave()
        HomePause.review = null
        checking = false
    }
}
