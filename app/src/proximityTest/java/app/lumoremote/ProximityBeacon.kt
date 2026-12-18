/**
 * Three synthetic, nonconnectable discovery reports for the offline TV parser comparison.
 * Synchronous, in memory only. Unknown framing or a different name fails before the manufacturer
 * check. The lab name stays in the fixture and never becomes an Android device name.
 */
package app.lumoremote

internal enum class ProximityBeacon(private val manufacturerHex: String) {
    LAB("ffff00004600"),
    VIZIO_ID("580000004600"),
    SETUP_ID("5800c1114600");

    fun field() = "07ff$manufacturerHex".hexToByteArray()

    fun report() = flags + field() + labName

    companion object {
        private val flags = byteArrayOf(2, 1, 6)
        private val labName = byteArrayOf(4, 9) + "Lab".encodeToByteArray()
        private const val FIELD_SIZE = 8

        /** Only strip the exact lab wrapper. The generic field reader still rejects names and other companies. */
        fun replay(report: ByteArray): ProximityAdvertisement? {
            val nameOffset = flags.size + FIELD_SIZE
            if (report.size != nameOffset + labName.size) return null
            if (!report.copyOfRange(0, flags.size).contentEquals(flags)) return null
            if (!report.copyOfRange(nameOffset, report.size).contentEquals(labName)) return null
            return ProximityAdvertisement.read(report.copyOfRange(0, nameOffset))
        }
    }
}
