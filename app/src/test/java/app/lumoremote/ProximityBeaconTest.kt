/**
 * Replays the three nonconnectable discovery controls on the JVM without a radio or saved state.
 * JUnit reports mismatched report bytes, lost controls and accidental acceptance of extra fields.
 * These assertions cover the phone's parsing only. They cannot assert a TV connection or PIN.
 */
package app.lumoremote

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ProximityBeaconTest {
    @Test
    fun unrelatedCompanyIsIgnoredEvenWithTheSameFlagsNameAndTargetBytes() {
        val report = ProximityBeacon.LAB.report()
        assertArrayEquals("02010607ffffff0000460004094c6162".hexToByteArray(), report)
        assertNull(ProximityBeacon.replay(report))
    }

    @Test
    fun productMismatchStillReachesTheManufacturerCheck() {
        val report = ProximityBeacon.VIZIO_ID.report()
        assertArrayEquals("02010607ff58000000460004094c6162".hexToByteArray(), report)
        val packet = checkNotNull(ProximityBeacon.replay(report))
        assertFalse(packet.inScanResponse)
        assertArrayEquals("00004600".hexToByteArray(), packet.manufacturerData())
    }

    @Test
    fun setupProductRetainsVersionAndTargetBytesWithoutRepeatingTheCompanyId() {
        val report = ProximityBeacon.SETUP_ID.report()
        assertArrayEquals("02010607ff5800c111460004094c6162".hexToByteArray(), report)
        val packet = checkNotNull(ProximityBeacon.replay(report))
        assertFalse(packet.inScanResponse)
        assertArrayEquals("c1114600".hexToByteArray(), packet.manufacturerData())
    }

    @Test
    fun onlyTheLabReaderAcceptsTheExactFlagsAndCompleteLocalName() {
        val report = ProximityBeacon.SETUP_ID.report()
        assertNull(ProximityAdvertisement.read(report))
        for (index in report.indices) {
            if (index in 7..10) continue // Opaque manufacturer body.
            val changed = report.copyOf()
            changed[index] = (changed[index].toInt() xor 1).toByte()
            assertNull(ProximityBeacon.replay(changed))
        }
        for (length in report.indices) assertNull(ProximityBeacon.replay(report.copyOf(length)))
        assertNull(ProximityBeacon.replay(report + report.copyOfRange(11, report.size)))
        assertNull(ProximityBeacon.replay(report + 0.toByte()))
    }
}
