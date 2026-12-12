/**
 * Defines SmartCast key codes, pairing PIN validation, firmware result checks and fingerprint
 * formatting for DeviceSetup and SmartCastClient. These operations do no I/O or persistence.
 * Unknown keys and unsuccessful firmware results raise errors.
 */
package app.lumoremote

import java.security.MessageDigest

enum class TvKey(val codeset: Int, val code: Int) {
    UP(3, 8),
    DOWN(3, 0),
    LEFT(3, 1),
    RIGHT(3, 7),
    OK(3, 2),
    BACK(4, 0),
    HOME(4, 15),
    MENU(4, 8),
    INFO(4, 6),
    INPUT_LIST(7, 1),
    VOLUME_UP(5, 1),
    VOLUME_DOWN(5, 0),
    MUTE(5, 4),
    POWER_OFF(11, 0),
    POWER_ON(11, 1),
    EXIT(9, 0),
    CC(4, 4),
    PIC(6, 0),
    SEEK_FORWARD(2, 0),
    SEEK_BACK(2, 1),
    PAUSE(2, 2),
    PLAY(2, 3),
    CHANNEL_UP(8, 1),
    CHANNEL_DOWN(8, 0),
    PREV(8, 2),
    DASH(0, 45);

    companion object {
        private val named = entries.associateBy { it.name.lowercase().replace('_', '-') }

        fun codes(name: String): Pair<Int, Int> {
            if (name.length == 1 && name[0] in '0'..'9') return 0 to name[0].code
            val key = named[name] ?: error("Unknown remote key.")
            return key.codeset to key.code
        }
    }
}

object SmartCastProtocol {
    const val TV_PORT = 7345

    /** The TV's pairing PIN is exactly four ASCII digits. */
    fun isValidPin(entered: String): Boolean = entered.length == 4 && entered.all { it in '0'..'9' }

    /**
     * Lowercase SHA-256 hex used by SmartCastClient for certificate pins and by Catalog for cache
     * keys.
     */
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun requireSuccess(result: String?) {
        if (result != "SUCCESS") {
            throw RemoteException(
                "Device returned ${result?.takeIf { it.isNotEmpty() } ?: "an unknown result"}.",
                result,
            )
        }
    }
}
