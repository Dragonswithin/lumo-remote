/**
 * Checks the local phone's BLE advertiser capabilities in order on the caller's worker.
 * No radio traffic or persistent state. A missing adapter, switched-off radio or denied query
 * has its own result so a temporary failure cannot label a handset incompatible.
 */
package app.lumoremote

internal interface ProximityRadio {
    val enabled: Boolean
    val supportsAdvertising: Boolean
    val hasAdvertiser: Boolean
}

internal enum class AdvertiserStatus {
    NO_ADAPTER,
    BLUETOOTH_OFF,
    UNSUPPORTED,
    UNAVAILABLE,
    AVAILABLE,
    ACCESS_DENIED,
}

internal fun advertiserStatus(radio: () -> ProximityRadio?): AdvertiserStatus =
    try {
        val adapter = radio()
        when {
            adapter == null -> AdvertiserStatus.NO_ADAPTER
            !adapter.enabled -> AdvertiserStatus.BLUETOOTH_OFF
            !adapter.supportsAdvertising -> AdvertiserStatus.UNSUPPORTED
            !adapter.hasAdvertiser -> AdvertiserStatus.UNAVAILABLE
            else -> AdvertiserStatus.AVAILABLE
        }
    } catch (_: SecurityException) {
        AdvertiserStatus.ACCESS_DENIED
    }
