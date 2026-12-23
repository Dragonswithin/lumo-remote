/**
 * Sends a paired Samsung TV its keys and typed text, reads whether it is on, and wakes it. Each TV
 * in use keeps one open channel, with a daemon thread that reads what the TV sends and notices
 * when it closes. Commands block the calling worker. A new token from the TV is handed to the
 * caller to save. A command that fails is never sent again by itself, because the TV may have
 * acted on it. Unknown keys and an unreachable or refusing TV raise errors.
 */
package app.lumoremote

import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

internal class SamsungRemote(
    private val tv: (Endpoint) -> SamsungTv,
    private val phoneName: () -> String,
    private val tokenChanged: (id: String, token: String) -> Unit,
) {
    private class Open(val endpoint: Endpoint, val link: SamsungLink) {
        @Volatile var closed = false
    }

    // Closing needs no lock, so a change of the saved devices can prune from any thread.
    private val links = ConcurrentHashMap<String, Open>()

    /** OFF only when the TV says it is in standby. A TV that gives no answer is UNKNOWN. */
    fun power(device: PairedDevice): DevicePower =
        try {
            if (tv(samsung(device)).info(STATUS_TIMEOUT_MS).standby) DevicePower.OFF else DevicePower.ON
        } catch (_: Exception) {
            DevicePower.UNKNOWN
        }

    fun press(device: PairedDevice, key: String) {
        val name = SamsungProtocol.keyName(key) ?: unavailable(Guidance(R.string.samsung_no_key))
        send(device, SamsungProtocol.key(name))
    }

    /** Replaces the text in the field the TV is editing with [text]. */
    fun type(device: PairedDevice, text: String) = send(device, SamsungProtocol.text(text))

    fun wake(device: PairedDevice, mac: String) = tv(samsung(device)).wake(mac)

    /** Closes the channel of a TV whose remote is no longer open. */
    fun release(id: String) {
        links.remove(id)?.link?.close()
    }

    /** Closes channels to TVs that are no longer saved or were paired again. */
    fun retain(saved: Map<String, Endpoint>) {
        for ((id, open) in links) if (saved[id] != open.endpoint && links.remove(id, open)) open.link.close()
    }

    @Synchronized
    private fun send(device: PairedDevice, command: String) {
        val endpoint = samsung(device)
        val open = links[device.id]?.takeIf { !it.closed && it.endpoint == endpoint } ?: connect(device.id, endpoint)
        try {
            open.link.send(command)
        } catch (failure: Exception) {
            release(device.id)
            throw failure
        }
    }

    private fun connect(id: String, endpoint: Endpoint): Open {
        release(id)
        val link = tv(endpoint).open(phoneName(), endpoint.auth, OPEN_TIMEOUT_MS)
        // Saving the token first lets [retain] see no channel yet, so it cannot close this one.
        link.token?.takeIf { it != endpoint.auth }?.let { tokenChanged(id, it) }
        val open = Open(endpoint.copy(auth = link.token ?: endpoint.auth), link)
        thread(isDaemon = true, name = "samsung-events") {
            // Reading keeps the TV's pings answered. The events themselves are not needed yet.
            runCatching { while (link.next() != null) Unit }
            open.closed = true
        }
        links[id] = open
        return open
    }

    private fun samsung(device: PairedDevice): Endpoint {
        requireInput(device.maker == DeviceMaker.SAMSUNG) { Guidance(R.string.issue_unknown_device) }
        return device.endpoint
    }

    private companion object {
        const val STATUS_TIMEOUT_MS = 3000
        // A TV that knows this phone answers at once. One that asks its owner again does not.
        const val OPEN_TIMEOUT_MS = 6000
    }
}
