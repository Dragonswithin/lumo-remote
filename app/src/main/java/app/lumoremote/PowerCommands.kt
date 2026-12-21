/**
 * Coordinates individual and group TV power on workers. Optional input and screen memory can
 * report a local save problem separately from the power result. Failed persistence is retried
 * by subsequent reads. A missed reply never replays a power key.
 */
package app.lumoremote

internal data class PowerResult(val link: LinkedPower?, val memorySaved: Boolean)

internal class PowerCommands(
    private val net: DeviceTransport,
    private val standby: SoundbarStandby,
    private val inputs: LastInput,
    private val screens: ScreenRequests,
) {
    fun request(
        primary: PairedDevice,
        bar: PairedDevice?,
        wanted: DevicePower,
        shown: () -> TvInput?,
        current: () -> Boolean = { true },
    ): PowerResult {
        val tv = if (primary.kind == "tv") inputs.begin(primary.id, primary) else null
        val follow =
            if (tv != null && wanted == DevicePower.ON) inputs.prepareReturn(tv, ReturnWait.POWER_ON) else null
        val remembered = tv == null || wanted != DevicePower.OFF || inputs.poweringOff(tv, shown)
        requireInput(current() && tv?.current() != false) { Guidance(R.string.issue_remote_changed) }
        val link = standby.request(primary, bar, wanted, net)
        if (tv == null) return PowerResult(link, true)
        val screen = screens.restored(primary.id, tv.epoch)
        follow?.run()
        return PowerResult(link, remembered && screen.saved)
    }

    fun group(tv: PairedDevice, wanted: DevicePower, current: () -> Boolean): PowerResult =
        request(tv, null, wanted, { tv.connect(net).inputs().singleOrNull { it.selected } }, current)

    fun read(primary: PairedDevice, active: () -> Boolean = { true }): PowerReading {
        fun sample() = try {
            primary.connect(net.whileActive(active)).power()
        } catch (_: Exception) {
            DevicePower.UNKNOWN
        }
        if (primary.kind == "soundbar") return standby.read(primary.id, ::sample)
        val before = screens.read(primary.id)
        val state = sample()
        val screen = if (state == DevicePower.OFF) screens.restored(primary.id, before.epoch)
            else screens.retrySave(primary.id)
        return PowerReading(state, memorySaved = inputs.retrySave(primary.id) && screen.saved)
    }
}
