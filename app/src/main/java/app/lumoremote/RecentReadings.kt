/**
 * Tracks short-lived observations for the group handset on the UI thread. No device is polled here.
 * Data stays in memory and expires independently for power and volume. Failed observations and
 * outgoing commands invalidate the corresponding values.
 */
package app.lumoremote

internal data class DeviceVolume(val id: String, val reading: VolumeReading)

internal data class ObservedVolume(val level: Int, val muted: Boolean)

internal class RecentReadings(private val now: () -> Long) {
    private data class Reading<T>(val value: T, val expires: Long)

    private val powers = mutableMapOf<String, Reading<DevicePower>>()
    private val levels = mutableMapOf<String, Reading<ObservedVolume>>()
    private val expires
        get() = now() + 30_000

    fun recordPower(id: String, value: DevicePower) {
        if (value == DevicePower.UNKNOWN) powers.remove(id)
        else powers[id] = Reading(value, expires)
        if (value != DevicePower.ON) levels.remove(id)
    }

    fun recordLevel(id: String, level: Int?, muted: Boolean) {
        if (level == null) levels.remove(id)
        else levels[id] = Reading(ObservedVolume(level, muted), expires)
    }

    fun invalidate(power: Boolean) {
        if (power) powers.clear()
        levels.clear()
    }

    fun snapshot(): Map<String, MemberStatus> {
        val time = now()
        powers.values.removeAll { time >= it.expires }
        levels.values.removeAll { time >= it.expires }
        return (powers.keys + levels.keys).associateWith { id ->
            MemberStatus(powers[id]?.value, levels[id]?.value)
        }
    }
}

internal data class MemberStatus(val power: DevicePower?, val volume: ObservedVolume?)
