/**
 * Two disposable APKs share only a temporary receiver's public certificate over Binder. Each
 * network endpoint is the emulator itself. The receiver outlives sender death, decodes on a
 * worker and observes Stop or disconnect. No recordings, payload logs or stored keys. Bounded
 * waits and fixed failure labels keep this test isolated from production.
 */
package app.lumoremote.fixture.probe

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import app.lumoremote.CastChannel
import app.lumoremote.CastMedia
import app.lumoremote.CastTrust
import app.lumoremote.CastVideo
import app.lumoremote.fixture.probe.MainActivity.Companion.TAG
import app.lumoremote.testing.CastAudioCheck
import app.lumoremote.testing.CastReceiverCheck
import app.lumoremote.testing.decode
import app.lumoremote.testing.softwareDecoder
import java.net.Inet4Address
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The scratch build routes RemoteBackend.castApp here. All projection and service code is unchanged. */
internal fun castFixture(
    context: Context,
    target: String,
    active: () -> Boolean,
    withSound: Boolean,
    ready: (CastMedia) -> Unit,
) {
    check(MainActivity.emulator() && context.packageName == "app.lumoremote" && target == "fixture")
    val manager = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
    val network = checkNotNull(manager.activeNetwork)
    val address = checkNotNull(manager.getLinkProperties(network)).linkAddresses
        .map { it.address }.filterIsInstance<Inet4Address>().first()
    val provider = checkNotNull(context.contentResolver.acquireContentProviderClient("app.lumoremote.sink.receiver"))
    provider.use {
        val reply = checkNotNull(it.call("listen", withSound.toString(), null))
        val root = checkNotNull(reply.getByteArray("root"))
        val trust = CastTrust(root.inputStream(), root.inputStream())
        CastChannel(trust, network, address).run(active, {}, withSound, ready)
    }
}

class Receiver : ContentProvider() {
    override fun onCreate() = MainActivity.emulator()

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = checkNotNull(context)
        check(MainActivity.emulator() && app.packageName == "app.lumoremote.sink")
        check(method == "listen" && callingPackage == "app.lumoremote")
        check(app.checkCallingPermission("app.lumoremote.fixture.RECEIVE") == PackageManager.PERMISSION_GRANTED)
        val sound = checkNotNull(arg).toBooleanStrict()
        val listening = CompletableFuture<ByteArray>()
        thread(name = "LocalReceiver") {
            try {
                Playback().receive(app, sound, listening)
            } catch (failure: Throwable) {
                listening.completeExceptionally(failure)
                val origin = failure.stackTrace.firstOrNull { it.className.startsWith("app.lumoremote") }
                Log.e(TAG, "stage=failed receiver=" + failure.javaClass.simpleName + " line=" + origin?.lineNumber)
            }
        }
        return Bundle().apply { putByteArray("root", listening.get(10, TimeUnit.SECONDS)) }
    }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?) = 0
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
}

private class Playback {
    private var levels = Levels()
    private var windows = 0
    private var pictures = 0
    private var dark = false
    private var light = false
    private var changing = false

    private fun samples(pcm: ByteBuffer) {
        while (pcm.remaining() >= 4) {
            levels.add(pcm.short.toInt(), pcm.short.toInt())
            if (levels.complete()) {
                Log.i(TAG, levels.report(++windows))
                levels = Levels()
            }
        }
    }

    fun receive(context: Context, sound: Boolean, listening: CompletableFuture<ByteArray>) {
        val decoder = CastVideo.HD.softwareDecoder()
        try {
            val track = if (sound) CastAudioCheck(samples = ::samples) else null
            track.use {
                track?.start()
                val receiver = CastReceiverCheck(context, track)
                val stopped = receiver.project(sound, { listening.complete(it) }) { bytes, _, pts ->
                    CastVideo.HD.decode(decoder, bytes, pts, 5_000) { luma, _ ->
                        pictures++
                        if (luma < 120) dark = true
                        if (luma > 150) light = true
                        if (!changing && dark && light) {
                            changing = true
                            Log.i(TAG, "stage=picture sound=$sound")
                        }
                    }
                }
                check(changing && pictures >= 2 && (windows > 0) == sound)
                Log.i(TAG, "stage=idle stop=$stopped quiet=true")
            }
        } finally {
            decoder.release()
        }
    }
}
