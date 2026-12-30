/**
 * Encodes one desktop keyboard action for a paired TV. Validation runs in memory. Workers size
 * text against the actual JSON and make a single blocking request over the selected transport.
 * The caller owns sequencing and any retry. Invalid input and device errors propagate. No text,
 * visits or keystrokes are logged or persisted.
 */
package app.lumoremote

import java.util.Collections
import java.util.concurrent.ThreadLocalRandom
import org.json.JSONArray
import org.json.JSONObject

internal const val DESKTOP_PATH = "/lumo/keyboard"
internal const val DESKTOP_REQUEST_BYTES = 1024
private const val MAX_CHARACTERS = 256
private const val MAX_VISIT = 0xffff_ffffL

internal enum class DesktopStatus { MISSING, WAITING, AVAILABLE }
internal enum class DesktopModifier { CTRL, ALT, SHIFT, SUPER }

internal sealed class DesktopEvent {
    data class Text(val value: String) : DesktopEvent()
    data class Key(val name: String, val mods: Set<DesktopModifier> = emptySet()) : DesktopEvent()

    final override fun toString() = "DesktopEvent"
}

private fun Device.pairedForDesktop() =
    peer.maker == DeviceMaker.VIZIO && !peer.pin.isNullOrBlank() && !peer.auth.isNullOrBlank()

internal fun Device.desktopStatus(): DesktopStatus {
    if (!pairedForDesktop()) return DesktopStatus.MISSING
    val item = try {
        get(DESKTOP_PATH).optJSONObject("ITEM")
    } catch (error: RemoteException) {
        if (error.result == "URI_NOT_FOUND") return DesktopStatus.MISSING
        throw error
    }
    return when {
        item?.opt("VERSION") != 1 -> DesktopStatus.MISSING
        item.opt("AVAILABLE") == true -> DesktopStatus.AVAILABLE
        else -> DesktopStatus.WAITING
    }
}

internal fun desktopVisit(): Long = ThreadLocalRandom.current().nextInt().toLong() and MAX_VISIT

internal fun desktopTextValid(value: String): Boolean =
    value.codePoints().noneMatch { Character.isISOControl(it) || it in 0xd800..0xdfff }

private val desktopKeys = setOf(
    "ESC", "TAB", "ENTER", "BACKSPACE", "DELETE", "INSERT", "HOME", "END", "PAGE_UP", "PAGE_DOWN",
    "UP", "DOWN", "LEFT", "RIGHT", "SPACE", "SUPER",
) + (1..12).map { "F$it" }

private fun DesktopEvent.Key.checked(): DesktopEvent.Key {
    val snapshot = DesktopModifier.entries.filterTo(linkedSetOf()) { it in mods }
    val symbol = name == "MINUS" || name == "EQUAL" ||
        name.singleOrNull()?.let { it in 'A'..'Z' || it in '0'..'9' } == true
    require(name in desktopKeys || symbol && snapshot.any { it != DesktopModifier.SHIFT })
    // A later change to the selected modifiers cannot change the next send of this batch.
    return copy(mods = Collections.unmodifiableSet(snapshot))
}

private fun desktopBody(visit: Long, sequence: Long, event: DesktopEvent): JSONObject {
    val action = when (event) {
        is DesktopEvent.Text -> json("T" to "S", "TEXT" to event.value)
        is DesktopEvent.Key -> json("T" to "K", "KEY" to event.name).apply {
            if (event.mods.isNotEmpty()) put("MODS", JSONArray(event.mods.map { it.name }))
        }
    }
    return json("VERSION" to 1, "VISIT" to visit, "SEQ" to sequence, "EVENTS" to JSONArray().put(action))
}

internal class DesktopBatch(val visit: Long, val sequence: Long, event: DesktopEvent) {
    val event = when (event) {
        is DesktopEvent.Key -> event.checked()
        is DesktopEvent.Text -> event.also {
            require(it.value.codePointCount(0, it.value.length) in 1..MAX_CHARACTERS && desktopTextValid(it.value))
        }
    }

    init {
        require(visit in 0..MAX_VISIT && sequence > 0)
        require(body().toString().toByteArray().size <= DESKTOP_REQUEST_BYTES)
    }

    fun body(): JSONObject = desktopBody(visit, sequence, event)
}

/** Find the largest prefix using the same UTF-8 serialization as SmartCastClient and BluetoothHttp. */
internal fun desktopBatch(visit: Long, sequence: Long, event: DesktopEvent): DesktopBatch {
    if (event !is DesktopEvent.Text) return DesktopBatch(visit, sequence, event)
    val text = event.value
    require(text.isNotEmpty() && desktopTextValid(text))
    fun prefix(count: Int) = DesktopEvent.Text(text.substring(0, text.offsetByCodePoints(0, count)))
    var low = 1
    var high = minOf(MAX_CHARACTERS, text.codePointCount(0, text.length))
    while (low < high) {
        val count = (low + high + 1) / 2
        val bytes = desktopBody(visit, sequence, prefix(count)).toString().toByteArray().size
        if (bytes <= DESKTOP_REQUEST_BYTES) low = count else high = count - 1
    }
    return DesktopBatch(visit, sequence, prefix(low))
}

internal fun Device.desktopSend(batch: DesktopBatch) {
    require(pairedForDesktop())
    put(DESKTOP_PATH, batch.body())
}
