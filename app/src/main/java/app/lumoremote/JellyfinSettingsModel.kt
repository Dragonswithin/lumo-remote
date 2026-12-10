/**
 * Owns the editable Jellyfin form on the main thread across rotation. Its worker loads, saves and
 * tests through the domain. The key stays in memory until saved or dismissed. Failures stay on
 * screen.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class JellyfinSettingsModel(app: Application) : ScreenWorkerModel(app) {
    var url by mutableStateOf("")
    val key = TextFieldState()
    var addresses by mutableStateOf("")
    var enabled by mutableStateOf(false)
        private set

    var saved by mutableStateOf(false)
        private set

    private fun preferences() = RemoteBackend.get(getApplication()).jellyfin

    fun enter() = enterPage("jellyfin") { work({ preferences().settings() }, ::fill) }

    private fun fill(settings: JellyfinSettings) {
        url = settings.url
        enabled = settings.enabled
        addresses = settings.addresses
        key.clearText()
    }

    fun save() {
        val form = JellyfinForm(url, key.text.toString(), addresses)
        work({ preferences().save(form) }) {
            key.clearText()
            saved = true
        }
    }

    fun test() {
        val form = JellyfinForm(url, key.text.toString(), addresses)
        work({ preferences().test(form) }) { status = "Connected" }
    }

    fun disconnect() {
        work({ preferences().apply { disconnect() }.settings() }) {
            fill(it)
            status = "Disconnected"
        }
    }

    override fun clearDraft() {
        saved = false
        fill(JellyfinSettings("", false, ""))
    }
}
