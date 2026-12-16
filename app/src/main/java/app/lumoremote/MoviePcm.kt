/**
 * Converts mono or stereo signed PCM16 to 20 ms Cast frames on the movie decoder worker. Linear
 * interpolation keeps fractional positions across codec buffers. No blocking, I/O or persistence.
 * Invalid formats fail the current soundtrack. A false consumer result stops an outdated stream.
 */
package app.lumoremote

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class MoviePcm(private val rate: Int, private val channels: Int) {
    private var previous = false
    private var left = 0
    private var right = 0
    private var phase = 0
    private var packet = ByteBuffer.allocate(PCM_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    private var time = 0L
    private var expected = Long.MIN_VALUE

    init {
        require(rate in 8_000..96_000 && channels in 1..2)
    }

    fun convert(input: ByteBuffer, pts: Long, send: (ByteArray, Long) -> Boolean): Boolean {
        input.order(ByteOrder.LITTLE_ENDIAN)
        require(input.remaining() % (2 * channels) == 0)
        if (!previous) time = pts
        else if (pts !in expected - 100_000..expected + 100_000) return false
        expected = pts + input.remaining() * 500_000L / channels / rate
        while (input.hasRemaining()) {
            val a = input.short.toInt()
            val b = if (channels == 2) input.short.toInt() else a
            if (previous) {
                while (phase < CAST_SAMPLE_RATE) {
                    packet.putShort(interpolate(left, a))
                    packet.putShort(interpolate(right, b))
                    if (!packet.hasRemaining()) {
                        if (!send(packet.array(), time)) return false
                        packet = ByteBuffer.allocate(PCM_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                        time += 20_000
                    }
                    phase += rate
                }
                phase -= CAST_SAMPLE_RATE
            }
            left = a
            right = b
            previous = true
        }
        return true
    }

    private fun interpolate(start: Int, end: Int) =
        (start + (end - start).toLong() * phase / CAST_SAMPLE_RATE).toShort()
}

internal fun adjustMovieLevel(pcm: ByteArray, level: Int) {
    require(level in 0..1000)
    if (level == 1000) return
    val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    for (i in 0 until samples.limit()) {
        samples.put(i, (samples.get(i) * level / 1000).toShort())
    }
}
