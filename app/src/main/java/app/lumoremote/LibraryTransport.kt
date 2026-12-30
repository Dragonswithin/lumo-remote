/**
 * Routes paired Player library calls on workers. Artwork and its polls use only pinned LAN.
 * A switch to Bluetooth cancels those calls. Other transport errors propagate without replay
 * here. No visit, response or device information is retained.
 */
package app.lumoremote

import java.util.concurrent.CancellationException

internal const val LIBRARY_PATH = "/lumo/player/library"
internal const val LIBRARY_REQUEST_BYTES = 4096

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
    routed: DeviceTransport,
    viaBluetooth: (Endpoint) -> Boolean,
    artwork: DeviceTransport,
) = DeviceTransport { peer, method, path, body ->
    require(peer.maker == DeviceMaker.VIZIO && !peer.pin.isNullOrBlank() && !peer.auth.isNullOrBlank())
    require(path.isLibraryPath())
    if (method == "PUT") {
        require(path == LIBRARY_PATH && body != null && (body.opt("OP") == "ART") == art)
    } else {
        require(method == "GET" && body == null && (!art || path != LIBRARY_PATH))
    }
    if (art && viaBluetooth(peer)) throw CancellationException()
    (if (art) artwork else routed).exchange(peer, method, path, body)
}
