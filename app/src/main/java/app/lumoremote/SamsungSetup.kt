/**
 * Adds a Samsung TV that is already on the home network. It recognises the TV by its own
 * description, pins the certificate that first contact showed, waits while the owner chooses Allow
 * on the TV, and saves the pairing through DeviceStore. Calls block the setup worker, except
 * [cancel], which any thread may call to end the wait. A TV that says no, gives no answer or shows
 * a different certificate than a saved one is refused with a message. No SmartCast request is
 * sent, and nothing reaches the TV after a failed pairing.
 */
package app.lumoremote

import java.net.SocketTimeoutException
import org.json.JSONObject

internal class SamsungSetup(
    private val net: SetupNetwork,
    private val store: DeviceStore,
    private val now: () -> Long,
) {
    private class Session(
        val token: String,
        val row: JSONObject,
        val tv: SamsungTv,
        val expires: Long,
    )

    /** A token the TV handed out, ready to save. */
    class Paired internal constructor(internal val row: JSONObject)

    @Volatile private var session: Session? = null

    /** A prompt for the Allow step, or null when no Samsung TV answers at [host]. */
    fun inspect(host: String): PairingPrompt? {
        val first = net.samsung(host, null) ?: return null
        val info =
            try {
                first.info(INFO_TIMEOUT_MS)
            } catch (_: Exception) {
                return null
            }
        val pin = first.seenFingerprint ?: return null
        val row =
            json(
                "host" to host,
                "port" to SamsungProtocol.PORT,
                "pin" to pin,
                "maker" to DeviceMaker.SAMSUNG.saved,
                "model" to info.model,
                "tv_name" to info.name,
            )
        info.mac?.let { row.put("mac", it) }
        savedSamsung(store.snapshot(), row)
        val pinned = requireInputValue(net.samsung(host, pin)) { Guidance(R.string.issue_connect_lan) }
        val next = Session(uid(), row, pinned, now() + ALLOW_TIMEOUT_MS)
        session?.tv?.cancel()
        session = next
        return PairingPrompt(next.token, host, info.model, false, next.expires, null, confirmOnTv = true)
    }

    fun owns(token: String) = session?.token == token

    /** Blocks until the owner answers the TV's prompt. Holds no lock, so [cancel] can end it. */
    fun await(token: String): Paired {
        val current = requireInputValue(session?.takeIf { it.token == token }) { Guidance(R.string.samsung_unanswered) }
        val granted =
            try {
                current.tv.pair(net.deviceName(), ALLOW_TIMEOUT_MS)
            } catch (refused: RemoteException) {
                val denied = refused.result == "UNAUTHORIZED"
                unavailable(Guidance(if (denied) R.string.samsung_denied else R.string.samsung_unanswered))
            } catch (_: SocketTimeoutException) {
                unavailable(Guidance(R.string.samsung_unanswered))
            } finally {
                if (session === current) session = null
            }
        return Paired(current.row.copyJson().put("auth", granted).put(BACKUP_PAIR, uid()))
    }

    /** Saves under the caller's settings lock and returns the device ID. */
    fun save(paired: Paired): String = store.update { rememberSamsung(it, paired.row) }

    fun cancel() {
        session?.tv?.cancel()
        session = null
    }

    private companion object {
        const val INFO_TIMEOUT_MS = 4000
        // Long enough to find the TV's remote, and no longer than the TV keeps its prompt up.
        const val ALLOW_TIMEOUT_MS = 60_000
    }
}

/**
 * The saved Samsung TV these details belong to, by address or hardware address. Two saved TVs that
 * both match, or a different certificate than the saved one, are refused. A SmartCast device saved
 * at the same address is left alone: it uses another port, and its own search finds it again.
 */
internal fun savedSamsung(state: JSONObject, details: JSONObject): JSONObject? {
    val host = details.string("host")
    val mac = details.string("mac")
    val samsung = state.rows("devices").filter { it.string("maker") == DeviceMaker.SAMSUNG.saved }
    val known = samsung.filter { it.string("host") == host || mac.isNotEmpty() && it.string("mac").equals(mac, true) }
    requireInput(known.size <= 1) { Guidance(R.string.issue_address_conflict) }
    val old = known.singleOrNull()
    requireInput(old == null || old.string("pin") == details.string("pin")) {
        Guidance(R.string.issue_certificate_changed)
    }
    return old
}

/** Adds or updates a Samsung TV row and selects it. It gets none of a SmartCast TV's defaults. */
internal fun rememberSamsung(state: JSONObject, details: JSONObject): String {
    val row =
        savedSamsung(state, details)
            ?: json("id" to uid(), "kind" to "tv").also {
                state.getJSONArray("devices").put(it)
                state.put("linked_volume", false)
            }
    row.merge(details)
    return row.getString("id").also { selectDevice(state, it) }
}
