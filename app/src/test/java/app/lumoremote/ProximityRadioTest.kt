/**
 * Simulates the local adapter on the JVM. No platform calls, radio activity or persistence.
 * JUnit reports incorrect capability results and queries made after a definitive result.
 */
package app.lumoremote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ProximityRadioTest {
    private class Radio(
        override val enabled: Boolean = true,
        private val supported: Boolean = true,
        private val available: Boolean = true,
    ) : ProximityRadio {
        override val supportsAdvertising: Boolean
            get() {
                check(enabled)
                return supported
            }

        override val hasAdvertiser: Boolean
            get() {
                check(enabled && supported)
                return available
            }
    }

    @Test
    fun aDisabledRadioOrMissingAdapterDoesNotImplyMissingAdvertisingSupport() {
        assertEquals(AdvertiserStatus.NO_ADAPTER, advertiserStatus { null })
        assertEquals(AdvertiserStatus.BLUETOOTH_OFF, advertiserStatus { Radio(enabled = false) })
    }

    @Test
    fun onlyAnEnabledSupportedAdapterWithAnAdvertiserIsAvailable() {
        assertEquals(AdvertiserStatus.UNSUPPORTED, advertiserStatus { Radio(supported = false) })
        assertEquals(AdvertiserStatus.UNAVAILABLE, advertiserStatus { Radio(available = false) })
        assertEquals(AdvertiserStatus.AVAILABLE, advertiserStatus { Radio() })
    }

    @Test
    fun accessDeniedAtAnyStepIsReportedWithoutAskingForPermission() {
        val denied = object : ProximityRadio by Radio() {
            override val hasAdvertiser: Boolean get() = throw SecurityException()
        }
        assertEquals(AdvertiserStatus.ACCESS_DENIED, advertiserStatus { throw SecurityException() })
        assertEquals(AdvertiserStatus.ACCESS_DENIED, advertiserStatus { denied })
        assertThrows(IllegalStateException::class.java) { advertiserStatus { error("Unexpected failure") } }
    }
}
