/**
 * Checks per-TV channel visibility, identity changes and tuner wire commands on the JVM. All state
 * is in memory. Failures are test assertions, with no device or disk access.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class ChannelControlsTest {
    @Test
    fun oldAndNewTvsDefaultOffAndOnlyTheSelectedTvCanChange() {
        val file = MemoryFile()
        fun store() = DeviceStore(file, { "fixture" }, { null }, {})
        val saved = store()
        fun add(kind: String, host: String) =
            saved.update {
                remember(
                    it,
                    kind,
                    json("host" to host, "pin" to host, "auth" to "token", "model" to "Display"),
                )
            }
        val tv = add("tv", "one")
        assertFalse(publicDevices(saved.snapshot()).current!!.showChannels)
        saved.update { showChannelControls(it, tv, true) }
        val second = add("tv", "two")
        assertFalse(publicDevices(saved.snapshot()).current!!.showChannels)
        assertThrows(IllegalArgumentException::class.java) {
            saved.update { showChannelControls(it, tv, false) }
        }
        val bar = add("soundbar", "bar")
        assertThrows(IllegalArgumentException::class.java) {
            saved.update { showChannelControls(it, bar, true) }
        }
        saved.saveGroupVisible(true)
        saved.update { selectDevice(it, "all") }
        assertThrows(IllegalArgumentException::class.java) {
            saved.update { showChannelControls(it, "all", true) }
        }
        val restored = store()
        val roster = publicDevices(restored.snapshot())
        assertEquals(listOf(tv), roster.devices.filter { it.showChannels }.map { it.id })
        restored.update {
            selectDevice(it, tv)
            showChannelControls(it, tv, false)
            selectDevice(it, second)
            showChannelControls(it, second, true)
            removeDevice(it, second)
        }
        assertTrue(publicDevices(store().snapshot()).devices.none { it.showChannels })
    }

    @Test
    fun digitsDashAndChannelKeysSendOnePressEachAndAreNeverGroupKeys() {
        val sent = mutableListOf<Pair<Int, Int>>()
        val tv =
            Device(
                DeviceTransport { _, method, path, body ->
                    assertEquals("PUT", method)
                    assertEquals("/key_command/", path)
                    val key = body!!.rows("KEYLIST").single()
                    assertEquals("KEYPRESS", key.getString("ACTION"))
                    sent.add(key.getInt("CODESET") to key.getInt("CODE"))
                    DeviceReply(json(), "pin")
                },
                Endpoint("test", SmartCastProtocol.TV_PORT),
            )
        val names =
            (0..9).map(Int::toString) + listOf("dash", "channel-up", "channel-down", "prev", "ok")
        for (name in names) {
            assertFalse(groupKeys.contains(name))
            assertThrows(IllegalArgumentException::class.java) { tv.key(name, "soundbar") }
            tv.key(name, "tv")
        }
        assertEquals(
            (48..57).map { 0 to it } + listOf(0 to 45, 8 to 1, 8 to 0, 8 to 2, 3 to 2),
            sent,
        )
        for (bad in listOf("10", "٠", "-1", "digit")) assertThrows(
            IllegalStateException::class.java
        ) {
            TvKey.codes(bad)
        }
    }
}
