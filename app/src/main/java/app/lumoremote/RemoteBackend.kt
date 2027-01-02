/**
 * Supplies device domains to native ViewModels and the monitor on workers. Rechecks the selected TV
 * and reports the active input and app for launches, Home, seeking and player commands.
 * A page or a user-approved app share can negotiate sound with the verified Cast receiver.
 * Lumo Hub supplies its own foreground label independently of the SmartCast catalog. DeviceStore
 * persists state. Groups use the exact approved membership. PowerLinks switches the devices linked to
 * a Power button and turns on those chosen for when Lumo opens. Selecting a source leaves per-port
 * settings alone. Bluetooth controls the TV directly, suspending Cast, linked actions and soundbar
 * routing. A monitor session checks the route and runs Home through a cancellable transport.
 * Power, restart and input changes tell LastInput, which may return the TV to its last input.
 * The monitor's InputRecovery keeps its tracking across sessions. A Samsung TV's keys, typing and
 * power go to [SamsungRemote] and its apps to [SamsungApps]. None of the SmartCast paths here
 * accept one. Firmware and validation errors propagate.
 */
package app.lumoremote

import android.content.Context
import android.os.SystemClock
import androidx.annotation.RequiresApi
import java.io.File
import java.util.concurrent.Executors
import org.json.JSONObject

/** A request keeps its original device identities even if the user switches pages during I/O. */
internal class RemoteBackend(private val appContext: Context) {
    companion object {
        @Volatile private var instance: RemoteBackend? = null

        /** Construct on a worker because the store and catalog read their private caches. */
        fun get(context: Context): RemoteBackend =
            instance
                ?: synchronized(this) {
                    instance ?: RemoteBackend(context.applicationContext).also { instance = it }
                }
    }

    private val net = DeviceNetwork(appContext)
    private val store = DeviceStore(appContext, ::devicesChanged)
    val bluetooth = BluetoothControl(appContext, store, net).also { net.bluetooth = it }

    private val samsung = SamsungRemote(
        { net.samsung(it) },
        net::deviceName,
        { store.samsungTvs()[it.id] == it.endpoint },
        store::saveSamsungToken,
    )

    private val samsungApps = SamsungApps(samsung::apps, samsung::launch, { net.samsung(it) })

    private fun devicesChanged() {
        bluetooth.retainPairing()
        net.retainPairings(store.pooledEndpoints())
        samsung.retain(store.samsungTvs())
        RemoteMonitor.changed()
    }

    private fun samsungTv(target: String) = selection(target).samsungTv()

    fun samsungPower(target: String) = samsung.power(samsungTv(target))

    fun saveSamsungWake(id: String, address: String?) = store.saveSamsungWake(id, address)

    fun allowSamsungWake(id: String, allowed: Boolean) = store.allowSamsungWake(id, allowed)

    fun samsungKey(target: String, key: String) = samsung.press(samsungTv(target), key)

    fun samsungHold(target: String, hold: SamsungHold) = samsung.hold(samsungTv(target), hold)

    fun samsungLift(id: String, hold: SamsungHold) = samsung.lift(id, hold)

    fun requestSamsungPower(target: String, wanted: DevicePower, linkFailed: (PairedDevice, Exception) -> Unit) {
        val s = selection(target)
        val tv = s.samsungTv()
        val owns = links.replace(tv.id)
        switchSamsung(tv, wanted)
        links.follow(s.partners(tv.id), wanted, { owns() && canLink(tv) }, linkFailed)
    }

    /** Power on is a wake-up packet to the TV's hardware address. Power off is a key on the channel. */
    private fun switchSamsung(tv: PairedDevice, wanted: DevicePower) {
        if (wanted == DevicePower.OFF) return samsung.press(tv, wanted.command)
        samsung.wake(tv, store.snapshot().samsungWakeMac(tv.id))
    }

    fun samsungType(target: String, text: String) = samsung.type(samsungTv(target), text)

    fun samsungEndInput(target: String) = samsung.endInput(samsungTv(target))

    fun samsungPins(target: String) = store.samsungPins(target)

    fun saveSamsungPin(target: String, app: SamsungApp, pin: Boolean) = store.saveSamsungPin(target, app, pin)

    fun samsungApps(target: String, active: () -> Boolean): SamsungAppList =
        samsungApps.list(samsungTv(target), active)

    /** False when the TV did not confirm that the app opened. */
    fun samsungOpen(target: String, app: SamsungApp, active: () -> Boolean): Boolean {
        val selected = selection(target)
        val tv = selected.samsungTv()
        val epoch = selected.state.rows("devices").single { it.string("id") == tv.id }.string(BACKUP_PAIR)
        return samsungApps.open(tv, app) { if (active()) store.currentSamsung(tv, epoch) else null }
    }

    fun samsungLeave(id: String) = samsung.release(id)

    val screens = ScreenRequests(store)
    val tvApps = TvAppAccess(store, net, net::viaBluetooth)
    val tvHome = TvHome(store, tvApps)
    private val volume = VolumeControls()
    val catalog = Catalog(appContext.filesDir, options = store.artworkOptions())

    fun saveArtwork(options: ArtworkOptions) {
        store.saveArtwork(options)
        catalog.setArtwork(options)
    }

    private fun refreshArtwork() = catalog.refreshArtwork { customApps(store.snapshot()) }
    val jellyfin = JellyfinPreferences(store, ::refreshArtwork)

    private val standby = SoundbarStandby(SystemClock::elapsedRealtime)
    private val group = GroupRemote(net, Executors.newFixedThreadPool(16), standby)
    private val settingsLock = Any()
    private val filesDir = appContext.filesDir
    val library = BackupLibrary(
        PrivateFile(File(filesDir, "tv-settings.json")),
        PrivateFile(File(filesDir, "soundbar-settings.json")),
        PrivateFile(File(filesDir, "settings-import.json")),
        ShortcutBackup(store, ::refreshArtwork),
        PreferenceBackup(store),
    )
    val tvBackups = SettingsBackups(store, net, library.tv, settingsLock)
    private val soundbarBackups = SettingsBackups(store, net, library.bar, settingsLock) { host ->
        net.discover(WifiDevice.SOUNDBAR).singleOrNull { it.host == host }?.model.orEmpty()
    }

    fun backupsFor(type: WifiDevice) = if (type == WifiDevice.TV) tvBackups else soundbarBackups
    private val launchLock = Any()
    private val stockPrograms = StockPrograms()
    private var nextHome = 0L
    private val playerHints = PlayerHints()
    private val lastInput = LastInput(store, tvApps, RemoteMonitor.lifetime)
    private val recovery = InputRecovery(store, SystemClock::elapsedRealtime)
    private val power = PowerCommands(net, standby, lastInput, screens)
    private val links = PowerLinks(::canLink, ::linkedReading, ::switchLinked)

    // A Samsung TV can renew its token at any time, so only the address identifies the pairing.
    private fun canLink(device: PairedDevice) =
        !net.viaBluetooth(device.endpoint) && store.snapshot().rows("devices").map(PairedDevice::read).any {
            it.id == device.id && it.endpoint.copy(auth = null) == device.endpoint.copy(auth = null)
        }

    private fun linkedReading(device: PairedDevice): PowerReading {
        if (device.maker != DeviceMaker.SAMSUNG) return power.read(device)
        // A Samsung TV that is off usually stops answering.
        val state = samsung.power(device)
        return PowerReading(if (state == DevicePower.ON) DevicePower.ON else DevicePower.OFF)
    }

    private fun switchLinked(device: PairedDevice, wanted: DevicePower, current: () -> Boolean) {
        when {
            device.maker == DeviceMaker.SAMSUNG -> {
                switchSamsung(device, wanted)
                if (store.snapshot().string("selected") != device.id) samsung.release(device.id)
            }
            device.kind == "tv" -> power.group(device, wanted, current)
            else -> standby.send(device.id, device.kind, device.connect(net), wanted.command)
        }
    }

    val settings = SettingsCommands(store, net, settingsLock, volume, lastInput, ::backupsFor)

    init {
        // Icon settings are offered only after the full app list is downloaded. Without a list,
        // including after an upgrade from a build that offered them earlier, no download is allowed.
        if (catalog.list().fetched == null && store.artworkOptions() != ArtworkOptions())
            saveArtwork(ArtworkOptions())
        refreshArtwork()
        net.retainPairings(store.pooledEndpoints())
        net.watchNetworks()
    }

    private inner class Selection(val state: JSONObject) {
        val selected = state.string("selected")
        private val paired = state.rows("devices").map(PairedDevice::read)
        val targetGroup = state.groupTarget()
        val members = paired.filter { it.id == selected || targetGroup?.members?.contains(it.id) == true }
        val controlTv = members.singleOrNull { it.kind == "tv" && it.maker == DeviceMaker.VIZIO }
        fun bluetooth() = controlTv?.let { net.viaBluetooth(it.endpoint) } == true

        val route =
            state
                .rows("devices")
                .find { it.smartCastTv() && it.string("id") == selected }
                ?.let {
                    volumeRoute(state, it).forControl(
                        bluetooth(),
                        controlTv?.let { tv -> net.bluetoothVolume(tv.endpoint) } ?: BluetoothVolume.CHECKING,
                    )
                }
        val volumeBar = route?.activeBarId?.let { id -> paired.find { it.id == id && it.kind == "soundbar" } }

        fun partners(id: String): List<PairedDevice> {
            val linked = powerPartners(state, state.rows("devices").first { it.string("id") == id })
            return paired.filter { it.id in linked }
        }

        fun preview(barId: String): SyncPreview {
            requireWifi(tv)
            val soundbar =
                paired.find { it.id == barId && it.kind == "soundbar" }
                    ?: unavailable(Guidance(R.string.issue_select_soundbar))
            tv.requirePower()
            return syncPreview(tv, soundbar.connect(net.whileActive { !bluetooth() }))
        }

        fun row(kind: String) =
            members.singleOrNull { it.kind == kind }
                ?: unavailable(
                    guidance(
                        R.string.choose_individual_device,
                        if (kind == "tv") "TV" else "soundbar",
                    )
                )

        fun samsungTv() = row("tv").also {
            requireInput(it.id == selected && it.maker == DeviceMaker.SAMSUNG) {
                Guidance(R.string.issue_remote_changed)
            }
        }

        fun playbackTarget(profileId: String) =
            JellyfinTarget(row("tv"), paired, JellyfinAddresses(state).otherAliases(profileId))

        fun device(kind: String) = row(kind).connect(net)

        val tv
            get() = device("tv")

        fun apps() = launchable(catalog.apps(), state)
    }

    private fun selection(target: String): Selection {
        val selection = Selection(store.snapshot())
        requireInput(selection.selected == target) { Guidance(R.string.issue_remote_changed) }
        return selection
    }

    fun device(target: String, kind: String) = selection(target).device(kind)

    /** A grant belongs to a single paired TV. Never carry a list over to a group or a new pairing. */
    fun libraryDevice(target: String, art: Boolean, active: () -> Boolean, wide: Boolean = false): Device {
        val tv = selection(target).row("tv")
        val transport = net.libraryTransport(art, wide)
        fun requireVisit() {
            val current = selection(target)
            requireInput(active() && tv.id == target && current.controlTv == tv &&
                publicDevices(current.state).activeTv?.appsAllowed == true
            ) { Guidance(R.string.issue_remote_changed) }
        }
        return tv.connect { peer, method, path, body ->
            requireVisit()
            transport.exchange(peer, method, path, body).also { requireVisit() }
        }
    }

    fun changeIp(target: String, type: WifiDevice, original: IpSettings, wanted: IpSettings) =
        synchronized(settingsLock) {
            settings.device(target, type).changeIp(type, original, wanted) { host ->
                net.localAddress(host) || store.snapshot().rows("devices").any {
                    it.string("id") != target && it.string("host") == host
                }
            }
        }

    fun setupWifi(target: String, type: WifiDevice, change: Boolean? = null): SetupWifiStatus {
        val device = settings.device(target, type)
        val wifi = DeviceWifi(device, type)
        if (change == null) return wifi.wifiStatus()
        device.requirePower(type)
        return wifi.setHotspot(change)
    }

    fun checkBroadcast(target: String, type: WifiDevice, previous: SetupWifiStatus) =
        DeviceWifi(settings.device(target, type), type).checkBroadcast(previous)

    fun castMenu(target: String): Pair<List<MenuEntry>, TvCastSetup> {
        val tv = settings.device(target, WifiDevice.TV)
        val menu = Menus(tv, "tv")
        val items = menu.items("cast")
        val setup = tv.readCastSetup(target = target, advertised = items[GOOGLE_PRIVACY])
        return menu.browse("cast", items) to setup
    }

    /** Casting needs Wi-Fi. Over Bluetooth only Lumo TV answers, which has no SmartCast opt-in to read. */
    fun castSetup(target: String, terms: TvTerms): TvCastSetup {
        val tv = settings.device(target, WifiDevice.TV)
        return if (net.viaBluetooth(tv.peer)) TvCastSetup(terms, null) else tv.readCastSetup(terms)
    }

    fun optInToGoogle(offer: GoogleOptIn, active: () -> Boolean) =
        synchronized(settingsLock) {
            settings.device(offer.tvId, WifiDevice.TV).optInToGoogle(offer, active)
        }

    private fun requireWifi(tv: Device) {
        requireInput(!net.viaBluetooth(tv.peer)) { Guidance(R.string.bluetooth_limitations) }
    }

    /** Reading the receiver ID can itself trigger fallback. Recheck just before LAN discovery. */
    private fun castChannel(tv: Device, receiver: CastReceiver): CastChannel {
        requireWifi(tv)
        return net.castChannel(receiver)
    }

    fun checkCastReceiver(target: String, active: () -> Boolean): Boolean {
        val tv = settings.device(target, WifiDevice.TV)
        requireWifi(tv)
        tv.requirePower()
        val receiver = CastReceiver(tv.peer.host, tv.googleCastId())
        check(active())
        val channel = castChannel(tv, receiver)
        check(active())
        requireInput(tv.googleCastId() == receiver.id) { Guidance(R.string.issue_remote_changed) }
        requireWifi(tv)
        return channel.checkReceiver(active)
    }

    fun browse(target: String, kind: String, folder: String, active: () -> Boolean = { true }): List<MenuEntry> {
        val selection = selection(target)
        val menu = Menus(selection.device(kind).whileActive(active), kind)
        if (kind == "tv" && folder == MOBILE_DEVICES) {
            val pairing = selection.state.rows("devices").first { it.string("id") == target }
            return menu.mobileDevices(pairing.string("device_id").ifEmpty { store.deviceId() })
        }
        return if (kind == "tv" && folder.substringBefore('/') == "picture")
            synchronized(settingsLock) { menu.browse(folder) }
        else menu.browse(folder)
    }

    fun privacyMenu(target: String) = Menus(settings.device(target, WifiDevice.TV), "tv")

    fun shortcuts() = shortcuts(store.snapshot())

    fun homeId() = store.snapshot().homeApp()

    fun remotePins() = store.snapshot().let { state ->
        val apps = catalog.apps()
        RemotePins(
            shortcuts(state),
            apps.filterValues { it.payload.installed }.keys,
            hint = !state.optBoolean(PINS_EDITED),
            offerAdd = !state.optBoolean(ADD_SHORTCUT_HIDDEN),
        )
    }

    /** Remembers one of the remote's one-time tips as done, for every TV on this phone. */
    fun finishTip(name: String) {
        store.update { it.put(name, true) }
    }

    fun installed(target: String, checkList: Boolean, knownLumo: Boolean, active: () -> Boolean): InstalledApps {
        val selected = selection(target)
        val tv = selected.row("tv")
        fun current(): Boolean {
            if (!active()) return false
            val latest = selection(target)
            return latest.row("tv") == tv && publicDevices(latest.state).activeTv?.appsAllowed == true
        }
        val device = selected.tv.whileActive(::current)
        val list = device.installedApps(tv.id, stockPrograms, catalog.apps(), checkList, knownLumo)
        requireInput(current()) { Guidance(R.string.issue_remote_changed) }
        return list
    }

    fun saveApps(target: String, shown: ShortcutList, draft: ShortcutList): ShortcutList =
        store.update { state ->
            selectedDeviceRecord(state, target)
            requireCurrentShortcuts(state, shown)
            val programs = draft.pins.map { it.app }.filter(::isTvAppId)
            saveShortcuts(state, draft, catalog.apps().keys + programs)
        }.also { refreshArtwork() }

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

    private fun <T> manualLaunch(target: String, action: (Selection, TvChoices.Choice) -> T): T {
        val tv = selection(target).row("tv")
        val choice = lastInput.begin(tv.id, tv)
        return synchronized(launchLock) {
            val current = checkedLaunch(target)
            requireInput(current.row("tv") == tv && choice.current()) { Guidance(R.string.issue_remote_changed) }
            action(current, choice)
        }
    }

    fun launch(target: String, id: String, savedLumoButton: Boolean = false, knownLumo: Boolean = false): Boolean =
        manualLaunch(target) { current, choice ->
            val device = choice.device(net)
            if (!isTvAppId(id)) launchOnTv(device, id, current.apps())
            else {
                if (!isLumoAppId(id) && device.isLumoTv()) unavailable(Guidance(R.string.stock_apps_only))
                playerHints.forget(device.peer)
                if (savedLumoButton) requireInput(
                    isLumoAppId(id) && shortcuts(current.state).pins.any { it.app == id }
                ) { Guidance(R.string.issue_shortcuts_changed) }
                // Software identification can still be running when the first button is tapped.
                val direct = savedLumoButton && (knownLumo || device.inputs().any { it.id == HUB_INPUT })
                device.openInstalled(id, direct) {
                    val latest = selection(target)
                    choice.current() && latest.members == current.members &&
                        publicDevices(latest.state).activeTv?.appsAllowed == true
                }
            }
        }

    fun openWallpaper(target: String, inputId: String): Boolean =
        manualLaunch(target) { before, choice ->
            val tv = before.tv
            requireWifi(tv)
            val receiver = CastReceiver(tv.peer.host, tv.googleCastId())
            castChannel(tv, receiver).wallpaper {
                val current = checkedLaunch(target)
                requireInput(
                    current.members == before.members && current.tv.googleCastId() == receiver.id &&
                        tv.inputs().any { it.id == inputId && it.smartCast && it.availableOnRemote } &&
                        selection(target).members == before.members && choice.current()
                ) { Guidance(R.string.issue_remote_changed) }
                requireWifi(tv)
            }
            tv.awaitApp(8) { it.isBackdrop() }
        }

    fun tvPage(target: String, id: String): TvPage {
        requireInput(target != "all") { Guidance(R.string.issue_remote_changed) }
        val current = checkedLaunch(target)
        requireWifi(current.tv)
        return TvPage.from(shortcuts(current.state), id)
    }

    fun castPage(
        target: String,
        id: String,
        active: () -> Boolean,
        ready: (TvPage, CastMedia) -> Unit,
    ) = castToTv(target, id, active, withSound = true) { page, media -> ready(checkNotNull(page), media) }

    fun castApp(target: String, active: () -> Boolean, withSound: Boolean, ready: (CastMedia) -> Unit) =
        castToTv(target, null, active, withSound) { _, media -> ready(media) }

    /** Both kinds of Cast use the same paired receiver. */
    private fun castToTv(
        target: String,
        pageId: String?,
        active: () -> Boolean,
        withSound: Boolean,
        ready: (TvPage?, CastMedia) -> Unit,
    ) {
        requireInput(target.isNotBlank() && target != "all") { Guidance(R.string.issue_remote_changed) }
        if (!active()) return
        val choice = lastInput.begin(target)
        val before = checkedLaunch(target)
        requireWifi(before.tv)
        val page = pageId?.let { TvPage.from(shortcuts(before.state), it) }
        if (!active()) return
        val receiver = CastReceiver(before.tv.peer.host, before.tv.googleCastId(), before.tv.castLimit())
        if (!active()) return
        val channel = castChannel(before.tv, receiver)
        if (!active()) return
        channel.run(
            active,
            {
                val current = checkedLaunch(target)
                val latest = pageId?.let { TvPage.from(shortcuts(current.state), it) }
                requireInput(
                    current.members == before.members && latest?.address == page?.address &&
                        current.tv.googleCastId() == receiver.id && selection(target).members == before.members &&
                        choice.current()
                ) { Guidance(R.string.issue_remote_changed) }
                requireWifi(current.tv)
            },
            withSound = withSound,
        ) { media -> ready(page, media) }
    }

    fun roster() = publicDevices(store.snapshot())

    fun autoDim(enabled: Boolean) = store.saveAutoDim(enabled)

    fun autoDimLevel(level: Int) = store.saveAutoDimLevel(level)

    fun fullScreen(enabled: Boolean) = store.saveFullScreen(enabled)

    fun placement(choice: RemotePlacement) = store.savePlacement(choice)

    fun appearance(choice: RemoteAppearance) = store.saveAppearance(choice)

    fun recordTvUse(target: String, today: Long) = store.recordTvUse(target, today)

    fun finishTvPrompt(number: String) = store.finishTvPrompt(number)

    fun showAllDevices(enabled: Boolean) = store.saveGroupVisible(enabled)

    fun changeGroups(action: JSONObject.() -> Unit) = store.update {
        it.action()
        publicDevices(it)
    }

    fun remove(id: String) =
        store.update {
            removeDevice(it, id)
            publicDevices(it)
        }.also { stockPrograms.forget(id) }

    fun finishSetup(id: String?) =
        store.update {
            if (id != null) selectDevice(it, id)
            it.put("setup_complete", true)
            publicDevices(it)
        }

    fun nearby(kind: String, progress: (List<SetupCandidate>) -> Unit) =
        net.nearby(kind, store.snapshot(), progress)

    fun newSetup() = DeviceSetup(net, store)

    fun requestSetupWifi(manual: Boolean, state: (SetupWifiEvent) -> Unit) =
        net.requestSetupWifi(manual, state)

    fun finishTv(setup: DeviceSetup, token: String, code: String, adjustSettings: Boolean) =
        synchronized(settingsLock) { setup.finishTv(token, code, adjustSettings) }

    fun codeTv(code: SetupCode) = store.codeTv(code)

    @RequiresApi(BLUETOOTH_MIN_API)
    fun codePairing(code: SetupCode) =
        CodePairing(code, store.deviceId(), net.deviceName()) { SetupChannel.over(appContext, code) }

    fun saveCodeTv(code: SetupCode, tv: CodeTv) =
        synchronized(settingsLock) { store.saveCodeTv(code, tv, net.deviceName()) }

    /** The wait for Allow on the TV holds no lock. Only saving the pairing does. */
    fun finishSamsung(setup: DeviceSetup, token: String): String {
        val paired = setup.awaitSamsung(token)
        return synchronized(settingsLock) { setup.saveSamsung(paired) }
    }

    fun retryDefaults(id: String, active: () -> Boolean): DeviceRoster = synchronized(settingsLock) {
        val epoch = selectedDeviceRecord(store.snapshot(), id).string(BACKUP_PAIR)
        applySetupDefaults(store, net, id, epoch, active)
        roster()
    }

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

    fun channels(show: Boolean) = store.saveShowChannels(show)

    fun powerOnOpen(id: String, enabled: Boolean) =
        store.update {
            setPowerOnOpen(it, id, enabled)
            publicDevices(it)
        }

    fun powerPartner(id: String, partner: String, linked: Boolean) =
        store.update {
            setPowerPartner(it, id, partner, linked)
            publicDevices(it)
        }

    /** Returns at once. PowerLinks checks and turns on the chosen devices on its own workers. */
    fun openDevices() {
        val s = Selection(store.snapshot())
        if (s.bluetooth()) return
        links.open(
            s.state.rows("devices").filter {
                it.optBoolean(POWER_ON_OPEN) && (it.samsungWakeSource() == null || it.allowsSamsungWake())
            }.map {
                PowerLinks.Opening(PairedDevice.read(it), s.partners(it.getString("id")))
            }
        ) { !s.bluetooth() }
    }

    fun returnLastInput(id: String, enabled: Boolean): DeviceRoster {
        lastInput.cancel(id)
        return store.update {
            returnToLastInput(it, id, enabled)
            publicDevices(it)
        }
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

    fun groupInEcoMode(expected: DeviceGroup): Set<String> {
        val s = selection("all")
        requireInput(s.targetGroup == expected) { Guidance(R.string.issue_remote_changed) }
        return group.inEcoMode(s.members)
    }

    // Owned by the serial group worker. Repeated volume taps can share the same channel.
    private var groupChannels = emptySet<String>()

    fun endGroup() {
        val selected = store.snapshot().string("selected")
        groupChannels.filterNot { it == selected }.forEach(samsung::release)
        groupChannels = emptySet()
    }

    fun sendGroup(key: String, expected: DeviceGroup): List<Delivery> {
        val s = selection("all")
        requireInput(s.targetGroup == expected) { Guidance(R.string.issue_remote_changed) }
        if (key.startsWith("power-")) s.members.forEach { links.replace(it.id) }
        val channels = s.members.filter { it.maker == DeviceMaker.SAMSUNG }.map { it.id }.toSet()
        (groupChannels - channels).forEach(samsung::release)
        groupChannels = channels
        fun current(member: PairedDevice): Boolean {
            val live = selection("all")
            if (live.targetGroup != expected || member !in live.members) return false
            return key != "power-on" || member.maker != DeviceMaker.SAMSUNG ||
                live.state.samsungWakeMac(member.id) == s.state.samsungWakeMac(member.id)
        }
        return group.send(s.members, key, expected, samsungKey = { member ->
            samsung.group(member, key, s.state.samsungWakeMac(member.id)) { current(member) }
        }) { member, wanted ->
            power.group(member, wanted) { current(member) }
        }
    }

    fun press(target: String, kind: String, key: String): ScreenReading? {
        val selected = selection(target)
        val row = selected.row(kind)
        val d = if (kind == "tv" && key == "home") lastInput.begin(row.id, row).device(net)
            else row.connect(net)
        if (key in listOf("mute", "volume-up", "volume-down")) {
            volume.exclusive { d.key(key, kind) }
            return null
        }
        d.key(key, kind)
        return if (kind == "tv") screens.afterKey(target, key) else null
    }

    /** shown is the input the TV remote last displayed, saved before Lumo turns the TV off. */
    fun requestPower(
        target: String,
        kind: String,
        wanted: DevicePower,
        shown: TvInput?,
        linkFailed: (PairedDevice, Exception) -> Unit,
    ): Boolean {
        val s = selection(target)
        val row = s.row(kind)
        val owns = links.replace(row.id)
        val linked = !s.bluetooth()
        val saved = power.request(row, wanted, { shown }) { selection(target).row(kind) == row }
        // Start the linked devices here. The user may leave the remote before this result arrives.
        if (linked && !s.bluetooth()) {
            links.follow(s.partners(row.id), wanted, { owns() && canLink(row) }, linkFailed)
        }
        return saved
    }

    fun readPower(target: String, kind: String, active: () -> Boolean) =
        power.read(selection(target).row(kind), active)

    val phoneVolume = PhoneVolume(store, net, volume, net::viaBluetooth, net::bluetoothVolume) {
        net.volumeTransport(it.tv.endpoint, it.route)
    }

    fun tvRemoteVolume(
        target: String, tvLocked: Boolean, previous: DeviceVolume?, expected: VolumeRoute, active: () -> Boolean,
    ): DeviceVolume? {
        val s = selection(target)
        if (!expected.adjustable || s.route != expected) return null
        val tv = s.row("tv")
        val source = s.volumeBar ?: if (tvLocked) return null else tv
        val transport = net.volumeTransport(tv.endpoint, expected).whileActive(active)
        return source.meter(transport, previous, expected.bluetooth).takeIf {
            active() && selection(target).route == expected
        }
    }

    fun volume(target: String, action: String, tvLocked: Boolean, expected: VolumeRoute): VolumeResult? {
        val s = selection(target)
        if (!expected.adjustable || s.route != expected) return null
        val tv = s.row("tv")
        val transport = net.volumeTransport(tv.endpoint, expected)
        return volume.adjust(
            action,
            tv.connect(transport),
            s.volumeBar?.connect(transport),
            tvLocked,
            expected,
        )
    }

    fun tvState(target: String, cachedInputs: List<TvInput>? = null, active: () -> Boolean = { true }): TvState {
        val s = selection(target)
        val tv = s.tv.whileActive(active)
        val inputs = tv.currentInputs(cachedInputs)
        tv.hubState(inputs)?.let { state ->
            playerHints.forget(tv.peer)
            return state
        }
        val observed = tv.visibleApp(inputs)
        if (observed.length() > 0 && publicDevices(s.state).activeTv?.appsAllowed == true)
            stockPrograms.observe(s.row("tv").id, observed)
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
        val selected = inputs.singleOrNull { it.selected }
        val player = if (selected?.smartCast == true) s.playbackSource { observed } else {
            if (selected != null) playerHints.forget(tv.peer)
            PlayerMatch()
        }
        return TvState(
            inputs,
            app,
            name,
            player?.profile?.string("id"),
            if (home || namespace.isBlank() || appId.isBlank() || appId.startsWith("hdmi")) null
            else "$namespace/$appId",
            playbackKnown = player != null,
            ambiguousPlayer = player?.ambiguous == true,
        )
    }

    fun input(target: String, id: String) = lastInput.select(target, id, settingsLock)

    private fun launchOnTv(tv: Device, id: String, apps: Map<String, CatalogApp>): Boolean {
        if (tv.isLumoTv()) {
            val page = apps[id]?.payload?.webPage == true
            unavailable(Guidance(if (page) R.string.website_not_on_lumo else R.string.stock_apps_only))
        }
        playerHints.forget(tv.peer)
        val confirmed = tv.launch(id, apps)
        if (confirmed && apps[id]?.payload?.webPage == true) {
            playerHints.launched(tv.peer, store.snapshot(), id, apps.getValue(id).payload.message)
        }
        return confirmed
    }

    private fun Selection.playbackSource(
        foreground: () -> JSONObject = { tv.visibleApp() },
    ): PlayerMatch? {
        val peer = row("tv").endpoint
        if (publicDevices(state).activeTv?.appsAllowed != true) {
            playerHints.forget(peer)
            return PlayerMatch()
        }
        return playerHints.resolve(peer, state, foreground)
    }

    fun player(target: String, profileId: String, active: () -> Boolean): PlayerRead? {
        val s = selection(target)
        val match = s.playbackSource { s.tv.whileActive(active).visibleApp() }
        val profile = match?.profile?.takeIf { it.string("id") == profileId && active() } ?: return null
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
        val profile = s.playbackSource()?.profile
        requireInput(profile != null && profile.string("id") == expected.profileId) {
            Guidance(R.string.issue_server_changed)
        }
        return Jellyfin.control(profile, s.playbackTarget(expected.profileId), command, expected) {
                store.revision == revision &&
                    s.playbackSource()?.profile?.string("id") == expected.profileId &&
                    store.revision == revision
            }
            ?.copy(profileId = expected.profileId, serverName = expected.serverName)
    }

    fun monitorSession(allowed: Boolean, volumeKeys: Boolean): MonitorSession {
        val revision = store.revision
        val current = store.snapshot()
        val id = current.homeApp()
        val available = id.isNotEmpty() && id in launchable(catalog.apps(), current)
        val plan = publicDevices(current).monitorPlan(available, allowed, volumeKeys)
        val tv = if (plan.active) Selection(current).controlTv else null
        val transport = if (plan.sync && tv != null && !net.viaBluetooth(tv.endpoint))
            net.volumeTransport(tv.endpoint, VolumeRoute()) else net
        return MonitorSession(
            plan, revision, store,
            if (plan.sync || plan.volumeKeys) phoneVolume.target(current) else null,
            transport, phoneVolume, volume, ::monitorHome, recovery, SystemClock::elapsedRealtime,
            { tv != null && net.viaBluetooth(tv.endpoint) },
        )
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
            requireInput(tv != null && tv.kind == "tv" && tv.smartCast && tv.id == target) {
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

    private fun monitorHome(transport: DeviceTransport, active: () -> Boolean): Long {
        val s = Selection(store.snapshot())
        val target = publicDevices(s.state).activeTv ?: return 0
        if (!active() || HomePause.appliesTo(target.id)) return 0
        val access = TvAppAccess(store, transport, net::viaBluetooth)
        if (target.returnInput != null) {
            // A launch in progress must settle before SmartCast Home can send the TV to an input.
            synchronized(launchLock) {
                TvHome(store, access).go(target, automatic = true, active)
            }
            return 0
        }
        if (!target.appsAllowed) return 0
        val shortcut = s.state.homeApp()
        val remaining = nextHome - SystemClock.elapsedRealtime()
        if (shortcut.isEmpty() || remaining > 0) return remaining.coerceAtLeast(0)
        // A group can contain a Samsung TV alongside the one SmartCast TV that owns Home.
        val tv = s.controlTv?.connect(transport) ?: return 0
        val apps = s.apps()
        if (shortcut !in apps) return 0
        synchronized(launchLock) {
            if (!tv.visibleApp().isStockHome()) return 0
            if (access.launchBlock(target.id) != null) return 0
            // Looking up the catalog and reading terms can outlast the stock Home screen.
            if (!tv.visibleApp().isStockHome()) return 0
            if (!active() || HomePause.appliesTo(target.id)) return 0
            val delay = if (launchOnTv(tv, shortcut, apps)) 4_500L else 30_000L
            nextHome = SystemClock.elapsedRealtime() + delay
            return delay
        }
    }
}

internal data class TvState(
    val inputs: List<TvInput>,
    val app: String?,
    val appName: String,
    val playbackProfileId: String?,
    val foregroundApp: String?,
    val playbackKnown: Boolean = true,
    val ambiguousPlayer: Boolean = false,
) {
    val selected = inputs.singleOrNull { it.selected }?.takeIf { it.enabledOnRemote }
    val smartCast = selected?.smartCast == true
    val sourceLabel
        get() = if (smartCast || (selected?.id == HUB_INPUT && foregroundApp != null)) appName else selected?.label
    // Keep the long press for input settings available even if every port is hidden.
    val hasInputs = inputs.any { it.enabledOnRemote }
}
