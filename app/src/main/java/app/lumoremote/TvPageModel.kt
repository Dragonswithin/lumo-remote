/**
 * Validates an explicit TV-page request on the main thread. Workers recheck the pairing, TV power,
 * terms and saved shortcut before releasing a page to the selected display. No state is persisted.
 * Leaving the screen or changing displays invalidates late replies and requires a new confirmation.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class TvPageModel(app: Application) : RemoteScreenModel(app) {
    var page by mutableStateOf<TvPage?>(null)
        private set

    var checking by mutableStateOf(false)
        private set

    var confirmed by mutableStateOf(false)
        private set

    private var target = ""
    private var shortcut = ""

    fun enter(tv: String, id: String) {
        leave()
        target = tv
        shortcut = id
        check()
    }

    fun check(show: ((TvPage) -> Unit)? = null) {
        if (checking || confirmed) return
        dismiss()
        val tv = target
        val id = shortcut
        if (tv.isEmpty() || id.isEmpty() || show != null && page == null) {
            message = uiString(R.string.cast_invalid)
            return
        }
        checking = true
        run(
            RemoteWorker.LAUNCH,
            { tvPage(tv, id) },
            {
                checking = false
                page = null
                message = display(it.userMessage())
            },
        ) {
            checking = false
            confirmed = show != null && it.address == page?.address
            page = it
            if (confirmed) show?.invoke(it)
        }
    }

    override fun leave() {
        super.leave()
        page = null
        confirmed = false
        checking = false
        target = ""
        shortcut = ""
    }
}
