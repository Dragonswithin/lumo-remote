/**
 * Owns encrypted remote.json, handset preferences, legacy migrations and the phone pairing ID. Access on
 * workers. Each SmartCast TV row also keeps its screen-off request, last input and, only after
 * opt-in, the private Bluetooth address received over the pinned LAN connection. A TV set up
 * with its code has that address from the start and [NO_ADDRESS] until it is met on the network.
 * A Samsung TV row keeps its maker, token, hardware address and its own optional pinned apps.
 * The owner's wake address and permission to broadcast live with that TV, outside settings backups.
 * Startup validates legacy JSON before encrypting and verifies the staged record with Android
 * Keystore before replacing it. Edits are serialized and published only after a successful write.
 * Neither startup nor normal edits fall back to writing cleartext on the phone.
 */
package app.lumoremote

import android.content.Context
import androidx.core.content.edit
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal class UnreadableRemotes : IOException()

private const val SCREEN_OFF_INPUT = "screen_off_input"
private const val INSTALLATION_ID = "installation_id"

internal class DeviceStore(
    private val file: SavedFile,
    private val phoneId: () -> String,
    private val previousPairing: () -> JSONObject?,
    private val clearLegacy: () -> Unit,
    private val legacyHome: () -> Boolean = { false },
    private val updated: () -> Unit = {},
    private val protection: RemoteEncryption? = null,
) {
    private constructor(
        context: Context,
        prefs: android.content.SharedPreferences,
        updated: () -> Unit,
    ) : this(
        PrivateFile(File(context.filesDir, "remote.json")),
        { prefs.getString("device_id", null) ?: UUID.randomUUID().toString() },
        {
            if (
                listOf("host", "auth_token", "cert_pin").all { prefs.getString(it, null) != null }
            ) {
                json(
                    "host" to prefs.getString("host", null),
                    "port" to prefs.getInt("port", SmartCastProtocol.TV_PORT),
                    "pin" to prefs.getString("cert_pin", null),
                    "auth" to prefs.getString("auth_token", null),
                    "name" to prefs.getString("device_name", ""),
                )
            } else null
        },
        {
            prefs.edit {
                listOf("host", "port", "cert_pin", "auth_token", "device_name", "device_id").forEach {
                    remove(it)
                }
            }
            context.getSharedPreferences("monitor", Context.MODE_PRIVATE).edit { remove("home") }
        },
        { context.getSharedPreferences("monitor", Context.MODE_PRIVATE).getBoolean("home", false) },
        updated,
        RemoteEncryption(::remoteKey),
    )

    constructor(
        context: Context,
        updated: () -> Unit,
    ) : this(context, context.getSharedPreferences("tv_pairing", Context.MODE_PRIVATE), updated)

    @Synchronized fun deviceId() = state.string(INSTALLATION_ID).ifEmpty(phoneId)

    init {
        // The unprotected adapter is only for in-memory domain fixtures.
        require(file !is PrivateFile || protection != null)
    }

    private var state = load()

    private fun load(): JSONObject {
        try {
            val bytes =
                try {
                    file.read()
                } catch (_: FileNotFoundException) {
                    null
                }
            // Only a JSON object can be a legacy record. Never retry a decryption failure as JSON.
            val legacy = bytes == null || bytes.firstOrNull { !it.toInt().toChar().isWhitespace() } == '{'.code.toByte()
            val saved = when {
                bytes == null -> JSONObject()
                legacy || protection == null -> decode(bytes)
                else -> protection.read(bytes, ::decode)
            }
            val upgrade = protection != null && legacy
            val initialId by lazy(phoneId)
            if (upgrade) saved.put(INSTALLATION_ID, initialId)
            if (protection != null) require((saved.opt(INSTALLATION_ID) as? String)?.isNotBlank() == true)
            var changed = upgrade
            if (!saved.has("devices")) {
                if (bytes == null)
                    previousPairing()?.let { saved.merge(it).put("device_id", initialId) }
                migratePairings(saved)
                changed = true
            }
            if (saved.rows("shortcuts").any { it.string("type") == "link" }) {
                migratePhoneLinks(saved)
                changed = true
            }
            if (migrateChannels(saved)) changed = true
            val homeEnabled = legacyHome()
            if (saved.has("jellyfin") || (homeEnabled && !saved.has("home_app"))) {
                val id = legacyJellyfinShortcut(customApps(saved))
                if (homeEnabled && !saved.has("home_app")) saved.put("home_app", id.orEmpty())
                val connection = saved.remove("jellyfin") as? JSONObject
                if (connection != null) {
                    val row = saved.rows("custom_apps").find { it.string("id") == id }
                    if (row != null) row.put("jellyfin", connection)
                    else saved.put("pending_jellyfin", connection)
                }
                changed = true
            }
            val identities = mutableSetOf<String>()
            for (row in saved.rows("devices")) {
                // No old file can grant permission for a broadcast.
                if (upgrade) row.remove(SAMSUNG_WAKE_ALLOWED)
                val peer = PairedDevice.read(row)
                require(peer.id.isNotBlank() && peer.id != "all" && identities.add(peer.id))
                require(peer.endpoint.host.isNotBlank() && peer.endpoint.port in 1..65535)
                require(
                    peer.endpoint.pin != null && (peer.kind != "tv" || peer.endpoint.auth != null)
                )
            }
            saved.validateGroups(identities)
            if (saved.recoverGroupSelection()) changed = true
            if (changed) persist(saved, upgrade)
            clearLegacy()
            return saved
        } catch (_: Exception) {
            // Android's JSON exceptions can include the entire input, including API keys.
            throw UnreadableRemotes()
        }
    }

    private fun persist(record: JSONObject, upgrade: Boolean = false) {
        val clear = record.toString().toByteArray()
        if (protection == null) return file.replaceVerified(clear)
        try {
            val sealed = protection.encrypt(clear)
            if (upgrade) {
                file.upgrade(sealed) { staged -> protection.read(staged) { check(it.contentEquals(clear)) } }
            } else file.replaceVerified(sealed)
        } catch (_: Exception) {
            throw IOException("Could not save remotes.")
        } finally {
            clear.fill(0)
        }
    }

    private fun decode(bytes: ByteArray): JSONObject {
        val input = JSONTokener(bytes.decodeToString(throwOnInvalidSequence = true))
        val record = input.nextValue() as JSONObject
        require(input.nextClean() == '\u0000')
        for (key in listOf("devices", "shortcuts", "custom_apps")) {
            if (record.has(key)) require(record.getJSONArray(key).values().all { it is JSONObject })
        }
        for (row in record.rows("devices")) {
            if (row.has("shortcuts")) require(row.getJSONArray("shortcuts").values().all { it is JSONObject })
            if (row.has("home_app")) require(row.get("home_app") is String)
        }
        if (!record.has("devices")) {
            // Do not erase an incomplete legacy pairing while constructing the roster.
            if (listOf("host", "auth", "pin").any { record.string(it).isNotBlank() })
                require(listOf("host", "auth", "pin").all { record.string(it).isNotBlank() })
            record.optJSONObject("soundbar")?.let {
                require(it.string("host").isBlank() == it.string("pin").isBlank())
            }
        }
        return record
    }

    private fun migratePairings(saved: JSONObject) {
        val rows = JSONArray()
        val fields = arrayOf("host", "port", "pin", "auth", "device_id", "name")
        if (listOf("host", "pin", "auth").all { saved.string(it).isNotEmpty() })
            rows.put(
                saved
                    .fields(*fields)
                    .merge(json("id" to uid(), "kind" to "tv", "model" to saved.string("tv_model")))
            )
        saved
            .optJSONObject("soundbar")
            ?.takeIf { it.string("host").isNotEmpty() && it.string("pin").isNotEmpty() }
            ?.let {
                rows.put(
                    it.merge(
                        json("id" to uid(), "kind" to "soundbar", "model" to it.string("model"))
                    )
                )
            }
        (fields.toList() + listOf("tv_model", "pending", "soundbar")).forEach(saved::remove)
        saved.merge(
            json(
                "devices" to rows,
                "selected" to rows.optJSONObject(0)?.get("id"),
                "setup_complete" to (rows.length() > 0),
                "linked_volume" to false,
            )
        )
    }

    /** Version 1.6.0 and earlier kept this choice in each TV's row. Any TV that had it on turns it on. */
    private fun migrateChannels(saved: JSONObject): Boolean {
        val rows = saved.rows("devices").filter { it.has(SHOW_CHANNELS) }
        if (rows.isEmpty()) return false
        if (!saved.has(SHOW_CHANNELS)) saved.put(SHOW_CHANNELS, rows.any { it.optBoolean(SHOW_CHANNELS) })
        rows.forEach { it.remove(SHOW_CHANNELS) }
        return true
    }

    private fun migratePhoneLinks(state: JSONObject) {
        val apps =
            state.optJSONArray("custom_apps") ?: JSONArray().also { state.put("custom_apps", it) }
        val pins = state.getJSONArray("shortcuts")
        for (index in 0 until pins.length()) {
            val old = pins.optJSONObject(index) ?: continue
            if (old.string("type") != "link") continue
            val url = old.getString("url")
            val match =
                apps.rows().find { it.string("opens") == "phone" && it.string("url") == url }
            val id =
                match?.getString("id")
                    ?: ("link-" + SmartCastProtocol.sha256Hex(url.toByteArray()).take(10)).also {
                        apps.put(
                            CustomShortcut(it, old.string("label").ifEmpty { "Link" }, url, "phone")
                                .toJson()
                        )
                    }
            pins.put(index, PinnedShortcut(id, old.string("label")).toJson())
        }
    }

    @Synchronized fun snapshot() = state.copyJson()

    @Synchronized
    fun samsungTvs() =
        state.rows("devices").map(PairedDevice::read).filter { it.maker == DeviceMaker.SAMSUNG }
            .associate { it.id to it.endpoint }

    private fun JSONObject.selectedSamsung(id: String): JSONObject {
        val row = rows("devices").singleOrNull { it.string("id") == id }
        requireInput(string("selected") == id && row != null) { Guidance(R.string.issue_remote_changed) }
        PairedDevice.read(row).samsung()
        return row
    }

    fun allowSamsungWake(id: String, allowed: Boolean) = update { next ->
        val row = next.selectedSamsung(id)
        requireInput(!allowed || row.samsungWakeSource() != SamsungWake.MISSING) {
            Guidance(R.string.samsung_no_wake)
        }
        if (allowed) row.put(SAMSUNG_WAKE_ALLOWED, true) else row.remove(SAMSUNG_WAKE_ALLOWED)
        publicDevices(next)
    }

    /** The owner chose Save and allow wake, Replace and allow wake or Forget wake address. */
    fun saveSamsungWake(id: String, address: String?) = update { next ->
        val row = next.selectedSamsung(id)
        requireInput(row.samsungWakeSource() != SamsungWake.FROM_TV) { Guidance(R.string.issue_remote_changed) }
        if (address == null) {
            row.remove(SAMSUNG_WAKE_MAC)
            row.remove(SAMSUNG_WAKE_ALLOWED)
        } else {
            val mac = requireInputValue(SamsungProtocol.wakeAddress(address)) { Guidance(R.string.samsung_invalid_mac) }
            row.put(SAMSUNG_WAKE_MAC, mac).put(SAMSUNG_WAKE_ALLOWED, true)
        }
        publicDevices(next)
    }

    private fun JSONObject.samsungPins() =
        rows("samsung_pins").take(MAX_PINS).mapNotNull { row ->
            val id = row.opt("id") as? String ?: return@mapNotNull null
            val name = row.opt("name") as? String ?: return@mapNotNull null
            val link = row.opt("deep_link") as? Boolean ?: return@mapNotNull null
            SamsungApp(id, name, link).takeIf(SamsungProtocol::validApp)
        }.distinctBy { it.id }

    @Synchronized
    fun samsungPins(id: String): List<SamsungApp> = state.selectedSamsung(id).samsungPins()

    /** A launch can outlive a channel refresh. Accept the new token only for the same saved pairing. */
    @Synchronized
    fun currentSamsung(tv: PairedDevice, epoch: String): PairedDevice? {
        if (tv.maker != DeviceMaker.SAMSUNG || state.string("selected") != tv.id) return null
        val row = state.rows("devices").singleOrNull { it.string("id") == tv.id } ?: return null
        if (row.string(BACKUP_PAIR) != epoch) return null
        val live = PairedDevice.read(row)
        return live.takeIf { it.endpoint == tv.endpoint.copy(auth = it.endpoint.auth) }
    }

    /** Phone-only, scoped to the current TV. Leave SmartCast pins and in-flight commands alone. */
    @Synchronized
    fun saveSamsungPin(id: String, app: SamsungApp, pin: Boolean): List<SamsungApp> = write { next ->
        requireInput(SamsungProtocol.validApp(app)) { Guidance(R.string.issue_unknown_pin_app) }
        val row = next.selectedSamsung(id)
        val pins = row.samsungPins()
        val updated = if (pin) (pins + app).distinctBy { it.id } else pins.filterNot { it.id == app.id }
        requireInput(updated.size <= MAX_PINS) { Guidance(R.string.issue_pin_limit) }
        if (updated.isEmpty()) row.remove("samsung_pins")
        else row.put("samsung_pins", JSONArray(updated.map {
            json("id" to it.id, "name" to it.name, "deep_link" to it.deepLink)
        }))
        updated
    }

    /** A Samsung TV may hand out a new token when Lumo reconnects. */
    fun saveSamsungToken(device: PairedDevice, token: String) {
        update { state ->
            val row = state.rows("devices").singleOrNull { it.string("id") == device.id }
            requireInput(device.maker == DeviceMaker.SAMSUNG && row != null && PairedDevice.read(row) == device) {
                Guidance(R.string.issue_active_pairing_changed)
            }
            row.put("auth", token)
        }
    }

    @Synchronized
    fun pooledEndpoints() = state.rows("devices").associate { row ->
        val device = PairedDevice.read(row)
        device.endpoint.copy(auth = null) to (device.id + "/" + row.string(BACKUP_PAIR))
    }

    @Synchronized
    fun currentPairing(expected: PairedDevice, epoch: String, serial: String, volumeFor: String?): Boolean {
        if (!state.activeRemote(expected.id, expected.kind, volumeFor)) return false
        val row = state.rows("devices").singleOrNull { it.string("id") == expected.id } ?: return false
        return row.string(BACKUP_PAIR) == epoch && row.string("serial") == serial && PairedDevice.read(row) == expected
    }

    private fun JSONObject.tv(id: String) =
        rows("devices").firstOrNull { it.string("id") == id && it.smartCastTv() }

    @Synchronized
    fun samePairing(tv: PairedDevice, epoch: String): Boolean {
        val row = state.tv(tv.id) ?: return false
        return row.string(BACKUP_PAIR) == epoch && PairedDevice.read(row).endpoint == tv.endpoint
    }

    @Synchronized fun tvEpoch(id: String) = state.tv(id)?.string(BACKUP_PAIR)

    @Synchronized
    fun bluetooth(id: String): BluetoothPairing? {
        val row = state.tv(id) ?: return null
        val tv = PairedDevice.read(row)
        if (!tv.endpoint.reachesLumo() || tv.endpoint.pin.isNullOrBlank() || tv.endpoint.auth.isNullOrBlank())
            return null
        val saved = BluetoothOffer.read(row.optJSONObject(BLUETOOTH_CONTROL))?.address
        return BluetoothPairing(tv, row.string(BACKUP_PAIR), saved)
    }

    @Synchronized
    fun currentBluetooth(pair: BluetoothPairing) =
        state.string("selected") == pair.tv.id && samePairing(pair.tv, pair.epoch)

    @Synchronized
    fun saveBluetooth(pair: BluetoothPairing, address: BluetoothAddress?) {
        requireInput(samePairing(pair.tv, pair.epoch)) { Guidance(R.string.issue_remote_changed) }
        write { state ->
            val row = checkNotNull(state.tv(pair.tv.id))
            if (address == null) row.remove(BLUETOOTH_CONTROL) else row.put(BLUETOOTH_CONTROL, address.item())
        }
    }

    // Absence means no outstanding request. An empty string means the input was unknown.
    @Synchronized fun screenOffInput(id: String) = state.tv(id)?.opt(SCREEN_OFF_INPUT) as? String

    @Synchronized
    fun saveScreenOff(id: String, input: String?) {
        if (state.tv(id) == null || screenOffInput(id) == input) return
        update { it.tv(id)?.put(SCREEN_OFF_INPUT, input) }
    }

    /** The input LastInput and InputRecovery return the TV to, or null before one is seen. */
    @Synchronized fun lastInput(id: String) = state.tv(id)?.opt(LAST_INPUT) as? String

    // Like appearance, the saved source never changes a pairing or route. Background input tracking
    // saves it while the monitor runs, so it must not restart the monitor or pending commands.
    @Synchronized
    fun saveLastInput(id: String, input: String) {
        if (state.tv(id) == null || lastInput(id) == input) return
        write { it.tv(id)?.put(LAST_INPUT, input) }
    }

    // A request started before a change must not regain permission just because the viewer
    // switched back to the old remote or route while its network reads were outstanding.
    @get:Synchronized
    var revision = 0L
        private set

    @Synchronized
    fun artworkOptions() = ArtworkOptions(
        state.opt("download_app_icons") == true,
        state.opt("download_site_icons") == true,
    )

    @Synchronized
    fun saveArtwork(options: ArtworkOptions) = write {
        it.put("download_app_icons", options.apps)
        it.put("download_site_icons", options.sites)
        Unit
    }

    fun saveAutoDim(enabled: Boolean) = saveDisplaySwitch(AUTO_DIM, enabled)

    fun saveFullScreen(enabled: Boolean) = saveDisplaySwitch(FULL_SCREEN, enabled)

    fun saveShowChannels(show: Boolean) = saveDisplaySwitch(SHOW_CHANNELS, show)

    // A color or placement change cannot affect a pairing or route. Leave pending keys and the monitor alone.
    @Synchronized
    fun saveAppearance(appearance: RemoteAppearance) = write {
        it.put(RemoteAppearance.THEME, appearance.theme.id)
        it.put(RemoteAppearance.BLACK, appearance.trueBlack)
        publicDevices(it)
    }

    @Synchronized
    fun savePlacement(placement: RemotePlacement) = write {
        it.put(RemotePlacement.FLIPPED, placement.flipped)
        it.put(RemotePlacement.BOTTOM, placement.bottom)
        publicDevices(it)
    }

    // As with appearance, these phone-only writes must leave in-flight remote commands alone.
    @Synchronized
    fun recordTvUse(target: String, today: Long): String? {
        if (state.string("selected") != target) return null
        val model = unconfirmedTvModel(state.tv(target)?.string("model").orEmpty()) ?: return null
        val previous = TvFeedbackPrompt.read(state, model)
        val current = previous.used(today)
        if (current != previous) write { current.save(it, model) }
        return model.takeIf { current.ready }
    }

    @Synchronized
    fun finishTvPrompt(number: String) {
        val model = unconfirmedTvModel(number) ?: return
        if (state.rows("devices").none { it.smartCastTv() && feedbackTvModel(it.string("model")) == model })
            return
        if (TvFeedbackPrompt.read(state, model) != TvFeedbackPrompt.seen)
            write { TvFeedbackPrompt.seen.save(it, model) }
    }

    fun saveGroupVisible(enabled: Boolean) = update {
        setGroupVisible(it, enabled)
        publicDevices(it)
    }

    fun saveAutoDimLevel(level: Int) = update {
        it.put(DarkRoom.LEVEL, level.coerceIn(DarkRoom.LEVELS))
        publicDevices(it)
    }

    private fun saveDisplaySwitch(key: String, enabled: Boolean) = update {
        it.put(key, enabled)
        publicDevices(it)
    }

    @Synchronized
    fun <T> update(change: (JSONObject) -> T): T {
        val result = write(change)
        revision++
        updated()
        return result
    }

    private fun <T> write(change: (JSONObject) -> T): T {
        val next = state.copyJson()
        val result = change(next)
        persist(next)
        state = next
        return result
    }
}
