/**
 * Binds backups to the selected device or its volume soundbar. Only the selected remote can
 * review or restore settings. Runs on workers and uses
 * SettingsArchive for the local copies and DeviceStore for pairing checks. A remote change, expired
 * job, cancellation or failed identity check stops access. Automatic work is always read-only.
 */
package app.lumoremote

import java.util.concurrent.ConcurrentHashMap

internal data class BackupSuggestion(
    val owner: BackupProfile,
    val copy: SettingsCopy,
    val recovery: Boolean = false,
)

internal class SettingsBackups(
    private val store: DeviceStore,
    private val network: DeviceTransport,
    val archive: SettingsArchive,
    private val settingsLock: Any,
    private val soundbarModel: (String) -> String = { "" },
) {
    private val type = archive.type
    private val revisions = ConcurrentHashMap<String, Long>()
    private data class Scope(val pair: String, val input: String)
    private val checked = linkedMapOf<Scope, Check>()
    private data class Check(
        val revision: Long,
        val archiveGeneration: Long,
        val next: Long,
        val mode: String?,
    )

    fun changed(target: String) {
        revisions.merge(target, 1L, Long::plus)
    }

    fun automatic(target: String): Boolean {
        val row = selectedDeviceRecord(store.snapshot(), target, type)
        return archive.automatic(BackupProfile.savedIdentity(row), BackupProfile.pairingKey(row))
    }

    fun setAutomatic(target: String, enabled: Boolean) {
        val row = selectedDeviceRecord(store.snapshot(), target, type)
        archive.setAutomatic(BackupProfile.savedIdentity(row), enabled, BackupProfile.pairingKey(row))
        changed(target)
    }

    /** Called on the serial backup queue on entry, input change and while the remote stays open. */
    fun observe(
        target: String,
        input: String,
        volumeFor: String? = null,
        active: () -> Boolean,
    ): BackupSuggestion? {
        val state = store.snapshot()
        val record = selectedDeviceRecord(state, target, type, volumeFor)
        val pair = BackupProfile.pairingKey(record)
        val scope = Scope(pair, input)
        revisions.keys.retainAll(state.rows("devices").map { it.string("id") }.toSet())
        val version = revisions[target] ?: 0L
        val now = System.currentTimeMillis()
        checked[scope]?.let {
            if (it.revision == version && it.archiveGeneration == archive.generation && now < it.next) {
                // A physical remote can change PIC without changing the input. One pinned read
                // avoids a full settings scan when the viewer is still using the same preset.
                if (it.mode == null || !active()) return null
                val live = PairedDevice.read(record).connect(network).backupMode()
                if (it.mode.equals(live, true)) return null
            }
        }
        val previous = archive.all()
        val identity = BackupProfile.savedIdentity(record)
        val automatic = archive.automatic(identity, pair)
        if (!automatic && (previous.isEmpty() || volumeFor != null)) return null
        if (!automatic && stableDeviceSerial(record.string("serial")) != null &&
            previous.none { it.owner.identity == identity }
        ) return null
        val session = Session(target, { active() && (revisions[target] ?: 0L) == version }, volumeFor = volumeFor)
        val owner = session.profile
        val selected = session.device.backupInput(type)
        archive.pending(owner, selected)?.let { return BackupSuggestion(owner, it, recovery = true) }
        archive.returning(owner, selected)?.let { return BackupSuggestion(owner, it) }
        val mode = if (automatic && type == WifiDevice.TV) session.device.backupMode() else null
        val latest = previous.firstOrNull {
            it.kind == CopyKind.AUTOMATIC && it.owner == owner && it.input == selected &&
                it.pictureMode.equals(mode, ignoreCase = true)
        }
        val interval = 24 * 60 * 60 * 1000L
        val fresh = latest != null && now - latest.created in 0 until interval
        val actual = Scope(pair, selected)
        val prior = checked[actual]
        val switched = prior != null && !prior.mode.equals(mode, true)
        val edited = version != 0L && prior?.revision != version
        if (automatic && (!fresh || switched || edited)) {
            val saved = session.save(CopyKind.AUTOMATIC)
            if (saved.input != selected || !saved.pictureMode.equals(mode, true)) return null
        }
        session.guard()
        checked[actual] = Check(version, archive.generation, now + 60 * 60 * 1000, mode)
        if (checked.size > MAX_COPIES) checked.remove(checked.keys.first())
        return null
    }

    fun profile(target: String, active: () -> Boolean) = Session(target, active).profile

    /** Also protect temporary edits made by the standalone custom-mode editor. */
    fun protection(target: String, tv: Device, active: () -> Boolean) = PictureProtection { input, base, values ->
        val session = Session(target, active)
        requireInput(type == WifiDevice.TV && session.device.peer == tv.peer) {
            Guidance(R.string.issue_active_pairing_changed)
        }
        PictureRecovery(tv, archive, session.profile, session.presets, session::guard).protect(input, base, values)
    }

    // Help distinguish identical models using addresses from current pairings only. The settings
    // archive itself never needs a network address.
    fun sourceAddresses() = store.snapshot().rows("devices")
        .filter { it.string("kind") == type.kind }
        .associate { BackupProfile.savedIdentity(it) to it.string("host") }

    fun save(target: String, active: () -> Boolean, reset: Boolean = false, onRead: (Int) -> Unit = {}) =
        synchronized(settingsLock) {
            val session = Session(target, active)
            session.save(if (reset) CopyKind.BEFORE_RESET else CopyKind.SAVED, onRead)
        }

    fun preview(target: String, copyId: String, onRead: (Int) -> Unit = {}, active: () -> Boolean): RestorePlan =
        synchronized(settingsLock) {
            val source = archive.get(copyId)
            val session = Session(target, active)
            requireInput(session.profile.accepts(source.owner)) { Guidance(R.string.backup_other_model) }
            val scan = session.device.scanSettings(type, session.presets, onRead = onRead)
            scan.plan(source, session.profile, session.device)
        }

    fun restore(
        target: String,
        plan: RestorePlan,
        paths: Set<String>,
        active: () -> Boolean,
        onRead: (Int, Boolean) -> Unit = { _, _ -> },
        progress: (Int, Int) -> Unit,
    ): RestoreReport = synchronized(settingsLock) {
        val newMode = plan.newMode?.takeIf { BACKUP_MODE in paths }
        val session = Session(target, active, writing = true, newMode = newMode)
        val restore = SettingsRestore(session.device, archive, session.profile, session.presets, session::guard)
        try {
            restore.apply(plan, paths, onRead, progress)
        } finally {
            changed(target)
        }
    }

    private inner class Session(
        target: String,
        val active: () -> Boolean,
        writing: Boolean = false,
        val volumeFor: String? = null,
        newMode: String? = null,
    ) {
        private val record = selectedDeviceRecord(store.snapshot(), target, type, volumeFor)
        private val paired = PairedDevice.read(record)
        private val epoch = record.string(BACKUP_PAIR)
        private val deadline = System.nanoTime() + if (writing) 240_000_000_000L else 90_000_000_000L
        private val transport = DeviceTransport { endpoint, method, path, body ->
            guard()
            check(endpoint == paired.endpoint)
            if (method != "GET") {
                check(volumeFor == null && writing && method == "PUT")
                // Never replay actions from a copy. Only the reviewed, missing name can be saved.
                check(body?.string("REQUEST") == "MODIFY" ||
                    type == WifiDevice.TV && newMode != null && body?.string("REQUEST") == "ACTION" &&
                    path == "/menu_native/dynamic/tv_settings/$EDIT_MODES/$SAVE_MODE" && body.opt("VALUE") == newMode)
            }
            network.exchange(endpoint, method, path, body)
        }
        val device = paired.connect(transport)
        val profile: BackupProfile
        val presets: List<String>

        init {
            device.requirePower(type)
            val (_, info) = transport.inspectDevice(paired.endpoint, type)
            presets = if (type == WifiDevice.TV) info.picturePresets() else emptyList()
            profile = BackupProfile.verified(record, info, type) { identity, pairing ->
                // Older soundbars publish a model only in their LAN service attributes. Reuse a
                // previous reading for this verified unit so edits don't each need a new search.
                archive.all().firstOrNull {
                    it.owner.identity == identity && it.owner.pairing == pairing && it.owner.model.isNotEmpty()
                }?.owner?.model ?: runCatching { soundbarModel(paired.endpoint.host) }.getOrDefault("")
            }
            guard()
        }

        fun guard() {
            requireInput(active() && store.currentPairing(paired, epoch, record.string("serial"), volumeFor)) {
                Guidance(R.string.issue_active_pairing_changed)
            }
            requireInput(System.nanoTime() < deadline) { Guidance(R.string.no_device_response) }
        }

        fun save(kind: CopyKind, onRead: (Int) -> Unit = {}): SettingsCopy {
            val scan = device.scanSettings(type, presets, onRead = onRead)
            guard()
            val copy = archive.save(scan.copyFor(profile, kind))
            requireInput(kind != CopyKind.BEFORE_RESET || copy.missed == 0) {
                Guidance(R.string.backup_reset_incomplete)
            }
            return copy
        }
    }
}
