/**
 * First pairing with a Lumo TV through the code on its screen, as docs/bluetooth-setup.md defines
 * it: prove that the code was read, wait for Allow on the TV, collect the new key and have the TV
 * save it. [run] blocks the setup worker. It lets the caller save only after the TV confirmed
 * PAIRED, and uses the new key for the first time only after that. Until then the TV keeps an
 * earlier key of this phone. [cancel] may come from any thread. Failures carry the text for the
 * viewer. Nothing is logged or persisted here except by [saveCodeTv].
 */
package app.lumoremote

import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject

/** The answer to a finished pairing. The key is a secret, so toString hides everything. */
internal class CodeTv(val auth: String, val model: String, val serial: String) {
    override fun toString() = "CodeTv(redacted)"
}

/** Milliseconds. The TV closes its question after 60 s and an unclaimed key 20 s after Allow. */
internal class CodeTiming(
    val reach: Long = 15_000,
    val link: Int = 6_000,
    val reply: Int = 5_000,
    val retry: Long = 500,
    val poll: Long = 1_000,
    val answer: Long = 70_000,
)

internal class CodePairing(
    private val code: SetupCode,
    private val phoneId: String,
    private val phoneName: String,
    private val timing: CodeTiming = CodeTiming(),
    private val connect: () -> SetupConnection,
) {
    private val cancelled = CountDownLatch(1)
    private val current = AtomicReference<SetupConnection?>()
    /** Once the proof is on its way the TV must hear about a cancel, so the link stays up. */
    @Volatile private var interruptible = true

    /**
     * All three run on this worker. [question] receives the number to compare when the TV starts
     * asking, [finishing] follows Allow, and [save] stores the finished pairing.
     */
    fun <T> run(question: (String) -> Unit, finishing: () -> Unit, save: (CodeTv) -> T): T {
        try {
            val number = prove()
            question(number)
            val key = awaitAllow()
            finishing()
            return save(finish(key)).also { claim(key) }
        } finally {
            disconnect()
        }
    }

    fun cancel() {
        cancelled.countDown()
        if (interruptible) disconnect()
    }

    private fun prove(): String {
        var lost = false
        while (true) {
            val connection = reach()
            val bound = SetupCode.bind(connection.exported(), phoneId, phoneName)
            val body = message("PROVE").put("DEVICE_ID", phoneId).put("DEVICE_NAME", phoneName)
                .put("PROOF", code.proof(bound))
            interruptible = false
            try {
                val reply = connection.exchange(body, null, timing.reply)
                if (reply.string("STATE") != "ASKING") throw IOException("Unknown setup reply.")
                return code.number(bound)
            } catch (refusal: RemoteException) {
                refused(refusal)
            } catch (_: IOException) {
                interruptible = true
                checkCancelled()
                if (lost) unavailable(Guidance(R.string.code_lost))
                lost = true
            }
        }
    }

    /** Opens the link while the time to reach the TV lasts. Only one phone can hold it. */
    private fun reach(): SetupConnection {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timing.reach)
        while (true) {
            checkCancelled()
            disconnect()
            val connection = connect()
            current.set(connection)
            try {
                // A cancel that came before set() did not see this connection.
                checkCancelled()
                val left = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()).coerceAtLeast(1)
                connection.open(minOf(left, timing.link.toLong()).toInt())
                return connection
            } catch (_: OtherTelevision) {
                unavailable(Guidance(R.string.code_other_tv))
            } catch (_: SecurityException) {
                unavailable(Guidance(R.string.bluetooth_permission))
            } catch (_: IOException) {
                checkCancelled()
                if (System.nanoTime() >= end) unavailable(Guidance(R.string.code_unreachable))
                if (interruptible) cancelled.await(timing.retry, TimeUnit.MILLISECONDS)
                else Thread.sleep(timing.retry)
            }
        }
    }

    private fun awaitAllow(): String {
        val connection = current.get() ?: throw CancellationException()
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timing.answer)
        try {
            while (System.nanoTime() < end) {
                if (cancelled.await(timing.poll, TimeUnit.MILLISECONDS)) withdraw(connection)
                val reply = try {
                    connection.exchange(message("WAIT"), null, timing.reply)
                } catch (refusal: RemoteException) {
                    if (refusal.result in askAgain) continue
                    throw refusal
                }
                when (reply.string("STATE")) {
                    "ASKING" -> Unit
                    "ALLOWED" -> {
                        if (cancelled.count == 0L) withdraw(connection)
                        return reply.string("AUTH_TOKEN").takeIf { key ->
                            key.length in 1..256 && key.isNotBlank() && key.all { it in ' '..'~' }
                        } ?: throw IOException("Unknown setup reply.")
                    }
                    else -> throw IOException("Unknown setup reply.")
                }
            }
        } catch (refusal: RemoteException) {
            refused(refusal)
        } catch (_: IOException) {
            // The question ends with this connection, so there is nothing to reconnect to.
        }
        unavailable(Guidance(R.string.code_lost))
    }

    /** Closes the question on the TV at once. The TV also closes it when the link ends. */
    private fun withdraw(connection: SetupConnection): Nothing {
        runCatching { connection.exchange(message("CANCEL"), null, CANCEL_MS) }
        throw CancellationException()
    }

    /**
     * The TV may have saved the key although its answer was lost or it is still busy, so FINISH is
     * repeated with the same key, on a new link if the old one ended. A cancel is too late here. It
     * would leave a key on the TV that no phone has.
     */
    private fun finish(key: String): CodeTv {
        var connection = current.get()
        repeat(FINISH_TRIES) {
            try {
                val link = connection ?: reach().also { connection = it }
                val reply = link.exchange(message("FINISH"), key, timing.reply)
                if (reply.string("STATE") != "PAIRED") throw IOException("Unknown setup reply.")
                return CodeTv(
                    key,
                    reply.string("MODEL").takeIf(::safeDeviceText).orEmpty(),
                    stableDeviceSerial(reply.string("SERIAL")).orEmpty(),
                )
            } catch (refusal: RemoteException) {
                if (refusal.result !in askAgain) unavailable(Guidance(R.string.code_lost))
                Thread.sleep(timing.poll)
            } catch (_: IOException) {
                connection = null
            }
        }
        unavailable(Guidance(R.string.code_lost))
    }

    /**
     * The first ordinary request makes the TV drop an earlier key of this phone. If it fails, the
     * next request of the app does the same.
     */
    private fun claim(key: String) {
        try {
            current.get()?.claim(key, timing.reply)
        } catch (_: IOException) {
        } catch (_: RemoteException) {
        }
    }

    private fun refused(refusal: RemoteException): Nothing = unavailable(
        Guidance(
            when (refusal.result) {
                "PAIRING_DENIED" -> R.string.code_denied
                "TOO_MANY_PAIRED_DEVICES" -> R.string.code_full
                // BLOCKED, also while the TV asks about another phone, CHALLENGE_INCORRECT and
                // MAX_CHALLENGES_EXCEEDED. Only a new code helps.
                else -> R.string.code_ended
            }
        )
    )

    private fun message(op: String) = json("VERSION" to 1, "OP" to op)

    private fun checkCancelled() {
        if (interruptible && cancelled.count == 0L) throw CancellationException()
    }

    private fun disconnect() {
        current.getAndSet(null)?.close()
    }

    private companion object {
        const val CANCEL_MS = 1_000
        const val FINISH_TRIES = 4

        /** The TV could not decide or save just now. The question and the new key are still good. */
        val askAgain = setOf("BUSY", "FAILURE")
    }
}

/** Only a SmartCast pairing can supply a saved address for a Lumo TV setup code. */
private fun JSONObject.tvWithCode(code: SetupCode) =
    rows("devices").firstOrNull { it.smartCastTv() && it.string("pin") == code.pin }

/** The saved TV with this certificate, before asking whether to pair it again. */
internal fun DeviceStore.codeTv(code: SetupCode): RemoteDevice? {
    val state = snapshot()
    val id = state.tvWithCode(code)?.string("id")
    return publicDevices(state).devices.find { it.id == id }
}

/** Saves the pairing and its Bluetooth address in one write. A known TV keeps its network address. */
internal fun DeviceStore.saveCodeTv(code: SetupCode, tv: CodeTv, phoneName: String): DeviceRoster {
    val details = json(
        "pin" to code.pin,
        "auth" to tv.auth,
        "name" to phoneName,
        "device_id" to deviceId(),
        BACKUP_PAIR to uid(),
    )
    if (tv.model.isNotEmpty()) details.put("model", tv.model)
    if (tv.serial.isNotEmpty()) details.put("serial", tv.serial)
    return update { state ->
        val known = state.tvWithCode(code)
        val before = known?.let(PairedDevice::read)?.endpoint
        details.put("host", before?.host ?: NO_ADDRESS).put("port", before?.port ?: SmartCastProtocol.TV_PORT)
        val id = remember(state, "tv", details)
        val row = state.rows("devices").first { it.string("id") == id }
        row.put(BLUETOOTH_CONTROL, code.address.item())
        if (known == null) row.startWithTvAppsOff()
        publicDevices(state)
    }
}
