/**
 * Tracks each bar's transition to network standby across individual and group remotes. Key and
 * status calls block on device workers. Acknowledged requests live in memory until the bar reports
 * standby or the deadline passes. Transport failures propagate without replaying a key.
 */
package app.lumoremote

import java.util.concurrent.ConcurrentHashMap

internal data class PowerReading(
    val state: DevicePower,
    val enteringStandby: Boolean = false,
    val memorySaved: Boolean = true,
)

/** Capture the actual pair at the time of the TV command. A later switch cannot redirect it. */
internal class LinkedPower(val tv: PairedDevice, val bar: PairedDevice, val wanted: DevicePower)

internal val DevicePower.command: String
    get() = when (this) {
        DevicePower.ON -> "power-on"
        DevicePower.OFF -> "power-off"
        DevicePower.UNKNOWN -> error("Power must have a destination")
    }

internal class SoundbarStandby(private val clock: () -> Long) {
    // A bar can continue to report On for about 35 seconds after accepting the standby key.
    private class Request(val until: Long)

    private val requests = ConcurrentHashMap<String, Request>()
    private val sending = ConcurrentHashMap.newKeySet<String>()

    fun request(
        primary: PairedDevice,
        bar: PairedDevice?,
        wanted: DevicePower,
        network: DeviceTransport,
    ): LinkedPower? {
        send(primary.id, primary.kind, primary.connect(network), wanted.command)
        return if (primary.kind == "tv" && bar?.kind == "soundbar") LinkedPower(primary, bar, wanted) else null
    }

    /** False asks the foreground remote to check again after a slow standby transition. */
    fun follow(link: LinkedPower, network: DeviceTransport, current: () -> Boolean): Boolean {
        if (!current()) return true
        val bar = link.bar.connect(network)
        val reading = read(link.bar.id, bar::power)
        if (!current()) return true
        if (reading.enteringStandby) return link.wanted == DevicePower.OFF
        if (reading.state == link.wanted) return true
        // HDMI-CEC may already have done the work. Only ever request a specific state.
        send(link.bar.id, link.bar.kind, bar, link.wanted.command)
        return true
    }

    fun read(id: String, sample: () -> DevicePower): PowerReading {
        val request = requests[id]
        val state = sample()
        if (request != null && (state == DevicePower.OFF || clock() >= request.until))
            requests.remove(id, request)
        return PowerReading(state, requests.containsKey(id))
    }

    fun send(id: String, kind: String, device: Device, key: String) {
        if (kind != "soundbar" || key != "power-off" && key != "power-on") return device.key(key, kind)
        if (!sending.add(id)) unavailable(Guidance(R.string.bar_checking))
        try {
            // A group has no power poll. Before waking a bar, check whether it has settled.
            if (requests.containsKey(id) && read(id, device::power).enteringStandby)
                unavailable(Guidance(R.string.bar_entering_standby))
            device.key(key, kind)
            if (key == "power-off") requests[id] = Request(clock() + 48_000L)
        } finally {
            sending.remove(id)
        }
    }
}
