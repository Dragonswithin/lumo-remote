/**
 * Checks the negotiated picture and initial encoder fallback. Plain values and a simulated TV and codecs
 * on the JVM. No device, storage or network. JUnit reports unexpected probes or retries.
 */
package app.lumoremote

import java.io.IOException
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CastVideoTest {
    @Test
    fun latencyHintIsOptionalAndCannotStartAnotherEncoderAfterCancellation() {
        val hints = mutableListOf<Boolean>()
        val result = withCastLatencyHint({ true }) { hint ->
            hints += hint
            if (hint) throw IllegalArgumentException()
            "ready"
        }
        assertEquals("ready", result)
        assertEquals(listOf(true, false), hints)
        assertTrue(withCastLatencyHint({ true }) { it })
        assertThrows(IOException::class.java) {
            withCastLatencyHint({ false }) { hint ->
                assertTrue(hint)
                throw IOException()
            }
        }
    }

    @Test
    fun aTvThatStatesNothingUsableGetsTheSmallestForm() {
        for (value in listOf(
            null, "", "On", 1080, "1080p60", "1920x1080", "1920x1080@", "1920 x 1080 @ 60", "1920x1080@60 ", "x1080@60",
            "99999x99999@999", "1280x720@30", "640x480@60", "1919x1080@60", "1920x1080@29",
        )) {
            assertEquals("$value", CastVideo.HD, castLimit(value))
        }
    }

    @Test
    fun theLimitComesFromTheTvsOwnEntryAndNeverFromAMissingOrFailedAnswer() {
        val asked = mutableListOf<String>()
        fun limit(answer: () -> List<JSONObject>) = Device(DeviceTransport { _, method, url, _ ->
            asked += "$method $url"
            DeviceReply(json("ITEMS" to JSONArray(answer())), "pin")
        }, Endpoint("192.0.2.50", 7345, "pin", "paired")).castLimit()
        fun video(value: String) = json("CNAME" to "google_video", "VALUE" to value)
        val others = listOf(json("CNAME" to "google_cast_id", "VALUE" to "1".repeat(32)))
        assertEquals(CastVideo.FULL_60, limit { others + video("1920x1080@60") })
        assertEquals(CastVideo.FULL_30, limit { others + video("1920x1080@30") })
        assertEquals(CastVideo.HD, limit { others })
        assertEquals(CastVideo.HD, limit { others + json("CNAME" to "google_video") })
        assertEquals(CastVideo.HD, limit { throw IOException() })
        assertEquals(setOf("GET /menu_native/dynamic/tv_settings/cast"), asked.toSet())
        assertEquals(5, asked.size)
    }

    @Test
    fun aStatedLimitAllowsOnlyFormsWithinIt() {
        assertEquals(CastVideo.FULL_60, castLimit("1920x1080@60"))
        assertEquals(CastVideo.FULL_60, castLimit("3840x2160@120"))
        assertEquals(CastVideo.FULL_30, castLimit("1920x1080@30"))
        assertEquals(CastVideo.FULL_30, castLimit("1920x1080@59"))
        assertEquals(CastVideo.HD, castLimit("1280x720@60"))
    }

    @Test
    fun phoneAndNetworkCanOnlyLowerTheLimit() {
        val any = { listOf(CastHardwareEncoder("both") { true }) }
        for (limit in CastVideo.entries) {
            assertEquals(limit, castVideo(limit, 0, any).video)
            assertEquals(limit, castVideo(limit, 100_000_000, any).video)
            assertEquals(CastVideo.HD, castVideo(limit, 1_000_000, any).video)
            assertEquals(CastEncoding(CastVideo.HD, null), castVideo(limit, 100_000_000) { emptyList() })
        }
        assertEquals(CastVideo.FULL_30, castVideo(CastVideo.FULL_60, 9_999_999, any).video)
        assertEquals(CastVideo.FULL_60, castVideo(CastVideo.FULL_60, 10_000_000, any).video)
    }

    @Test
    fun noHardwareProbeFor720pOrALimitedNetwork() {
        val fallback = CastEncoding(CastVideo.HD, null)
        assertEquals(fallback, castVideo(CastVideo.HD, 0) { throw AssertionError() })
        assertEquals(fallback, castVideo(CastVideo.FULL_60, 5_999_999) { throw AssertionError() })
        assertEquals(fallback, castVideo(CastVideo.FULL_60, 0) { error("No codec list") })
    }

    @Test
    fun theChosenHardwareEncoderMustAlsoHandleTheSlowerPictureRate() {
        val broken = CastHardwareEncoder("broken") { error("No capabilities") }
        val slower = CastHardwareEncoder("slower") { it == CastVideo.FULL_30 }
        val faster = CastHardwareEncoder("faster") { it == CastVideo.FULL_60 }
        val both = CastHardwareEncoder("both") { true }
        fun select(vararg candidates: CastHardwareEncoder) = castVideo(CastVideo.FULL_60, 0) { candidates.toList() }
        assertEquals(CastEncoding(CastVideo.HD, null), select(broken, faster))
        assertEquals(CastEncoding(CastVideo.FULL_30, "slower"), select(broken, faster, slower))
        assertEquals(CastEncoding(CastVideo.FULL_60, "both"), select(broken, slower, faster, both))
    }

    @Test
    fun aFailedFirstEncoderTriesTheDefaultOnceAndKeepsTheSmallerPicture() {
        for (failure in listOf(IOException(), IllegalStateException())) {
            val flow = CastFlow(CastVideo.FULL_60, 0)
            val attempts = mutableListOf<CastEncoding>()
            val opened = startCastEncoder(flow, "both", { true }) { name ->
                attempts.add(CastEncoding(flow.video, name))
                if (attempts.size == 1) throw failure
                flow.video
            }
            assertEquals(CastVideo.HD, opened)
            assertEquals(
                listOf(CastEncoding(CastVideo.FULL_60, "both"), CastEncoding(CastVideo.HD, null)),
                attempts,
            )
            repeat(240) { tick ->
                repeat(8) { flow.encoded(0) }
                flow.update((tick + 1) * 250_000_000L, null)
            }
            assertEquals(CastVideo.HD, flow.video)
            assertEquals(CastVideo.HD.rate, flow.rate)
        }
    }

    @Test
    fun startupStopsOnCancellationOrFailureAt720p() {
        fun attempts(video: CastVideo, active: Boolean, failure: Exception): Int {
            var count = 0
            val error = assertThrows(Exception::class.java) {
                startCastEncoder<Unit>(CastFlow(video, 0), null, { active }) {
                    count++
                    throw failure
                }
            }
            assertSame(failure, error)
            return count
        }
        assertEquals(1, attempts(CastVideo.HD, true, IOException()))
        assertEquals(1, attempts(CastVideo.FULL_60, false, IllegalStateException()))
        assertEquals(1, attempts(CastVideo.FULL_60, true, CancellationException()))
        assertEquals(2, attempts(CastVideo.FULL_30, true, IOException()))
    }

    @Test
    fun everyFormShowsAPageInTheSameLayoutAndFewerPicturesKeepItsSize() {
        for (video in CastVideo.entries) {
            assertEquals(1280, video.width * 160 / video.density)
            assertEquals(720, video.height * 160 / video.density)
        }
        assertEquals(CastVideo.FULL_30, CastVideo.FULL_60.slower)
        assertNull(CastVideo.FULL_30.slower)
        assertNull(CastVideo.HD.slower)
    }
}
