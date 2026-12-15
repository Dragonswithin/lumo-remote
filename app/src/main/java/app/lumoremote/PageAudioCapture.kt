/**
 * Captures only Lumo's own playback after Android grants projection and recording permission.
 * An audio worker polls without blocking the UI, encodes 20 ms stereo Opus frames and releases
 * capture on cancellation. No microphone, files or network. A failure stops sound alone.
 */
package app.lumoremote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Process
import java.nio.ByteOrder
import java.util.concurrent.locks.LockSupport

internal class PageAudioCapture(private val context: Context, private val source: CastAudio.Source) {
    fun run(projection: MediaProjection, started: () -> Unit) {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException()
        }
        val capture = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUid(Process.myUid())
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(CAST_SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val recorder = AudioRecord.Builder()
            .setAudioPlaybackCaptureConfig(capture)
            .setAudioFormat(format)
            .setBufferSizeInBytes(SAMPLES * 2 * 8)
            .build()
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            try {
                val config = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, CAST_SAMPLE_RATE, 2)
                config.setInteger(MediaFormat.KEY_BIT_RATE, CAST_AUDIO_RATE)
                encoder.configure(config, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                encoder.start()
                if (!source.active()) return
                recorder.startRecording()
                check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                encode(recorder, encoder, started)
            } finally {
                encoder.release()
            }
        } finally {
            recorder.release()
        }
    }

    private fun encode(recorder: AudioRecord, encoder: MediaCodec, started: () -> Unit) {
        val samples = ShortArray(SAMPLES)
        val info = MediaCodec.BufferInfo()
        var filled = 0
        var time = 0L
        var sending = false
        var lastOutput = System.nanoTime()
        while (source.active()) {
            check(System.nanoTime() - lastOutput < 4_000_000_000L)
            if (filled < samples.size) {
                val n = recorder.read(samples, filled, samples.size - filled, AudioRecord.READ_NON_BLOCKING)
                check(n >= 0)
                filled += n
                if (n == 0) LockSupport.parkNanos(3_000_000L)
            }
            if (filled == samples.size) {
                val index = encoder.dequeueInputBuffer(5000)
                if (index >= 0) {
                    val buffer = checkNotNull(encoder.getInputBuffer(index))
                    buffer.order(ByteOrder.nativeOrder()).asShortBuffer().put(samples)
                    encoder.queueInputBuffer(index, 0, filled * 2, time, 0)
                    time += 20_000
                    filled = 0
                }
            }
            while (source.active()) {
                val index = encoder.dequeueOutputBuffer(info, 0)
                if (index < 0) break
                try {
                    check(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0 || info.size == 0) continue
                    require(info.size in 1..4096)
                    val data = ByteArray(info.size)
                    checkNotNull(encoder.getOutputBuffer(index)).get(data)
                    source.write(data)
                    lastOutput = System.nanoTime()
                    if (!sending) {
                        sending = true
                        started()
                    }
                } finally {
                    encoder.releaseOutputBuffer(index, false)
                }
            }
        }
    }

    private companion object {
        const val SAMPLES = CAST_SAMPLE_RATE / 50 * 2
    }
}
