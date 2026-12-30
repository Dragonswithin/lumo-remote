/**
 * Loads artwork for visible Compose rows. The ViewModel decodes bounded catalog images on the
 * artwork pool and serves a small in-memory cache. Catalog owns disk persistence. Until artwork
 * arrives, and after a failed load, AppIcon draws nothing, so the button shows only its label.
 * Leaving a row cancels delivery to that row. Over Bluetooth only existing memory hits are used.
 */
package app.lumoremote

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewmodel.compose.viewModel

internal class ArtworkModel(app: Application) : AndroidViewModel(app) {
    companion object {
        var revision by mutableIntStateOf(0)
            private set

        fun invalidate() {
            revision++
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val images =
        object : LruCache<Pair<String, Any?>, Bitmap>(2 * 1024 * 1024) {
            override fun sizeOf(key: Pair<String, Any?>, value: Bitmap) = value.allocationByteCount
        }

    fun load(id: String, version: Any?, cacheOnly: Boolean, receive: (Bitmap) -> Unit): () -> Unit {
        val key = id to version
        images.get(key)?.let {
            receive(it)
            return {}
        }
        if (cacheOnly) return {}
        var active = true
        val request =
            RemoteWorker.ARTWORK.executor.submit {
                val result =
                    runCatching {
                            val bytes =
                                RemoteBackend.get(getApplication()).icon(id)?.first ?: return@submit
                            val options =
                                BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                            options.inSampleSize = 1
                            // Keep 288–320 px catalog artwork sharp on high-density 36 dp keys.
                            while (
                                maxOf(options.outWidth, options.outHeight) / options.inSampleSize >
                                    160
                            ) options.inSampleSize *= 2
                            options.inJustDecodeBounds = false
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                        }
                        .getOrNull() ?: return@submit
                main.post {
                    if (active) {
                        images.put(key, result)
                        receive(result)
                    }
                }
            }
        return {
            active = false
            request.cancel(false)
        }
    }
}

@Composable
internal fun AppIcon(
    id: String,
    url: String?,
    modifier: Modifier = Modifier,
    model: ArtworkModel = viewModel(),
) {
    val version = ArtworkModel.revision to url
    val cacheOnly = LocalTvBluetooth.current
    var bitmap by remember(id, version) { mutableStateOf<Bitmap?>(null) }
    DisposableEffect(id, version, cacheOnly) { onDispose(model.load(id, version, cacheOnly) { bitmap = it }) }
    bitmap?.let { Image(it.asImageBitmap(), null, modifier.size(24.dp)) }
}
