/**
 * Checks setup navigation, field validation and Wi-Fi security in memory on the JVM. No Android
 * network, saved state or background work. Bad input must fail before a device can be contacted.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class SetupRulesTest {
    @Test
    fun addressesAreCompleteLocalIpv4Literals() {
        for (host in
            listOf(
                "10.0.2.2",
                "172.16.0.1",
                "172.31.254.1",
                "192.168.0.1",
                "169.254.1.1",
            )) assertTrue(host, isLanIpv4(host))
        for (host in
            listOf(
                "192.168.0.",
                "192.168.1",
                "10.01.0.2",
                "10.0.2.-1",
                "10.0.2.+1",
                "10.1.1.256",
                "10,0,0,2",
                "tv.local",
                "172.32.0.1",
                "127.0.0.1",
                "255.255.255.255",
                "8.8.8.8",
                "0.0.0.0",
            )) assertFalse(host, isLanIpv4(host))
    }

    @Test
    fun securitySelectionNeverSendsAPasswordToAnOpenOrAmbiguousNetwork() {
        fun point(name: String, encryption: String?) = json("NAME" to name, "EM" to encryption)
        val rows =
            homeNetworks(
                listOf(
                    point("Private", "WPA2"),
                    point("Open", "NONE"),
                    point("Open", "WEP/NONE"),
                    point("Mixed", "WPA2"),
                    point("Mixed", "none"),
                    point("Private", "WPA3"),
                    point("Hidden", null),
                    point("", null),
                    point("a".repeat(33), "WPA2"),
                )
            )
        assertEquals(listOf("Hidden", "Mixed", "Open", "Private"), rows.map { it.name })
        assertEquals(
            listOf(
                WifiSecurity.UNKNOWN,
                WifiSecurity.CONFLICT,
                WifiSecurity.OPEN,
                WifiSecurity.SECURED,
            ),
            rows.map { it.security },
        )
        rows[0].checkPassword("")
        rows[2].checkPassword("")
        rows[3].checkPassword("passphrase")
        for (index in listOf(1, 3)) assertThrows(IllegalArgumentException::class.java) {
            rows[index].checkPassword("")
        }
        for (index in listOf(1, 2)) assertThrows(IllegalArgumentException::class.java) {
            rows[index].checkPassword("passphrase")
        }
        assertThrows(IllegalArgumentException::class.java) { rows[3].checkPassword("é".repeat(65)) }
    }

    @Test
    fun manualPinIsAvailableOnlyForAnIdleTvOrWhileWatchingWifiSettings() {
        for (step in SetupStep.entries) {
            assertEquals(step == SetupStep.TV_HOTSPOT, step.canRequestSetupPin(busy = false, automaticWifi = false))
            assertFalse(step.canRequestSetupPin(busy = false, automaticWifi = true))
            assertFalse(step.canRequestSetupPin(busy = true, automaticWifi = false))
            assertFalse(step.canRequestSetupPin(busy = true, automaticWifi = true))
        }
    }

    @Test
    fun backAndColdRecoveryReturnOnlyToReusableSteps() {
        assertEquals(SetupStep.TV, SetupStep.TV_HOTSPOT.previous(true, false))
        assertEquals(SetupStep.BAR, SetupStep.BAR_HOTSPOT.previous(false, true))
        assertEquals(SetupStep.TV, SetupStep.PIN.previous(false, false))
        assertEquals(SetupStep.TV, SetupStep.CODE.previous(false, false))
        assertEquals(SetupStep.TV, SetupStep.CODE.resumeStep(false, false))
        assertEquals(SetupStep.TV_HOTSPOT, SetupStep.PIN.resumeStep(true, false))
        assertEquals(SetupStep.BAR_HOTSPOT, SetupStep.NETWORK.resumeStep(false, true))
        assertEquals(SetupStep.DEVICE_DETAILS, SetupStep.NETWORK.previous(false, false))
        assertEquals(SetupStep.BAR, SetupStep.NETWORK.resumeStep(false, false))
        assertEquals(SetupStep.TV, SetupStep.RECONNECT.resumeStep(true, false))
        assertEquals(SetupStep.BAR, SetupStep.RECONNECT.resumeStep(false, true))
        for (step in SetupStep.entries) {
            assertFalse(
                step.resumeStep(false, false) in
                    listOf(
                        SetupStep.PIN,
                        SetupStep.DEVICE_DETAILS,
                        SetupStep.RECONNECT,
                        SetupStep.NETWORK,
                    )
            )
        }
    }
}
