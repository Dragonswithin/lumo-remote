/**
 * Binds backup, review and restore operations to one selected, paired TV. Runs on workers. Uses
 * TvBackupStore for the local copies and DeviceStore for pairing checks. A remote change, expired
 * job, cancellation or failed identity check stops access. Automatic work is always read-only.
 */
package app.lumoremote

import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

internal data class BackupSuggestion(val owner: TvProfile, val copy: TvSettingsCopy)

internal class TvBackups(
    private val store: DeviceStore,
    private val network: DeviceTransport,
    val archive: TvBackupStore,
    private val pictureLock: Any,
) {
    private val revision = AtomicLong()
    private var checked: Check? = null
    private data class Check(val pair: String, val input: String, val revision: Long, val next: Long)

    fun changed() {
        revision.incrementAndGet()
    }

    /** Called on the serial backup queue on entry, input change and while the remote stays open. */
    fun observe(target: String, input: String, active: () -> Boolean): BackupSuggestion? {
        val record = selectedTvRecord(store.snapshot(), target)
        val key = record.string(BACKUP_PAIR).ifBlank { target }
        val version = revision.get()
        val now = System.currentTimeMillis()
        checked?.let {
            if (it.pair == key && it.input == input && it.revision == version && now < it.next) return null
        }
        val previous = archive.all()
        if (!archive.automatic() && previous.isEmpty()) return null
        val session = Session(target, { active() && revision.get() == version })
        val owner = session.profile
        val selected = session.device.backupInput()
        archive.returning(owner, selected)?.let { return BackupSuggestion(owner, it) }
        val latest = previous.firstOrNull {
            it.kind == TvCopyKind.AUTOMATIC && it.owner == owner && it.input == selected
        }
        val interval = 24 * 60 * 60 * 1000L
        val fresh = latest != null && now - latest.created in 0 until interval
        if (archive.automatic() && (!fresh || version != 0L && checked?.revision != version)) {
            session.save(TvCopyKind.AUTOMATIC)
        }
        checked = Check(key, input, version, now + 60 * 60 * 1000)
        return null
    }

    fun profile(target: String, active: () -> Boolean) = Session(target, active).profile

    // Help distinguish identical models using addresses from current pairings only. The settings
    // archive itself never needs a network address.
    fun sourceAddresses() = store.snapshot().rows("devices")
        .filter { it.string("kind") == "tv" }
        .associate { TvProfile.savedIdentity(it) to it.string("host") }

    fun save(target: String, active: () -> Boolean, reset: Boolean = false, onRead: (Int) -> Unit = {}) =
        synchronized(pictureLock) {
            val session = Session(target, active)
            session.save(if (reset) TvCopyKind.BEFORE_RESET else TvCopyKind.SAVED, onRead)
        }

    fun preview(target: String, copyId: String, onRead: (Int) -> Unit = {}, active: () -> Boolean): TvRestorePlan =
        synchronized(pictureLock) {
            val source = archive.get(copyId)
            val session = Session(target, active)
            requireInput(session.profile.accepts(source.owner)) { Guidance(R.string.backup_other_model) }
            session.device.scanSettings(onRead).plan(source, session.profile)
        }

    fun restore(
        target: String,
        plan: TvRestorePlan,
        paths: Set<String>,
        active: () -> Boolean,
        onRead: (Int, Boolean) -> Unit = { _, _ -> },
        progress: (Int, Int) -> Unit,
    ): TvRestoreReport = synchronized(pictureLock) {
        val session = Session(target, active, writing = true)
        val restore = TvRestore(session.device, archive, session.profile, session::guard)
        try {
            restore.apply(plan, paths, onRead, progress)
        } finally {
            changed()
        }
    }

    private inner class Session(target: String, val active: () -> Boolean, writing: Boolean = false) {
        private val record = selectedTvRecord(store.snapshot(), target)
        private val paired = PairedDevice.read(record)
        private val epoch = record.string(BACKUP_PAIR)
        private val deadline = System.nanoTime() + if (writing) 240_000_000_000L else 90_000_000_000L
        val device = paired.connect { endpoint, method, path, body ->
            guard()
            check(endpoint == paired.endpoint)
            check(method == "GET" || writing && method == "PUT" && body?.string("REQUEST") == "MODIFY")
            network.exchange(endpoint, method, path, body)
        }
        val profile: TvProfile

        init {
            device.requirePower()
            profile = TvProfile.verified(record, device.value(INFO) as JSONObject)
            guard()
        }

        fun guard() {
            requireInput(active() && store.currentTv(paired, epoch)) { Guidance(R.string.issue_active_pairing_changed) }
            requireInput(System.nanoTime() < deadline) { Guidance(R.string.no_device_response) }
        }

        fun save(kind: TvCopyKind, onRead: (Int) -> Unit = {}): TvSettingsCopy {
            val scan = device.scanSettings(onRead)
            guard()
            val copy = archive.save(scan.copyFor(profile, kind))
            requireInput(kind != TvCopyKind.BEFORE_RESET || copy.missed == 0) {
                Guidance(R.string.backup_reset_incomplete)
            }
            return copy
        }
    }
}
