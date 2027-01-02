/**
 * Bounded worker-thread stream reads and atomic writes. Write failures leave the previous file
 * intact.
 */
package app.lumoremote

import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal fun InputStream.limited(
    limit: Int,
    oversized: () -> Exception = {
        IllegalArgumentException("Download exceeded the expected size.")
    },
): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val size = read(buffer)
        if (size == -1) break
        if (size > limit - result.size()) throw oversized()
        result.write(buffer, 0, size)
    }
    return result.toByteArray()
}

private fun AtomicFile.writeBytes(bytes: ByteArray) {
    val stream = startWrite()
    try {
        stream.write(bytes)
        finishWrite(stream)
    } catch (e: Exception) {
        failWrite(stream)
        throw e
    }
}

internal interface SavedFile {
    fun read(): ByteArray

    fun replace(bytes: ByteArray)

    /** Validate a replacement before committing a one-way format change. */
    fun upgrade(bytes: ByteArray, verify: (ByteArray) -> Unit) {
        verify(bytes)
        replaceVerified(bytes)
    }
}

/** Verify critical state before publishing it or relying on a recovery copy for a device edit. */
internal fun SavedFile.replaceVerified(bytes: ByteArray) {
    replace(bytes)
    if (!read().contentEquals(bytes)) throw IOException("Saved state could not be verified.")
}

internal class PrivateFile(path: File) : SavedFile {
    private val atomic = AtomicFile(path)

    override fun read(): ByteArray =
        try {
            atomic.readFully()
        } catch (failure: java.io.FileNotFoundException) {
            if (atomic.baseFile.exists()) throw java.io.IOException("Saved file is unavailable.")
            throw failure
        }

    override fun replace(bytes: ByteArray) = atomic.writeBytes(bytes)

    /** Check the bytes and the new key on disk while the previous file is still untouched. */
    override fun upgrade(bytes: ByteArray, verify: (ByteArray) -> Unit) {
        val target = atomic.baseFile
        val candidate = File(target.parentFile, target.name + ".upgrade")
        val stage = PrivateFile(candidate)
        try {
            stage.replaceVerified(bytes)
            verify(stage.read())
            Files.move(
                candidate.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            stage.atomic.delete()
        }
    }
}
