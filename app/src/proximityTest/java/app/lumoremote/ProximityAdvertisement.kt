/**
 * Converts synthetic legacy BLE advertising and scan response records into Android manufacturer data.
 * Pure, synchronous and memory-only. Rejects ambiguous or unsupported records without partial data.
 * A matching envelope says nothing about a TV, a supported product or an authenticated pairing.
 */
package app.lumoremote

internal class ProximityAdvertisement private constructor(
    val inScanResponse: Boolean,
    private val body: ByteArray,
) {
    fun manufacturerData() = body.copyOf()

    companion object {
        const val COMPANY_ID = 0x0058
        private const val MAX_LEGACY_BYTES = 31
        private const val FLAGS_BYTES = 3
        private const val FIELD_HEADER_BYTES = 2
        private const val COMPANY_BYTES = 2
        private const val MANUFACTURER_TYPE = 0xff

        /** A single complete manufacturer field must fit in one of the two separate records. */
        fun read(primary: ByteArray, scanResponse: ByteArray = byteArrayOf()): ProximityAdvertisement? {
            if (primary.size > MAX_LEGACY_BYTES || scanResponse.size > MAX_LEGACY_BYTES) return null
            val flags = primary.size >= FLAGS_BYTES && primary[0].toInt() == 2 && primary[1].toInt() == 1
            val offset = if (flags) FLAGS_BYTES else 0
            // Reserve the stack's flags on the primary packet even when omitted in the fixture.
            if (primary.size - offset > MAX_LEGACY_BYTES - FLAGS_BYTES) return null
            val response = scanResponse.isNotEmpty()
            if (response && primary.size != offset) return null
            val record = if (response) scanResponse else primary
            val start = if (response) 0 else offset
            val size = record.size - start
            if (size <= FIELD_HEADER_BYTES + COMPANY_BYTES || record[start].toInt() != size - 1) return null
            if ((record[start + 1].toInt() and 0xff) != MANUFACTURER_TYPE) return null
            val company = (record[start + 2].toInt() and 0xff) or ((record[start + 3].toInt() and 0xff) shl 8)
            if (company != COMPANY_ID) return null
            val body = record.copyOfRange(start + FIELD_HEADER_BYTES + COMPANY_BYTES, record.size)
            return ProximityAdvertisement(response, body)
        }
    }
}
