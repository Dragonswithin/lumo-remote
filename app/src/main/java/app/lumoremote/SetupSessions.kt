/**
 * Describes verified setup steps for the wizard without exposing credentials. Session IDs and
 * monotonic expiry times stay in memory. These values perform no I/O, scheduling or validation.
 */
package app.lumoremote

internal const val INFO = "/state/device/deviceinfo"

internal data class SetupCandidate(
    val host: String,
    val name: String,
    val pairedId: String?,
    val tvModel: String,
    val maker: DeviceMaker,
) {
    val guide = if (maker == DeviceMaker.VIZIO) TvSetupGuide.forModel(tvModel) else null
}

internal data class PairingPrompt(
    val session: String,
    val host: String,
    val model: String,
    val hotspot: Boolean,
    val expiresAt: Long,
    val guide: TvSetupGuide?,
    /** A Samsung TV asks its owner to choose Allow on the TV. There is no PIN to enter. */
    val confirmOnTv: Boolean = false,
    /** Only a first SmartCast pairing can offer optional power and privacy changes. */
    val offerDefaults: Boolean = false,
)

internal data class SoundbarPrompt(
    val session: String,
    val name: String,
    val host: String,
    val hotspot: Boolean,
    val connection: WifiConnection?,
)

internal data class VerifiedDevice(
    val host: String,
    val name: String,
    val connection: WifiConnection,
)
