/**
 * The back camera while Scan Code is open: a preview on the caller's surface and brightness frames
 * for [CodeReader]. Opening, frames and closing run on one thread owned here, and a slow frame only
 * drops older ones. Frames stay in memory for one reading and are never saved or sent. [found] and
 * [failed] are called on that thread. The caller holds the CAMERA permission, and [close] releases
 * the camera from any thread.
 */
package app.lumoremote

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface
import java.util.concurrent.Executor

/** The largest frame up to 1920 x 1080. More pixels cost time without reading from further away. */
internal fun codeFrameSize(sizes: List<Pair<Int, Int>>): Pair<Int, Int>? =
    sizes.filter { (width, height) -> width <= 1920 && height <= 1080 }.maxByOrNull { it.first * it.second }

/** One stop darker, in the camera's own steps. A lit code in a dark room otherwise washes out. */
internal fun codeExposure(stepsPerStop: Float, lowest: Int): Int =
    if (stepsPerStop <= 0f) 0 else maxOf(-Math.round(stepsPerStop), lowest).coerceAtMost(0)

internal class CodeCamera(
    context: Context,
    private val preview: Surface,
    private val found: (ScannedCode) -> Unit,
    private val failed: () -> Unit,
) : AutoCloseable {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("Code camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }

    // Used on the camera thread only.
    private var device: CameraDevice? = null
    private var frames: ImageReader? = null
    private var luma = ByteArray(0)
    private var closed = false
    private var opening = false

    init {
        handler.post(::open)
    }

    // The screen starts the camera only after Android granted the permission. A revocation in
    // between arrives as a SecurityException.
    @SuppressLint("MissingPermission")
    private fun open() {
        if (closed) return
        attempt {
            val ids = manager.cameraIdList
            val id = ids.firstOrNull {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            } ?: ids.firstOrNull() ?: return@attempt fail()
            val traits = manager.getCameraCharacteristics(id)
            val sizes = traits.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty().map { it.width to it.height }
            val (width, height) = codeFrameSize(sizes) ?: return@attempt fail()
            frames = ImageReader.newInstance(width, height, ImageFormat.YUV_420_888, 2).apply {
                setOnImageAvailableListener(::read, handler)
            }
            opening = true
            manager.openCamera(id, executor, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    opened(camera)
                    if (!closed) attempt { start(camera, traits) }
                }

                override fun onDisconnected(camera: CameraDevice) = lost(camera)

                override fun onError(camera: CameraDevice, error: Int) = lost(camera)

                private fun lost(camera: CameraDevice) {
                    opened(camera)
                    fail()
                }
            })
        }
    }

    /** Android answers an open request even after [close], and then the camera must be given back. */
    private fun opened(camera: CameraDevice) {
        opening = false
        device = camera
        if (closed) end()
    }

    private fun start(camera: CameraDevice, traits: CameraCharacteristics) {
        val reader = checkNotNull(frames)
        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(preview)
            addTarget(reader.surface)
            val focus = traits.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            if (focus?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            val step = traits.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
            val range = traits.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
            if (step != null && step.numerator > 0) set(
                CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                codeExposure(step.denominator.toFloat() / step.numerator, range.lower),
            )
        }.build()
        val outputs = listOf(OutputConfiguration(preview), OutputConfiguration(reader.surface))
        camera.createCaptureSession(SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR, outputs, executor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (!closed) attempt { session.setRepeatingRequest(request, null, null) }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) = fail()
            },
        ))
    }

    private fun read(reader: ImageReader) {
        if (closed) return
        val code = reader.acquireLatestImage()?.use { image ->
            val plane = image.planes[0]
            val buffer = plane.buffer
            // The buffer may omit the padding of its last row, which the reader never looks at.
            val size = plane.rowStride * image.height
            if (luma.size != size) luma = ByteArray(size)
            buffer.get(luma, 0, minOf(buffer.remaining(), size))
            CodeReader.read(luma, plane.rowStride, image.width, image.height)
        }
        if (code != null) found(code)
    }

    private inline fun attempt(action: () -> Unit) {
        try {
            action()
        } catch (_: CameraAccessException) {
            fail()
        } catch (_: SecurityException) {
            fail()
        } catch (_: IllegalStateException) {
            // The camera or its surface ended between two calls.
            fail()
        } catch (_: IllegalArgumentException) {
            // The surface was already gone, or the camera rejects this combination of sizes.
            fail()
        }
    }

    private fun fail() {
        if (closed) return
        closed = true
        // An open request that failed at once has no callback to wait for.
        opening = false
        release()
        failed()
    }

    private fun release() {
        device?.close()
        device = null
        frames?.close()
        frames = null
        luma.fill(0)
        luma = ByteArray(0)
    }

    private fun end() {
        release()
        thread.quitSafely()
    }

    override fun close() {
        handler.post {
            closed = true
            if (!opening) end()
        }
    }

    companion object {
        /** Every camera can combine a preview of this size with the frames. */
        val PREVIEW = Size(1280, 720)
    }
}
