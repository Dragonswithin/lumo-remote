/**
 * Checks setup hints against synthetic discovery, pairing and hotspot reads on the JVM.
 * All data stays in memory. JUnit reports model mix-ups, extra requests or unsafe assumptions
 * about Bluetooth support. No radio or real devices are used.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class TvSetupGuideTest {
    private val tv = SetupDisplay()
    private val store = DeviceStore(MemoryFile(), { "phone" }, { null }, {})
    private val wizard = DeviceSetup(tv, store) { 0L }
    private val host = "10.0.2.9"
    private val guide = TvSetupGuide.M60_D1

    @Test
    fun onlyTheExactModelNumberGetsTheCustomFirmwareNote() {
        assertEquals(R.string.tv_proximity_custom_firmware, guide.note)
        assertEquals("11.0.120.1-1", guide.testedFirmware)
        for (number in listOf("M60-D1", "  m60-d1  ", "VIZIO M60‑D1", "Vizio M60‐D1")) {
            assertEquals(guide, TvSetupGuide.forModel(number))
        }
        for (number in listOf("", "M60-D10", "M60-D1 office", "M60-D2", "M60-D1\n", "TV M60-D1")) {
            assertNull(TvSetupGuide.forModel(number))
        }
    }

    @Test
    fun localDiscoveryKeepsTheModelSeparateFromNamesAndOtherDevices() {
        tv.discovered = listOf(
            DiscoveredDevice(host, "Display", guide.number),
            DiscoveredDevice("10.0.2.10", guide.number, "X50-D2"),
            DiscoveredDevice("10.0.2.11", guide.number),
        )
        val devices = tv.nearby("tv", store.snapshot())
        assertEquals(listOf(guide, null, null), devices.map { it.guide })
        assertEquals("Display", devices.first().name)
        assertTrue(tv.nearby("soundbar", store.snapshot()).all { it.guide == null })
        assertTrue(tv.paths.isEmpty())
    }

    @Test
    fun setupListsEachTvAsItAnswersAndChecksASavedAddressOnceAfterNewTvs() {
        val prompt = wizard.startTv(host, "")
        val id = wizard.finishTv(prompt.session, "0123")
        tv.paths.clear()
        val paired = DiscoveredDevice(host, "Den")
        val first = DiscoveredDevice("10.0.2.10", "Office")
        val late = DiscoveredDevice("10.0.2.11", "Attic")
        tv.announced = listOf(listOf(paired, first), listOf(late, paired, first))
        tv.discovered = listOf(late, paired, first)
        val shown = mutableListOf<List<String>>()
        val devices = tv.nearby("tv", store.snapshot()) { list -> shown += list.map { it.name } }
        assertEquals(
            listOf(listOf("Office"), listOf("Office", "Den"), listOf("Office", "Den", "Attic")),
            shown,
        )
        assertEquals(listOf(null, id, null), devices.map { it.pairedId })
        assertEquals(listOf(INFO), tv.paths)
    }

    @Test
    fun aReportedModelOverridesDiscoveryAndAFriendlyNameNeverEnablesGuidance() {
        tv.info.put("MODEL_NAME", "X50-D2")
        tv.info.put("NAME", guide.number)
        val prompt = wizard.startTv(host, guide.number)
        assertNull(prompt.guide)
        wizard.cancelTv(prompt.session)
        tv.info.remove("MODEL_NAME")
        assertNull(wizard.startTv(host, "").guide)
        assertEquals("", reportedModel(tv.info))
        assertEquals("X50-D2", reportedModel(tv.info, "X50-D2"))
    }

    @Test
    fun aGenericLabelDoesNotHideASpecificModelInSystemInfoOrDiscovery() {
        tv.info.put("MODEL_NAME", " SmartCast TV ")
        tv.info.put("SYSTEM_INFO", json("MODEL_NAME" to guide.number))
        val prompt = wizard.startTv(host, "X50-D2")
        assertEquals(guide.number, prompt.model)
        assertEquals(guide, prompt.guide)
        wizard.cancelTv(prompt.session)
        tv.info.put("SYSTEM_INFO", json("MODEL_NAME" to "Unknown"))
        assertEquals("", reportedModel(tv.info))
        assertEquals(guide, wizard.startTv(host, guide.number).guide)
    }

    @Test
    fun aDiscoveryNameCanLabelThePromptButOnlyAModelFieldSelectsTheGuide() {
        tv.info.remove("MODEL_NAME")
        val named = wizard.startTv(host, "", fallbackName = guide.number)
        assertEquals(guide.number, named.model)
        assertNull(named.guide)
        wizard.cancelTv(named.session)
        val identified = wizard.startTv(host, guide.number, fallbackName = "Display")
        assertEquals(guide.number, identified.model)
        assertEquals(guide, identified.guide)
    }

    @Test
    fun bluetoothFlagsAndUntrustedLabelsCannotSelectAModelOrAConnectionMethod() {
        for (ble in listOf(false, true)) {
            tv.info.put("CAPABILITIES", json("BLE" to ble))
            tv.info.put("MODEL_NAME", "M60-D1")
            val known = wizard.startTv(host, "")
            assertEquals(guide, known.guide)
            assertFalse(known.hotspot)
            wizard.cancelTv(known.session)
            tv.info.put("MODEL_NAME", "X50-D2")
            val other = wizard.startTv(host, "")
            assertNull(other.guide)
            wizard.cancelTv(other.session)
        }
        assertNull(TvSetupGuide.forModel(reportedModel(json("MODEL_NAME" to "M60-D1\n"))))
        assertEquals("", reportedModel(json("MODEL_NAME" to 10, "NAME" to "M60-D1")))
        assertTrue(tv.paths.all { it in listOf(INFO, "/pairing/start", "/pairing/cancel") })
    }

    @Test
    fun verifiedTvReportTakesPrecedenceWhenRediscoveringASavedTv() {
        tv.info.put("MODEL_NAME", "X50-D2")
        val prompt = wizard.startTv(host, "")
        val id = wizard.finishTv(prompt.session, "0123")
        tv.discovered = listOf(DiscoveredDevice(host, "Display", guide.number))
        val found = tv.nearby("tv", store.snapshot()).single()
        assertEquals(id, found.pairedId)
        assertNull(found.guide)
    }

    @Test
    fun hotspotAndRetryUseTheActualModelWithoutProbingBluetoothOrChangingPairing() {
        tv.info.remove("MODEL_NAME")
        tv.info.put("SYSTEM_INFO", json("MODEL_NAME" to "VIZIO M60-D1"))
        tv.info.put("CAPABILITIES", json("BLE" to false))
        val prompt = wizard.startHotspotTv(SetupHotspot(host, { true }, tv))
        assertEquals(guide, prompt.guide)
        assertTrue(prompt.hotspot)
        assertEquals(listOf(INFO, "/pairing/start"), tv.paths)
        assertEquals(guide, wizard.requestNewPin(prompt.session).guide)
        assertEquals(listOf(INFO, "/pairing/start", "/pairing/cancel", "/pairing/start"), tv.paths)
        assertTrue(store.snapshot().rows("devices").isEmpty())
    }
}
