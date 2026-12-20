/**
 * Keeps a bounded, sparse window of the public movie bytes read by WebView. Browser workers
 * append data. Only the extractor waits, briefly, for missing bytes. No disk writes or network.
 * A closed player returns EOF. A gap never becomes fabricated media or a request for more data.
 */
package app.lumoremote

import java.nio.ByteBuffer
import java.util.BitSet
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal class MovieWindow(
    val size: Long,
    private val pending: () -> Boolean = { false },
    private val live: () -> Boolean,
) {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    // Evict in arrival order. Touching a block during playback must never push the *next*
    // unplayed block to the front of the eviction queue.
    private val blocks = LinkedHashMap<Long, Block>()
    private val header = ByteBuffer.allocate(16)
    private var nextBox = 0L
    private var boxesLeft = 64
    private var indexBlocks = LongRange.EMPTY
    private var indexSize = 0

    private class Block {
        val data = ByteArray(BLOCK)
        val loaded = BitSet(BLOCK)
    }

    fun append(position: Long, bytes: ByteArray, offset: Int, length: Int) {
        if (!live() || length <= 0 || position < 0 || position > size - length) return
        lock.withLock {
            var copied = 0
            while (copied < length) {
                val index = (position + copied) / BLOCK
                val start = ((position + copied) % BLOCK).toInt()
                val count = minOf(BLOCK - start, length - copied)
                val block = blocks.getOrPut(index) { Block() }
                bytes.copyInto(block.data, start, offset + copied, offset + copied + count)
                block.loaded.set(start, start + count)
                copied += count
                if (boxesLeft > 0) locateIndex()
                val capacity = minOf(LIMIT, (if (pending()) PRELOAD else BASE) + indexSize)
                if (blocks.size > capacity) {
                    val old = blocks.keys.first { it >= EDGE && it < size / BLOCK - EDGE && it !in indexBlocks }
                    blocks.remove(old)
                }
            }
            changed.signalAll()
        }
    }

    // Long programs can have several megabytes of MP4 sample tables. Walk only top-level box
    // headers already in memory to protect the moov box across a seek. It can be at either end.
    // Invalid or oversized boxes never expand the cache. Android still parses the media itself.
    private fun locateIndex() {
        while (boxesLeft > 0 && nextBox <= size - 8) {
            if (!headerBytes(0, 8)) return
            var length = header.getInt(0).toLong() and 0xffff_ffffL
            if (length == 1L) {
                if (!headerBytes(8, 16)) return
                length = header.getLong(8)
                if (length < 16L) break
            }
            if (length !in 8..(size - nextBox)) break
            if (header.getInt(4) == MOOV) {
                if (length <= MAX_INDEX) {
                    indexBlocks = nextBox / BLOCK..(nextBox + length - 1) / BLOCK
                    indexSize = (indexBlocks.last - indexBlocks.first + 1).toInt()
                }
                break
            }
            boxesLeft--
            nextBox += length
        }
        boxesLeft = 0
    }

    private fun headerBytes(start: Int, end: Int): Boolean {
        for (i in start until end) {
            val position = nextBox + i
            val block = blocks[position / BLOCK] ?: return false
            val offset = (position % BLOCK).toInt()
            if (!block.loaded[offset]) return false
            header.put(i, block.data[offset])
        }
        return true
    }

    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int, active: () -> Boolean): Int {
        if (length == 0) return 0
        if (position < 0 || position >= size) return -1
        val until = System.nanoTime() + 120_000_000L
        lock.withLock {
            while (live() && active()) {
                val block = blocks[position / BLOCK]
                val start = (position % BLOCK).toInt()
                if (block != null && block.loaded[start]) {
                    val count = minOf(length, block.loaded.nextClearBit(start) - start)
                    block.data.copyInto(buffer, offset, start, start + count)
                    return count
                }
                val wait = until - System.nanoTime()
                // MediaExtractor probes beyond the MP4 header, including bytes the player
                // skipped. End this read at the gap. Throwing here invalidates the whole
                // extractor and prevents a later seek into a range we already have.
                if (wait <= 0) return -1
                changed.awaitNanos(minOf(50_000_000L, wait))
            }
            return -1
        }
    }

    private companion object {
        const val BLOCK = 32 * 1024
        const val PRELOAD = 4 * 1024 * 1024 / BLOCK
        const val BASE = 24 * 1024 * 1024 / BLOCK
        const val LIMIT = 40 * 1024 * 1024 / BLOCK
        const val EDGE = 256 * 1024 / BLOCK
        const val MAX_INDEX = 24L * 1024 * 1024
        const val MOOV = 0x6d6f6f76
    }
}
