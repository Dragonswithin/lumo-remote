/**
 * Scores signed RTP onset differences after startup in the synthetic Cast check.
 * Negative means audio led the picture. Pure test code, with no I/O, clocks or saved data.
 * Missing pairs or an absent step down cannot pass the load check.
 */
package app.lumoremote.testing

import kotlin.math.abs

internal class CastCueTiming(offsetsUs: List<Long>) {
    private val offsets = offsetsUs.sorted()
    val medianUs: Double? = if (offsets.isEmpty()) null else {
        (offsets[(offsets.size - 1) / 2] + offsets[offsets.size / 2]) / 2.0
    }
    val outside80 get() = offsets.count { abs(it) > 80_000 }
    val early get() = offsets.count { it < -60_000 }
    val late get() = offsets.count { it > 125_000 }
    val synchronized get() = offsets.isNotEmpty() && outside80 == 0

    fun underLoad(stepDownUs: Long?): Boolean {
        val median = medianUs ?: return false
        return offsets.size >= 6 && early == 0 && late == 0 && abs(median) <= 45_000 &&
            stepDownUs != null && stepDownUs in 0L..4_000_000L
    }
}
