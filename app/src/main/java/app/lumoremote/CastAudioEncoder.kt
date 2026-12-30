/**
 * Converts one source’s 20 ms stereo frames into Opus on the audio worker. Queue a capture
 * timestamp only once the codec accepts the block, independently of its codec time. Input waits and
 * codec polls are bounded. No recording, playback, disk or network access. Release the codec on
 * disconnect and let the caller continue with picture only on failure.
 */
package app.lumoremote

import android.media.MediaCodec
import android.media.MediaFormat

/** The current source alone can report a codec error. Notify its owner on the audio worker. */
internal fun CastAudio.Source.encode(failed: () -> Unit) {
    RemoteWorker.CAST_AUDIO.executor.execute {
        try {
            CastAudioEncoder(this).run()
        } catch (_: Exception) {
            if (close()) failed()
        }
    }
}

private class CastAudioEncoder(private val source: CastAudio.Source) {
    fun run() {
        while (source.active()) runTrack(source.track)
    }

    // An old codec can still have samples pending after mute, seek or a program change.
    // Bind its output to the queue that supplied the input, even if a new track starts.
    private fun runTrack(track: CastAudio.Source.Track) {
        if (!track.active()) return
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, CAST_SAMPLE_RATE, 2)
            format.setInteger(MediaFormat.KEY_BIT_RATE, CAST_AUDIO_RATE)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            encode(codec, track)
        } finally {
            codec.release()
        }
    }

    private fun encode(codec: MediaCodec, track: CastAudio.Source.Track) {
        val info = MediaCodec.BufferInfo()
        var time = 0L
        var pending: CastAudio.Block? = null
        var stalled = 0
        while (track.active()) {
            val pcm = pending ?: track.input()
            if (pcm != null) {
                val index = codec.dequeueInputBuffer(5000)
                if (index >= 0) {
                    checkNotNull(codec.getInputBuffer(index)).put(pcm.data)
                    codec.queueInputBuffer(index, 0, pcm.data.size, time, 0)
                    track.queued(pcm.startNs)
                    time += 20_000
                    pending = null
                    stalled = 0
                } else {
                    check(++stalled < 200)
                    pending = pcm
                }
            }
            // A codec often needs a moment after queueInputBuffer. Collect that packet now
            // instead of waiting a whole frame for the next WebView callback.
            var waitUs = if (pcm == null) 0L else 5000L
            while (track.active()) {
                val index = codec.dequeueOutputBuffer(info, waitUs)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                if (index < 0) break
                waitUs = 0
                try {
                    check(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0 || info.size == 0) continue
                    require(info.size in 1..4096)
                    val packet = ByteArray(info.size)
                    checkNotNull(codec.getOutputBuffer(index)).get(packet)
                    track.write(packet)
                } finally {
                    codec.releaseOutputBuffer(index, false)
                }
            }
        }
    }
}
