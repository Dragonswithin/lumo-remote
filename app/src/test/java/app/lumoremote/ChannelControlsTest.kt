/**
 * Checks the channel controls choice, its move from older per-TV rows and tuner wire commands on the JVM. All state
 * is in memory. Failures are test assertions, with no device or disk access.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChannelControlsTest {
    @Test
    fun oneChoiceCoversEveryTvAndAnOlderPerTvChoiceTurnsItOn() {
        fun saved(vararg rows: JSONObject) = MemoryFile().apply {
            replaceVerified(json("devices" to JSONArray(rows.toList()), "selected" to "one").toString().toByteArray())
        }
        fun tv(id: String, show: Boolean? = null) =
            json("id" to id, "kind" to "tv", "host" to id, "pin" to id, "auth" to "token").apply {
                if (show != null) put(SHOW_CHANNELS, show)
            }
        fun open(file: MemoryFile) = DeviceStore(file, { "fixture" }, { null }, {})
        fun shown(file: MemoryFile) = publicDevices(open(file).snapshot()).showChannels
        assertFalse(shown(saved(tv("one"), tv("two"))))
        assertFalse(shown(saved(tv("one", false))))
        val file = saved(tv("one", false), tv("two", true))
        assertTrue(shown(file))
        assertTrue(open(file).snapshot().rows("devices").none { it.has(SHOW_CHANNELS) })
        assertFalse(open(file).saveShowChannels(false).showChannels)
        assertFalse(shown(file))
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
