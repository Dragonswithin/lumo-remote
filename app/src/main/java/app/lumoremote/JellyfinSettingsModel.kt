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
    private var profileId: String? = null
    private var pin = false
    var name by mutableStateOf("Jellyfin")
    var player by mutableStateOf("")
    var url by mutableStateOf("")
    val key = TextFieldState()
    var addresses by mutableStateOf("")
    var enabled by mutableStateOf(false)
        private set

    var saved by mutableStateOf(false)
        private set

    private fun preferences() = RemoteBackend.get(getApplication()).jellyfin

    fun enter(id: String?, pinShortcut: Boolean) =
        enterPage("jellyfin/${id.orEmpty()}/$pinShortcut") {
            profileId = id
            pin = pinShortcut
            work({ preferences().settings(id) }) {
                name = it.name
                player = it.player
                url = it.connection.url
                enabled = it.connection.enabled
                addresses = it.connection.addresses
            }
        }

    fun save() {
        val form = JellyfinForm(url, key.text.toString(), addresses)
        val id = profileId
        val title = name
        val page = player
        val pinShortcut = pin
        work({ preferences().save(id, title, page, form, pinShortcut) }) {
            key.clearText()
            saved = true
        }
    }

    fun test() {
        val form = JellyfinForm(url, key.text.toString(), addresses)
        val id = profileId
        work({ preferences().test(id, form) }) { status = "Connected" }
    }

    fun disconnect() {
        val id = profileId
        work({ preferences().disconnect(id) }) { saved = true }
    }

    override fun clearDraft() {
        saved = false
        profileId = null
        pin = false
        name = "Jellyfin"
        player = ""
        enabled = false
        url = ""
        addresses = ""
        key.clearText()
    }
}
