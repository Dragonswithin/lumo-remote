/**
 * Routes paired Player library calls on workers. Artwork, wide pages and their polls stay
 * on pinned LAN. A handover cancels art and signals the model to ask for a smaller page.
 * No operation is replayed here and no visit, response or device information is retained.
 */
package app.lumoremote

import java.util.concurrent.CancellationException

internal const val LIBRARY_PATH = "/lumo/player/library"
internal const val LIBRARY_REQUEST_BYTES = 4096

/** Refresh the TV's NEXT before requesting eight rows. The previous PUT may have arrived. */
internal class LibraryHandover : Exception()

internal fun String.isLibraryPath() = this == LIBRARY_PATH || startsWith("$LIBRARY_PATH?")

internal fun String.libraryReplyLimit(bluetooth: Boolean, art: Boolean = false): Int = when {
    !isLibraryPath() -> SmartCastClient.MAX_REPLY_BYTES
    bluetooth -> 4 * 1024
    art -> 34 * 1024
    else -> 16 * 1024
}

/** Polls carry only a visit and sequence, so keep the original operation's route for the whole request. */
internal fun libraryRequests(
    art: Boolean,
    wide: Boolean,
    routed: DeviceTransport,
    viaBluetooth: (Endpoint) -> Boolean,
    lanOnly: DeviceTransport,
) = DeviceTransport { peer, method, path, body ->
    require(peer.maker == DeviceMaker.VIZIO && !peer.pin.isNullOrBlank() && !peer.auth.isNullOrBlank())
    require(path.isLibraryPath() && !(art && wide))
    if (method == "PUT") {
        require(path == LIBRARY_PATH && body != null && (body.opt("OP") == "ART") == art)
        if (wide) {
            require((body.opt("OP") == "LIST" || body.opt("OP") == "SEARCH") && body.opt("LIMIT") == 20)
        } else {
            require(!body.has("LIMIT") || body.optInt("LIMIT") in 1..8)
        }
    } else {
        require(method == "GET" && body == null && (!(art || wide) || path != LIBRARY_PATH))
    }
    if ((art || wide) && viaBluetooth(peer)) {
        if (wide) throw LibraryHandover()
        throw CancellationException()
    }
    (if (art || wide) lanOnly else routed).exchange(peer, method, path, body)
}
