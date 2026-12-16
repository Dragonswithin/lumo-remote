/**
 * Tracks an explicit setup network request from successive device reports. Pure, nonblocking and
 * scoped to one open Network page. Keeps no saved state. A missing reading never counts as success.
 */
package app.lumoremote

internal data class AccessPointCheck(
    val requested: Boolean,
    private val readings: Int = 0,
    private val consecutive: Int = 0,
    private val seen: Boolean = false,
    private val latest: Boolean? = null,
) {
    fun read(active: Boolean?) = copy(
        readings = (readings + 1).coerceAtMost(6),
        consecutive = if (active == requested) (consecutive + 1).coerceAtMost(3) else 0,
        seen = seen || active == requested,
        latest = active,
    )

    // Don't present the first matching reading as a settled state. Some devices restart the AP.
    val checking get() = when {
        latest == requested -> consecutive < 3
        seen && latest != null -> false
        else -> readings < 6
    }

    val message: Int?
        get() = when {
            checking || latest == requested -> null
            latest == null -> R.string.issue_hotspot_unconfirmed
            requested && seen -> R.string.access_point_stopped
            requested -> R.string.access_point_still_off
            seen -> R.string.access_point_restarted
            else -> R.string.access_point_still_on
        }
}
