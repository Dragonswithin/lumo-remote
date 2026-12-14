/**
 * Decides which background controls have a unique target. Pure snapshots perform no I/O or writes.
 * A TV with a Home input returns to it instead of launching an app. Sync is independent.
 */
package app.lumoremote

internal data class MonitorPlan(
    val target: String = "",
    val home: Boolean = false,
    val sync: Boolean = false,
    val input: Boolean = false,
) {
    val active
        get() = home || sync || input
}

internal fun DeviceRoster.monitorPlan(homeAvailable: Boolean, allowed: Boolean): MonitorPlan {
    val tv = activeTv ?: return MonitorPlan()
    val route = tv.volume
    val sync =
        current?.id == tv.id &&
            route?.sync == true &&
            route.output == VolumeOutput.BOTH &&
            devices.any { it.id == route.barId && it.kind == "soundbar" }
    return MonitorPlan(
        label(tv),
        allowed && homeAvailable && tv.appsAllowed && tv.returnInput == null,
        allowed && sync,
        input = allowed && tv.returnInput != null,
    )
}
