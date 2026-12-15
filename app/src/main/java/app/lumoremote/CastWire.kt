/**
 * Owns the length-prefixed Cast V2 envelope and the small protobuf subset used by device
 * authentication. Read and write block only on the Cast channel worker. No data is persisted.
 * Oversized, ambiguous, malformed and unsupported messages terminate the channel.
 */
package app.lumoremote

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

internal const val CAST_LIMIT = 65536
internal const val PLATFORM_SENDER = "sender-0"
internal const val PLATFORM_RECEIVER = "receiver-0"
private const val PREFIX = "urn:x-cast:com.google.cast."

internal class CastMessage(
    val source: String,
    val destination: String,
    val namespace: String,
    val payload: ByteArray,
    val binary: Boolean = false,
) {
    fun write(output: DataOutputStream) {
        val bytes = castProto {
            number(1, 0)
            bytes(2, source.toByteArray())
            bytes(3, destination.toByteArray())
            bytes(4, (PREFIX + namespace).toByteArray())
            number(5, if (binary) 1 else 0)
            bytes(if (binary) 7 else 6, payload)
        }
        require(bytes.size <= CAST_LIMIT)
        output.writeInt(bytes.size)
        output.write(bytes)
        output.flush()
    }

    companion object {
        fun read(input: DataInputStream): CastMessage {
            val length = input.readInt()
            require(length in 1..CAST_LIMIT)
            val record = CastFields(ByteArray(length).also { input.readFully(it) })
            require(record.number(1) == 0L && record.number(8, 0) == 0L)
            val source = record.text(2)
            val destination = record.text(3)
            val namespace = record.text(4)
            require(namespace.startsWith(PREFIX))
            val kind = record.number(5)
            require(kind == 0L || kind == 1L)
            val binary = kind == 1L
            require(record.all(if (binary) 6 else 7).isEmpty())
            return CastMessage(
                source,
                destination,
                namespace.removePrefix(PREFIX),
                record.bytes(if (binary) 7 else 6),
                binary,
            )
        }
    }
}

internal fun castProto(write: CastWriter.() -> Unit) = CastWriter().apply(write).toByteArray()

internal class CastWriter : ByteArrayOutputStream() {
    fun number(field: Int, value: Int) {
        varInt(field shl 3)
        varInt(value)
    }

    fun bytes(field: Int, value: ByteArray) {
        require(value.size <= CAST_LIMIT)
        varInt((field shl 3) or 2)
        varInt(value.size)
        write(value)
    }

    private fun varInt(number: Int) {
        require(number >= 0)
        var n = number
        while (n >= 128) {
            write((n and 127) or 128)
            n = n ushr 7
        }
        write(n)
    }
}

internal class CastFields(input: ByteArray) {
    private val numbers = mutableMapOf<Int, Long>()
    private val blobs = mutableMapOf<Int, MutableList<ByteArray>>()

    init {
        require(input.size in 1..CAST_LIMIT)
        var offset = 0
        fun varInt(): Long {
            var result = 0L
            for (shift in 0..63 step 7) {
                require(offset < input.size)
                val b = input[offset++].toInt() and 255
                require(shift < 63 || b == 1)
                result = result or ((b and 127).toLong() shl shift)
                if (b < 128) return result
            }
            throw IllegalArgumentException()
        }
        var count = 0
        while (offset < input.size) {
            val tag = varInt()
            require(++count <= 2048 && tag in 8..Int.MAX_VALUE.toLong())
            val field = tag.toInt() ushr 3
            require(field !in numbers)
            when (tag.toInt() and 7) {
                0 -> {
                    require(field !in blobs)
                    numbers[field] = varInt()
                }
                2 -> {
                    val length = varInt()
                    require(length in 0L..(input.size - offset).toLong())
                    val end = offset + length.toInt()
                    blobs.getOrPut(field) { mutableListOf() }.add(input.copyOfRange(offset, end))
                    offset = end
                }
                else -> throw IllegalArgumentException()
            }
        }
    }

    fun number(field: Int, default: Long? = null): Long {
        require(field !in blobs)
        return requireNotNull(numbers[field] ?: default)
    }

    fun all(field: Int): List<ByteArray> {
        require(field !in numbers)
        return blobs[field].orEmpty()
    }

    fun bytes(field: Int) = requireNotNull(all(field).singleOrNull())

    fun text(field: Int): String =
        bytes(field).decodeToString(throwOnInvalidSequence = true).also { require(it.length in 1..256) }
}
