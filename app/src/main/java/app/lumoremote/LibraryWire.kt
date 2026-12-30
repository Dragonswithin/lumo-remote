/**
 * Owns Player library v1 request and reply formats. Each worker call makes one blocking exchange
 * with the paired TV. A poll uses only the visit and sequence, never replaying an operation. Nothing
 * is logged or persisted. Unsupported versions, malformed fields and transport failures reach the caller.
 */
package app.lumoremote

import java.util.Base64
import org.json.JSONObject

internal class UnsupportedLibrary : Exception()

internal enum class LibraryOp { ASK, LIST, SEARCH, TITLE, ART, PLAY }

internal data class LibraryAccess(val state: LibraryState, val visit: String = "", val next: Long = 0)

internal data class LibraryRequest(
    val visit: String,
    val seq: Long,
    val op: LibraryOp,
    val ref: String = "",
    val offset: Int = 0,
    val limit: Int = 8,
    val query: String = "",
    val list: String = "",
    val resume: Boolean = false,
)

internal data class LibraryRow(
    val ref: String,
    val kind: String,
    val name: String,
    val subtitle: String,
    val durationMs: Long?,
    val resumeMs: Long?,
    val flags: Set<String>,
)

internal sealed interface LibraryReply
internal enum class LibraryPlayFailure : LibraryReply { BUSY, UNAVAILABLE }
internal enum class LibraryState : LibraryReply { CLOSED, ALLOW_ON_TV, READY, PENDING, UNAVAILABLE, STALE }
internal data class LibraryPage(val list: String, val rows: List<LibraryRow>, val nextOffset: Int?) : LibraryReply
internal data class LibraryTitle(val row: LibraryRow, val about: String) : LibraryReply
internal data class LibraryArt(val jpeg: ByteArray) : LibraryReply
internal data class LibraryStarted(val id: String?) : LibraryReply

private const val MAX_SEQ = 0xffff_ffffL
internal const val LIBRARY_MAX_OFFSET = 5_000
private const val MAX_ART_BYTES = 24 * 1024
private val token = Regex("[0-9a-f]{32}")
private val kinds = setOf(
    "source", "shelf", "folder", "show", "season", "film", "episode",
    "artist", "album", "song", "book", "chapter", "photo", "video",
)
private val flags = setOf("LIST", "SEARCH", "TITLE", "ART", "PLAY", "RESUME")

private fun String.withinScalars(limit: Int) =
    length <= limit * 2 && codePointCount(0, length) <= limit && codePoints().noneMatch { it in 0xd800..0xdfff }

internal fun validLibraryQuery(query: String) = query.withinScalars(128) && query.isNotBlank()

private fun LibraryRequest.validate(poll: Boolean) {
    require(token.matches(visit) && seq in 1..MAX_SEQ)
    if (op != LibraryOp.ASK) require(op == LibraryOp.LIST && ref == "ROOT" || token.matches(ref))
    if (op == LibraryOp.LIST || op == LibraryOp.SEARCH) require(offset in 0..LIBRARY_MAX_OFFSET && limit in 1..20)
    if (op == LibraryOp.SEARCH && !poll) require(validLibraryQuery(query))
    if (op == LibraryOp.PLAY) require(token.matches(list))
}

private fun LibraryRequest.body(): JSONObject {
    val body = json("VERSION" to 1, "VISIT" to visit, "SEQ" to seq, "OP" to op.name)
    if (op != LibraryOp.ASK) body.put("REF", ref)
    if (op == LibraryOp.LIST || op == LibraryOp.SEARCH) body.put("OFFSET", offset).put("LIMIT", limit)
    if (op == LibraryOp.SEARCH) body.put("QUERY", query)
    if (op == LibraryOp.PLAY) body.put("LIST", list).put("MODE", if (resume) "RESUME" else "START")
    require(body.toString().toByteArray().size <= LIBRARY_REQUEST_BYTES)
    return body
}

// Avoid org.json coercions and exception messages that can include private values.
private fun JSONObject.text(key: String) = requireNotNull(opt(key) as? String)

private fun JSONObject.handle(key: String) = text(key).also { require(token.matches(it)) }

private fun JSONObject.displayText(key: String, limit: Int): String {
    val value = text(key)
    require(value.withinScalars(limit))
    return value.filterNot(Char::isISOControl)
}

private fun JSONObject.unsigned(key: String): Long {
    val value = opt(key)
    require(value is Int || value is Long)
    return (value as Number).toLong().also { require(it >= 0) }
}

private fun JSONObject.nullableUnsigned(key: String) = if (opt(key) === JSONObject.NULL) null else unsigned(key)

private fun JSONObject.libraryItem(): JSONObject {
    val item = requireNotNull(optJSONObject("ITEM"))
    if (item.unsigned("VERSION") != 1L) throw UnsupportedLibrary()
    return item
}

internal fun Device.libraryAccess(): LibraryAccess {
    val item = get(LIBRARY_PATH).libraryItem()
    val state = when (item.text("STATE")) {
        "CLOSED" -> {
            require(item.length() == 2)
            return LibraryAccess(LibraryState.CLOSED)
        }
        "ALLOW_ON_TV" -> LibraryState.ALLOW_ON_TV
        "READY" -> LibraryState.READY
        else -> throw IllegalArgumentException()
    }
    val next = item.unsigned("NEXT")
    require(item.length() == 4 && next in 1..MAX_SEQ)
    return LibraryAccess(state, item.handle("VISIT"), next)
}

private fun JSONObject.row(): LibraryRow {
    require(length() == 7)
    val kind = text("KIND")
    require(kind in kinds)
    val actions = requireNotNull(optJSONArray("FLAGS"))
    require(actions.length() <= flags.size)
    val supported = mutableSetOf<String>()
    for (i in 0 until actions.length()) {
        val flag = actions.opt(i)
        require(flag is String && flag in flags && supported.add(flag))
    }
    return LibraryRow(
        handle("REF"), kind, displayText("NAME", 96), displayText("SUBTITLE", 96),
        nullableUnsigned("DURATION_MS"), nullableUnsigned("RESUME_MS"), supported,
    )
}

private fun JSONObject.page(request: LibraryRequest): LibraryPage {
    require(length() == 6 && (request.op == LibraryOp.LIST || request.op == LibraryOp.SEARCH))
    val rows = requireNotNull(optJSONArray("ROWS"))
    require(rows.length() <= request.limit)
    val next = nullableUnsigned("NEXT_OFFSET")
    if (next != null) require(next > request.offset && next <= LIBRARY_MAX_OFFSET)
    return LibraryPage(
        handle("LIST"),
        List(rows.length()) { requireNotNull(rows.optJSONObject(it)).row() },
        next?.toInt(),
    )
}

private fun JSONObject.art(): LibraryArt {
    val encoded = text("JPEG")
    require(encoded.length in 4..(MAX_ART_BYTES / 3 * 4) && encoded.length % 4 == 0)
    val bytes = Base64.getDecoder().decode(encoded)
    // The decoder accepts noncanonical final bits. Require the original padded representation.
    require(Base64.getEncoder().encodeToString(bytes) == encoded)
    return LibraryArt(bytes)
}

internal fun Device.libraryExchange(request: LibraryRequest, poll: Boolean): LibraryReply {
    request.validate(poll)
    val reply = try {
        if (poll) get("$LIBRARY_PATH?VISIT=${request.visit}&SEQ=${request.seq}")
        else put(LIBRARY_PATH, request.body())
    } catch (error: RemoteException) {
        // A BUSY error carries no sequence. Only a matching ITEM can confirm a busy refusal.
        if (request.op == LibraryOp.PLAY && error.result == "UNAVAILABLE") return LibraryPlayFailure.UNAVAILABLE
        throw error
    }
    val item = reply.libraryItem()
    require(item.unsigned("SEQ") == request.seq)
    return when (val state = item.text("STATE")) {
        "PAGE" -> item.page(request)
        "TITLE" -> {
            require(request.op == LibraryOp.TITLE && item.length() == 5)
            val row = requireNotNull(item.optJSONObject("ROW")).row()
            require(row.ref == request.ref)
            LibraryTitle(row, item.displayText("ABOUT", 512))
        }
        "ART" -> {
            require(request.op == LibraryOp.ART && item.length() == 4)
            item.art()
        }
        "STARTED" -> {
            require(request.op == LibraryOp.PLAY && item.length() == 4)
            val id = if (item.opt("ID") === JSONObject.NULL) null else item.text("ID")
            require(id == null || LumoPlayback.itemId.matches(id))
            LibraryStarted(id)
        }
        else -> {
            require(item.length() == 3)
            if (request.op == LibraryOp.PLAY) {
                LibraryPlayFailure.entries.find { it.name == state }?.let { return it }
            }
            val answer = requireNotNull(LibraryState.entries.find { it.name == state })
            require(answer != LibraryState.READY || request.op == LibraryOp.ASK)
            answer
        }
    }
}
