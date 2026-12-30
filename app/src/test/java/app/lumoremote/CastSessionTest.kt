/**
 * Exercises authenticated Cast control exchanges, launch ownership, picture limits, Stop confirmation and bounded
 * framing on the JVM. No network, storage or real receiver. JUnit reports routing or protocol regressions.
 */
package app.lumoremote

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CastSessionTest {
    private val id = "1234567890abcdef1234567890abcdef"
    private val host = "192.168.2.9"
    private val receiver = CastReceiver(host, id)
    private val sent = mutableListOf<CastMessage>()
    private var active = ""
    private val commands get() = sent.map { it.jsonBody().getString("type") }
    private val requestId get() = sent.last().jsonBody().getInt("requestId")

    private fun wallpaperSession(current: JSONObject? = null, launch: JSONObject? = null) =
        CastSession({ sent.add(it) }) {
            val app = when (commands.last()) {
                "GET_STATUS" -> current
                "LAUNCH" -> launch ?: json("appId" to "CC1AD845", "sessionId" to "empty")
                "STOP" -> null
                else -> error("Unexpected request")
            }
            val state = if (app == null) JSONObject() else json("applications" to JSONArray().put(app))
            event("receiver", json("type" to "RECEIVER_STATUS", "requestId" to requestId, "status" to state))
        }

    @Test
    fun wallpaperReleasesOnlyTheNewEmptySessionWithoutSendingMedia() {
        val session = wallpaperSession()
        session.wallpaper()
        session.stop()
        assertEquals(listOf("CONNECT", "GET_STATUS", "LAUNCH", "STOP"), commands)
        assertEquals("CC1AD845", sent[2].jsonBody().string("appId"))
        assertEquals("empty", sent.last().jsonBody().string("sessionId"))
        assertTrue(sent.all { it.destination == PLATFORM_RECEIVER })
    }

    @Test
    fun existingWallpaperAndBusyCastSessionsAreLeftAlone() {
        wallpaperSession(json("appId" to CAST_BACKDROP)).wallpaper()
        assertEquals(listOf("CONNECT", "GET_STATUS"), commands)
        for (app in listOf("CC1AD845", CAST_MIRROR, "another", "")) {
            sent.clear()
            val session = wallpaperSession(json("appId" to app, "sessionId" to "theirs"))
            assertThrows(IllegalStateException::class.java) { session.wallpaper() }
            session.stop()
            assertEquals(listOf("CONNECT", "GET_STATUS"), commands)
        }
    }

    @Test
    fun unrecognizedLaunchRepliesCannotStopAnySession() {
        for (app in listOf(json("appId" to CAST_MIRROR, "sessionId" to "foreign"), json("appId" to "CC1AD845"))) {
            sent.clear()
            val session = wallpaperSession(launch = app)
            assertThrows(RuntimeException::class.java) { session.wallpaper() }
            session.stop()
            assertEquals(listOf("CONNECT", "GET_STATUS", "LAUNCH"), commands)
        }
    }

    @Test
    fun onlyPairedHostWithMatchingVideoIdAndPortCanReceive() {
        assertTrue(receiver.matches(listOf(host), 8009, id.uppercase(), "5"))
        assertTrue(receiver.matches(listOf(host), 8009, "12345678-90ab-cdef-1234-567890abcdef", "1"))
        assertFalse(receiver.matches(listOf(host), 8009, "a".repeat(32), "1"))
        assertFalse(receiver.matches(listOf(host), 8009, id, "4"))
        assertFalse(receiver.matches(listOf(host), 8009, id, "-1"))
        assertFalse(receiver.matches(listOf(host), 8009, id, ""))
        assertFalse(receiver.matches(listOf(host), 7345, id, "1"))
        assertFalse(receiver.matches(listOf("192.168.2.8"), 8009, id, "1"))
        assertNull(castId("0".repeat(32)))
        assertNull(castId("not an id"))
        assertThrows(IllegalArgumentException::class.java) { CastReceiver("example.org", id) }
        assertThrows(IllegalArgumentException::class.java) { CastReceiver("8.8.8.8", id) }
    }

    @Test
    fun messagesRoundTripAndTruncatedOrOversizedInputIsRejected() {
        val message = CastMessage("from", "to", "tp.deviceauth", ByteArray(300) { it.toByte() }, true)
        val bytes = ByteArrayOutputStream().also { message.write(DataOutputStream(it)) }.toByteArray()
        val decoded = read(bytes)
        assertEquals(message.source, decoded.source)
        assertEquals(message.destination, decoded.destination)
        assertEquals(message.namespace, decoded.namespace)
        assertTrue(decoded.binary)
        assertArrayEquals(message.payload, decoded.payload)
        assertThrows(EOFException::class.java) { read(bytes.copyOf(bytes.size - 1)) }
        assertThrows(IllegalArgumentException::class.java) { read(byteArrayOf(0, 1, 0, 1)) }
        assertThrows(IllegalArgumentException::class.java) { read(byteArrayOf(-1, -1, -1, -1)) }
        for (bad in listOf(byteArrayOf(8, 0, 8, 1), byteArrayOf(10, 127), ByteArray(12) { -1 })) {
            assertThrows(IllegalArgumentException::class.java) { CastFields(bad) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            CastFields(castProto { bytes(1, byteArrayOf(1)); bytes(1, byteArrayOf(2)) }).bytes(1)
        }
    }

    @Test
    fun explicitLaunchNegotiatesVideoOnlyWithItsOwnTransportAndStopsItsOwnSessionOnce() {
        val session = session()
        val destination = session.start { assertEquals(listOf("CONNECT", "GET_STATUS"), commands) }
        assertEquals(42001, destination.port)
        assertEquals(88, destination.receiver)
        assertEquals(listOf("CONNECT", "GET_STATUS", "LAUNCH", "CONNECT", "OFFER"), commands)
        assertEquals("transport", sent.last().destination)
        val streams = sent.last().jsonBody().getJSONObject("offer").rows("supportedStreams")
        val stream = streams.single { it.string("type") == "video_source" }
        val sound = streams.single { it.string("type") == "audio_source" }
        assertEquals("opus", sound.getString("codecName"))
        assertNotEquals(stream.getString("aesKey"), sound.getString("aesKey"))
        assertNotEquals(stream.getInt("ssrc"), sound.getInt("ssrc"))
        assertNull(destination.soundReceiver)
        assertEquals("h264", stream.getString("codecName"))
        assertEquals(32, stream.getString("aesKey").length)
        assertEquals(32, stream.getString("aesIvMask").length)
        assertNotEquals(CastStream().offer().string("aesKey"), stream.string("aesKey"))
        assertEquals(CAST_MIRROR, sent[2].jsonBody().getString("appId"))
        assertTrue(sent.none { it.payload.decodeToString().contains("://") })
        session.handle(event("tp.heartbeat", json("type" to "PING")))
        assertEquals("PONG", commands.last())
        session.stop()
        session.stop()
        assertEquals(1, commands.count { it == "STOP" })
        assertEquals("ours", sent[commands.indexOf("STOP")].jsonBody().string("sessionId"))
    }

    @Test
    fun onlyTheCorrelatedLaunchReplyCanEstablishOwnership() {
        for (broadcast in listOf(false, true)) {
            active = ""
            sent.clear()
            val owners = mutableListOf<String>()
            val foreign = JSONArray().put(mirror("theirs"))
            val ours = JSONArray().put(mirror("ours"))
            var replies = 0
            val session = session(launchStatus = { request ->
                assertNotEquals(2, request)
                when (replies++) {
                    0 -> status(2, foreign, destination = "*")
                    1 -> status(request, foreign, destination = "another-sender")
                    2 -> status(request, foreign, source = "another-receiver")
                    else -> status(request, ours, if (broadcast) "*" else sent.first().source)
                }
            })
            session.start(onLaunched = {
                assertEquals(listOf("CONNECT", "GET_STATUS", "LAUNCH"), commands)
                owners.add(it)
            }) {}
            assertEquals(listOf("ours"), owners)
            session.stop()
            assertEquals("ours", sent[commands.indexOf("STOP")].jsonBody().string("sessionId"))
        }
    }

    @Test
    fun anAmbiguousLaunchOrInvalidSessionIdDoesNotAcquireAnySession() {
        val invalid = listOf(
            JSONArray(),
            JSONArray().put(mirror("another").put("appId", "foreign")),
            JSONArray().put(json("appId" to CAST_MIRROR, "transportId" to "transport")),
            JSONArray().put(mirror("ours")).put(mirror("another")),
            JSONArray().put(mirror("ours")).put("malformed"),
            JSONArray().put(mirror(42)),
            JSONArray().put(mirror(" ")),
            JSONArray().put(mirror("unsafe\nname")),
            JSONArray().put(mirror("*")),
            JSONArray().put(mirror(PLATFORM_RECEIVER)),
            JSONArray().put(mirror("a".repeat(129))),
        )
        for (apps in invalid) {
            active = ""
            sent.clear()
            val session = session(launchStatus = { status(it, apps, destination = "*") })
            assertThrows(RuntimeException::class.java) {
                session.start(onLaunched = { fail("Acquired a session from $apps") }) {}
            }
            session.stop()
            assertEquals(listOf("CONNECT", "GET_STATUS", "LAUNCH"), commands)
        }
    }

    @Test
    fun anOwnershipCallbackFailureStillAllowsStopBeforeSendingAnyOffer() {
        val session = session()
        val failure = IllegalStateException("Failed to retain ownership")
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            session.start(onLaunched = {
                assertEquals("ours", it)
                throw failure
            }) {}
        })
        session.stop()
        assertEquals(listOf("CONNECT", "GET_STATUS", "LAUNCH", "STOP", "GET_STATUS"), commands)
        assertEquals("ours", sent[commands.indexOf("STOP")].jsonBody().string("sessionId"))
    }

    @Test
    fun confirmedStopRequiresFreshStatusAndLeavesAReplacementAlone() {
        checkStop(JSONArray(), confirmed = true, broadcast = false)
        checkStop(JSONArray().put(mirror("replacement")), confirmed = true, broadcast = true)
    }

    @Test
    fun anIdleStopReplyCannotHideTheOriginalSessionOrMalformedConfirmation() {
        checkStop(JSONArray().put(mirror("ours")), confirmed = false, broadcast = true)
        checkStop(JSONArray().put(mirror("replacement")).put(mirror("ours")), confirmed = false, broadcast = false)
        checkStop(JSONArray().put("malformed"), confirmed = false, broadcast = false)
        checkStop("malformed", confirmed = false, broadcast = true)
    }

    private fun checkStop(apps: Any, confirmed: Boolean, broadcast: Boolean) {
        active = ""
        sent.clear()
        var replies = 0
        val session = session(stopStatus = { request ->
            when (replies++) {
                0 -> status(4, JSONArray(), destination = "*")
                1 -> event("tp.connection", json("type" to "CLOSE"), source = "transport")
                2 -> status(request, JSONArray(), destination = "another-sender")
                else -> status(request, apps, if (broadcast) "*" else sent.first().source)
            }
        })
        session.start {}
        if (confirmed) session.stop()
        else assertThrows(RuntimeException::class.java) { session.stop() }
        session.stop()
        assertEquals(4, replies)
        assertEquals(listOf("CONNECT", "GET_STATUS", "LAUNCH", "CONNECT", "OFFER", "STOP", "GET_STATUS"), commands)
        val stop = sent[5].jsonBody()
        assertEquals("ours", stop.string("sessionId"))
        assertEquals(4, stop.getInt("requestId"))
        assertTrue(sent.takeLast(2).all { it.namespace == "receiver" && it.destination == PLATFORM_RECEIVER })
        val previous = sent.dropLast(1).mapNotNull { it.jsonBody().opt("requestId") }
        assertFalse(requestId in previous)
    }

    @Test
    fun recoveryStopsOnlyTheSavedMirrorAndConfirmsOnTheNewConnection() {
        for (current in listOf("", "replacement", "ours")) {
            active = current
            sent.clear()
            val session = session(stopStatus = { status(it, JSONArray(), destination = "*") })
            session.recoverStop("ours")
            session.stop()
            if (current == "ours") {
                assertEquals(listOf("CONNECT", "GET_STATUS", "STOP", "GET_STATUS"), commands)
                assertEquals("ours", sent[2].jsonBody().string("sessionId"))
                assertNotEquals(sent[1].jsonBody().getInt("requestId"), requestId)
            } else assertEquals(listOf("CONNECT", "GET_STATUS"), commands)
        }
    }

    @Test
    fun theCallerCanRestrictLaunchToIdleScreens() {
        for (app in listOf(CAST_BACKDROP, "EurekaIdleScreen", "another")) {
            sent.clear()
            val session = CastSession({ sent.add(it) }) {
                status(requestId, JSONArray().put(json("appId" to app)))
            }
            val cancelled = IllegalStateException("Do not launch")
            assertSame(cancelled, assertThrows(IllegalStateException::class.java) {
                session.start { idle ->
                    assertEquals(app != "another", idle)
                    throw cancelled
                }
            })
            assertEquals(listOf("CONNECT", "GET_STATUS"), commands)
        }
    }

    @Test
    fun singleAppShareOffersOnlyVideoAndRejectsAnUnrequestedSoundTrack() {
        for (profile in CastVideo.entries) {
            active = ""
            sent.clear()
            val destination = session().start(withSound = false, video = profile) {}
            val streams = sent.last().jsonBody().getJSONObject("offer").rows("supportedStreams")
            assertEquals("video_source", streams.single().string("type"))
            assertEquals(profile, destination.video)
            assertEquals(profile != CastVideo.HD, destination.canScaleDown)
            assertNull(destination.soundReceiver)
            assertEquals(88, destination.receiver)
        }
        active = ""
        sent.clear()
        assertThrows(IllegalArgumentException::class.java) { session("reversed").start(withSound = false) {} }
    }

    @Test
    fun declinedFullHdRetriesOnceInTheSameSessionAndKeepsTheSoundChoice() {
        for (audio in listOf(true, false)) {
            sent.clear()
            active = ""
            val session = session("declined")
            val result = session.start(audio, CastVideo.FULL_60) {}
            assertEquals(CastVideo.HD, result.video)
            assertFalse(result.canScaleDown)
            session.stop()
            val offers = sent.map { it.jsonBody() }.filter { it.string("type") == "OFFER" }
            assertEquals(listOf(3, 5), offers.map { it.getInt("seqNum") })
            assertEquals(listOf(listOf(1080, 720), listOf(720)), offers.map {
                val streams = it.getJSONObject("offer").rows("supportedStreams")
                assertEquals(if (audio) 2 else 1, streams.size)
                streams.first().rows("resolutions").map { size -> size.getInt("height") }
            })
            assertEquals(1, commands.count { it == "LAUNCH" })
            assertEquals(1, commands.count { it == "STOP" })
        }
    }

    @Test
    fun aDeclinedHdOfferEndsNegotiationAndAnInvalidAnswerNeverRetries() {
        for (profile in CastVideo.entries) {
            for (failure in listOf("declinedTwice", "port", "index", "invalidId", "fraction", "stringPort")) {
                sent.clear()
                active = ""
                assertThrows(IllegalArgumentException::class.java) { session(failure).start(video = profile) {} }
                val retry = profile != CastVideo.HD && failure == "declinedTwice"
                assertEquals(if (retry) 2 else 1, commands.count { it == "OFFER" })
            }
        }
    }

    @Test
    fun offerNamesTheChosenFormAndDefaultsToTheSmallest() {
        val hd = listOf(1280 to 720)
        val full = listOf(1920 to 1080, 1280 to 720)
        fun offered(start: CastSession.() -> Unit): List<Any?> {
            active = ""
            sent.clear()
            session().start()
            val streams = sent.last().jsonBody().getJSONObject("offer").rows("supportedStreams")
            val video = streams.single { it.string("type") == "video_source" }
            val sizes = video.rows("resolutions").map { it.getInt("width") to it.getInt("height") }
            assertEquals("baseline", video.string("profile"))
            return listOf(sizes, video.get("maxFrameRate"), video.getInt("maxBitRate"), video.string("level"))
        }
        assertEquals(listOf(hd, "30", 3_000_000, "3.1"), offered { start {} })
        assertEquals(listOf(full, "30", 6_000_000, "4"), offered { start(video = CastVideo.FULL_30) {} })
        assertEquals(listOf(full, "60", 10_000_000, "4.2"), offered { start(video = CastVideo.FULL_60) {} })
    }

    @Test
    fun theReceiverMinimumCanRuleOutALiveSwitchToHd() {
        fun allows(constraints: Any): Boolean {
            active = ""
            sent.clear()
            val result = session(constraints = constraints).start(video = CastVideo.FULL_30) {}
            assertEquals(CastVideo.FULL_30, result.video)
            return result.canScaleDown
        }
        fun minimum(size: Any?) = json("video" to json("minResolution" to size))
        fun size(width: Any, height: Any) = json("width" to width, "height" to height)
        assertTrue(allows(json("video" to JSONObject())))
        assertTrue(allows(minimum(size(1280, 720))))
        assertTrue(allows(minimum(size(320, 180))))
        for (bad in listOf(
            size(1281, 720), size(1280, 721), size(0, 720), size(1280, -1), size("320", 180),
            size(320, 180.5), json("width" to 320), "1280x720", null,
        )) assertFalse("Minimum $bad", allows(minimum(bad)))
        assertFalse(allows(json("video" to "malformed")))
        assertFalse(allows(JSONObject.NULL))
    }

    @Test
    fun receiverCanChooseBothStreamsInEitherOrderButCannotAliasThem() {
        val destination = session("reversed").start {}
        assertEquals(88, destination.receiver)
        assertEquals(99, destination.soundReceiver)
        for (invalid in listOf("duplicate", "collision")) {
            active = ""
            sent.clear()
            assertThrows(IllegalArgumentException::class.java) { session(invalid).start {} }
        }
    }

    @Test
    fun statusCheckLeavesBothIdleAndBusyReceiversAlone() {
        for (running in listOf(false, true)) {
            active = if (running) "another" else ""
            sent.clear()
            val session = session()
            assertEquals(running, session.mirrorRunning())
            session.stop()
            assertEquals(listOf("CONNECT", "GET_STATUS"), commands)
        }
    }

    @Test
    fun statusCheckNeverLaunchesAfterAnUnexpectedReply() {
        val session = CastSession({ sent.add(it) }) {
            event("receiver", json("type" to "INVALID_REQUEST", "requestId" to requestId))
        }
        assertThrows(IllegalArgumentException::class.java) { session.mirrorRunning() }
        session.stop()
        assertEquals(listOf("CONNECT", "GET_STATUS"), commands)
    }

    @Test
    fun stopsBeforeLaunchIfRemoteChangesOrAnotherMirrorIsAlreadyActive() {
        val session = session()
        assertThrows(IllegalStateException::class.java) { session.start { error("changed") } }
        assertFalse("LAUNCH" in commands)
        sent.clear()
        active = "already running"
        assertThrows(IllegalStateException::class.java) { session.start { fail() } }
        session.stop()
        assertFalse("LAUNCH" in commands || "STOP" in commands)
    }

    @Test
    fun neverStopsAnotherSendersSession() {
        val session = session()
        session.start {}
        active = "replacement"
        assertThrows(IllegalStateException::class.java) { session.handle(status(0)) }
        session.stop()
        assertFalse("STOP" in commands)
    }

    @Test
    fun wrongSourceSequenceOrPortCannotRedirectVideo() {
        for (wrong in listOf("source", "sequence", "port", "index", "receiver")) {
            sent.clear()
            active = ""
            assertThrows(RuntimeException::class.java) { session(wrong).start {} }
        }
    }

    private fun session(
        wrong: String = "",
        launchStatus: ((Int) -> CastMessage)? = null,
        stopStatus: ((Int) -> CastMessage)? = null,
        constraints: Any? = null,
    ) = CastSession({ sent.add(it) }) {
        when (commands.last()) {
            "GET_STATUS" -> {
                if ("STOP" !in commands) status(requestId)
                else stopStatus?.invoke(requestId) ?: status(requestId, JSONArray())
            }
            "LAUNCH" -> {
                active = "ours"
                launchStatus?.invoke(requestId) ?: status(requestId)
            }
            "OFFER" -> {
                val request = sent.last().jsonBody().getInt("seqNum")
                val declined = wrong == "declinedTwice" || wrong == "declined" && request == 3
                val answer = json(
                    "udpPort" to if (wrong == "port") 443 else 42001,
                    "ssrcs" to JSONArray().put(if (wrong == "receiver") 0 else 88),
                    "sendIndexes" to JSONArray().put(if (wrong == "index") 1 else 0),
                )
                if (constraints != null) answer.put("constraints", constraints)
                if (wrong == "invalidId") answer.put("ssrcs", JSONArray().put(10.5))
                if (wrong == "fraction") answer.put("sendIndexes", JSONArray().put(0.5))
                if (wrong == "stringPort") answer.put("udpPort", "42001")
                if (wrong in listOf("reversed", "collision", "duplicate")) {
                    answer.put("sendIndexes", JSONArray().put(if (wrong == "duplicate") 0 else 1).put(0))
                    answer.put("ssrcs", JSONArray().put(if (wrong == "collision") 88 else 99).put(88))
                }
                event(
                    "webrtc",
                    json(
                        "type" to "ANSWER",
                        "seqNum" to if (wrong == "sequence") 99 else request,
                        "result" to if (declined) "error" else "ok",
                        "answer" to answer,
                    ),
                    if (wrong == "source") "other" else "transport",
                )
            }
            else -> error("Unexpected request")
        }
    }

    private fun mirror(session: Any) =
        json("appId" to CAST_MIRROR, "sessionId" to session, "transportId" to "transport")

    private fun status(
        request: Int,
        apps: Any = if (active.isEmpty()) JSONArray() else JSONArray().put(mirror(active)),
        destination: String = sent.first().source,
        source: String = PLATFORM_RECEIVER,
    ) = event(
        "receiver",
        json("type" to "RECEIVER_STATUS", "requestId" to request, "status" to json("applications" to apps)),
        source,
        destination,
    )

    private fun event(
        namespace: String,
        json: JSONObject,
        source: String = PLATFORM_RECEIVER,
        destination: String = sent.first().source,
    ) = CastMessage(source, destination, namespace, json.toString().toByteArray())

    private fun read(input: ByteArray) = CastMessage.read(DataInputStream(input.inputStream()))

    private fun CastMessage.jsonBody() = JSONObject(payload.decodeToString())
}
