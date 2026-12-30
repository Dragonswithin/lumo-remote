/**
 * Checks the scanned bytes, the proof and the number against docs/bluetooth-setup.md, and reads
 * drawn codes with ZXing. The fixed values were calculated separately from the app and are the
 * vector for the TV side as well. Pure JVM work without a camera or files.
 */
package app.lumoremote

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.junit.Assert.*
import org.junit.Test

internal fun setupCodeBytes(
    version: Int = 1,
    psm: Int = 129,
    address: ByteArray = byteArrayOf(0xC1.toByte(), 2, 3, 4, 5, 6),
    pin: ByteArray = ByteArray(32) { (it + 0x40).toByte() },
) = "LUMO".toByteArray() + version.toByte() + psm.toByte() + address + ByteArray(16) { (it + 0x10).toByte() } + pin

internal fun setupCode() = (ScannedCode.read(setupCodeBytes()) as ScannedCode.Lumo).code

class SetupCodeTest {
    private val exported = ByteArray(32) { it.toByte() }
    private val phone = "0b9fd9f2-4f57-4c0e-9e0b-5d2f3c1a7e64"

    @Test
    fun readsTheAddressChannelAndCertificate() {
        val code = setupCode()
        assertEquals(BluetoothAddress("C1:02:03:04:05:06", 129), code.address)
        assertEquals((0x40..0x5f).joinToString("") { "%02x".format(it) }, code.pin)
        assertEquals("SetupCode(redacted)", code.toString())
    }

    @Test
    fun otherCodesKeepTheCameraOpenAndLaterVersionsAskForAnUpdate() {
        val other = listOf(
            null, ByteArray(0), "LUMO".toByteArray(), "https://example.com/".toByteArray(),
            setupCodeBytes().copyOf(59), setupCodeBytes() + 0, setupCodeBytes(psm = 127),
            setupCodeBytes(address = byteArrayOf(0x41, 2, 3, 4, 5, 6)),
            setupCodeBytes(address = byteArrayOf(0xC0.toByte(), 0, 0, 0, 0, 0)),
        )
        for (bytes in other) assertEquals(ScannedCode.Other, ScannedCode.read(bytes))
        assertEquals(ScannedCode.Newer, ScannedCode.read(setupCodeBytes(version = 2)))
        assertEquals(ScannedCode.Newer, ScannedCode.read("LUMO".toByteArray() + 2))
    }

    @Test
    fun proofAndNumberMatchTheSharedVector() {
        val bound = SetupCode.bind(exported, phone, "Lumo Remote")
        assertEquals(1 + 32 + 2 + phone.length + 2 + 11, bound.size)
        assertEquals("25ed063e34abbcea5a78816c2d184adf32861e8c0efd7cf18a9d5ed04c40d709", setupCode().proof(bound))
        assertEquals("9124", setupCode().number(bound))
    }

    @Test
    fun everyBoundValueChangesTheProof() {
        val code = setupCode()
        val proofs = listOf(
            SetupCode.bind(exported, "ab", "c"),
            SetupCode.bind(exported, "a", "bc"),
            SetupCode.bind(exported, "ab", "d"),
            SetupCode.bind(exported.copyOf().also { it[31] = 0 }, "ab", "c"),
        ).map(code::proof)
        assertEquals(proofs.size, proofs.toSet().size)
        assertThrows(IllegalArgumentException::class.java) { SetupCode.bind(ByteArray(31), "ab", "c") }
        assertThrows(IllegalArgumentException::class.java) { SetupCode.bind(exported, "", "c") }
    }

    /** One brightness byte per pixel, with padding after each row as cameras add it. */
    private fun frame(content: String, version: Int?, stride: Int, turned: Boolean): ByteArray {
        val hints = buildMap<EncodeHintType, Any> {
            put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M)
            put(EncodeHintType.MARGIN, 0)
            if (version != null) put(EncodeHintType.QR_VERSION, version)
            if (version != null) put(EncodeHintType.QR_MASK_PATTERN, 0)
        }
        val code = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
        val pixels = ByteArray(stride * HEIGHT) { 90 }
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            val column = Math.floorDiv(x - 300, 8)
            val row = Math.floorDiv(y - 100, 8)
            val (a, b) = if (turned) row to code.width - 1 - column else column to row
            val dark = a in 0 until code.width && b in 0 until code.width && code[a, b]
            val margin = column in -4 until code.width + 4 && row in -4 until code.width + 4
            if (margin) pixels[y * stride + x] = if (dark) 30 else 220.toByte()
        }
        return pixels
    }

    @Test
    fun readsADrawnCodeInAnyDirectionAndIgnoresOthers() {
        val text = String(setupCodeBytes(), Charsets.ISO_8859_1)
        for (turned in listOf(false, true)) for (stride in listOf(WIDTH, WIDTH + 64)) {
            val read = CodeReader.read(frame(text, 4, stride, turned), stride, WIDTH, HEIGHT)
            assertEquals(setupCode().pin, (read as ScannedCode.Lumo).code.pin)
        }
        for (content in listOf("https://example.com/", "0123456789", "LUMO ABC 12"))
            assertEquals(ScannedCode.Other, CodeReader.read(frame(content, null, WIDTH, false), WIDTH, WIDTH, HEIGHT))
        assertNull(CodeReader.read(ByteArray(WIDTH * HEIGHT) { 90 }, WIDTH, WIDTH, HEIGHT))
    }

    @Test
    fun framesStayWithinFullHdAndTheExposureWithinTheCameraRange() {
        assertEquals(1920 to 1080, codeFrameSize(listOf(4000 to 3000, 1920 to 1080, 1280 to 720, 1080 to 1920)))
        assertEquals(1280 to 960, codeFrameSize(listOf(1280 to 960, 1280 to 720, 2560 to 1440)))
        assertNull(codeFrameSize(listOf(4000 to 3000)))
        assertEquals(-3, codeExposure(3f, -9))
        assertEquals(-2, codeExposure(6f, -2))
        assertEquals(0, codeExposure(3f, 0))
        assertEquals(0, codeExposure(0f, -9))
    }

    private companion object {
        const val WIDTH = 960
        const val HEIGHT = 540
    }
}
