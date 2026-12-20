/**
 * Supplies device domains to native ViewModels and the monitor on workers. Rechecks the selected TV
 * and reports the active input and app for launches, Home, seeking and player commands. DeviceStore
 * persists state. Groups use the exact approved membership. Individual TV power follows the
 * selected volume route. Selecting a source leaves per-port settings alone. The monitor asks whether
 * the TV shows an app for the phone's volume buttons. Power, restart and input changes made here
 * tell LastInput, which may return the TV to its last input. Firmware and validation errors propagate.
 */
package app.lumoremote

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.util.concurrent.Executors
import org.json.JSONObject

/** A request keeps its original device identities even if the user switches pages during I/O. */
internal class RemoteBackend(context: Context) {
    companion object {
        @Volatile private var instance: RemoteBackend? = null

        /** Construct on a worker because the store and catalog read their private caches. */
        fun get(context: Context): RemoteBackend =
            instance
                ?: synchronized(this) {
                    instance ?: RemoteBackend(context.applicationContext).also { instance = it }
                }
    }

    private val net = DeviceNetwork(context)
    private val store = DeviceStore(context) { RemoteMonitor.changed() }
    val screens = ScreenRequests(store)
    val jellyfin = JellyfinPreferences(store)
    val tvApps = TvAppAccess(store, net)
    val tvHome = TvHome(store, tvApps)
    private val volume = VolumeControls()
    val catalog = Catalog(context.filesDir)
    private val standby = SoundbarStandby(SystemClock::elapsedRealtime)
    private val group = GroupRemote(net, Executors.newFixedThreadPool(16), standby)
    private val settingsLock = Any()
    private val filesDir = context.filesDir
    private fun archive(type: WifiDevice) =
        SettingsArchive(PrivateFile(File(filesDir, "${type.kind}-settings.json")), type)
    val tvBackups = SettingsBackups(store, net, archive(WifiDevice.TV), settingsLock)
    private val soundbarBackups = SettingsBackups(store, net, archive(WifiDevice.SOUNDBAR), settingsLock) { host ->
        net.discover(WifiDevice.SOUNDBAR).singleOrNull { it.host == host }?.model.orEmpty()
    }

    fun backupsFor(type: WifiDevice) = if (type == WifiDevice.TV) tvBackups else soundbarBackups
    private val launchLock = Any()
    private var nextHome = 0L
    private val lastInput = LastInput(store, tvApps, launchLock)

    private inner class Selection(val state: JSONObject) {
        val selected = state.string("selected")
        private val paired = state.rows("devices").map(PairedDevice::read)
        val targetGroup = state.groupTarget()
        val members = paired.filter { it.id == selected || targetGroup?.members?.contains(it.id) == true }
        val route =
            state
                .rows("devices")
                .find { it.string("kind") == "tv" && it.string("id") == selected }
                ?.let { volumeRoute(state, it) }
        val volumeBar = route?.activeBarId?.let { id -> paired.find { it.id == id && it.kind == "soundbar" } }

        fun preview(barId: String): SyncPreview {
            val soundbar =
                paired.find { it.id == barId && it.kind == "soundbar" }
                    ?: unavailable(Guidance(R.string.issue_select_soundbar))
            tv.requirePower()
            return syncPreview(tv, soundbar.connect(net))
        }

        fun row(kind: String) =
            members.singleOrNull { it.kind == kind }
                ?: unavailable(
                    guidance(
                        R.string.choose_individual_device,
                        if (kind == "tv") "TV" else "soundbar",
                    )
                )

        fun playbackTarget(profileId: String) =
            JellyfinTarget(row("tv"), paired, JellyfinAddresses(state).otherAliases(profileId))

        fun device(kind: String) = row(kind).connect(net)

        val tv
            get() = device("tv")

        fun apps() = launchable(catalog.apps(), state)

        fun linked() = route?.sync == true && volumeBar != null
    }

    private fun selection(target: String): Selection {
        val selection = Selection(store.snapshot())
        requireInput(selection.selected == target) { Guidance(R.string.issue_remote_changed) }
        return selection
    }

    fun device(target: String, kind: String) = selection(target).device(kind)

    /** Recheck the individual pairing for each request, including the final write after a slow read. */
    private fun settingsDevice(target: String, type: WifiDevice): Device {
        val paired = selection(target).row(type.kind)
        requireInput(paired.id == target) { Guidance(R.string.issue_remote_changed) }
        return paired.connect { endpoint, method, path, body ->
            requireInput(selection(target).row(type.kind) == paired) { Guidance(R.string.issue_remote_changed) }
            net.exchange(endpoint, method, path, body)
        }
    }

    fun changeIp(target: String, type: WifiDevice, original: IpSettings, wanted: IpSettings) =
        synchronized(settingsLock) {
            settingsDevice(target, type).changeIp(type, original, wanted) { host ->
                net.localAddress(host) || store.snapshot().rows("devices").any {
                    it.string("id") != target && it.string("host") == host
                }
            }
        }

    fun setupWifi(target: String, type: WifiDevice, change: Boolean? = null): SetupWifiStatus {
        val device = settingsDevice(target, type)
        val wifi = DeviceWifi(device, type)
        if (change == null) return wifi.wifiStatus()
        device.requirePower(type)
        return wifi.setHotspot(change)
    }

    fun checkBroadcast(target: String, type: WifiDevice, previous: SetupWifiStatus) =
        DeviceWifi(settingsDevice(target, type), type).checkBroadcast(previous)

    fun castMenu(target: String): Pair<List<MenuEntry>, TvCastSetup> {
        val tv = settingsDevice(target, WifiDevice.TV)
        val menu = Menus(tv, "tv")
        val items = menu.items("cast")
        val setup = tv.readCastSetup(target = target, advertised = items[GOOGLE_PRIVACY])
        return menu.browse("cast", items) to setup
    }

    fun castSetup(target: String, terms: TvTerms) = settingsDevice(target, WifiDevice.TV).readCastSetup(terms)

    fun optInToGoogle(offer: GoogleOptIn, active: () -> Boolean) =
        synchronized(settingsLock) {
            settingsDevice(offer.tvId, WifiDevice.TV).optInToGoogle(offer, active)
        }

    fun checkCastReceiver(target: String, active: () -> Boolean): Boolean {
        val tv = settingsDevice(target, WifiDevice.TV)
        tv.requirePower()
        val receiver = CastReceiver(tv.peer.host, tv.googleCastId())
        check(active())
        val channel = net.castChannel(receiver)
        check(active())
        requireInput(tv.googleCastId() == receiver.id) { Guidance(R.string.issue_remote_changed) }
        return channel.checkReceiver(active)
    }

    fun <T> picture(target: String, writing: Boolean = false, read: PictureModes.() -> T): T =
        synchronized(settingsLock) {
            val device = device(target, "tv")
            if (writing) device.requirePower()
            PictureModes(device).read().also { if (writing) tvBackups.changed() }
        }

    fun browse(target: String, kind: String, folder: String): List<MenuEntry> {
        val selection = selection(target)
        val menu = Menus(selection.device(kind), kind)
        if (kind == "tv" && folder == MOBILE_DEVICES) {
            val pairing = selection.state.rows("devices").first { it.string("id") == target }
            return menu.mobileDevices(pairing.string("device_id").ifEmpty { store.deviceId() })
        }
        return if (kind == "tv" && folder.substringBefore('/') == "picture")
            synchronized(settingsLock) { menu.browse(folder) }
        else menu.browse(folder)
    }

    fun change(
        target: String,
        kind: String,
        folder: String,
        name: String,
        value: String,
        context: String?,
    ) =
        synchronized(settingsLock) {
            val type = WifiDevice.entries.single { it.kind == kind }
            val device = settingsDevice(target, type)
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
        }.also {
            if (kind == "tv") tvBackups.changed()
            else if (name !in setOf("mute", "volume", "sleep_timer")) soundbarBackups.changed()
        }

    fun action(
        target: String,
        kind: String,
        folder: String,
        name: String,
        confirmation: String,
        text: String,
        saveBeforeReset: Boolean = false,
        active: () -> Boolean = { true },
    ) =
        synchronized(settingsLock) {
            val type = WifiDevice.entries.single { it.kind == kind }
            val device = settingsDevice(target, type)
            device.requirePower(type)
            val barReset = kind == "soundbar" && "$folder/$name" == BAR_RESET
            val reset = barReset || kind == "tv" && folder == TV_ADMIN && name == TV_FACTORY_RESET
            if (saveBeforeReset && reset && confirmation == "RESET") {
                backupsFor(type).save(target, active, reset = true)
            }
            val restart = kind == "tv" && "$folder/$name" == TV_RESTART
            if (restart)
                lastInput.poweringOff(target) {
                    runCatching { device.inputs().singleOrNull { it.selected } }.getOrNull()
                }
            Menus(device, kind).action(folder, name, confirmation, text) {
                requireInput(!saveBeforeReset || active()) {
                    Guidance(R.string.issue_active_pairing_changed)
                }
            }.also {
                if (restart) lastInput.restarted(target)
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

    fun privacyMenu(target: String) = Menus(settingsDevice(target, WifiDevice.TV), "tv")

    fun shortcuts() = shortcuts(store.snapshot())

    fun homeId() = store.snapshot().homeApp()

    fun saveApps(target: String, draft: ShortcutList): ShortcutList =
        store.update { state ->
            selectedDeviceRecord(state, target)
            saveShortcuts(state, draft, catalog.apps().keys)
        }

    private fun checkedLaunch(target: String): Selection {
        val before = selection(target)
        before.tv.requirePower()
        tvApps.launchBlock(before.row("tv").id)?.let(::invalidInput)
        val latest = selection(target)
        requireInput(
            latest.members == before.members &&
                publicDevices(latest.state).activeTv?.appsAllowed == true
        ) {
            Guidance(R.string.issue_remote_changed)
        }
        return latest
    }

    fun launch(target: String, id: String): Boolean =
        synchronized(launchLock) {
            val current = checkedLaunch(target)
            launchOnTv(current.tv, id, current.apps())
        }

    fun openWallpaper(target: String, inputId: String): Boolean =
        synchronized(launchLock) {
            val before = checkedLaunch(target)
            val tv = before.tv
            val receiver = CastReceiver(tv.peer.host, tv.googleCastId())
            net.castChannel(receiver).wallpaper {
                val current = checkedLaunch(target)
                requireInput(
                    current.members == before.members && current.tv.googleCastId() == receiver.id &&
                        tv.inputs().any { it.id == inputId && it.smartCast && it.availableOnRemote } &&
                        selection(target).members == before.members
                ) { Guidance(R.string.issue_remote_changed) }
            }
            tv.awaitApp(8) { it.isBackdrop() }
        }

    fun tvPage(target: String, id: String): TvPage {
        requireInput(target != "all") { Guidance(R.string.issue_remote_changed) }
        return TvPage.from(shortcuts(checkedLaunch(target).state), id)
    }

    fun castPage(
        target: String,
        id: String,
        active: () -> Boolean,
        ready: (TvPage, CastMedia) -> Unit,
    ) = castToTv(target, id, active) { page, media -> ready(checkNotNull(page), media) }

    fun castApp(target: String, active: () -> Boolean, ready: (CastMedia) -> Unit) =
        castToTv(target, null, active) { _, media -> ready(media) }

    /** Both kinds of Cast use the same paired receiver. Only a saved page can also send audio. */
    private fun castToTv(
        target: String,
        pageId: String?,
        active: () -> Boolean,
        ready: (TvPage?, CastMedia) -> Unit,
    ) {
        requireInput(target.isNotBlank() && target != "all") { Guidance(R.string.issue_remote_changed) }
        if (!active()) return
        val before = checkedLaunch(target)
        val page = pageId?.let { TvPage.from(shortcuts(before.state), it) }
        if (!active()) return
        val receiver = CastReceiver(before.tv.peer.host, before.tv.googleCastId())
        if (!active()) return
        val channel = net.castChannel(receiver)
        if (!active()) return
        channel.run(
            active,
            {
                val current = checkedLaunch(target)
                val latest = pageId?.let { TvPage.from(shortcuts(current.state), it) }
                requireInput(
                    current.members == before.members && latest?.address == page?.address &&
                        current.tv.googleCastId() == receiver.id && selection(target).members == before.members
                ) { Guidance(R.string.issue_remote_changed) }
            },
            withSound = page != null,
        ) { media -> ready(page, media) }
    }

    fun roster() = publicDevices(store.snapshot())

    fun autoDim(enabled: Boolean) = store.saveAutoDim(enabled)

    fun autoDimLevel(level: Int) = store.saveAutoDimLevel(level)

    fun fullScreen(enabled: Boolean) = store.saveFullScreen(enabled)

    fun showAllDevices(enabled: Boolean) = store.saveGroupVisible(enabled)

    fun changeGroups(action: JSONObject.() -> Unit) = store.update {
        it.action()
        publicDevices(it)
    }

    fun remove(id: String) =
        store.update {
            removeDevice(it, id)
            publicDevices(it)
        }

    fun finishSetup(id: String?) =
        store.update {
            if (id != null) selectDevice(it, id)
            it.put("setup_complete", true)
            publicDevices(it)
        }

    fun nearby(kind: String) = net.nearby(kind, store.snapshot())

    fun newSetup() = DeviceSetup(net, store)

    fun requestSetupWifi(manual: Boolean, state: (SetupWifiEvent) -> Unit) =
        net.requestSetupWifi(manual, state)

    fun finishTv(setup: DeviceSetup, token: String, code: String) =
        synchronized(settingsLock) { setup.finishTv(token, code) }

    fun icon(id: String) =
        catalog.icon(
            id,
            if (id.all { it in '0'..'9' }) emptyList() else customApps(store.snapshot()),
        )

    fun identify(id: String) = net.identify(store, id)

    fun reconnectDevice(selected: String, row: RemoteDevice, active: () -> Boolean) =
        net.reconnectDevice(store, row.id, row.host, selected, active)

    fun select(id: String) =
        store.update {
            selectDevice(it, id)
            publicDevices(it)
        }

    fun channels(id: String, show: Boolean) =
        store.update {
            showChannelControls(it, id, show)
            publicDevices(it)
        }

    fun returnLastInput(id: String, enabled: Boolean) =
        store.update {
            returnToLastInput(it, id, enabled)
            publicDevices(it)
        }

    fun previewVolume(id: String, barId: String) = selection(id).preview(barId)

    fun chooseVolume(id: String, route: VolumeRoute, confirmed: SyncPreview?): DeviceRoster {
        if (route.sync) {
            val preview = selection(id).preview(route.barId.orEmpty())
            requireInput(preview == confirmed && preview.target(route.share) != null) {
                Guidance(R.string.issue_sync_levels_changed)
            }
        }
        return store.update { state ->
            requireInput(state.string("selected") == id) {
                Guidance(R.string.issue_volume_tv_changed)
            }
            saveVolumeRoute(state, id, route)
            publicDevices(state)
        }
    }

    fun sendGroup(key: String, expected: DeviceGroup): List<Delivery> {
        val s = selection("all")
        requireInput(s.targetGroup == expected) { Guidance(R.string.issue_remote_changed) }
        val results = group.send(s.members, key, expected)
        if (key.startsWith("power-"))
            for (delivery in results) if (delivery.error == null) {
                screens.restored(delivery.id)
                if (key == "power-on") lastInput.poweredOn(delivery.id)
            }
        return results
    }

    fun press(target: String, kind: String, key: String): ScreenReading? {
        val d = device(target, kind)
        if (key in listOf("mute", "volume-up", "volume-down")) {
            volume.exclusive { d.key(key, kind) }
            return null
        }
        d.key(key, kind)
        return if (kind == "tv") screens.restored(target) else null
    }

    /** shown is the input the TV remote last displayed, saved before Lumo turns the TV off. */
    fun requestPower(target: String, kind: String, wanted: DevicePower, shown: TvInput? = null): LinkedPower? {
        val s = selection(target)
        val row = s.row(kind)
        if (kind == "tv" && wanted == DevicePower.OFF) lastInput.poweringOff(row.id) { shown }
        val link = standby.request(row, s.volumeBar, wanted, net)
        if (kind == "tv") {
            screens.restored(target)
            if (wanted == DevicePower.ON) lastInput.poweredOn(row.id)
        }
        return link
    }

    fun followPower(link: LinkedPower, active: () -> Boolean) =
        standby.follow(link, net) {
            val s = Selection(store.snapshot())
            active() && s.selected == link.tv.id && s.row("tv") == link.tv && s.volumeBar == link.bar
        }

    fun readPower(target: String, kind: String): PowerReading {
        fun sample() = runCatching { device(target, kind).power() }.getOrDefault(DevicePower.UNKNOWN)
        if (kind == "soundbar") return standby.read(target, ::sample)
        val state = sample()
        if (kind == "tv" && state == DevicePower.OFF) screens.restored(target)
        return PowerReading(state)
    }

    @Volatile private var volumeKeyInputs: List<TvInput>? = null

    /**
     * Returns the remote whose TV should follow the phone's volume buttons now, or null. Runs on the
     * monitor worker. The TV must be on and showing a SmartCast app or cast; an HDMI source does not
     * count.
     */
    fun volumeKeysTarget(): String? {
        val s = Selection(store.snapshot())
        val tv = runCatching { s.tv }.getOrNull() ?: return null
        if (tv.power() != DevicePower.ON) return null
        val inputs = tv.currentInputs(volumeKeyInputs).also { volumeKeyInputs = it }
        return s.selected.takeIf { volumeKeysApply(DevicePower.ON, inputs) }
    }

    fun tvRemoteVolume(target: String, tvLocked: Boolean): DeviceVolume? {
        val s = selection(target)
        val source = s.volumeBar ?: if (tvLocked) return null else s.row("tv")
        return DeviceVolume(source.id, source.readVolume(net))
    }

    fun volume(target: String, action: String, tvLocked: Boolean): VolumeResult {
        val s = selection(target)
        val tv = s.row("tv")
        return volume.adjust(
            action,
            tv.connect(net),
            s.volumeBar?.connect(net),
            tvLocked,
            checkNotNull(s.route),
        )
    }

    fun tvState(target: String, cachedInputs: List<TvInput>? = null): TvState {
        val s = selection(target)
        val tv = s.tv
        val inputs = tv.currentInputs(cachedInputs)
        val observed = tv.visibleApp(inputs)
        val apps = if (observed.length() == 0 || observed.isBackdrop()) emptyMap() else s.apps()
        val app = identifyApp(observed, apps)
        val appId = observed.string("APP_ID")
        val namespace = observed.string("NAME_SPACE")
        val home = namespace == "4" && appId == "1"
        val name =
            when {
                appId.startsWith("hdmi") -> appId.uppercase()
                home -> "SmartCast"
                observed.isBackdrop() -> CHROMECAST
                else -> apps[app]?.name ?: "App"
            }
        return TvState(
            inputs,
            app,
            name,
            s.playbackSource { observed }?.string("id"),
            if (home || namespace.isBlank() || appId.isBlank() || appId.startsWith("hdmi")) null
            else "$namespace/$appId",
        )
    }

    fun input(target: String, id: String): Boolean {
        val confirmed =
            synchronized(settingsLock) {
                val tv = device(target, "tv")
                tv.requirePower()
                tv.selectInput(id)
            }
        val tvId = publicDevices(store.snapshot()).activeTv?.id
        if (confirmed && tvId != null) lastInput.chosen(tvId, id)
        return confirmed
    }

    private fun launchOnTv(tv: Device, id: String, apps: Map<String, CatalogApp>): Boolean {
        val confirmed = tv.launch(id, apps)
        if (
            confirmed &&
                apps[id]?.payload?.webPage == true &&
                customApps(store.snapshot()).any { it.id == id && it.jellyfin }
        ) {
            store.update { state ->
                state
                    .rows("devices")
                    .find { it.string("kind") == "tv" && PairedDevice.read(it).endpoint == tv.peer }
                    ?.put("last_jellyfin", id)
            }
        }
        return confirmed
    }

    private fun Selection.playbackSource(
        foreground: () -> JSONObject = { tv.visibleApp() }
    ): JSONObject? {
        val row = row("tv")
        val paired = state.rows("devices").first { it.string("id") == row.id }
        if (publicDevices(state).activeTv?.appsAllowed != true) return null
        return playbackProfile(state, paired.string("last_jellyfin"), foreground)
    }

    fun player(target: String, profileId: String): PlayerRead? {
        val s = selection(target)
        val profile = s.playbackSource()?.takeIf { it.string("id") == profileId } ?: return null
        val name = profile.string("name")
        return try {
            val session =
                Jellyfin.playing(profile) { s.playbackTarget(profileId) }
                    ?.copy(profileId = profile.string("id"), serverName = name)
            PlayerRead(name, session)
        } catch (_: Exception) {
            PlayerRead(name, null, failed = true)
        }
    }

    fun playback(
        target: String,
        command: PlayerCommand,
        expected: PlayingSession,
    ): PlayingSession? {
        val revision = store.revision
        val s = selection(target)
        val profile = s.playbackSource()
        requireInput(profile != null && profile.string("id") == expected.profileId) {
            Guidance(R.string.issue_server_changed)
        }
        return Jellyfin.control(profile, s.playbackTarget(expected.profileId), command, expected) {
                store.revision == revision &&
                    s.playbackSource()?.string("id") == expected.profileId &&
                    store.revision == revision
            }
            ?.copy(profileId = expected.profileId, serverName = expected.serverName)
    }

    fun monitorPlan(allowed: Boolean, volumeKeys: Boolean): MonitorPlan {
        val current = store.snapshot()
        val id = current.homeApp()
        val available = id.isNotEmpty() && id in launchable(catalog.apps(), current)
        return publicDevices(current).monitorPlan(available, allowed, volumeKeys)
    }

    fun homeChoices(): HomeChoices {
        val s = Selection(store.snapshot())
        val options =
            s.apps()
                .map { (id, app) ->
                    HomeApp(
                        id,
                        app.name,
                        if (app.payload.webPage) safeWebsite(app.payload.message.orEmpty()) else "",
                    )
                }
                .sortedBy { it.label.lowercase() }
        return HomeChoices(s.state.homeApp(), options, publicDevices(s.state))
    }

    fun chooseHome(target: String?, id: String) =
        store.update { state ->
            val tv = publicDevices(state).current
            requireInput(tv != null && tv.kind == "tv" && tv.id == target) {
                Guidance(R.string.issue_single_tv)
            }
            requireInput(id.isEmpty() || tv.appsEnabled) {
                Guidance(R.string.tv_apps_paused)
            }
            requireInput(id.isEmpty() || !tv.termsPending) {
                Guidance(R.string.tv_terms_required)
            }
            requireInput(id.isEmpty() || id in launchable(catalog.apps(), state)) {
                Guidance(R.string.issue_select_app)
            }
            state.setHomeApp(tv.id, id)
        }

    fun monitor(active: () -> Boolean) {
        val revision = store.revision
        val s = Selection(store.snapshot())
        if (s.linked())
            volume.monitor(s.tv, checkNotNull(s.volumeBar).connect(net), s.route) {
                store.revision == revision && active()
            }
        else volume.monitor(null, null, null) { false }
        if (store.revision != revision || !active()) return
        val target = publicDevices(s.state).activeTv ?: return
        if (HomePause.appliesTo(target.id)) return
        if (target.returnInput != null) {
            // A launch in progress must settle before SmartCast Home can send the TV to an input.
            synchronized(launchLock) {
                tvHome.go(target, automatic = true) { active() && store.revision == revision }
            }
            return
        }
        if (!target.appsAllowed) return
        val shortcut = s.state.homeApp()
        if (shortcut.isEmpty() || SystemClock.elapsedRealtime() < nextHome) return
        nextHome = SystemClock.elapsedRealtime() + 4000
        val tv = runCatching { s.tv }.getOrNull() ?: return
        val apps = s.apps()
        if (shortcut !in apps) return
        synchronized(launchLock) {
            if (!tv.visibleApp().isStockHome()) return
            if (tvApps.launchBlock(target.id) != null) return
            // Looking up the catalog and reading terms can outlast the stock Home screen.
            if (!tv.visibleApp().isStockHome()) return
            if (!active() || HomePause.appliesTo(target.id) || store.revision != revision) return
            val confirmed = launchOnTv(tv, shortcut, apps)
            nextHome = SystemClock.elapsedRealtime() + if (confirmed) 4000 else 30000
        }
    }
}

internal data class TvState(
    val inputs: List<TvInput>,
    val app: String?,
    val appName: String,
    val playbackProfileId: String?,
    val foregroundApp: String?,
) {
    val selected = inputs.singleOrNull { it.selected }?.takeIf { it.enabledOnRemote }
    val smartCast = selected?.smartCast == true
    // Keep the long press for input settings available even if every port is hidden.
    val hasInputs = inputs.any { it.enabledOnRemote }
}
