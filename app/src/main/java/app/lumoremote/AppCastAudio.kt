/**
 * Reads media and game playback from an approved app projection on the soundtrack worker.
 * Nonblocking reads and short idle waits keep cancellation prompt. Only complete 20 ms stereo
 * blocks reach the encoder. Check permission again during playback. Capture failures propagate to
 * the caller for picture-only playback, and every exit releases the recorder.
 */
package app.lumoremote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class AppCastAudio(private val context: Context, private val projection: MediaProjection) {
    fun capture(active: () -> Boolean, ready: () -> Unit, submit: (ByteArray) -> Unit) {
        if (!active()) return
        check(Build.VERSION.SDK_INT >= APP_CAST_API)
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException()
        }
        val capture = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(CAST_SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()
        val minimum = AudioRecord.getMinBufferSize(CAST_SAMPLE_RATE, format.channelMask, format.encoding)
        check(minimum > 0)
        val recorder = AudioRecord.Builder()
            .setAudioPlaybackCaptureConfig(capture)
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minimum, PCM_BYTES * 4))
            .build()
        try {
            if (!active()) return
            check(recorder.state == AudioRecord.STATE_INITIALIZED && recorder.sampleRate == CAST_SAMPLE_RATE)
            check(recorder.channelCount == 2 && recorder.audioFormat == AudioFormat.ENCODING_PCM_16BIT)
            recorder.startRecording()
            if (!active()) return
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            ready()
            var nextCheck = 0L
            readAppAudio(active, submit) { samples, offset, count ->
                // If Android leaves the process alive on revocation, close only the sound track.
                val now = SystemClock.elapsedRealtime()
                if (now >= nextCheck) {
                    val permission = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    check(permission == PackageManager.PERMISSION_GRANTED)
                    nextCheck = now + 250
                }
                recorder.read(samples, offset, count, AudioRecord.READ_NON_BLOCKING)
            }
        } finally {
            recorder.release()
        }
    }
}

/** A zero return means no samples are ready. A complete block of zeros is valid audio. */
internal fun readAppAudio(
    active: () -> Boolean,
    submit: (ByteArray) -> Unit,
    idle: () -> Unit = { Thread.sleep(5) },
    read: (ShortArray, Int, Int) -> Int,
) {
    val samples = ShortArray(PCM_BYTES / Short.SIZE_BYTES)
    var offset = 0
    var waits = 0
    while (active()) {
        val remaining = samples.size - offset
        val count = read(samples, offset, remaining)
        if (!active()) return
        check(count in 0..remaining && count % 2 == 0)
        if (count == 0) {
            check(++waits <= 600) // At most three seconds of polling without a complete block.
            idle()
            continue
        }
        offset += count
        if (offset == samples.size) {
            val pcm = ByteArray(PCM_BYTES)
            ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(samples)
            submit(pcm)
            offset = 0
            waits = 0
        }
    }
}
