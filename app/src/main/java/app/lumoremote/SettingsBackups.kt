/**
 * Binds backups to the selected device or its volume soundbar. Only the selected remote can
 * review or restore settings. Runs on workers and uses
 * SettingsArchive for the local copies and DeviceStore for pairing checks. A remote change, expired
 * job, cancellation or failed identity check stops access. Automatic work is always read-only.
 */
package app.lumoremote

import java.util.concurrent.atomic.AtomicLong

internal data class BackupSuggestion(val owner: BackupProfile, val copy: SettingsCopy)

internal class SettingsBackups(
    private val store: DeviceStore,
    private val network: DeviceTransport,
    val archive: SettingsArchive,
    private val settingsLock: Any,
    private val soundbarModel: (String) -> String = { "" },
) {
    private val type = archive.type
    private val revision = AtomicLong()
    private var checked: Check? = null
    private data class Check(val pair: String, val input: String, val revision: Long, val next: Long)

    fun changed() {
        revision.incrementAndGet()
    }

    private fun identity(target: String) =
        BackupProfile.savedIdentity(selectedDeviceRecord(store.snapshot(), target, type))

    fun automatic(target: String) = archive.automatic(identity(target))

    fun setAutomatic(target: String, enabled: Boolean) {
        archive.setAutomatic(identity(target), enabled)
        changed()
    }

    /** Called on the serial backup queue on entry, input change and while the remote stays open. */
    fun observe(
        target: String,
        input: String,
        volumeFor: String? = null,
        active: () -> Boolean,
    ): BackupSuggestion? {
        val record = selectedDeviceRecord(store.snapshot(), target, type, volumeFor)
        val key = record.string(BACKUP_PAIR).ifBlank { target }
        val version = revision.get()
        val now = System.currentTimeMillis()
        checked?.let {
            if (it.pair == key && it.input == input && it.revision == version && now < it.next) return null
        }
        val previous = archive.all()
        val identity = BackupProfile.savedIdentity(record)
        val automatic = archive.automatic(identity)
        if (!automatic && (previous.isEmpty() || volumeFor != null)) return null
        if (!automatic && stableDeviceSerial(record.string("serial")) != null &&
            previous.none { it.owner.identity == identity }
        ) return null
        val session = Session(target, { active() && revision.get() == version }, volumeFor = volumeFor)
        val owner = session.profile
        val selected = session.device.backupInput(type)
        archive.returning(owner, selected)?.let { return BackupSuggestion(owner, it) }
        val latest = previous.firstOrNull {
            it.kind == CopyKind.AUTOMATIC && it.owner == owner && it.input == selected
        }
        val interval = 24 * 60 * 60 * 1000L
        val fresh = latest != null && now - latest.created in 0 until interval
        if (automatic && (!fresh || version != 0L && checked?.revision != version)) {
            session.save(CopyKind.AUTOMATIC)
        }
        checked = Check(key, input, version, now + 60 * 60 * 1000)
        return null
    }

    fun profile(target: String, active: () -> Boolean) = Session(target, active).profile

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
            session.device.scanSettings(type, onRead).plan(source, session.profile)
        }

    fun restore(
        target: String,
        plan: RestorePlan,
        paths: Set<String>,
        active: () -> Boolean,
        onRead: (Int, Boolean) -> Unit = { _, _ -> },
        progress: (Int, Int) -> Unit,
    ): RestoreReport = synchronized(settingsLock) {
        val session = Session(target, active, writing = true)
        val restore = SettingsRestore(session.device, archive, session.profile, session::guard)
        try {
            restore.apply(plan, paths, onRead, progress)
        } finally {
            changed()
        }
    }

    private inner class Session(
        target: String,
        val active: () -> Boolean,
        writing: Boolean = false,
        val volumeFor: String? = null,
    ) {
        private val record = selectedDeviceRecord(store.snapshot(), target, type, volumeFor)
        private val paired = PairedDevice.read(record)
        private val epoch = record.string(BACKUP_PAIR)
        private val deadline = System.nanoTime() + if (writing) 240_000_000_000L else 90_000_000_000L
        private val transport = DeviceTransport { endpoint, method, path, body ->
            guard()
            check(endpoint == paired.endpoint)
            check(method == "GET" ||
                volumeFor == null && writing && method == "PUT" && body?.string("REQUEST") == "MODIFY")
            network.exchange(endpoint, method, path, body)
        }
        val device = paired.connect(transport)
        val profile: BackupProfile

        init {
            device.requirePower(type)
            val (_, info) = transport.inspectDevice(paired.endpoint, type)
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
            val scan = device.scanSettings(type, onRead)
            guard()
            val copy = archive.save(scan.copyFor(profile, kind))
            requireInput(kind != CopyKind.BEFORE_RESET || copy.missed == 0) {
                Guidance(R.string.backup_reset_incomplete)
            }
            return copy
        }
    }
}
