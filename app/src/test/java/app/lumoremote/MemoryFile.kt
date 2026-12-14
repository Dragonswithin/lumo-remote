/**
 * Holds an in-memory copy of a file for single-threaded JVM tests. Reads and writes do no disk I/O.
 * Missing data and simulated failed writes throw without changing the previous bytes.
 */
package app.lumoremote

import java.io.FileNotFoundException
import java.io.IOException

internal class MemoryFile : SavedFile {
    private var bytes: ByteArray? = null
    var fail = false

    override fun read() = bytes?.copyOf() ?: throw FileNotFoundException()

    override fun replace(bytes: ByteArray) {
        if (fail) throw IOException("Write failed")
        this.bytes = bytes.copyOf()
    }
}
