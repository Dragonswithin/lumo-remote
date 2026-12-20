/**
 * Tracks confirmed screen-off commands on device workers. Firmware has no screen status. DeviceStore
 * saves the request with the TV until a restore, power-off or known input change. Failed commands
 * keep the previous state. Pairing changes invalidate late replies and unsaved flags. Only local
 * state uses the store lock. It is always released before contacting the TV. The dedicated
 * Screen On action retains its own restore command, separate from navigation keys.
 */
package app.lumoremote

internal data class ScreenReading(
    val off: Boolean = false,
    val revision: Long = 0,
    val saved: Boolean = true,
    val epoch: String? = null,
)

internal class ScreenRequests(private val store: DeviceStore) {
    private class Request(val epoch: String, val input: String?)

    private var revision = 0L
    private val pending = mutableMapOf<String, Request>()
    private val unsaved = mutableMapOf<String, Request>()

    private fun input(id: String) =
        if (id in unsaved) unsaved[id]?.input else store.screenOffInput(id)

    fun read(id: String): ScreenReading = synchronized(store) {
        val epoch = store.tvEpoch(id)
        if (pending[id]?.epoch != epoch) pending.remove(id)
        if (unsaved[id]?.epoch != epoch) unsaved.remove(id)
        ScreenReading(input(id) != null, revision, id !in unsaved, epoch)
    }

    private fun save(id: String, epoch: String, input: String?): ScreenReading {
        unsaved.entries.removeIf { store.tvEpoch(it.key) != it.value.epoch }
        unsaved[id] = Request(epoch, input)
        ++revision
        return retrySave(id)
    }

    fun retrySave(id: String): ScreenReading = synchronized(store) {
        val before = read(id)
        val value = unsaved[id] ?: return before
        try {
            store.saveScreenOff(id, value.input)
            unsaved.remove(id)
            read(id)
        } catch (_: Exception) {
            // The physical result is known. Retain it for this process and retry only the local write.
            before
        }
    }

    fun restored(id: String, epoch: String? = store.tvEpoch(id)): ScreenReading = synchronized(store) {
        val before = read(id)
        if (epoch == null || epoch != before.epoch) return before
        if (pending.remove(id) != null || before.off) save(id, epoch, null) else retrySave(id)
    }

    // Exit acknowledges navigation. Keep Screen On available until the picture is restored.
    fun afterKey(id: String, key: String) = if (key == "exit") read(id) else restored(id)

    fun observeInput(id: String, input: String?, started: ScreenReading): ScreenReading = synchronized(store) {
        val latest = read(id)
        if (started.revision != revision || started.epoch != latest.epoch) return latest
        val before = pending[id]?.input ?: input(id)
        if (!before.isNullOrEmpty() && !input.isNullOrEmpty() && before != input) restored(id)
        else latest
    }

    /** The request may finish after leaving the app. Save it before reporting success to the UI. */
    fun send(id: String, input: String?, wake: Boolean, command: () -> Boolean): ScreenReading? {
        val request = synchronized(store) {
            val before = read(id)
            if (id in pending || before.off != wake || before.epoch == null) return null
            Request(before.epoch, input).also { pending[id] = it }
        }
        try {
            if (!command()) return null
            synchronized(store) {
                val latest = read(id)
                if (pending[id] !== request) return latest
                return save(id, request.epoch, if (wake) null else input.orEmpty())
            }
        } finally {
            synchronized(store) { pending.remove(id, request) }
        }
    }
}

internal fun RemoteBackend.toggleScreen(id: String, input: String?, wake: Boolean) =
    screens.send(id, input, wake) {
        if (!wake) return@send settings.action(id, "tv", "timers", "blank_screen", "", "")
        // Keep the legacy wake request confined to this TV's acknowledged Blank Screen state.
        device(id, "tv").presses(listOf(9 to 0))
        true
    }
