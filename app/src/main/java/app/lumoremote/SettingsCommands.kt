/**
 * Serializes menu and picture changes on workers. Each exchange verifies the original individual
 * pairing and the screen lifetime. DeviceStore owns pairing epochs and SettingsBackups owns
 * recovery copies. A stale request fails before transmission and actions are never retried.
 */
package app.lumoremote

internal class SettingsCommands(
    private val store: DeviceStore,
    private val net: DeviceTransport,
    private val settingsLock: Any,
    private val volume: VolumeControls,
    private val lastInput: LastInput,
    private val backupsFor: (WifiDevice) -> SettingsBackups,
) {
    fun device(
        target: String,
        type: WifiDevice,
        active: () -> Boolean = { true },
        dispatch: () -> Unit = {},
    ): Device {
        val row = selectedDeviceRecord(store.snapshot(), target, type)
        val paired = PairedDevice.read(row)
        val epoch = row.string(BACKUP_PAIR)
        val serial = row.string("serial")
        return paired.connect { endpoint, method, path, body ->
            requireInput(store.currentPairing(paired, epoch, serial, null) && active()) {
                Guidance(R.string.issue_active_pairing_changed)
            }
            if (method == "PUT") dispatch()
            net.exchange(endpoint, method, path, body)
        }
    }

    fun <T> picture(target: String, active: () -> Boolean, writing: Boolean = false, read: PictureModes.() -> T): T {
        val tv = device(target, WifiDevice.TV, active)
        return synchronized(settingsLock) {
            if (writing) tv.requirePower()
            val backups = backupsFor(WifiDevice.TV)
            try {
                PictureModes(tv, backups.protection(target, tv, active)).read()
            } finally {
                if (writing) backups.changed(target)
            }
        }
    }

    fun change(
        target: String,
        kind: String,
        folder: String,
        name: String,
        value: String,
        context: String?,
        active: () -> Boolean,
    ) {
        val type = WifiDevice.entries.single { it.kind == kind }
        val device = device(target, type, active)
        synchronized(settingsLock) {
            device.requirePower(type)
            val menu = Menus(device, kind)
            fun applySetting(known: AdvertisedSetting? = null) = menu.change(folder, name, value, known) {
                if (context != null)
                    requireInput(PictureModes(device).current().context == context) {
                        Guidance(R.string.issue_picture_context)
                    }
            }
            if (
                folder == "audio" &&
                    (kind == "soundbar" && name in barSettings ||
                        kind == "tv" && name == "tv_speakers")
            ) {
                val known =
                    menu.items(folder)[name]
                        ?: unavailable(Guidance(R.string.issue_missing_setting))
                if (kind == "soundbar") volume.exclusive { applySetting(known) }
                else applySetting(known)
            } else applySetting()
            if (kind == "tv" || name !in setOf("mute", "volume", "sleep_timer")) backupsFor(type).changed(target)
        }
    }

    fun action(
        target: String,
        kind: String,
        folder: String,
        name: String,
        confirmation: String,
        text: String,
        saveBeforeReset: Boolean = false,
        dispatch: () -> Unit = {},
        active: () -> Boolean = { true },
    ): Boolean {
        val type = WifiDevice.entries.single { it.kind == kind }
        val device = device(target, type, active, dispatch)
        return synchronized(settingsLock) {
            device.requirePower(type)
            val barReset = kind == "soundbar" && "$folder/$name" == BAR_RESET
            val reset = barReset || kind == "tv" && folder == TV_ADMIN && name == TV_FACTORY_RESET
            if (saveBeforeReset && reset && confirmation == "RESET") {
                backupsFor(type).save(target, active, reset = true)
            }
            val restart = kind == "tv" && "$folder/$name" == TV_RESTART
            val request = if (restart) lastInput.begin(target) else null
            val follow = request?.let { lastInput.prepareReturn(it, ReturnWait.RESTART) }
            if (request != null)
                lastInput.poweringOff(request) {
                    runCatching { device.inputs().singleOrNull { it.selected } }.getOrNull()
                }
            Menus(device, kind).action(folder, name, confirmation, text).also {
                follow?.run()
                // A wired soundbar can restart with the same address and certificate, without
                // asking to pair again. A lost reset reply may also mean it already restarted.
                if (barReset) store.update { state ->
                    val row = state.rows("devices").singleOrNull {
                        it.string("id") == target && it.string("kind") == kind
                    }
                    if (row != null && PairedDevice.read(row).endpoint == device.peer) row.put(BACKUP_PAIR, uid())
                }
            }
        }
    }
}
