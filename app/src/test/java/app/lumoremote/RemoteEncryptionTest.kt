/**
 * Exercises the record upgrade and failure paths with synthetic remotes on the JVM.
 * Uses temporary in-memory AES keys, runs synchronously and leaves no files. Failures must
 * preserve the last good state and expose only a fixed message.
 */
package app.lumoremote

import java.io.IOException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RemoteEncryptionTest {
    private val data = MemoryFile()
    private val key = newKey()
    private var cleared = false
    private val identifier = "synthetic-installation"
    private val marker = "synthetic-credential"
    private val server = "https://media.example"
    private val mac = "02:00:5e:10:00:01"

    private fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun open(
        file: SavedFile = data,
        previous: () -> JSONObject? = { null },
        getKey: (Boolean) -> SecretKey = { key },
    ) = DeviceStore(
        file,
        { if (cleared) error("Reused old preferences") else identifier },
        previous,
        { cleared = true },
        protection = RemoteEncryption(getKey),
    )

    private fun tv() = json("host" to "10.0.2.2", "port" to 7345, "pin" to "test-cert", "auth" to marker)

    private fun legacy(): ByteArray {
        val old = DeviceStore(data, { identifier }, { null }, {})
        old.update { state ->
            remember(state, "tv", tv())
            val samsung = tv().put("host", "10.0.2.3").put("port", 8002).put("maker", "samsung")
            rememberSamsung(state, samsung.put(SAMSUNG_WAKE_MAC, mac))
            val link = json("url" to server, "key" to "a".repeat(32))
            val shortcut = CustomShortcut("fixture", "Example", "$server/web", "tv").toJson()
            state.put("custom_apps", JSONArray().put(shortcut.put("jellyfin", link)))
        }
        return data.read()
    }

    private fun checkProtected() {
        val record = data.read().decodeToString()
        for (field in listOf(identifier, marker, "a".repeat(32), "test-cert", "devices", "media.example", mac))
            assertFalse(record.contains(field))
    }

    @Test
    fun upgradeKeepsBothKindsOfTvConnectionAndTheInstallationIdentity() {
        val saved = JSONObject(legacy().decodeToString())
        val original = publicDevices(saved)
        val first = open()
        assertTrue(cleared)
        assertEquals(original, publicDevices(first.snapshot()))
        assertEquals("", first.snapshot().samsungWakeMac(saved.string("selected")))
        checkProtected()
        val sealed = data.read()
        val again = open()
        assertArrayEquals(sealed, data.read())
        assertEquals(identifier, again.deviceId())
        assertEquals(original, publicDevices(again.snapshot()))
        assertTrue(again.snapshot().rows("devices").all { it.string("auth") == marker })
        val credentials = again.snapshot().rows("custom_apps").single().getJSONObject("jellyfin")
        assertTrue(credentials.string("key") == "a".repeat(32) && credentials.string("url") == server)
        again.allowSamsungWake(saved.string("selected"), true)
        assertEquals(mac, open().snapshot().samsungWakeMac(saved.string("selected")))
        checkProtected()
    }

    @Test
    fun anOldFileCannotGrantWakePermissionEvenIfItContainsALookalikePreference() {
        val source = JSONObject(legacy().decodeToString())
        val id = source.string("selected")
        source.rows("devices").last().put(SAMSUNG_WAKE_ALLOWED, true).put(POWER_ON_OPEN, true)
        data.replace(source.toString().toByteArray())
        val restored = open().snapshot()
        assertEquals("", restored.samsungWakeMac(id))
        assertTrue(publicDevices(restored).current!!.powerOnOpen)
        assertFalse(open().snapshot().rows("devices").last().has(SAMSUNG_WAKE_ALLOWED))
    }

    @Test
    fun firstRunAlwaysWritesEncryptedAndIndependentRecords() {
        val store = open()
        checkProtected()
        val initial = data.read()
        store.update {}
        assertFalse(initial.contentEquals(data.read()))
        val id = store.update { remember(it, "tv", tv()) }
        checkProtected()
        assertEquals(id, open().snapshot().string("selected"))
        assertEquals(identifier, open().deviceId())
    }

    @Test
    fun preferencesAreClearedOnlyAfterReloadingTheEncryptedReplacement() {
        val requests = mutableListOf<Boolean>()
        assertThrows(UnreadableRemotes::class.java) {
            open(previous = ::tv) { create ->
                requests += create
                if (create) key else error(marker)
            }
        }
        assertEquals(listOf(true, false), requests)
        assertFalse(cleared)
        assertThrows(java.io.FileNotFoundException::class.java) { data.read() }
        val store = open(previous = ::tv)
        assertTrue(cleared)
        assertEquals(identifier, store.snapshot().rows("devices").single().string("device_id"))
        assertTrue(open().snapshot().rows("devices").single().string("auth") == marker)
        checkProtected()
    }

    @Test
    fun failuresBeforeTheRenameAlwaysLeaveTheOriginalAvailableForRetry() {
        val original = legacy()
        val failed = object : SavedFile by data {
            override fun upgrade(bytes: ByteArray, verify: (ByteArray) -> Unit) {
                verify(bytes)
                throw IOException(marker)
            }
        }
        for (attempt in listOf<() -> DeviceStore>(
            { open { error(marker) } },
            { open { create -> if (create) key else newKey() } },
            { open(file = failed) },
        )) {
            val error = assertThrows(UnreadableRemotes::class.java) { attempt() }
            assertNull(error.cause)
            assertFalse(error.toString().contains(marker))
            assertArrayEquals(original, data.read())
            assertFalse(cleared)
        }
        assertEquals(2, open().snapshot().rows("devices").size)
        checkProtected()
    }

    @Test
    fun invalidLegacyDataIsNeverEncryptedOrReplaced() {
        val original = json("devices" to JSONArray().put(tv())).toString().toByteArray()
        data.replace(original)
        assertThrows(UnreadableRemotes::class.java) { open { throw AssertionError("Key used too early") } }
        assertFalse(cleared)
        assertArrayEquals(original, data.read())
    }

    @Test
    fun unreadableCiphertextNeverCreatesANewKeyOrResetsPairings() {
        legacy()
        open()
        val original = data.read()
        for (changed in listOf(original.copyOf(1), original.copyOf(22), original.copyOf(original.size - 1),
            original.clone().apply { this[2] = 0 }, original.clone().apply { this[50] = (this[50] + 1).toByte() })) {
            data.replace(changed)
            assertThrows(UnreadableRemotes::class.java) { open() }
            assertArrayEquals(changed, data.read())
        }
        data.replace(original)
        for (absent in listOf(true, false)) {
            assertThrows(UnreadableRemotes::class.java) {
                open { create ->
                    assertFalse(create)
                    if (absent) error(marker) else newKey()
                }
            }
            assertArrayEquals(original, data.read())
        }
        assertEquals(2, open().snapshot().rows("devices").size)
    }

    @Test
    fun failedEditDoesNotChangeMemoryOrDisk() {
        val store = open()
        val saved = data.read()
        data.fail = true
        assertThrows(IOException::class.java) { store.update { remember(it, "tv", tv()) } }
        assertArrayEquals(saved, data.read())
        assertTrue(store.snapshot().rows("devices").isEmpty())
        assertTrue(open().snapshot().rows("devices").isEmpty())
    }
}
