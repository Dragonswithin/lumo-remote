/**
 * Verifies desktop keyboard discovery, one-shot delivery and exact text boundaries. JVM tests
 * use synthetic input and an in-memory transport only. Nothing is saved. Assertions fail on
 * replay, unsupported keys, malformed Unicode or any change to an already prepared batch.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DesktopKeysTest {
    private val peer = Endpoint("tv.invalid", 7345, "pin", "paired")
    private var response = json()
    private var failure: Exception? = null
    private val methods = mutableListOf<String>()
    private val bodies = mutableListOf<JSONObject>()
    private val network = DeviceTransport { remote, method, path, body ->
        assertEquals(peer, remote)
        assertEquals("/lumo/keyboard", path)
        assertEquals(method == "GET", body == null)
        methods.add(method)
        if (body != null) bodies.add(body)
        failure?.let { throw it }
        DeviceReply(response, "pin")
    }
    private val tv = Device(network, peer)
    private val max = 0xffff_ffffL
    private val glyph = "\uD83D\uDE80"

    @Test
    fun onlyThePairedTvCanUseTheEndpoint() {
        val batch = desktopBatch(1, 1, DesktopEvent.Key("TAB"))
        for (other in listOf(
            peer.copy(maker = DeviceMaker.SAMSUNG), peer.copy(pin = null), peer.copy(auth = ""),
        )) {
            val device = Device(network, other)
            assertEquals(DesktopStatus.MISSING, device.desktopStatus())
            assertThrows(IllegalArgumentException::class.java) { device.desktopSend(batch) }
        }
        assertTrue(methods.isEmpty())
    }

    @Test
    fun availabilityCanChangeAndOnlyTheMissingEndpointHidesAnOtherwiseValidOffer() {
        fun status(version: Any, available: Any): DesktopStatus {
            response = json("ITEM" to json("VERSION" to version, "AVAILABLE" to available))
            return tv.desktopStatus()
        }
        assertEquals(DesktopStatus.MISSING, tv.desktopStatus())
        assertEquals(DesktopStatus.MISSING, status(2, true))
        assertEquals(DesktopStatus.MISSING, status("1", true))
        assertEquals(DesktopStatus.WAITING, status(1, false))
        assertEquals(DesktopStatus.AVAILABLE, status(1, true))
        assertEquals(DesktopStatus.WAITING, status(1, "true"))
        failure = RemoteException("", "URI_NOT_FOUND")
        assertEquals(DesktopStatus.MISSING, tv.desktopStatus())
        failure = RemoteException("", "BLOCKED")
        assertSame(failure, assertThrows(RemoteException::class.java) { tv.desktopStatus() })
        assertEquals(List(8) { "GET" }, methods)
    }

    @Test
    fun oneCompleteKeyWithAnImmutableOrderedSetOfModifiers() {
        val selected = mutableSetOf(DesktopModifier.SUPER, DesktopModifier.CTRL, DesktopModifier.ALT)
        val batch = desktopBatch(max, 1, DesktopEvent.Key("C", selected))
        selected.clear()
        assertEquals(max, batch.visit)
        assertEquals(1L, batch.sequence)
        val expected = batch.body().toString()
        batch.body().getJSONArray("EVENTS").getJSONObject(0).put("KEY", "Z")
        tv.desktopSend(batch)
        val packet = bodies.single()
        assertEquals(expected, packet.toString())
        assertEquals(4, packet.length())
        assertEquals(1, packet.getInt("VERSION"))
        assertEquals(max, packet.getLong("VISIT"))
        assertEquals(1L, packet.getLong("SEQ"))
        val key = packet.rows("EVENTS").single()
        assertEquals(3, key.length())
        assertEquals("K", key.getString("T"))
        assertEquals("C", key.getString("KEY"))
        assertEquals(listOf("CTRL", "ALT", "SUPER"), key.getJSONArray("MODS").values())
        assertEquals(listOf("PUT"), methods)
    }

    @Test
    fun plainLettersAndDigitsRequireTextAndOnlyNamedKeysOrShortcutsAreAccepted() {
        val simple = listOf(
            "ESC", "TAB", "ENTER", "BACKSPACE", "DELETE", "INSERT", "HOME", "END",
            "PAGE_UP", "PAGE_DOWN", "UP", "DOWN", "LEFT", "RIGHT", "SPACE", "SUPER",
        ) + (1..12).map { "F$it" }
        fun key(name: String, vararg mods: DesktopModifier) =
            desktopBatch(0, 1, DesktopEvent.Key(name, mods.toSet())).body().rows("EVENTS").single()
        for (name in simple) {
            assertEquals(name, key(name).getString("KEY"))
            assertFalse(key(name).has("MODS"))
            assertEquals("SHIFT", key(name, DesktopModifier.SHIFT).getJSONArray("MODS").getString(0))
        }
        for (name in (('A'..'Z') + ('0'..'9')).map { it.toString() } + listOf("MINUS", "EQUAL")) {
            assertThrows(IllegalArgumentException::class.java) { key(name) }
            assertThrows(IllegalArgumentException::class.java) { key(name, DesktopModifier.SHIFT) }
            for (mod in listOf(DesktopModifier.CTRL, DesktopModifier.ALT, DesktopModifier.SUPER))
                assertEquals(name, key(name, mod).getString("KEY"))
        }
        for (name in listOf("", "a", "ESCAPE", "CTRL", "F0", "F13", "F01", " ", "A\n", "-", "="))
            assertThrows(IllegalArgumentException::class.java) { key(name, DesktopModifier.CTRL) }
    }

    @Test
    fun tvDecidesRestrictedCombinationsAndNoFailureRetriesTheWrite() {
        for (name in listOf("F1", "BACKSPACE")) {
            val mods = setOf(DesktopModifier.CTRL, DesktopModifier.ALT)
            failure = RemoteException("", "BLOCKED")
            val batch = desktopBatch(desktopVisit(), 1, DesktopEvent.Key(name, mods))
            assertSame(failure, assertThrows(RemoteException::class.java) { tv.desktopSend(batch) })
        }
        failure = IOException()
        val text = desktopBatch(desktopVisit(), 1, DesktopEvent.Text("sample"))
        assertSame(failure, assertThrows(IOException::class.java) { tv.desktopSend(text) })
        assertEquals(List(3) { "PUT" }, methods)
    }

    @Test
    fun visitIsUnsignedAndSequenceStartsAtOne() {
        repeat(100) { assertTrue(desktopVisit() in 0..max) }
        val event = DesktopEvent.Text("sample")
        assertFalse(event.toString().contains(event.value))
        assertFalse(desktopBatch(0, 1, event).toString().contains(event.value))
        for (visit in listOf(-1L, max + 1))
            assertThrows(IllegalArgumentException::class.java) { desktopBatch(visit, 1, event) }
        for (seq in listOf(-1L, 0L))
            assertThrows(IllegalArgumentException::class.java) { desktopBatch(0, seq, event) }
    }

    @Test
    fun draftsAllowEmptyAndLongUnicodeButNoControlsOrIsolatedSurrogatesEvenInTheTail() {
        assertTrue(desktopTextValid(""))
        assertTrue(desktopTextValid("a".repeat(5000) + glyph))
        assertThrows(IllegalArgumentException::class.java) { desktopBatch(0, 1, DesktopEvent.Text("")) }
        val invalid = ((0..31) + (127..159)).map { it.toChar().toString() } +
            listOf("\uD800", "\uDFFF", "\uDBFF\uD800", "\uDE80\uD83D")
        for (part in invalid) {
            val input = "a".repeat(300) + part + "z"
            assertFalse(desktopTextValid(input))
            assertThrows(IllegalArgumentException::class.java) { desktopBatch(0, 1, DesktopEvent.Text(input)) }
        }
    }

    @Test
    fun fullUtf8BodyFitsExactlyAndMatchesBluetoothSerialization() {
        val sample = desktopBatch(max, max, DesktopEvent.Text("a")).body()
        val bytes = 1024 - (sample.toString().toByteArray().size - 1)
        val whole = glyph.repeat(bytes / 4) + "a".repeat(bytes % 4)
        val batch = desktopBatch(max, max, DesktopEvent.Text(whole + "b"))
        assertEquals(DesktopEvent.Text(whole), batch.event)
        val body = batch.body()
        val payload = body.toString().toByteArray()
        assertEquals(1024, payload.size)
        val request = BluetoothHttp.request(peer, "PUT", DESKTOP_PATH, body)
        assertArrayEquals(payload, request.copyOfRange(request.size - 1024, request.size))
        assertThrows(IllegalArgumentException::class.java) { DesktopBatch(max, max, DesktopEvent.Text(whole + "b")) }
    }

    @Test
    fun longTextUsesMaximalWholeScalarPrefixesWithEscapesAndReassemblesExactly() {
        val message = "界".repeat(255) + glyph + "ä".repeat(300) + "مرحبا 中文".repeat(40) +
            (glyph + "\"\\</\u2028").repeat(300) + glyph.repeat(500)
        var rest = message
        var seq = 1L
        while (rest.isNotEmpty()) {
            val batch = desktopBatch(42, seq++, DesktopEvent.Text(rest))
            val prefix = (batch.event as DesktopEvent.Text).value
            assertTrue(rest.startsWith(prefix) && desktopTextValid(prefix))
            val count = prefix.codePointCount(0, prefix.length)
            assertTrue(count in 1..256)
            if (batch.sequence == 1L) assertEquals("界".repeat(255) + glyph, prefix)
            rest = rest.drop(prefix.length)
            tv.desktopSend(batch)
            val body = bodies.last()
            val action = body.rows("EVENTS").single()
            assertEquals(2, action.length())
            assertEquals("S", action.getString("T"))
            assertEquals(prefix, action.getString("TEXT"))
            assertTrue(body.toString().toByteArray().size <= 1024)
            if (rest.isNotEmpty() && count < 256) {
                val larger = batch.body()
                larger.rows("EVENTS").single().put("TEXT", prefix + rest.take(rest.offsetByCodePoints(0, 1)))
                assertTrue(larger.toString().toByteArray().size > 1024)
            }
        }
        val delivered = bodies.joinToString("") { it.rows("EVENTS").single().getString("TEXT") }
        assertEquals(message, delivered)
    }
}
