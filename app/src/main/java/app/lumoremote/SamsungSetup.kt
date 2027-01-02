/**
 * Adds a Samsung TV that is already on the home network. It recognises the TV by its own
 * description, pins the certificate that first contact showed, waits while the owner chooses Allow
 * on the TV, and saves the pairing through DeviceStore. Calls block the setup worker, except
 * [cancel], which any thread may call to end the wait. A TV that says no, gives no answer or shows
 * a different certificate than a saved one is refused with a message. A missing token capability
 * changes the explanation only after an unsuccessful encrypted attempt. No SmartCast request is
 * sent, and nothing reaches the TV after a failed pairing.
 */
package app.lumoremote

import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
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
        val advertisesToken: Boolean,
    ) {
        val started = AtomicBoolean()
    }

    /** A grant can be saved exactly once, while its original prompt is still current. */
    class Paired internal constructor(internal val token: String, internal val row: JSONObject)

    private val session = AtomicReference<Session?>()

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
        val next = Session(uid(), row, pinned, now() + ALLOW_TIMEOUT_MS, info.advertisesToken)
        session.getAndSet(next)?.tv?.cancel()
        return PairingPrompt(next.token, host, info.model, false, next.expires, null, confirmOnTv = true)
    }

    fun owns(token: String) = session.get()?.token == token

    private fun current(token: String) =
        requireInputValue(session.get()?.takeIf { it.token == token && it.expires > now() }) {
            Guidance(R.string.samsung_unanswered)
        }

    /** Blocks until the owner answers the TV's prompt. Holds no lock, so [cancel] can end it. */
    fun await(token: String): Paired {
        val prompt = current(token)
        requireInput(prompt.started.compareAndSet(false, true)) { Guidance(R.string.samsung_unanswered) }
        try {
            val remaining = (prompt.expires - now()).coerceIn(1L, ALLOW_TIMEOUT_MS.toLong())
            val granted = prompt.tv.pair(net.deviceName(), remaining.toInt())
            val row = current(token).row.copyJson().put("auth", granted).put(BACKUP_PAIR, uid())
            return Paired(token, row)
        } catch (error: Exception) {
            session.compareAndSet(prompt, null)
            if (error is RemoteException || error is SocketTimeoutException) {
                val result = (error as? RemoteException)?.result
                val message = when {
                    result == "UNAUTHORIZED" -> R.string.samsung_denied
                    result == "NO_TOKEN" -> R.string.samsung_missing_token
                    result == "UNANSWERED" && !prompt.advertisesToken -> R.string.samsung_legacy
                    else -> R.string.samsung_unanswered
                }
                unavailable(Guidance(message))
            }
            throw error
        }
    }

    /** Saves under the caller's settings lock and returns the device ID. */
    fun save(paired: Paired): String = store.update {
        requireInput(session.compareAndSet(current(paired.token), null)) { Guidance(R.string.samsung_unanswered) }
        rememberSamsung(it, paired.row)
    }

    fun cancel() {
        session.getAndSet(null)?.tv?.cancel()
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
    val mac = SamsungProtocol.mac(details.string("mac"))
    val samsung = state.rows("devices").filter { it.string("maker") == DeviceMaker.SAMSUNG.saved }
    val known = samsung.filter {
        it.string("host") == host || mac != null && SamsungProtocol.mac(it.string("mac")) == mac
    }
    requireInput(known.size <= 1) { Guidance(R.string.issue_address_conflict) }
    val old = known.singleOrNull()
    requireInput(old == null || old.string("pin") == details.string("pin")) {
        Guidance(R.string.issue_certificate_changed)
    }
    val savedMac = old?.let { SamsungProtocol.mac(it.string("mac")) }
    requireInput(mac == null || savedMac == null || mac == savedMac) { Guidance(R.string.issue_address_conflict) }
    return old
}

/** Adds or updates a Samsung TV row and selects it. It gets none of a SmartCast TV's defaults. */
internal fun rememberSamsung(state: JSONObject, details: JSONObject): String {
    val row =
        savedSamsung(state, details)
            ?: json("id" to uid(), "kind" to "tv").also {
                state.getJSONArray("devices").put(it)
            }
    // A new TV-supplied address must not inherit consent for a different manual wake address.
    val reported = SamsungProtocol.mac(details.string("mac"))
    if (reported != null && reported != state.samsungWakeMac(row.getString("id"))) row.remove(SAMSUNG_WAKE_ALLOWED)
    row.merge(details)
    if (row.samsungWakeSource() == SamsungWake.FROM_TV) row.remove(SAMSUNG_WAKE_MAC)
    return row.getString("id").also { selectDevice(state, it) }
}
