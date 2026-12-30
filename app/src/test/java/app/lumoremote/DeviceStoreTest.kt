/**
 * Exercises safe startup, migration, display preferences and retry on the JVM with in-memory files.
 * No real devices, credentials or disk I/O. Failed reads and writes must preserve the saved data.
 */
package app.lumoremote

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class DeviceStoreTest {
    private val file = MemoryFile()
    private var cleared = false

    private fun open(source: SavedFile = file) =
        DeviceStore(source, { "fixture" }, { null }, { cleared = true })

    @Test
    fun bluetoothAddressBelongsToAnExplicitlyChosenPairingUntilOffOrRepaired() {
        val store = open()
        val details = json("host" to "192.168.3.4", "pin" to "p", "auth" to "test", BACKUP_PAIR to "one")
        val id = store.update { remember(it, "tv", details) }
        val pair = checkNotNull(store.bluetooth(id))
        assertTrue(store.currentBluetooth(pair))
        assertNull(pair.saved)
        val target = BluetoothAddress("C1:45:67:89:AB:01", 241)
        store.saveBluetooth(pair, target)
        assertEquals(target, open().bluetooth(id)?.saved)
        store.saveBluetooth(pair, null)
        assertNull(open().bluetooth(id)?.saved)
        store.saveBluetooth(pair, target)
        val bar = store.update { remember(it, "soundbar", json("host" to "192.168.3.5", "pin" to "b")) }
        assertNull(store.bluetooth(bar))
        assertFalse(store.currentBluetooth(pair))
        assertEquals(id, store.update { remember(it, "tv", details.put(BACKUP_PAIR, "two")) })
        assertNull(open().bluetooth(id)?.saved)
        assertThrows(IllegalArgumentException::class.java) { store.saveBluetooth(pair, target) }
        store.update { removeDevice(it, id) }
        assertNull(open().bluetooth(id))
    }

    private fun saved(id: String, host: String, pin: String) =
        """{"id":"$id","kind":"tv","host":"$host","port":7345,"pin":"$pin","auth":"a","model":"M","serial":"$id"}"""

    @Test
    fun savedRemotesOfEarlierVersionsStayAsTheyAreAndCanBeJoinedByATvWithoutAnAddress() {
        val before = """{"devices":[${saved("one", "192.168.3.4", "p1")}],"selected":"one","setup_complete":true}"""
        file.replace(before.toByteArray())
        val store = open()
        assertEquals(before, file.read().decodeToString())
        val code = setupCode()
        assertNull(store.codeTv(code))
        val roster = store.saveCodeTv(code, CodeTv("key", "M2", "S-2"), "Lumo Remote")
        assertEquals(listOf("192.168.3.4", NO_ADDRESS), roster.devices.map { it.host })
        assertEquals("M2" to "Bluetooth", roster.current?.let { it.model to it.place })

        // The rules of every earlier version's loader, whose failure would hide all saved remotes.
        val rows = org.json.JSONObject(file.read().decodeToString()).rows("devices")
        for (row in rows) {
            assertTrue(row.getString("host").isNotBlank() && row.getInt("port") in 1..65535)
            assertTrue(row.getString("pin").isNotEmpty() && row.getString("auth").isNotEmpty())
        }
        assertFalse(isLanIpv4(NO_ADDRESS))
        assertEquals("p1", rows.first().getString("pin"))

        val again = open()
        val pair = checkNotNull(again.bluetooth(rows.last().getString("id")))
        assertEquals(code.address, pair.saved)
        assertEquals("M2", again.codeTv(code)?.model)
    }

    @Test
    fun televisionsWithoutAnAddressNeverMixAndKeepBluetoothWhenTheirAddressIsFound() {
        val store = open()
        val first = setupCode()
        val second = (ScannedCode.read(setupCodeBytes(pin = ByteArray(32) { 7 })) as ScannedCode.Lumo).code
        store.saveCodeTv(first, CodeTv("k1", "M", ""), "Lumo Remote")
        store.saveCodeTv(second, CodeTv("k2", "M", "S-2"), "Lumo Remote")
        val rows = store.snapshot().rows("devices")
        assertEquals(listOf("k1", "k2"), rows.map { it.getString("auth") })

        // Pairing one again replaces its key only.
        store.saveCodeTv(first, CodeTv("k3", "", ""), "Lumo Remote")
        assertEquals(listOf("k3", "k2"), store.snapshot().rows("devices").map { it.getString("auth") })
        assertEquals("M", store.snapshot().rows("devices").first().getString("model"))

        val id = rows.last().getString("id")
        store.update { state ->
            moveDeviceAddress(state, state.rows("devices").last(), "192.168.3.9", "S-2")
        }
        assertEquals("192.168.3.9", store.bluetooth(id)?.tv?.endpoint?.host)
        assertEquals(second.address, store.bluetooth(id)?.saved)

        // A new code for a TV already met on the network keeps that address.
        store.saveCodeTv(second, CodeTv("k4", "M", "S-2"), "Lumo Remote")
        assertEquals("192.168.3.9" to "k4", store.bluetooth(id)?.tv?.endpoint?.let { it.host to it.auth })
    }

    @Test
    fun malformedOrUnpairedRowsCannotActivateBluetooth() {
        val store = open()
        val id = store.update { remember(it, "tv", json("host" to "192.168.3.4", "pin" to "p", "auth" to "a")) }
        store.update {
            it.rows("devices").single().put(BLUETOOTH_CONTROL, json("ENABLED" to true, "PSM" to "129"))
        }
        assertNull(checkNotNull(store.bluetooth(id)).saved)
        store.update { it.rows("devices").single().remove("auth") }
        assertNull(store.bluetooth(id))
    }

    @Test
    fun artworkRequiresExplicitChoicesAndKeepsOtherPreferences() {
        assertEquals(ArtworkOptions(), open().artworkOptions())
        file.replace("""{"devices":[],"home_app":"42","download_app_icons":"true"}""".toByteArray())
        val store = open()
        assertEquals(ArtworkOptions(), store.artworkOptions())
        store.saveArtwork(ArtworkOptions(sites = true))
        assertEquals(ArtworkOptions(sites = true), open().artworkOptions())
        store.saveArtwork(ArtworkOptions(apps = true))
        assertEquals(ArtworkOptions(apps = true), open().artworkOptions())
        store.saveArtwork(ArtworkOptions())
        assertEquals(ArtworkOptions(), open().artworkOptions())
        assertEquals("42", open().snapshot().string("home_app"))
    }

    @Test
    fun fullScreenDefaultsOnForNewAndExistingInstallsWithoutASavedChoice() {
        assertTrue(DeviceRoster(emptyList(), null, false, null).fullScreen)
        assertTrue(publicDevices(open().snapshot()).fullScreen)
        file.replace("""{"devices":[],"auto_dim":false}""".toByteArray())
        val restored = publicDevices(open().snapshot())
        assertTrue(restored.fullScreen)
        assertFalse(restored.autoDim)
    }

    @Test
    fun fullScreenStartsWithAndroid11AndKeepsTheSavedChoiceOnAndroid10() {
        assertTrue(fullScreenAvailable(FULL_SCREEN_API))
        assertTrue(fullScreenAvailable(37))
        assertFalse(fullScreenAvailable(FULL_SCREEN_API - 1))
        // The saved switch is untouched, so it applies again after an Android update.
        assertTrue(DeviceRoster(emptyList(), null, false, null).fullScreen)
    }

    @Test
    fun fullScreenOptOutFollowsThePhoneAcrossRemotesAndRestarts() {
        val store = open()
        store.saveAutoDim(false)
        val tv =
            store.update {
                remember(it, "tv", json("host" to "display", "pin" to "p", "auth" to "test"))
            }
        val bar = store.update { remember(it, "soundbar", json("host" to "bar", "pin" to "p")) }
        val original = publicDevices(store.snapshot())
        assertEquals(original.copy(fullScreen = false), store.saveFullScreen(false))
        store.saveGroupVisible(true)
        for (id in listOf(tv, "all", bar)) {
            store.update { selectDevice(it, id) }
            val restored = publicDevices(open().snapshot())
            assertFalse(restored.fullScreen)
            assertFalse(restored.autoDim)
            assertEquals(id, restored.selected)
        }
        assertFalse(store.saveAutoDim(true).fullScreen)
        assertTrue(store.saveFullScreen(true).fullScreen)
        val restored = publicDevices(open().snapshot())
        assertTrue(restored.fullScreen)
        assertTrue(restored.autoDim)
        assertEquals(original.devices, restored.devices)
    }

    @Test
    fun failedFullScreenSaveKeepsThePreviousChoice() {
        val store = open()
        val saved = store.saveFullScreen(true)
        file.fail = true
        assertThrows(IOException::class.java) { store.saveFullScreen(false) }
        assertEquals(saved, publicDevices(store.snapshot()))
        assertEquals(saved, publicDevices(open().snapshot()))
    }

    @Test
    fun aWriteThatReturnsWithoutSavingNeverPublishesNewPreferences() {
        val previous = open().saveAutoDimLevel(7)
        val ignored = object : SavedFile by file {
            override fun replace(bytes: ByteArray) = Unit
        }
        val session = open(ignored)
        assertThrows(IOException::class.java) { session.saveAutoDimLevel(22) }
        assertEquals(previous, publicDevices(session.snapshot()))
        assertEquals(previous, publicDevices(open().snapshot()))
    }

    @Test
    fun damagedRecordsStayPrivateAndAreNeverReplacedOnRetry() {
        for (record in
            listOf(
                "{\"auth\":\"test-marker\",",
                "{\"devices\":\"test-marker\"}",
                "{\"devices\":[{}],\"auth\":\"test-marker\"}",
                "{\"devices\":[]}test-marker",
                "{\"shortcuts\":[{\"type\":\"link\"}],\"auth\":\"test-marker\"}",
                "[\"test-marker\"]",
            )) {
            val original = record.toByteArray()
            file.replace(original)
            repeat(2) {
                val error = assertThrows(UnreadableRemotes::class.java) { open() }
                assertFalse(error.toString().contains("test-marker"))
                assertNull(error.cause)
                assertArrayEquals(original, file.read())
                assertFalse(cleared)
            }
        }
    }

    @Test
    fun displayOnlyExplicitGuidanceAndNeverRawExceptionText() {
        val marker = "test-marker"
        val exceptions =
            listOf(
                org.json.JSONException(marker),
                IllegalArgumentException(marker),
                IllegalStateException(marker),
                java.net.URISyntaxException(marker, marker),
                java.net.SocketTimeoutException(marker),
                javax.net.ssl.SSLException(marker),
                RemoteException(marker, marker),
                SecurityException(marker),
                IndexOutOfBoundsException(marker),
                RemoteException(marker, "INVALID_PARAMETER"),
            )
        for (failure in exceptions) {
            val advice = failure.userMessage()
            assertTrue(advice.id != 0)
            assertTrue(advice.arguments.isEmpty())
        }
        val reason = Guidance(R.string.saved_remotes_unreadable)
        assertEquals(
            reason,
            assertThrows(IllegalArgumentException::class.java) { requireInput(false) { reason } }
                .userMessage(),
        )
        assertEquals(reason, ConnectionProblem(reason, IOException(marker)).userMessage())
        assertEquals(
            reason,
            assertThrows(IllegalStateException::class.java) { unavailable(reason) }.userMessage(),
        )
    }

    @Test
    fun ioFailureIsSafeAndRetryCanRecover() {
        val unavailable =
            object : SavedFile {
                override fun read(): ByteArray = throw IOException("test-marker")

                override fun replace(bytes: ByteArray) = error("unexpected write")
            }
        assertThrows(UnreadableRemotes::class.java) { open(unavailable) }
        assertFalse(cleared)
        file.replace("{\"devices\":[],\"setup_complete\":true}".toByteArray())
        assertTrue(publicDevices(open().snapshot()).complete)
        assertTrue(cleared)
    }

    @Test
    fun makerChoosesThePortAndSurvivesARewrite() {
        file.replace(
            """{"devices":[
                {"id":"samsung","kind":"tv","host":"tv","pin":"p","auth":"a","maker":"samsung"},
                {"id":"vizio","kind":"tv","host":"other","pin":"p","auth":"a"},
                {"id":"bar","kind":"soundbar","host":"speaker","pin":"p"}
            ]}"""
                .toByteArray()
        )
        val store = open()
        val rows = store.snapshot().rows("devices").associateBy { it.string("id") }
        assertEquals(DeviceMaker.SAMSUNG, PairedDevice.read(rows.getValue("samsung")).maker)
        assertEquals(SamsungProtocol.PORT, PairedDevice.read(rows.getValue("samsung")).endpoint.port)
        assertEquals(DeviceMaker.VIZIO, PairedDevice.read(rows.getValue("vizio")).maker)
        assertEquals(7345, PairedDevice.read(rows.getValue("vizio")).endpoint.port)
        assertEquals(DeviceMaker.VIZIO, PairedDevice.read(rows.getValue("bar")).maker)
        assertEquals(9000, PairedDevice.read(rows.getValue("bar")).endpoint.port)
        store.saveArtwork(ArtworkOptions(sites = true))
        val again = open()
        val reloaded = again.snapshot().rows("devices").associateBy { it.string("id") }
        assertEquals(SamsungProtocol.PORT, PairedDevice.read(reloaded.getValue("samsung")).endpoint.port)
    }

    @Test
    fun aSamsungTvNeverGetsASmartCastConnection() {
        var requests = 0
        val transport = DeviceTransport { _, _, _, _ -> error("request ${++requests}") }
        val samsung = PairedDevice("s", "tv", "QN00TEST", Endpoint("192.168.1.9", 8002, "p", "t", DeviceMaker.SAMSUNG))
        val refused = assertThrows(IllegalStateException::class.java) { samsung.connect(transport) }
        assertEquals(Guidance(R.string.issue_needs_smartcast), refused.userMessage())
        assertEquals(0, requests)
        val vizio = PairedDevice("v", "tv", "", Endpoint("192.168.1.8", 7345, "p", "a"))
        assertEquals(vizio.endpoint, vizio.connect(transport).peer)
        // The two makes never share a pooled client, even at one address and port.
        assertFalse(samsung.endpoint == samsung.endpoint.copy(maker = DeviceMaker.VIZIO))
    }

    @Test
    fun impossibleMakerCombinationsAreUnreadable() {
        for (record in
            listOf(
                """{"devices":[{"id":"bar","kind":"soundbar","host":"speaker","pin":"p","maker":"samsung"}]}""",
                """{"devices":[{"id":"tv","kind":"tv","host":"tv","pin":"p","auth":"a","maker":"lg"}]}""",
            )) {
            file.replace(record.toByteArray())
            assertThrows(UnreadableRemotes::class.java) { open() }
            assertFalse(cleared)
        }
    }
}
