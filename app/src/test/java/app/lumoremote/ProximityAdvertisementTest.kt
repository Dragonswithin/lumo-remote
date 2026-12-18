/**
 * Replays synthetic BLE advertising fields on the JVM. No adapter, I/O or saved state.
 * JUnit reports malformed records that were accepted or bytes changed at the Android boundary.
 */
package app.lumoremote

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProximityAdvertisementTest {
    private val flags = byteArrayOf(2, 1, 6)
    private val sample = flags + ProximityBeacon.SETUP_ID.field()

    @Test
    fun androidTakesTheCompanyIdOnceAndTheRemainderAsOpaqueBytes() {
        assertEquals(0x0058, ProximityAdvertisement.COMPANY_ID)
        val body = "c1114600".hexToByteArray()
        val packet = checkNotNull(ProximityAdvertisement.read(sample))
        assertEquals(false, packet.inScanResponse)
        assertArrayEquals(body, packet.manufacturerData())
        assertArrayEquals(body, ProximityAdvertisement.read(ProximityBeacon.SETUP_ID.field())?.manufacturerData())
    }

    @Test
    fun allLegacySizesLeaveSpaceForFlagsAndKeepTheFullBody() {
        for (length in 1..24) {
            val body = ByteArray(length) { (0xff - it).toByte() }
            val field = byteArrayOf((length + 3).toByte(), -1, 0x58, 0) + body
            val record = flags + field
            val data = checkNotNull(ProximityAdvertisement.read(record))
            record.fill(0)
            data.manufacturerData().fill(0)
            assertArrayEquals(body, data.manufacturerData())
            assertArrayEquals(body, ProximityAdvertisement.read(field)?.manufacturerData())
        }
        val oversized = byteArrayOf(28, -1, 0x58, 0) + ByteArray(25)
        assertNull(ProximityAdvertisement.read(oversized))
        assertNull(ProximityAdvertisement.read(flags + oversized))
    }

    @Test
    fun activeScanResponsesHaveTheirOwnBudgetAndNoFlags() {
        for (length in 1..27) {
            val body = ByteArray(length) { it.toByte() }
            val response = byteArrayOf((length + 3).toByte(), -1, 0x58, 0) + body
            for (primary in listOf(byteArrayOf(), flags)) {
                val packet = checkNotNull(ProximityAdvertisement.read(primary, response))
                assertEquals(true, packet.inScanResponse)
                assertArrayEquals(body, packet.manufacturerData())
            }
        }
        val oversized = byteArrayOf(31, -1, 0x58, 0) + ByteArray(28)
        assertNull(ProximityAdvertisement.read(flags, oversized))
        assertNull(ProximityAdvertisement.read(flags, sample))
    }

    @Test
    fun duplicateOrSplitFieldsNeverGetCombinedAcrossPackets() {
        val field = ProximityBeacon.SETUP_ID.field()
        assertNull(ProximityAdvertisement.read(sample, field))
        assertNull(ProximityAdvertisement.read(byteArrayOf(2, 9, 65), field))
        for (split in 1 until field.size) {
            val partial = field.copyOfRange(0, split)
            assertNull(ProximityAdvertisement.read(partial, field.copyOfRange(split, field.size)))
            assertNull(ProximityAdvertisement.read(flags, partial))
        }
    }

    @Test
    fun truncatedRecordsAndIncorrectFieldLengthsFailClosed() {
        for (end in sample.indices) assertNull(ProximityAdvertisement.read(sample.copyOf(end)))
        for (length in 0..255) {
            if (length == sample.size - flags.size - 1) continue
            val changed = sample.copyOf().apply { this[3] = length.toByte() }
            assertNull(ProximityAdvertisement.read(changed))
        }
    }

    @Test
    fun changingEitherCompanyByteRejectsAnOtherwiseIdenticalField() {
        val field = ProximityBeacon.SETUP_ID.field()
        for (index in 2..3) {
            for (value in 0..255) {
                if (value.toByte() == field[index]) continue
                val changed = field.copyOf().apply { this[index] = value.toByte() }
                assertNull(ProximityAdvertisement.read(flags + changed))
                assertNull(ProximityAdvertisement.read(flags, changed))
            }
        }
    }

    @Test
    fun companyIdAloneWrongByteOrderAndWrongTypeAreInsufficient() {
        assertNull(ProximityAdvertisement.read(byteArrayOf(3, -1, 0x58, 0)))
        assertNull(ProximityAdvertisement.read(byteArrayOf(4, -1, 0, 0x58, 0)))
        assertNull(ProximityAdvertisement.read(byteArrayOf(4, 9, 0x58, 0, 0)))
    }

    @Test
    fun neverSilentlyStripsNamesExtraFieldsOrPadding() {
        val field = sample.copyOfRange(3, sample.size)
        val name = byteArrayOf(2, 9, 65)
        for (extra in listOf(name, field, byteArrayOf(2, 1, 6), byteArrayOf(0))) {
            assertNull(ProximityAdvertisement.read(extra + sample))
            assertNull(ProximityAdvertisement.read(sample + extra))
        }
        assertNull(ProximityAdvertisement.read(name + field))
    }
}
