/**
 * Validates an explicit TV-page request on the main thread. Workers recheck the pairing, TV power,
 * terms and saved shortcut. Native sessions own separate control and media workers, and release
 * the page only when the selected receiver reports video. A manual Android route needs an explicit
 * confirmation. Ending either session invalidates late replies. No state is persisted.
 */
package app.lumoremote

import android.app.Application
import android.view.Display
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicBoolean

internal class TvPageModel(app: Application) : RemoteScreenModel(app) {
    var page by mutableStateOf<TvPage?>(null)
        private set

    var checking by mutableStateOf(false)
        private set

    var confirmed by mutableStateOf(false)
        private set

    var output by mutableStateOf<Display?>(null)
        private set

    var sound by mutableStateOf<PageSound?>(null)
        private set

    private var live: AtomicBoolean? = null
    private var target = ""
    private var shortcut = ""

    fun cast(request: TvPageRequest) {
        leave()
        dismiss()
        if (request.tv.isBlank() || request.tv == "all" || request.shortcut.isBlank()) {
            message = uiString(R.string.cast_invalid)
            return
        }
        val app = getApplication<Application>()
        val running = AtomicBoolean(true)
        live = running
        checking = true
        fun fail(reason: Guidance) {
            if (!running.getAndSet(false)) return
            main.post {
                if (live === running) {
                    leave()
                    message = display(reason)
                }
            }
        }
        RemoteWorker.CAST_CONTROL.executor.execute {
            if (!running.get()) return@execute
            try {
                RemoteBackend.get(app).castPage(request.tv, request.shortcut, running::get) { site, media ->
                    RemoteWorker.CAST_MEDIA.executor.execute {
                        try {
                            if (running.get()) media.play(
                                app,
                                running::get,
                                { screen -> main.post { if (running.get()) output = screen } },
                                {
                                    main.post {
                                        if (running.get()) {
                                            page = site
                                            sound = media.audio?.let { PageSound(app, it) }
                                            confirmed = true
                                            checking = false
                                        }
                                    }
                                },
                            )
                        } catch (error: Exception) {
                            fail((error as? GuidedFailure)?.reason ?: Guidance(R.string.cast_encode_failed))
                        }
                    }
                }
            } catch (error: Exception) {
                fail(error.userMessage())
            }
        }
    }

    fun lostDisplay() {
        if (live?.get() != true) return
        leave()
        message = uiString(R.string.cast_encode_failed)
    }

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
        live?.set(false)
        live = null
        sound?.close()
        sound = null
        super.leave()
        output = null
        page = null
        confirmed = false
        checking = false
        target = ""
        shortcut = ""
    }
}
