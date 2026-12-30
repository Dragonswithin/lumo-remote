/**
 * Retains a single server draft during recreation on the main thread. No secret enters saved UI
 * state. Credential tests, reads and atomic edits use a worker. Failures keep the form open and
 * successful edits or deliberate exits erase the in-memory key.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.*

internal class JellyfinSettingsModel(app: Application) : ScreenWorkerModel(app) {
    private var profileId: String? = null
    private var initialPin = false
    private var otherNames = emptyList<String>()
    private var original: JellyfinProfile? = null

    var pinned by mutableStateOf(false)
        private set

    var home by mutableStateOf(false)
        private set

    var pin by mutableStateOf(false)
        private set

    var name by mutableStateOf("")
        private set

    var player by mutableStateOf("")
        private set

    var url by mutableStateOf("")
        private set

    val key = TextFieldState()
    var addresses by mutableStateOf("")
        private set

    var ready by mutableStateOf(false)
        private set

    var advanced by mutableStateOf(false)
        private set

    var result by mutableStateOf<String?>(null)
        private set

    var problems by mutableStateOf(ServerErrors())
        private set

    var progress by mutableStateOf("")
        private set

    var confirmRemoval by mutableStateOf(false)
        private set

    var leaving by mutableStateOf<String?>(null)
        private set

    val enabled
        get() = original?.connection?.enabled == true

    val needsKey
        get() = original?.connection?.needsKey == true

    val currentName
        get() = original?.name.orEmpty()

    val tvLabel
        get() = original?.tvLabel

    fun enter(id: String?, pinShortcut: Boolean) =
        enterPage("jellyfin/${id.orEmpty()}/$pinShortcut") {
            profileId = id
            initialPin = pinShortcut
            reload()
        }

    fun reload() {
        progress = uiString(R.string.label_reading_server_settings)
        val id = profileId
        work({
            val backend = RemoteBackend.get(getApplication())
            Triple(backend.jellyfin.settings(id), backend.shortcuts(), backend.homeId())
        }) { (profile, buttons, selectedHome) ->
            otherNames = buttons.custom.filter { it.jellyfin && it.id != id }.map { it.name }
            original = profile
            name = profile.name
            player = profile.player
            url = profile.connection.url
            addresses = profile.connection.addresses
            pinned = buttons.pins.any { it.app == id }
            home = selectedHome == id
            pin = initialPin
            if (enabled) problems = ServerErrors(
                player = player.takeIf { it.isNotEmpty() }?.let(::webAddressError),
                url = apiAddressError(url),
            )
            advanced = addresses.isNotEmpty()
            ready = true
        }
    }

    fun leaveFor(route: String, navigate: (String) -> Unit) {
        if (busy) return
        val prior = original
        if (
            prior != null &&
                (key.text.isNotEmpty() ||
                    pin != initialPin ||
                    name != prior.name ||
                    player != prior.player ||
                    url != prior.connection.url ||
                    addresses != prior.connection.addresses)
        ) {
            leaving = route
        } else navigate(route)
    }

    fun stay() {
        leaving = null
    }

    fun removal(ask: Boolean) {
        if (busy) return
        status = ""
        confirmRemoval = ask
    }

    fun advanced() {
        advanced = !advanced
    }

    fun editName(value: String) {
        name = value.take(128)
        changed()
    }

    fun editPlayer(value: String) {
        player = value.take(SHORTCUT_URL_LIMIT + 1)
        changed()
    }

    fun editUrl(value: String) {
        url = value.take(SHORTCUT_URL_LIMIT + 1)
        changed()
    }

    fun editAddresses(value: String) {
        addresses = value.take(ADDRESS_LIST_LIMIT + 1)
        changed()
    }

    fun pinToRemote(value: Boolean) {
        pin = value
    }

    fun changed() {
        status = ""
        problems = ServerErrors()
    }

    private fun validate(saving: Boolean): JellyfinForm? {
        if (!ready || busy) return null
        val form = JellyfinForm(url, key.text.toString(), addresses)
        val api = form.errors(original?.connection?.keyedUrl.orEmpty())
        problems =
            if (!saving) api
            else
                api.copy(
                    name = jellyfinNameError(name, otherNames),
                    player = webAddressError(player.trim()),
                )
        status =
            if (problems.first == null) "" else uiString(R.string.label_review_the_marked_fields)
        if (api.addresses != null) advanced = true
        return if (problems.first == null) form else null
    }

    fun save() {
        val form = validate(true) ?: return
        progress = uiString(R.string.label_saving_server)
        val id = profileId
        val title = name
        val page = player
        val pinShortcut = pin
        val tv = original?.tvId
        work({
            RemoteBackend.get(getApplication()).jellyfin.save(id, title, page, form, pinShortcut, tv)
        }) {
            key.clearText()
            result = it
        }
    }

    fun test(lumo: Boolean) {
        val form = validate(false) ?: return
        progress = uiString(R.string.label_testing_api_access)
        val id = profileId
        work({ RemoteBackend.get(getApplication()).jellyfin.test(id, form) }) {
            status = uiString(if (lumo) R.string.jellyfin_connected else R.string.api_connected)
        }
    }

    fun disconnect() {
        if (!confirmRemoval || !enabled) return
        progress = uiString(R.string.label_removing_server)
        val id = profileId
        work({ RemoteBackend.get(getApplication()).jellyfin.disconnect(id) }) {
            key.clearText()
            result = ""
        }
    }

    override fun clearDraft() {
        result = null
        profileId = null
        original = null
        ready = false
        otherNames = emptyList()
        leaving = null
        confirmRemoval = false
        problems = ServerErrors()
        name = ""
        player = ""
        url = ""
        addresses = ""
        key.clearText()
    }
}
