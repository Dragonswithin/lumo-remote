/**
 * Runs the automatic controls for one unchanged selection on a serial worker. The next pass waits
 * for actual work. A failed connection backs off only the affected device and blocks further reads
 * in that pass. Manual commands bypass this transport. Deadlines and failures stay in memory.
 * InputRecovery runs first so it sees the TV's power before Home acts, and hears about every failed
 * TV exchange, because it outlives the session. A link or volume output change retires the pass. On Bluetooth
 * only opted-in phone volume buttons remain active.
 */
package app.lumoremote

import java.io.IOException
import java.util.concurrent.CancellationException

internal class MonitorSession(
    val plan: MonitorPlan,
    val revision: Long,
    private val store: DeviceStore,
    private val target: PhoneVolumeTarget?,
    private val network: DeviceTransport,
    private val phone: PhoneVolume,
    private val volume: VolumeControls,
    private val home: (DeviceTransport, () -> Boolean) -> Long,
    private val recovery: InputRecovery,
    private val clock: () -> Long,
    private val viaBluetooth: () -> Boolean = { false },
) {
    private companion object {
        const val FAST = 1_500L
        // These were the effective intervals on the old 1.5 second timer.
        const val HOME = 4_500L
        const val KEYS = 6_000L
    }

    private class Peer(normal: Long) {
        private val interval = PollInterval(normal)
        val retryAt get() = interval.retryAt
        var attempted = false
        var failed = false

        fun finish(now: Long) {
            if (attempted) interval.record(now, !failed)
            attempted = false
            failed = false
        }
    }

    private val bluetooth = target?.bluetooth ?: viaBluetooth()
    private val tv = Peer(
        when {
            bluetooth -> KEYS
            plan.input || plan.sync -> FAST
            plan.home || plan.lastInput -> HOME
            else -> KEYS
        }
    )
    private val bar = Peer(FAST)
    private var keysAt = if (plan.volumeKeys) 0L else Long.MAX_VALUE
    private var syncAt = if (!bluetooth && plan.sync) 0L else Long.MAX_VALUE
    private var homeAt = if (!bluetooth && (plan.input || plan.home)) 0L else Long.MAX_VALUE
    private var recoverAt = if (!bluetooth && plan.lastInput) 0L else Long.MAX_VALUE

    /** A stopped session never rearms itself. Only the caller can start another session. */
    fun poll(owned: () -> Boolean, show: (PhoneVolumeTarget?) -> Unit): Long? {
        val active = {
            owned() && store.revision == revision &&
                if (target != null) phone.sameOutput(target) else viaBluetooth() == bluetooth
        }
        if (!plan.active || !active()) return null
        if (bluetooth && !plan.volumeKeys) return HOME
        val start = clock()
        val checkKeys = start >= keysAt
        val sync = start >= maxOf(syncAt, bar.retryAt)
        val checkHome = start >= homeAt
        val checkRecovery = start >= recoverAt
        val guarded = DeviceTransport { peer, method, path, body ->
            val device = if (peer == target?.bar?.endpoint) bar else tv
            if (device.failed || start < device.retryAt || !active()) throw CancellationException()
            device.attempted = true
            try {
                network.exchange(peer, method, path, body)
            } catch (error: IOException) {
                device.failed = true
                throw error
            }
        }
        val recoveryDelay = if (checkRecovery && active()) {
            runCatching { recovery.check(guarded, active) }.getOrDefault(InputTracker.WATCH_MS)
        } else 0L
        if (checkKeys) {
            val eligible = target?.takeIf { runCatching { phone.showingApp(it, guarded) }.getOrDefault(false) }
            if (!tv.failed && active()) show(eligible)
        }
        if (sync && !tv.failed && active() && target != null) {
            volume.monitor(target.tv.connect(guarded), target.bar?.connect(guarded), target.route, active)
        }
        val homeDelay = if (checkHome && !tv.failed && !(plan.lastInput && recovery.settling) && active()) {
            runCatching { home(guarded, active) }.getOrDefault(0L)
        } else 0L
        if (!active()) return null
        val now = clock()
        if (plan.volumeKeys && tv.failed) {
            show(null)
            keysAt = now
        } else if (checkKeys) keysAt = now + KEYS
        if (sync) syncAt = now + FAST
        if (checkHome) homeAt = now + maxOf(homeDelay, if (plan.input) FAST else HOME)
        if (checkRecovery) recoverAt = now + recoveryDelay
        if (!bluetooth && plan.lastInput && tv.failed) recovery.lost()
        tv.finish(now)
        bar.finish(now)
        val due = minOf(keysAt, maxOf(syncAt, bar.retryAt), homeAt, recoverAt)
        return maxOf(FAST, maxOf(due, tv.retryAt) - now)
    }
}
