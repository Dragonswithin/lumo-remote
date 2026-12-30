/**
 * Measures the pulses of the synthetic Cast test page. The relay worker copies bounded complete
 * access units into memory. Only after shutdown does the instrumentation worker decode the cues and
 * verify the picture size of each new sequence. Load checks inspect every scheduled cue even
 * when its tone was absent. The 18 s budget allows partial results for a gap,
 * timeout or unsupported codec. No storage, device calls, real page content or playback.
 * Receiver timing requires actual playout reports.
 */
package app.lumoremote.testing

import android.os.SystemClock
import app.lumoremote.CastStream
import app.lumoremote.CastVideo
import java.nio.ByteBuffer
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

internal class CastTvCues(picture: CastStream, sound: CastStream) {
    private class Sample(val pts: Int, val id: Int, val key: Boolean, val bytes: ByteArray)
    private val video = Track(picture, 1_048_576)
    private val audio = Track(sound, 16_384)
    private var retained = 0
    private var limited = false

    /** Only the local sender's monotonically timestamped first transmissions are relevant. */
    private inner class Track(val stream: CastStream, capacity: Int) {
        val samples = mutableListOf<Sample>()
        private val pending = ByteBuffer.allocate(capacity)
        private var stamp = -1
        private var id = -1
        private var nextPart = 0

        fun add(data: ByteBuffer) {
            val pts = data.getInt(4)
            if (pts < stamp) return
            if (pts > stamp) {
                val wire = data[13].toInt() and 255
                id += (wire - id) and 255
                stamp = pts
                nextPart = 0
                pending.clear()
            }
            val part = data.getShort(14).toInt() and 65535
            if (part != nextPart || data.limit() - 19 > pending.remaining()) return
            data.position(19)
            pending.put(data)
            nextPart++
            if (part != (data.getShort(16).toInt() and 65535)) return
            nextPart = -1
            val length = pending.position()
            if (retained + length > 36 * 1024 * 1024 || samples.size >= 10_000) {
                limited = true
                return
            }
            samples += Sample(pts, id, data[12].toInt() and 128 != 0, pending.array().copyOf(length))
            retained += length
        }
    }

    fun record(packet: ByteBuffer, picture: Boolean) {
        if (!limited) (if (picture) video else audio).add(packet)
    }

    private class Reader(private val stream: CastStream) {
        private val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        private val key = SecretKeySpec(stream.key, "AES")

        fun read(sample: Sample): ByteArray {
            val iv = ByteBuffer.wrap(stream.mask.copyOf())
            iv.putInt(8, iv.getInt(8) xor sample.id)
            cipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(iv.array()))
            return cipher.doFinal(sample.bytes)
        }
    }

    private val trace = CastCueTrace()
    private val tones get() = trace.tones
    private val flashes = mutableListOf<Long>()
    private var deadline = 0L
    private var decoded = 0
    private var decoderDifference = 0L
    private var calibrationUs: Long? = null
    var roundTrip = false
        private set
    var synchronizedUnderLoad = false
        private set
    private var fallbackHd = false
    private val starts = mutableListOf<Int>()
    private val sizes = mutableListOf<String>()
    var verified = false
        private set

    // Each change of H.264 sequence starts with an independent picture. The sequence identifies
    // a change of encoder settings. The actual image crop below determines the picture size.
    private fun sequences(): String {
        val reader = Reader(video.stream)
        val forms = mutableListOf<ByteArray>()
        val changes = mutableListOf<String>()
        var last = -1
        for ((index, sample) in video.samples.withIndex()) {
            if (!sample.key) continue
            val params = castSequenceParameters(reader.read(sample))
            val form = forms.indexOfFirst { it.contentEquals(params) }.takeIf { it >= 0 }
                ?: forms.size.also { forms += params }
            if (last == form) continue
            starts += index
            if (form == 0 && last == 1) roundTrip = true
            changes += "$form@${sample.pts / 90}"
            last = form
        }
        return changes.take(10).joinToString(",")
    }

    /** At -30 dBFS the peak is about 1036 on a 16-bit channel, less after stereo panning. */
    private fun listen() {
        val reader = Reader(audio.stream)
        CastAudioCheck(threshold = 550, block = trace::block).use {
            it.start()
            for (sample in audio.samples) {
                if (SystemClock.elapsedRealtime() >= deadline) return
                it.accept(reader.read(sample), sample.pts * 1000L / 48, waitUs = 250L)
            }
            decoderDifference = it.maxClockDifferenceUs
        }
    }

    /** Replay a captured burst locally twice. On the second pass insert a 100 ms RTP gap in
     * the preceding silence. A decoder clock based on sample count will miss this change.
     * Neither pass alters any measurement or transmits another packet.
     */
    private fun calibrate() {
        val first = tones.firstOrNull() ?: return
        val at = audio.samples.indexOfFirst { it.pts * 1000L / 48 == first }
        if (at < 12 || at + 10 >= audio.samples.size) return
        val packets = audio.samples.subList(at - 12, at + 11)
        val reader = Reader(audio.stream)
        fun measure(gap: Int): Long {
            val copy = CastCueTrace()
            CastAudioCheck(threshold = 550, block = copy::block).use { decoder ->
                decoder.start()
                for ((index, sample) in packets.withIndex()) {
                    val rtp = if (index < 8) sample.pts else sample.pts + gap
                    decoder.accept(reader.read(sample), rtp * 1000L / 48, waitUs = 5000)
                }
            }
            return copy.tones.first()
        }
        calibrationUs = measure(4800) - measure(0)
        check(calibrationUs == 100_000L)
    }

    /** Drain each sequence before restarting on the next independent frame, keeping the original RTP clock. */
    private fun watch(mode: CastVideo, allowResize: Boolean) {
        val reader = Reader(video.stream)
        val windows = if (allowResize) (tones + trace.schedule).sorted() else tones
        var dark = false
        var size: CastVideo? = null
        fun inspect(luma: Int, timestamp: Long) {
            decoded++
            if (allowResize) trace.picture(luma, timestamp)
            if (luma < 90) dark = true
            if (luma > 180 && dark) {
                if (flashes.isEmpty() || timestamp - flashes.last() >= 500_000) flashes += timestamp
                dark = false
            }
        }

        for ((part, start) in starts.withIndex()) {
            if (SystemClock.elapsedRealtime() >= deadline) return
            val end = starts.getOrNull(part + 1) ?: video.samples.size
            val initialPts = video.samples[start].pts * 1000L / 90
            var first = true
            fun inspectSize(actual: CastVideo, timestamp: Long) {
                if (first) {
                    check(timestamp == initialPts) { "Missing initial picture of a Cast sequence" }
                    first = false
                }
                if (actual != size) {
                    sizes += "${actual.width}x${actual.height}@$timestamp"
                    if (size == null) {
                        fallbackHd = actual != mode
                    } else {
                        check(allowResize && !fallbackHd && timestamp == initialPts) { "Unexpected Cast size change" }
                    }
                    size = actual
                }
            }

            val decoder = mode.softwareDecoder()
            try {
                var lastId = -2
                var through = -1L
                for (index in start until end) {
                    if (SystemClock.elapsedRealtime() >= deadline) return
                    val sample = video.samples[index]
                    val pts = sample.pts * 1000L / 90
                    if (sample.key) {
                        var stop = index
                        while (stop + 1 < end && !video.samples[stop + 1].key) stop++
                        val last = video.samples[stop].pts * 1000L / 90
                        val pulse = windows.lastOrNull { it in (pts - 1_000_000L)..(last + 1_000_000L) }
                        through = if (pulse == null) -1L else pulse + 1_000_000L
                    }
                    // Observe startup and every new form even if the next pulse is many seconds away.
                    if (index != start && (pts > through || !sample.key && sample.id != lastId + 1)) {
                        lastId = -2
                        continue
                    }
                    lastId = sample.id
                    mode.decode(decoder, reader.read(sample), pts, 500, ::inspectSize, ::inspect)
                }
                val lastPts = video.samples[end - 1].pts * 1000L / 90
                mode.decode(decoder, null, lastPts + 1, inspectSize = ::inspectSize, inspect = ::inspect)
                check(!first) { "No decoded picture for Cast sequence" }
            } finally {
                decoder.release()
            }
        }
    }

    fun measure(
        mode: CastVideo,
        videoTime: (Int) -> Int?,
        audioTime: (Int) -> Int?,
        allowResize: Boolean = false,
    ): String {
        // Leave time to release the codec after the last bounded dequeue.
        deadline = SystemClock.elapsedRealtime() + 17_600
        var sequence = "unavailable"
        var controls = ""
        var step: Long? = null
        val lost = (video.samples.lastOrNull()?.id ?: -1) + 1 - video.samples.size
        val status = try {
            sequence = sequences()
            step = starts.getOrNull(1)?.let { video.samples[it].pts * 1000L / 90 }
            listen()
            calibrate()
            watch(mode, allowResize)
            if (allowResize && tones.isNotEmpty()) controls = " " + trace.controls()
            when {
                SystemClock.elapsedRealtime() >= deadline -> "timeout"
                limited -> "captureLimit"
                tones.isEmpty() -> "noTone"
                flashes.isEmpty() -> "noFlash"
                else -> "complete"
            }
        } catch (error: Exception) {
            "decodeError-${error.javaClass.simpleName}"
        } finally {
            video.samples.clear()
            audio.samples.clear()
        }
        val pairs = mutableListOf<String>()
        val settled = mutableListOf<Long>()
        val available = flashes.toMutableList()
        for (tone in tones) {
            val flash = available.minByOrNull { abs(tone - it) } ?: break
            if (abs(tone - flash) > 1_000_000L) continue
            available.remove(flash)
            if (tone >= 3_000_000) settled += tone - flash
            val a = audioTime(((tone * 48 + 500) / 1000).toInt())
            val v = videoTime(((flash * 90 + 500) / 1000).toInt())
            val played = if (a != null && v != null) "$a/$v/${a - v}" else "absent"
            val delta = String.format(Locale.ROOT, "%+.1f", (tone - flash) / 1000.0)
            pairs += "${tone / 1000}/${flash / 1000}/$delta:$played"
        }
        val timing = CastCueTiming(settled)
        val median = timing.medianUs?.let { String.format(Locale.ROOT, "%+.1f", it / 1000) } ?: "absent"
        verified = status == "complete" && calibrationUs == 100_000L && !fallbackHd && pairs.isNotEmpty() &&
            (allowResize || timing.synchronized)
        synchronizedUnderLoad = timing.underLoad(step)
        return "encoderSequenceMs=$sequence returnedTo60=$roundTrip fallbackHd=$fallbackHd " +
            "decodedSizePtsUs=${sizes.take(10).joinToString(",").ifEmpty { "absent" }} " +
            "maxDecoderClockErrorMs=${decoderDifference / 1000} measuredShiftMs=${calibrationUs?.div(1000)} " +
            "cueDecode=$status decodedV=$decoded missingV=$lost tones=${tones.size} flashes=${flashes.size} " +
            "after3s=${settled.size} outside80ms=${timing.outside80} medianMs=$median " +
            "earlyOver60=${timing.early} lateOver125=${timing.late} firstStepMs=${step?.div(1000) ?: -1} " +
            "pairs=${pairs.size} firstAudible20msPacket/flash/audioMinusVideoMs PTS:PLAYED_OUT " +
            pairs.joinToString(" ").ifEmpty { "absent" } + controls + if (allowResize) " " + trace.report() else ""
    }
}
