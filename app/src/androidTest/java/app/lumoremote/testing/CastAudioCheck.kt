/**
 * Supplies offline Web Audio and HTML media tones. On the emulator's instrumentation thread an
 * independent Opus decoder associates each decoded block with its original packet time and checks
 * silence for embedded, restricted and muted players. A quieter cue can use a lower crossing threshold.
 * The projection probe can inspect decoded PCM. Codec waits are bounded. No device access or storage.
 */
package app.lumoremote.testing

import android.media.MediaCodec
import android.media.MediaFormat
import android.webkit.WebResourceResponse
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

internal class CastAudioCheck(
    private val threshold: Int = 1000,
    private val burst: ((Long) -> Unit)? = null,
    private val samples: ((ByteBuffer) -> Unit)? = null,
    private val heard: (frequency: Int, ptsUs: Long) -> Unit = { _, _ -> },
) : AutoCloseable {
    private val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
    private val info = MediaCodec.BufferInfo()
    private val timestamps = ArrayDeque<Long>()
    var maxClockDifferenceUs = 0L
        private set
    private var webAudioFrames = 0
    private var player = 0
    val toneFrames get() = webAudioFrames + player
    private var quiet = 0
    private var restricted = 0
    private var other = 0
    private var packets = 0
    private var onset = -1L
    private var steady = 0

    fun start() {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48_000, 2)
        val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
        head.put("OpusHead".toByteArray()).put(1).put(2).putShort(0).putInt(48_000).putShort(0).put(0)
        head.flip()
        format.setByteBuffer("csd-0", head)
        format.setByteBuffer("csd-1", ByteBuffer.allocate(8))
        format.setByteBuffer("csd-2", ByteBuffer.allocate(8))
        decoder.configure(format, null, null, 0)
        decoder.start()
    }

    fun accept(opus: ByteArray, timestamp: Long, waitUs: Long = 0) {
        val input = decoder.dequeueInputBuffer(100_000)
        check(input >= 0) { "Decoder could not accept audio" }
        checkNotNull(decoder.getInputBuffer(input)).put(opus)
        decoder.queueInputBuffer(input, 0, opus.size, timestamp, 0)
        timestamps.addLast(timestamp)
        check(timestamps.size <= 64) { "Opus decoder stopped producing frames" }
        packets++
        while (true) {
            val index = decoder.dequeueOutputBuffer(info, waitUs)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (index < 0) return
            try {
                val pcm = checkNotNull(decoder.getOutputBuffer(index)).order(ByteOrder.LITTLE_ENDIAN)
                if (!pcm.hasRemaining()) continue
                // Android's Opus decoder can generate a continuous output clock across input
                // timestamp gaps. Each packet here carries exactly one 20 ms stereo frame.
                check(pcm.remaining() == 3840) { "Unexpected Opus output duration" }
                val pts = timestamps.removeFirst()
                maxClockDifferenceUs = maxOf(maxClockDifferenceUs, abs(pts - info.presentationTimeUs))
                if (samples != null) samples.invoke(pcm) else listen(pcm, pts)
            } finally {
                decoder.releaseOutputBuffer(index, false)
            }
        }
    }

    private fun listen(pcm: ByteBuffer, pts: Long) {
        var peak = 0
        var cycles = 0
        var negative = false
        repeat(960) {
            val left = pcm.short.toInt()
            pcm.short
            peak = maxOf(peak, abs(left))
            if (left < -threshold) negative = true
            if (left > threshold && negative) {
                negative = false
                cycles++
            }
        }
        // Remember a partial first packet, but require two full 600 Hz packets to identify the cue.
        if (burst != null) {
            if (peak <= threshold) {
                onset = -1L
                steady = 0
            } else {
                if (onset < 0) onset = pts
                if (cycles in 11..13 && ++steady == 2) burst.invoke(onset)
            }
        }
        when {
            peak < 100 -> if (player >= 12) quiet++
            cycles in 11..13 -> {
                webAudioFrames++
                heard(600, pts)
            }
            cycles in 19..21 && webAudioFrames >= 12 -> {
                player++
                heard(1000, pts)
            }
            cycles in 27..29 -> restricted++
            else -> other++
        }
    }

    fun verify(): String {
        val detail = "Opus frames $packets, Web Audio $webAudioFrames, player $player, blocked $restricted, " +
            "silence $quiet, other $other"
        check(webAudioFrames >= 80 && player >= 85 && restricted == 0 && quiet >= 150) { detail }
        return detail
    }

    override fun close() = decoder.release()

    companion object {
        // Even an iframe on the saved origin cannot supply its own audio to the native sender.
        fun embeddedPlayer(): WebResourceResponse {
            val html = """
                <!doctype html><audio id="embedded" src="/quiet.wav"></audio>
                <script>
                embedded.onended = () => parent.frameFinished = true;
                embedded.play();
                </script>
            """.trimIndent()
            return WebResourceResponse("text/html", "UTF-8", html.byteInputStream())
        }

        fun wave(frequency: Int): WebResourceResponse {
            val data = ByteBuffer.allocate(44 + 96000 * 2).order(ByteOrder.LITTLE_ENDIAN)
            data.put("RIFF".toByteArray()).putInt(data.capacity() - 8).put("WAVEfmt ".toByteArray())
            data.putInt(16).putShort(1).putShort(1).putInt(48_000).putInt(96_000)
            data.putShort(2).putShort(16).put("data".toByteArray()).putInt(data.capacity() - 44)
            repeat(96000) { n -> data.putShort((15000 * sin(2 * PI * n * frequency / 48_000)).toInt().toShort()) }
            return WebResourceResponse("audio/wav", null, data.array().inputStream())
        }

        const val SCRIPT = """
            const ctx = new AudioContext({sampleRate:48000});
            const tone = ctx.createOscillator();
            tone.frequency.value = 600;
            tone.connect(ctx.destination);
            // Keep the same audible graph playing when a second context needs a shared mixer.
            // Either half alone is too short to meet the decoded Web Audio frame requirement.
            let second;
            setTimeout(() => {
                second = new AudioContext({sampleRate:44100});
                const silent = second.createGain();
                silent.gain.value = 0;
                silent.connect(second.destination);
            }, 1050);
            tone.onended = () => {
                tone.disconnect(ctx.destination);
                ctx.close();
                if (second) second.close();
                const player = document.createElement("audio");
                document.body.append(player);
                player.src = "/tone.wav";
                player.onended = () => {
                    // Neither an unshared cross-origin player nor a locally muted one should be heard.
                    const restricted = new Audio("https://media.invalid/quiet.wav");
                    const frame = document.createElement("iframe");
                    frame.src = "/embedded";
                    frame.hidden = true;
                    document.body.append(frame);
                    restricted.onended = () => {
                        const silent = new Audio("/quiet.wav");
                        silent.muted = true;
                        silent.onended = () => window.finished = true;
                        silent.play();
                    };
                    restricted.play();
                };
                player.play();
            };
            tone.start();
            tone.stop(ctx.currentTime + 2.25);
        """
    }
}
