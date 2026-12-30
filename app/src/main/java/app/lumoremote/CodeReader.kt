/**
 * Finds a QR code in the brightness plane of one camera frame with ZXing. Pure work on the camera
 * thread. The frame is neither copied nor kept. Unreadable frames are normal and return no result.
 */
package app.lumoremote

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.ResultMetadataType
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

internal object CodeReader {
    private val hints = mapOf(DecodeHintType.TRY_HARDER to true)

    /**
     * Null when the frame shows no readable code. [luma] holds [height] rows of [stride] bytes, of
     * which the first [width] are picture. The last row may end after its picture.
     */
    fun read(luma: ByteArray, stride: Int, width: Int, height: Int): ScannedCode? {
        val source = PlanarYUVLuminanceSource(luma, stride, height, 0, 0, width, height, false)
        val result = try {
            QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), hints)
        } catch (_: ReaderException) {
            return null
        }
        // Text of a mixed code has several segments or none in byte mode. Lumo's has exactly one.
        val segments = result.resultMetadata?.get(ResultMetadataType.BYTE_SEGMENTS) as? List<*>
        return ScannedCode.read(segments?.singleOrNull() as? ByteArray)
    }
}
