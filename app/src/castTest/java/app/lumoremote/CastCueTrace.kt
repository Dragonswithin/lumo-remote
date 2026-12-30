/**
 * Checks the 40 s synthetic clip on the instrumentation thread or in JVM tests. Stores only
 * packet statistics and frame times in memory. A missing burst does not suppress its picture
 * window. This is a diagnostic of the transmitted timeline, independent of playout. No I/O.
 */
package app.lumoremote.testing

internal class CastCueTrace {
    private class Block(val pts: Long, val peak: Int, val cycles: Int, val firstSample: Int)
    private val blocks = mutableListOf<Block>()
    private val dark = mutableListOf<Long>()
    private val bright = mutableListOf<Long>()
    private var onset = -1L
    private var steady = 0
    val tones = mutableListOf<Long>()

    /** Keep the partial first packet. Require two full 600 Hz packets between quiet packets. */
    fun block(pts: Long, peak: Int, cycles: Int, firstSample: Int) {
        blocks += Block(pts, peak, cycles, firstSample)
        if (firstSample < 0) {
            onset = -1L
            steady = 0
        } else {
            if (onset < 0) onset = pts
            if (cycles in 11..13 && ++steady == 2 && (tones.isEmpty() || onset - tones.last() >= 500_000)) {
                tones += onset
            }
        }
    }

    // WebView startup varies. Estimate its phase once using the five-second cadence.
    // Every slot remains visible even with no corresponding tone or no audio at all.
    val schedule: List<Long>
        get() {
            val phase = tones.map { it % 5_000_000L }.sorted()
            val first = phase.getOrNull(phase.size / 2) ?: 1_000_000L
            return List(8) { first + it * 5_000_000L }
        }

    fun picture(luma: Int, pts: Long) {
        if (luma < 90) dark += pts
        if (luma > 180) bright += pts
    }

    /**
     * After Stop, replay three full blocks using a decoded 600 Hz block from the clip.
     * Keep the picture fixed. Shift audio on its 48 kHz clock or silence only the middle
     * block. The latter leaves two strong blocks with no qualifying pair. No packet is sent.
     */
    fun controls(): String {
        val tone = blocks.first { it.cycles in 11..13 }
        val quiet = blocks.first { it.firstSample < 0 }
        fun replay(advance: Int, split: Boolean = false): CastCueTrace {
            val copy = CastCueTrace()
            copy.picture(20, 933_333)
            copy.picture(220, 1_000_000)
            repeat(5) { n ->
                val block = if (n == 0 || n == 4 || split && n == 2) quiet else tone
                val ticks = 48_000L + (n - 1) * 960 - advance
                copy.block(ticks * 1000 / 48, block.peak, block.cycles, block.firstSample)
            }
            return copy
        }
        fun offset(advance: Int) = replay(advance).let { it.tones.single() - it.bright.single() }
        check(offset(0) == 0L)
        val early = listOf(offset(4080), offset(3542))
        val split = replay(0, split = true)
        val timing = CastCueTiming(early + List(4) { 0L })
        check(timing.early == 2 && !timing.underLoad(1_000_000))
        check(split.bright.size == 1 && split.tones.isEmpty())
        return "controlEarlyUs=${early.joinToString(",")} splitTone=absent splitFlash=present"
    }

    fun report(): String = schedule.withIndex().joinToString(" ") { (index, center) ->
        val window = (center - 1_000_000)..(center + 1_000_000)
        val audio = blocks.filter { it.pts in window }
        val rise = audio.firstOrNull { it.firstSample >= 0 }?.let { it.pts + it.firstSample * 1000L / 48 }
        val flash = bright.firstOrNull { it in window }
        val before = dark.lastOrNull { it in window && (flash == null || it < flash) }
        val gap = audio.zipWithNext { a, b -> b.pts - a.pts }.maxOrNull()
        val full = audio.count { it.cycles in 11..13 }
        val shape = audio.joinToString("") {
            when {
                it.firstSample < 0 -> "q"
                it.cycles in 11..13 -> "t"
                else -> "p"
            }
        }.trim('q').take(16).ifEmpty { "none" }
        val peak = audio.maxOfOrNull { it.peak }
        val tone = tones.firstOrNull { it in window }
        "s${1 + index * 5}[n=${audio.size},gapUs=${gap ?: -1},shape=$shape,peak=${peak ?: -1},full=$full," +
            "toneUs=${tone ?: -1},riseUs=${rise ?: -1},darkUs=${before ?: -1},flashUs=${flash ?: -1}]"
    }
}
