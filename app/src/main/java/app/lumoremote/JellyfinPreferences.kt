/**
 * Owns the settings operations for an optional Jellyfin server. Call on workers. DeviceStore
 * commits credential changes atomically. Validation and network failures propagate to the caller.
 */
package app.lumoremote

internal data class JellyfinSettings(val url: String, val enabled: Boolean, val addresses: String)

// Keep credentials out of generated toString methods and saved UI state.
internal class JellyfinForm(val url: String, val key: String, val addresses: String)

internal class JellyfinPreferences(private val store: DeviceStore) {
    fun settings() = Jellyfin.settings(store.snapshot())

    fun save(form: JellyfinForm) = store.update(Jellyfin.settingsUpdate(form))

    fun test(form: JellyfinForm) = Jellyfin.test(store.snapshot(), form)

    fun disconnect() {
        store.update { it.remove("jellyfin") }
    }
}
