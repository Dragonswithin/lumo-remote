/**
 * Tracks confirmed screen-off commands on device workers. Firmware has no screen status. DeviceStore
 * saves the request with the TV until a restore, power-off or known input change. Failed commands
 * keep the previous state. A newer observation invalidates a late reply without blocking on the TV.
 */
package app.lumoremote

internal data class ScreenReading(val off: Boolean = false, val revision: Long = 0)

internal class ScreenRequests(private val store: DeviceStore) {
    private class Request(val input: String?)

    private var revision = 0L
    private val pending = mutableMapOf<String, Request>()

    @Synchronized
    fun read(id: String) = ScreenReading(store.screenOffInput(id) != null, revision)

    @Synchronized
    fun restored(id: String): ScreenReading {
        if (pending.remove(id) != null || store.screenOffInput(id) != null) {
            store.saveScreenOff(id, null)
            ++revision
        }
        return read(id)
    }

    @Synchronized
    fun observeInput(id: String, input: String?, started: ScreenReading): ScreenReading {
        if (started.revision != revision) return read(id)
        val before = pending[id]?.input ?: store.screenOffInput(id)
        return if (!before.isNullOrEmpty() && !input.isNullOrEmpty() && before != input)
            restored(id)
        else read(id)
    }

    /** The request may finish after leaving the app. Save it before reporting success to the UI. */
    fun send(id: String, input: String?, wake: Boolean, command: () -> Boolean): ScreenReading? {
        val request = Request(input)
        synchronized(this) {
            if (id in pending || read(id).off != wake) return null
            pending[id] = request
        }
        try {
            if (!command()) return null
            synchronized(this) {
                if (pending[id] !== request) return read(id)
                store.saveScreenOff(id, if (wake) null else input.orEmpty())
                ++revision
                return read(id)
            }
        } finally {
            synchronized(this) { pending.remove(id, request) }
        }
    }
}

internal fun RemoteBackend.toggleScreen(id: String, input: String?, wake: Boolean) =
    screens.send(id, input, wake) {
        if (!wake) return@send action(id, "tv", "timers", "blank_screen", "", "")
        device(id, "tv").key("exit", "tv")
        true
    }
