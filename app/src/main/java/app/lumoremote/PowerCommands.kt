/**
 * Coordinates individual, group and linked power on workers. Optional input and screen memory can
 * report a local save problem separately from the power result. Failed persistence is retried
 * by subsequent reads. A missed reply never replays a power key. A read reports a TV that refuses the
 * saved key apart from one that gives no answer.
 */
package app.lumoremote

internal class PowerCommands(
    private val net: DeviceTransport,
    private val standby: SoundbarStandby,
    private val inputs: LastInput,
    private val screens: ScreenRequests,
) {
    /** True when the TV's input and screen memory was saved. A failed power command throws. */
    fun request(
        primary: PairedDevice,
        wanted: DevicePower,
        shown: () -> TvInput?,
        current: () -> Boolean = { true },
    ): Boolean {
        val tv = if (primary.kind == "tv") inputs.begin(primary.id, primary) else null
        val follow =
            if (tv != null && wanted == DevicePower.ON) inputs.prepareReturn(tv, ReturnWait.POWER_ON) else null
        val remembered = tv == null || wanted != DevicePower.OFF || inputs.poweringOff(tv, shown)
        requireInput(current() && tv?.current() != false) { Guidance(R.string.issue_remote_changed) }
        standby.send(primary.id, primary.kind, primary.connect(net), wanted.command)
        if (tv == null) return true
        val screen = screens.restored(primary.id, tv.epoch)
        follow?.run()
        return remembered && screen.saved
    }

    fun group(tv: PairedDevice, wanted: DevicePower, current: () -> Boolean): Boolean =
        request(tv, wanted, { tv.connect(net).inputs().singleOrNull { it.selected } }, current)

    fun read(primary: PairedDevice, active: () -> Boolean = { true }): PowerReading {
        var refused = false
        fun sample() = try {
            primary.connect(net.whileActive(active)).power()
        } catch (error: Exception) {
            refused = error is RemoteException && error.needsPairing
            DevicePower.UNKNOWN
        }
        if (primary.kind == "soundbar") return standby.read(primary.id, ::sample)
        val before = screens.read(primary.id)
        val state = sample()
        val screen = if (state == DevicePower.OFF) screens.restored(primary.id, before.epoch)
            else screens.retrySave(primary.id)
        return PowerReading(state, memorySaved = inputs.retrySave(primary.id) && screen.saved, refused = refused)
    }
}
