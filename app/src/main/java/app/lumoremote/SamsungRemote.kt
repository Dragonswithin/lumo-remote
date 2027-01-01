/**
 * Sends a paired Samsung TV its taps, key holds, typed text and app requests, reads whether it is on, and
 * wakes it. Each TV in use keeps one open channel, with a daemon thread that reads what the TV
 * sends and notices when it closes. Commands block the calling worker, and so does the short wait
 * for the TV's app list. A new token from the TV is handed to the caller to save. A command that
 * fails is never sent again by itself, because the TV may have acted on it. Unknown keys and an
 * unreachable or refusing TV raise errors.
 */
package app.lumoremote

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The address of a Samsung TV. A SmartCast device is refused before anything is sent to it. */
internal fun PairedDevice.samsung(): Endpoint {
    requireInput(
        kind == "tv" && maker == DeviceMaker.SAMSUNG &&
            endpoint.port == SamsungProtocol.PORT && isLanIpv4(endpoint.host)
    ) {
        Guidance(R.string.issue_unknown_device)
    }
    requireInput(!endpoint.pin.isNullOrBlank() && !endpoint.auth.isNullOrBlank()) { Guidance(R.string.issue_pair_tv) }
    return endpoint
}

/** Identity, not just the key name, ties a finger lift to one press on one open channel. */
internal class SamsungHold(name: String) {
    val key =
        SamsungProtocol.keyName(name)?.takeUnless { name == "power-off" }
            ?: unavailable(Guidance(R.string.samsung_no_key))
}

internal class SamsungRemote(
    private val tv: (Endpoint) -> SamsungTv,
    private val phoneName: () -> String,
    private val paired: (PairedDevice) -> Boolean,
    private val tokenChanged: (device: PairedDevice, token: String) -> Unit,
) {
    private class Open(val endpoint: Endpoint, val link: SamsungLink) {
        @Volatile var closed = false
        var held: SamsungHold? = null
        var typing = false

        fun lift() {
            val hold = held ?: return
            held = null
            if (!closed) link.send(SamsungProtocol.key(hold.key, SamsungKeyAction.RELEASE))
        }

        /** The TV's newest app list that nobody has taken yet. */
        val apps = ArrayBlockingQueue<List<SamsungApp>>(1)
    }

    // Closing needs no lock, so a change of the saved devices can prune from any thread.
    private val links = ConcurrentHashMap<String, Open>()
    private val locks = ConcurrentHashMap<String, Any>()

    private fun lock(id: String) = locks.computeIfAbsent(id) { Any() }

    /** A reachable TV may omit power. Keep its handset usable, but never assume it is on for a group. */
    fun power(device: PairedDevice, requireReading: Boolean = false): DevicePower =
        try {
            tv(device.samsung()).info(STATUS_TIMEOUT_MS).power
                ?: if (requireReading) DevicePower.UNKNOWN else DevicePower.ON
        } catch (_: Exception) {
            DevicePower.UNKNOWN
        }

    fun press(device: PairedDevice, key: String) {
        val name = SamsungProtocol.keyName(key) ?: unavailable(Guidance(R.string.samsung_no_key))
        send(device, SamsungProtocol.key(name), keyPress = true)
    }

    fun hold(device: PairedDevice, hold: SamsungHold) {
        send(device, SamsungProtocol.key(hold.key, SamsungKeyAction.PRESS), keyPress = true, hold = hold)
    }

    /** Never reconnect, retry or send a release to a replacement TV. */
    fun lift(id: String, hold: SamsungHold) = onExisting(id) { open ->
        if (open.held === hold) open.lift()
    }

    private fun onExisting(id: String, action: (Open) -> Unit) {
        synchronized(lock(id)) {
            val open = links[id] ?: return
            if (open.closed) return
            try {
                action(open)
            } catch (error: Exception) {
                release(id)
                throw error
            }
        }
    }

    /** Replaces the text in the field the TV is editing with [text]. */
    fun type(device: PairedDevice, text: String) {
        send(device, SamsungProtocol.text(text), typing = true)
    }

    /** An explicit Done belongs only to the active field on the same channel. */
    fun endInput(device: PairedDevice) = onExisting(device.id) { open ->
        if (open.endpoint == device.samsung() && open.typing) {
            open.link.send(SamsungProtocol.textEnd())
            open.typing = false
        }
    }

    /**
     * The apps the TV lists itself. None when it stays silent, as TVs since about 2020 do. A list
     * that arrives too late is returned by the next call.
     */
    fun apps(device: PairedDevice): List<SamsungApp> =
        send(device, SamsungProtocol.installedApps()).apps.poll(LIST_TIMEOUT_MS, TimeUnit.MILLISECONDS).orEmpty()

    /** Asks the TV to open an app. It does not say whether it did. */
    fun launch(device: PairedDevice, app: SamsungApp) {
        send(device, SamsungProtocol.launch(app))
    }

    fun wake(device: PairedDevice, mac: String) {
        val address = requireInputValue(SamsungProtocol.mac(mac)) { Guidance(R.string.samsung_no_wake) }
        tv(device.samsung()).wake(address)
    }

    /** False if already in the requested state. Never toggle standby or a TV with unknown power. */
    fun group(device: PairedDevice, key: String, mac: String, current: () -> Boolean): Boolean {
        requireInput(key in groupKeys) { Guidance(R.string.issue_group_action) }
        val state = if (key.startsWith("power-")) power(device, requireReading = true) else null
        requireInput(current()) { Guidance(R.string.issue_remote_changed) }
        when (key) {
            "power-on" -> {
                if (state == DevicePower.ON) return false
                wake(device, mac)
            }
            "power-off" -> {
                checkDevice(state != DevicePower.UNKNOWN) { Guidance(R.string.issue_tv_power) }
                if (state == DevicePower.OFF) return false
                press(device, key)
            }
            else -> press(device, key)
        }
        return true
    }

    /** Closes the channel of a TV whose remote is no longer open. */
    fun release(id: String) {
        synchronized(lock(id)) {
            val open = links.remove(id) ?: return
            runCatching { open.lift() }
            open.link.close()
        }
    }

    /** Closes channels to TVs that are no longer saved or were paired again. */
    fun retain(saved: Map<String, Endpoint>) {
        for ((id, open) in links) if (saved[id] != open.endpoint && links.remove(id, open)) open.link.close()
        locks.keys.retainAll(saved.keys)
    }

    private fun send(
        device: PairedDevice,
        command: String,
        keyPress: Boolean = false,
        hold: SamsungHold? = null,
        typing: Boolean = false,
    ): Open = synchronized(lock(device.id)) {
        val endpoint = device.samsung()
        val open = links[device.id]?.takeIf { !it.closed && it.endpoint == endpoint } ?: connect(device)
        try {
            if (keyPress) {
                open.lift()
                open.typing = false
            }
            if (typing && !open.typing) {
                open.link.send(SamsungProtocol.textStart())
                open.typing = true
            }
            open.link.send(command)
            if (hold != null) open.held = hold
        } catch (failure: Exception) {
            release(device.id)
            throw failure
        }
        open
    }

    private fun connect(device: PairedDevice): Open {
        val id = device.id
        val endpoint = device.endpoint
        release(id)
        val link = tv(endpoint).open(phoneName(), endpoint.auth, OPEN_TIMEOUT_MS)
        // Saving the token first lets [retain] see no channel yet, so it cannot close this one.
        try {
            link.token?.takeIf { it != endpoint.auth }?.let { tokenChanged(device, it) }
        } catch (error: Exception) {
            link.close()
            throw error
        }
        val open = Open(endpoint.copy(auth = link.token ?: endpoint.auth), link)
        links[id] = open
        // Opening a channel may have waited for another Allow prompt. A removal, move or new
        // pairing during that wait could not prune a channel that did not exist yet.
        if (!paired(device.copy(endpoint = open.endpoint))) {
            if (links.remove(id, open)) link.close()
            unavailable(Guidance(R.string.issue_active_pairing_changed))
        }
        thread(isDaemon = true, name = "samsung-events") {
            // Reading also keeps the TV's pings answered.
            runCatching {
                while (true) {
                    val event = link.next() ?: break
                    if (event !is SamsungEvent.Apps) continue
                    open.apps.clear()
                    open.apps.offer(event.apps)
                }
            }
            open.closed = true
            if (links.remove(id, open)) link.close()
        }
        return open
    }

    private companion object {
        const val STATUS_TIMEOUT_MS = 3000
        const val LIST_TIMEOUT_MS = 2000L
        // A TV that knows this phone answers at once. One that asks its owner again does not.
        const val OPEN_TIMEOUT_MS = 6000
    }
}
