/**
 * Extracts only clear audio from the public video bytes that a cast page is already consuming.
 * A dedicated worker owns extractor and decoder, uses bounded input and output waits, and releases
 * both when playback changes. Missing, encrypted or unsupported data leaves a silent picture.
 * The extractor receives memory only, never a URL, credentials, file handle or speaker.
 */
package app.lumoremote

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat

internal class MovieDecoder(
    private val active: () -> Boolean,
    private val send: (ByteArray, Long) -> Boolean,
) {
    fun play(movie: MovieWindow, positionUs: Long) {
        if (!active()) return
        val file = MediaExtractor()
        try {
            file.setDataSource(reader(movie))
            require(file.drmInitData == null)
            val track = (0 until file.trackCount).first { i ->
                file.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            val format = file.getTrackFormat(track)
            val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
            require(mime in supported)
            file.selectTrack(track)
            file.seekTo(positionUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            if (!active()) return
            val decoder = MediaCodec.createDecoderByType(mime)
            try {
                decoder.configure(format, null, null, 0)
                decoder.start()
                process(file, decoder)
            } finally {
                decoder.release()
            }
        } finally {
            file.release()
        }
    }

    private fun reader(movie: MovieWindow) = object : MediaDataSource() {
        @Volatile private var closed = false

        override fun close() {
            closed = true
        }

        override fun getSize() = movie.size

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int) =
            movie.read(position, buffer, offset, size) { !closed && active() }
    }

    private fun process(file: MediaExtractor, decoder: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var samples: MoviePcm? = null
        var ended = false
        var last = System.nanoTime()
        while (active()) {
            check(System.nanoTime() - last < 3_000_000_000L)
            if (!ended) {
                val index = decoder.dequeueInputBuffer(5_000)
                if (index >= 0) {
                    val time = file.sampleTime
                    require(time < 0 || file.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0)
                    val bytes = checkNotNull(decoder.getInputBuffer(index))
                    val length = if (time < 0) -1 else file.readSampleData(bytes, 0)
                    if (length < 0) {
                        ended = true
                        decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    } else {
                        decoder.queueInputBuffer(index, 0, length, time, 0)
                        file.advance()
                    }
                }
            }
            val output = decoder.dequeueOutputBuffer(info, 5_000)
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = decoder.outputFormat
                val encoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                require(encoding == AudioFormat.ENCODING_PCM_16BIT)
                samples = MoviePcm(
                    format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                    format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                )
            }
            if (output < 0) continue
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val pcm = checkNotNull(decoder.getOutputBuffer(output))
                    if (!checkNotNull(samples).convert(pcm, info.presentationTimeUs, send)) return
                    last = System.nanoTime()
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            } finally {
                decoder.releaseOutputBuffer(output, false)
            }
        }
    }

    private companion object {
        val supported = setOf(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            MediaFormat.MIMETYPE_AUDIO_MPEG,
            MediaFormat.MIMETYPE_AUDIO_OPUS,
        )
    }
}
