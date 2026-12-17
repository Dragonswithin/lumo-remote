/**
 * Exercises detection and lifetime of HDMI signal captions on the JVM using synthetic replies
 * and a manual clock. Synchronous, no real device or disk access. Unexpected requests fail.
 */
package app.lumoremote

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class HdmiSignalTest {
    private fun signal(
        resolution: String,
        hz: Any? = 60,
        hdr: String? = "NO",
        source: String = "HDMI",
        duplicate: Boolean = false,
    ): HdmiSignal? {
        val tv = Device(
            { _, method, path, body ->
                assertEquals("GET", method)
                assertNull(body)
                assertEquals("/menu_native/dynamic/tv_settings/system/system_information/tv_information", path)
                val items = JSONArray()
                fun field(name: String, value: Any?) {
                    if (value != null) items.put(json("CNAME" to name, "VALUE" to value))
                }
                field("resolution", resolution)
                field("source_type", source)
                field("vertical_frequency", hz)
                field("hdr", hdr)
                field("device_instance_id", "unrelated")
                if (duplicate) field("resolution", "720p")
                DeviceReply(json("ITEMS" to items), "fixture")
            },
            Endpoint("192.0.2.12", 7345, "fixture", "fixture-token"),
        )
        return tv.hdmiSignal()
    }

    @Test
    fun detectsTheSignalIndependentlyOfThePortsUhdSetting() {
        assertEquals(HdmiSignal("1080p", "120", "SDR"), signal("1080p", 120))
        assertEquals(HdmiSignal("1920×1080", "59.94", "HDR"), signal("1920x1080", "59.940 Hz", "yes"))
        for (input in listOf("2160p", "3840 x 2160", "3840×2160", "4K UHD", "UHD")) {
            assertEquals(HdmiSignal("4K UHD", "60", "HDR10"), signal(input, "60.00", "HDR10"))
        }
        assertEquals(HdmiSignal("8K UHD", null, "HLG"), signal("4320p", null, "HLG"))
        assertEquals(HdmiSignal("4096×2160", "24", "Dolby Vision"), signal("4096x2160", 24, "Dolby Vision"))
        assertEquals(HdmiSignal("1080i", "50", "HDR10+"), signal("1080i", 50, "HDR10+"))
    }

    @Test
    fun noAssumedResolutionOrHdrWhenTheSignalIsMissingOrAmbiguous() {
        for (input in listOf("", "No signal", "0x0", "Unknown", "2160p extra text")) assertNull(signal(input))
        assertNull(signal("2160p", source = "CAST"))
        assertNull(signal("2160p", source = ""))
        assertNull(signal("2160p", duplicate = true))
        assertEquals(HdmiSignal("720p", null, null), signal("720p", 0, "unknown"))
        assertEquals(HdmiSignal("1080p", null, null), signal("1080p", "invalid", null))
    }

    @Test
    fun lateReadCannotLabelADifferentPortOrASecondVisitToTheFirstPort() {
        val first = TvInput("hdmi1", "HDMI-1", "Console", true, true)
        val other = first.copy(id = "hdmi2")
        val reader = HandsetSignal { 0L }
        val pending = checkNotNull(reader.observe(first))
        val newer = checkNotNull(reader.observe(other))
        reader.finish(newer, signal("2160p"))
        assertEquals("4K UHD", reader.value?.resolution)
        val back = checkNotNull(reader.observe(first))
        assertNull(reader.value)
        reader.finish(pending, signal("720p"))
        assertNull(reader.value)
        reader.finish(back, signal("1080p"))
        assertEquals("1080p", reader.value?.resolution)
        assertNull(reader.observe(first.copy(id = "cast")))
        assertNull(reader.value)
    }

    @Test
    fun activeSignalRefreshesWithTheRemoteAndDisappearsOnFailureOrLeaving() {
        val port = TvInput("hdmi1", "HDMI-1", "", true, true)
        var time = 0L
        val reader = HandsetSignal { time }
        assertNull(reader.observe(port.copy(selected = false)))
        assertNull(reader.observe(port.copy(enabled = false)))
        assertNull(reader.observe(port.copy(id = "comp")))
        val first = checkNotNull(reader.observe(port))
        assertNull(reader.observe(port, refresh = true))
        reader.finish(first, signal("1080p"))
        time = 3999
        assertNull(reader.observe(port))
        time++
        reader.finish(checkNotNull(reader.observe(port)), signal("2160p"))
        assertEquals("4K UHD", reader.value?.resolution)
        reader.finish(checkNotNull(reader.observe(port, refresh = true)), null)
        assertNull(reader.value)
        val late = checkNotNull(reader.observe(port, refresh = true))
        assertNull(reader.observe(null))
        reader.finish(late, signal("1080p"))
        assertNull(reader.value)
    }
}
