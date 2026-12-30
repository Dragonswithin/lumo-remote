/**
 * Checks Player v1 wire limits, operation binding and privacy on an in-memory transport.
 * Runs synchronously on the JVM with no devices or persistence. JUnit reports unexpected
 * requests, replies accepted outside the contract and lost device errors.
 */
package app.lumoremote

import java.io.IOException
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LibraryWireTest {
    private val visit = "01".repeat(16)
    private val ref = "ab".repeat(16)
    private val list = "cd".repeat(16)
    private val seq = 0xffff_ffffL
    private val ask = LibraryRequest(visit, seq, LibraryOp.ASK)
    private val root = ask.copy(op = LibraryOp.LIST, ref = "ROOT")
    private val search = ask.copy(op = LibraryOp.SEARCH, ref = ref, query = "Film")
    private val title = ask.copy(op = LibraryOp.TITLE, ref = ref)
    private val art = ask.copy(op = LibraryOp.ART, ref = ref)
    private val play = ask.copy(op = LibraryOp.PLAY, ref = ref, list = list)
    private val glyph = "\uD83C\uDFAC"
    private val path = "/lumo/player/library"

    private data class Call(val method: String, val path: String, val body: JSONObject?)

    private val calls = mutableListOf<Call>()
    private var reply = json()
    private var failure: Exception? = null
    private val tv = Device(
        DeviceTransport { _, method, path, body ->
            calls.add(Call(method, path, body))
            failure?.let { throw it }
            DeviceReply(json("ITEM" to reply), "")
        },
        Endpoint("tv.invalid", 7345),
    )

    private fun access(state: String = "READY") =
        json("VERSION" to 1, "STATE" to state, "VISIT" to visit, "NEXT" to seq)

    private fun result(state: String, vararg fields: Pair<String, Any?>) =
        json("VERSION" to 1, "STATE" to state, "SEQ" to seq, *fields)

    private fun row() = json(
        "REF" to ref,
        "KIND" to "film",
        "NAME" to "<b>Title</b>\u0000",
        "SUBTITLE" to "Film\n\u009f",
        "DURATION_MS" to 7_200_000,
        "RESUME_MS" to null,
        "FLAGS" to JSONArray(listOf("TITLE", "PLAY", "ART")),
    )

    private fun page(rows: JSONArray = JSONArray().put(row()), next: Any? = null) =
        result("PAGE", "ROWS" to rows, "LIST" to list, "NEXT_OFFSET" to next)

    private fun answer(request: LibraryRequest, item: JSONObject, poll: Boolean = false): LibraryReply {
        reply = item
        return tv.libraryExchange(request, poll)
    }

    private fun rejected(request: LibraryRequest, item: JSONObject) {
        assertThrows(IllegalArgumentException::class.java) { answer(request, item) }
    }

    @Test
    fun discoveryOnlyGetsTheCurrentAccessState() {
        reply = json("VERSION" to 1, "STATE" to "CLOSED")
        assertEquals(LibraryAccess(LibraryState.CLOSED, "", 0), tv.libraryAccess())
        reply = access("ALLOW_ON_TV").put("NEXT", 1)
        assertEquals(LibraryAccess(LibraryState.ALLOW_ON_TV, visit, 1), tv.libraryAccess())
        reply = access()
        assertEquals(LibraryAccess(LibraryState.READY, visit, seq), tv.libraryAccess())
        assertEquals(List(3) { Call("GET", path, null) }, calls)
    }

    @Test
    fun discoveryRejectsMalformedVisitSequenceOrDataBeforeConsent() {
        for (item in listOf(
            access("CLOSED"), access("PENDING"), access("ready"), access("ALLOW_ON_TV").put("ROWS", JSONArray()),
            access().put("VISIT", "ROOT"), access().put("VISIT", ref.uppercase()), access().put("VISIT", 0),
            access().put("NEXT", "1"), access().put("NEXT", 1.0), access().put("NEXT", 0),
            access().put("NEXT", seq + 1), access().put("VERSION", true), access().put("VERSION", "1"),
            access().apply { remove("NEXT") },
        )) {
            reply = item
            assertThrows(IllegalArgumentException::class.java) { tv.libraryAccess() }
        }
    }

    @Test
    fun anUnsupportedVersionAndARefusedRequestKeepDistinctFailures() {
        reply = json("VERSION" to 2)
        assertThrows(UnsupportedLibrary::class.java) { tv.libraryAccess() }
        assertThrows(UnsupportedLibrary::class.java) { tv.libraryExchange(art, true) }
        for (word in listOf("URI_NOT_FOUND", "REQUIRES_PAIRING", "BUSY", "FAILURE", "INVALID_PARAMETER")) {
            failure = RemoteException("", word)
            assertSame(failure, assertThrows(RemoteException::class.java) { tv.libraryAccess() })
            assertSame(failure, assertThrows(RemoteException::class.java) { tv.libraryExchange(ask, false) })
        }
    }

    private fun put(request: LibraryRequest, vararg fields: Pair<String, Any?>) {
        calls.clear()
        assertEquals(LibraryState.PENDING, answer(request, result("PENDING")))
        val call = calls.single()
        assertEquals("PUT", call.method)
        assertEquals(path, call.path)
        val expected = json("VERSION" to 1, "VISIT" to visit, "SEQ" to seq, "OP" to request.op.name, *fields)
        val body = checkNotNull(call.body)
        assertEquals(expected.length(), body.length())
        for (key in expected.keys()) assertEquals(expected.get(key), body.get(key))
        assertTrue(body.toString().toByteArray().size <= 4096)
    }

    @Test
    fun putOnlySendsFieldsForTheChosenOperation() {
        put(ask)
        put(root, "REF" to "ROOT", "OFFSET" to 0, "LIMIT" to 8)
        put(root.copy(ref = ref, offset = 5000, limit = 20), "REF" to ref, "OFFSET" to 5000, "LIMIT" to 20)
        val query = glyph.repeat(128)
        put(search.copy(limit = 1, query = query), "REF" to ref, "QUERY" to query, "OFFSET" to 0, "LIMIT" to 1)
        put(title, "REF" to ref)
        put(art, "REF" to ref)
        put(play, "REF" to ref, "LIST" to list, "MODE" to "START")
        put(play.copy(resume = true), "REF" to ref, "LIST" to list, "MODE" to "RESUME")
    }

    @Test
    fun aPollStillWorksWhenTheOriginalQueryHasBeenForgotten() {
        assertEquals(LibraryState.PENDING, answer(search.copy(query = ""), result("PENDING"), poll = true))
    }

    @Test
    fun malformedRequestsDoNotReachEitherTransportMethod() {
        val invalid = listOf(
            ask.copy(visit = ref.uppercase()), ask.copy(visit = "ROOT"), ask.copy(visit = visit + "&SEQ=1"),
            ask.copy(seq = 0), ask.copy(seq = seq + 1), root.copy(ref = ""), root.copy(ref = "root"),
            root.copy(offset = -1), root.copy(offset = 5001), search.copy(limit = 0), root.copy(limit = 21),
            search.copy(ref = "ROOT"), title.copy(ref = ref.dropLast(1)), art.copy(ref = "ROOT"),
            play.copy(list = "ROOT"), play.copy(list = list.uppercase()), play.copy(ref = "ROOT"),
        )
        for (request in invalid) {
            for (poll in listOf(false, true)) {
                assertThrows(IllegalArgumentException::class.java) { tv.libraryExchange(request, poll) }
            }
        }
        for (query in listOf("", " \t\n", "a\uD800", "\uDC00", glyph.repeat(129))) {
            assertFalse(validLibraryQuery(query))
            assertThrows(IllegalArgumentException::class.java) { tv.libraryExchange(search.copy(query = query), false) }
        }
        assertTrue(validLibraryQuery(glyph.repeat(128)))
        assertTrue(calls.isEmpty())
    }

    @Test
    fun aLostPlayIsPolledByVisitAndSequenceWithoutResendingItsPayload() {
        failure = IOException()
        assertThrows(IOException::class.java) { tv.libraryExchange(play, false) }
        failure = null
        assertEquals(LibraryState.PENDING, answer(play, result("PENDING"), poll = true))
        assertEquals(LibraryStarted("1.2.3"), answer(play, result("STARTED", "ID" to "1.2.3"), poll = true))
        assertEquals(listOf("PUT", "GET", "GET"), calls.map { it.method })
        assertEquals(List(2) { Call("GET", "$path?VISIT=$visit&SEQ=$seq", null) }, calls.drop(1))
        assertEquals(LibraryStarted(null), answer(play, result("STARTED", "ID" to null)))
        for (id in listOf("a.b.c", "1.2", "1.2.3.4", 1, "9".repeat(21) + ".2.3")) {
            rejected(play, result("STARTED", "ID" to id))
        }
        rejected(play, result("STARTED"))
    }

    @Test
    fun pendingAndTerminalStatesNeverContainRowsOrAcceptAnotherSequence() {
        assertEquals(LibraryState.READY, answer(ask, result("READY")))
        for (state in LibraryState.entries - LibraryState.READY) {
            assertEquals(state, answer(search, result(state.name), poll = true))
            rejected(search, result(state.name, "ROW" to row()))
        }
        for (bad in listOf(seq - 1, seq + 1, seq.toString(), seq.toDouble(), JSONObject.NULL)) {
            rejected(ask, result("READY").put("SEQ", bad))
        }
        rejected(root, result("READY"))
        rejected(root, result("UNKNOWN"))
        rejected(ask, page())
        rejected(search, result("STARTED", "ID" to null))
        rejected(title, result("ART", "JPEG" to "AQ=="))
        rejected(art, result("TITLE", "ROW" to row(), "ABOUT" to ""))
    }

    @Test
    fun liveItemChecksCanRefuseAnEarlierRowWithoutReturningAnyData() {
        for (request in listOf(root, search, title, art)) {
            for (poll in listOf(false, true)) {
                assertEquals(LibraryState.UNAVAILABLE, answer(request, result("UNAVAILABLE"), poll))
            }
            rejected(request, result("UNAVAILABLE", "ROW" to row()))
        }
    }

    @Test
    fun aMatchingPlayStateIsFinalButOnlyUnavailableIsFinalAsAnError() {
        for (refusal in LibraryPlayFailure.entries) {
            for (poll in listOf(false, true)) {
                calls.clear()
                assertEquals(refusal, answer(play, result(refusal.name), poll))
                assertEquals(if (poll) "GET" else "PUT", calls.single().method)
                calls.clear()
                failure = RemoteException("", refusal.name)
                if (refusal == LibraryPlayFailure.UNAVAILABLE) {
                    assertEquals(refusal, tv.libraryExchange(play, poll))
                } else {
                    assertSame(failure, assertThrows(RemoteException::class.java) { tv.libraryExchange(play, poll) })
                }
                assertEquals(if (poll) "GET" else "PUT", calls.single().method)
                assertSame(failure, assertThrows(RemoteException::class.java) { tv.libraryExchange(title, poll) })
                failure = null
            }
            rejected(play, result(refusal.name, "ROW" to row()))
            rejected(play, result(refusal.name).put("SEQ", seq - 1))
        }
        rejected(title, result("BUSY"))
    }

    private fun firstReadAfterBusy(session: LibraryVisit): LibraryJob {
        session.reset(LibraryAccess(LibraryState.READY, visit, seq))
        val film = LibraryRow(ref, "film", "Film", "", null, null, setOf("PLAY"))
        val page = LibraryPage(list, listOf(film), null)
        val sent = checkNotNull(session.begin(LibraryOp.PLAY, 10, listOf(LibraryLocation()), film, page))
        failure = RemoteException("", "BUSY")
        val error = assertThrows(RemoteException::class.java) { tv.libraryExchange(sent.request, sent.poll) }
        assertEquals("BUSY", error.result)
        failure = null
        val checking = session.checkBusy(sent)
        assertFalse(checking.lost)
        assertEquals(sent.destination, checking.destination)
        assertEquals(250L, checking.waitMs(10))
        return session.poll(checking)
    }

    @Test
    fun busyErrorThenStaleConfirmsNothingStartedWithOneReadAndNoSecondPlay() {
        val poll = firstReadAfterBusy(LibraryVisit())
        val outcome = poll.outcome(answer(poll.request, result("STALE"), poll.poll))
        assertEquals(LibraryPlayFailure.BUSY, outcome)
        assertFalse(poll.unresolvedAfterLoss(outcome))
        assertEquals(listOf("PUT", "GET"), calls.map { it.method })
        assertEquals(Call("GET", "$path?VISIT=$visit&SEQ=$seq", null), calls.last())
    }

    @Test
    fun busyErrorThenPendingAndStartedUsesOnePlayWithoutShowingARefusal() {
        val session = LibraryVisit()
        val first = firstReadAfterBusy(session)
        assertEquals(LibraryState.PENDING, first.outcome(answer(first.request, result("PENDING"), first.poll)))
        assertEquals(250L, first.waitMs(260))
        val second = session.poll(first)
        assertEquals(LibraryState.STALE, second.outcome(LibraryState.STALE))
        val started = result("STARTED", "ID" to "1.2.3")
        assertEquals(LibraryStarted("1.2.3"), second.outcome(answer(second.request, started, second.poll)))
        assertEquals(listOf("PUT", "GET", "GET"), calls.map { it.method })
        assertEquals(List(2) { Call("GET", "$path?VISIT=$visit&SEQ=$seq", null) }, calls.drop(1))
    }

    @Test
    fun aPageMayBeShortAndRowsAreLiteralWithControlCharactersRemoved() {
        val expected = LibraryRow(
            ref, "film", "<b>Title</b>", "Film", 7_200_000, null, setOf("TITLE", "PLAY", "ART"),
        )
        assertEquals(LibraryPage(list, listOf(expected), 1), answer(root, page(next = 1)))
        assertEquals(LibraryPage(list, listOf(expected), null), answer(search, page(), poll = true))
        assertEquals(LibraryPage(list, emptyList(), null), answer(root, page(JSONArray())))
        val last = answer(search.copy(offset = 4999), page(next = 5000)) as LibraryPage
        assertEquals(5000, last.nextOffset)
    }

    @Test
    fun invalidPageShapesAndNonAdvancingOffsetsAreRefused() {
        for (next in listOf(-1, 0, 5, 5001, 6.0, "6", false, Long.MAX_VALUE)) {
            rejected(root.copy(offset = 5), page(next = next))
        }
        rejected(root, page().apply { remove("NEXT_OFFSET") })
        rejected(root, page().put("LIST", "ROOT"))
        rejected(root, page().put("ROWS", row()))
        rejected(root, page(JSONArray().put(JSONObject.NULL)))
        rejected(search.copy(limit = 1), page(JSONArray().put(row()).put(row().put("REF", visit))))
    }

    @Test
    fun allKindsAndFlagsAcceptUnsignedLongTimesOrExplicitNull() {
        val kinds = listOf(
            "source", "shelf", "folder", "show", "season", "film", "episode",
            "artist", "album", "song", "book", "chapter", "photo", "video",
        )
        val flags = listOf("LIST", "SEARCH", "TITLE", "ART", "PLAY", "RESUME")
        for (kind in kinds) {
            val row = row().put("KIND", kind).put("FLAGS", JSONArray(flags))
                .put("DURATION_MS", JSONObject.NULL).put("RESUME_MS", Long.MAX_VALUE)
            val value = (answer(root, page(JSONArray().put(row))) as LibraryPage).rows.single()
            assertEquals(kind, value.kind)
            assertEquals(flags.toSet(), value.flags)
            assertNull(value.durationMs)
            assertEquals(Long.MAX_VALUE, value.resumeMs)
        }
    }

    @Test
    fun malformedRowsDoNotProducePartialLists() {
        for ((key, value) in listOf(
            "REF" to "ROOT", "REF" to ref.uppercase(), "KIND" to "movie", "NAME" to glyph.repeat(97),
            "NAME" to 1, "SUBTITLE" to "a\uD800", "SUBTITLE" to "x".repeat(97), "FLAGS" to "PLAY",
            "FLAGS" to JSONArray(listOf("PLAY", 1)), "FLAGS" to JSONArray(listOf("PLAY", "UNKNOWN")),
            "FLAGS" to JSONArray(listOf("PLAY", "PLAY")), "DURATION_MS" to -1, "DURATION_MS" to "10",
            "RESUME_MS" to 0.5, "RESUME_MS" to true, "PATH" to "extra",
        )) {
            rejected(root, page(JSONArray().put(row().put("REF", visit)).put(row().put(key, value))))
        }
        rejected(root, page(JSONArray().put(row().apply { remove("DURATION_MS") })))
    }

    @Test
    fun titleChecksItemAndCountsScalarsInsteadOfUtf16Units() {
        val name = glyph.repeat(96)
        val about = glyph.repeat(511)
        val item = row().put("NAME", name).put("SUBTITLE", name)
        val details = answer(title, result("TITLE", "ROW" to item, "ABOUT" to "$about\t")) as LibraryTitle
        assertEquals(name, details.row.name)
        assertEquals(name, details.row.subtitle)
        assertEquals(about, details.about)
        rejected(title, result("TITLE", "ROW" to row().put("REF", visit), "ABOUT" to ""))
        for (bad in listOf(glyph.repeat(513), "\uDC00", 1, JSONObject.NULL)) {
            rejected(title, result("TITLE", "ROW" to row(), "ABOUT" to bad))
        }
    }

    @Test
    fun artRequiresBoundedCanonicalPaddedBase64() {
        fun encoded(size: Int) = Base64.getEncoder().encodeToString(ByteArray(size))
        for (size in listOf(1, 2, 3, 24 * 1024)) {
            val value = answer(art, result("ART", "JPEG" to encoded(size))) as LibraryArt
            assertArrayEquals(ByteArray(size), value.jpeg)
        }
        for (bad in listOf("", "AA", "AAA", "AA==\n", "AB==", "%%==", 42, encoded(24 * 1024 + 1))) {
            rejected(art, result("ART", "JPEG" to bad))
        }
    }
}
