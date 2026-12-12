/**
 * Supplies device domains to native ViewModels and the monitor on workers. Rechecks the selected
 * target for each command. DeviceStore persists state. Firmware and validation errors propagate.
 */
package app.lumoremote

import android.content.Context
import android.os.SystemClock
import androidx.core.net.toUri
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
    private val store = DeviceStore(context)
    val jellyfin = JellyfinPreferences(store)
    private val setup = DeviceSetup(net, store)
    private val volume = VolumeControls(store)
    val catalog = Catalog(context.filesDir)
    private val group = GroupRemote(net, Executors.newFixedThreadPool(16))
    private val pictureLock = Any()
    private val launchLock = Any()
    private var nextHome = 0L

    private inner class Selection(val state: JSONObject) {
        val selected = state.string("selected")
        private val paired = state.rows("devices").map(PairedDevice::read)
        val members = paired.filter { selected == "all" || it.id == selected }
        val volumeBar = paired.soundbarForTv(selected)

        fun row(kind: String) =
            members.singleOrNull { it.kind == kind }
                ?: error("Choose an individual ${if (kind == "tv") "TV" else "soundbar"} remote.")

        fun device(kind: String) = row(kind).connect(net)

        val tv
            get() = device("tv")

        val bar
            get() = device("soundbar")

        fun apps() = launchable(catalog.apps(), state)

        fun linked() =
            selected == "all" &&
                state.optBoolean("linked_volume") &&
                members.map { it.kind }.sorted() == listOf("soundbar", "tv")
    }

    private fun selection(target: String): Selection {
        val selection = Selection(store.snapshot())
        require(selection.selected == target) {
            "The selected remote changed. Use the controls on its new page."
        }
        return selection
    }

    fun device(target: String, kind: String) = selection(target).device(kind)

    fun <T> picture(target: String, writing: Boolean = false, read: PictureModes.() -> T): T =
        synchronized(pictureLock) {
            val device = device(target, "tv")
            if (writing) device.requirePower()
            PictureModes(device).read()
        }

    fun browse(target: String, kind: String, folder: String): List<MenuEntry> {
        val selection = selection(target)
        val menu = Menus(selection.device(kind), kind)
        if (kind == "tv" && folder == MOBILE_DEVICES) {
            val pairing = selection.state.rows("devices").first { it.string("id") == target }
            return menu.mobileDevices(pairing.string("device_id").ifEmpty { store.deviceId() })
        }
        return if (kind == "tv" && folder.substringBefore('/') == "picture")
            synchronized(pictureLock) { menu.browse(folder) }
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
        synchronized(pictureLock) {
            val device = device(target, kind)
            if (kind == "tv") device.requirePower()
            if (context != null)
                require(PictureModes(device).current().context == context) {
                    "The input or picture mode changed. Check the page and try again."
                }
            val menu = Menus(device, kind)
            if (
                folder == "audio" &&
                    (kind == "soundbar" && name in barSettings ||
                        kind == "tv" && name == "tv_speakers")
            ) {
                val known =
                    menu.items(folder)[name] ?: error("The device did not advertise that setting.")
                if (kind == "soundbar") volume.exclusive { menu.change(folder, name, value, known) }
                else menu.change(folder, name, value, known)
            } else menu.change(folder, name, value)
        }

    fun action(
        target: String,
        kind: String,
        folder: String,
        name: String,
        confirmation: String,
        text: String,
    ) =
        synchronized(pictureLock) {
            val device = device(target, kind)
            if (kind == "tv") device.requirePower()
            if (
                kind == "tv" &&
                    folder == EDIT_MODES &&
                    name in listOf("reset_picture_mode", "delete_picture_mode")
            ) {
                PictureModes(device).action(name)
                true
            } else Menus(device, kind).action(folder, name, confirmation, text)
        }

    fun privacyMenu(target: String) = Menus(selection(target).tv, "tv")

    fun shortcuts() = shortcuts(store.snapshot())

    fun saveApps(target: String, draft: ShortcutList): ShortcutList =
        store.update { state ->
            require(state.string("selected") == target) {
                "The selected remote changed. Use the controls on its new page."
            }
            saveShortcuts(state, draft, catalog.apps().keys)
        }

    fun launch(target: String, id: String): LaunchResult =
        synchronized(launchLock) {
            val s = selection(target)
            val tv = s.tv
            tv.requirePower()
            launchOnTv(tv, id, s.apps())
        }

    fun foregroundApp(target: String) =
        selection(target).let { identifyApp(it.tv.currentApp(), it.apps()) }

    fun roster() = publicDevices(store.snapshot())

    fun remove(id: String) =
        store.update {
            removeDevice(it, id)
            publicDevices(it)
        }

    fun finishSetup() =
        store.update {
            it.put("setup_complete", true)
            Unit
        }

    fun newSetup() = DeviceSetup(net, store)

    fun watchForSetupWifi(ready: (SetupHotspot) -> Unit) = net.watchForSetupWifi(ready)

    fun requestSetupWifi(ready: (SetupHotspot) -> Unit, failed: () -> Unit) =
        net.requestSetupWifi(ready, failed)

    fun finishTv(setup: DeviceSetup, token: String, code: String) =
        synchronized(pictureLock) { setup.finishTv(token, code) }

    fun icon(id: String) =
        catalog.icon(
            id,
            if (id.all { it in '0'..'9' }) emptyList() else customApps(store.snapshot()),
        )

    fun identify(id: String): DeviceRoster {
        val state = store.snapshot()
        val row =
            state.rows("devices").find { it.string("id") == id && it.string("model").isEmpty() }
                ?: return publicDevices(state)
        val info = PairedDevice.read(row).connect(net).value(INFO) as JSONObject
        val model =
            if (row.string("kind") == "tv") model(info)
            else setup.barModel(info, row.getString("host"))
        return store.update { latest ->
            val saved = latest.rows("devices").find { it.string("id") == id }
            if (model.isNotEmpty() && saved?.toString() == row.toString()) saved.put("model", model)
            publicDevices(latest)
        }
    }

    fun select(id: String) =
        store.update {
            selectDevice(it, id)
            publicDevices(it)
        }

    fun link(enabled: Boolean) =
        store.update { state ->
            require(
                state.string("selected") == "all" &&
                    state.rows("devices").map { it.string("kind") }.sorted() ==
                        listOf("soundbar", "tv")
            ) {
                "Volume share needs one TV and one soundbar on the group remote."
            }
            state.put("linked_volume", enabled)
            publicDevices(state)
        }

    fun sendGroup(key: String): List<Delivery> {
        val s = selection("all")
        return group.send(s.members, key)
    }

    fun press(target: String, kind: String, key: String) {
        val d = device(target, kind)
        if (key in listOf("mute", "volume-up", "volume-down")) volume.exclusive { d.key(key, kind) }
        else d.key(key, kind)
    }

    fun tvRemoteVolume(target: String, tvLocked: Boolean): VolumeReading? {
        val s = selection(target)
        val source = s.volumeBar ?: if (tvLocked) return null else s.row("tv")
        return source.readVolume(net)
    }

    fun volume(target: String, action: String, tvLocked: Boolean): VolumeResult {
        val s = selection(target)
        val tv = s.row("tv")
        return volume.adjust(action, tv.connect(net), s.volumeBar?.connect(net), tvLocked)
    }

    fun balance() = store.snapshot().optInt("tv_balance", 50)

    fun balance(value: Int) {
        val s = selection("all")
        volume.setBalance(value, { s.tv }, { s.bar })
    }

    fun tvState(target: String): TvState {
        val s = selection(target)
        val tv = s.tv
        val inputs = tv.inputs()
        val observed = tv.currentApp()
        val apps = s.apps()
        val app = identifyApp(observed, apps)
        val appId = observed.string("APP_ID")
        val name =
            when {
                appId.startsWith("hdmi") -> appId.uppercase()
                observed.string("NAME_SPACE") == "4" && appId == "1" -> "SmartCast"
                else -> apps[app]?.name ?: "App"
            }
        return TvState(
            inputs.filter { it.availableOnRemote },
            inputs.firstOrNull { it.selected }?.id,
            app,
            name,
        )
    }

    fun input(target: String, id: String, uhd: UhdColor?) =
        synchronized(pictureLock) {
            val tv = device(target, "tv")
            tv.requirePower()
            tv.selectInput(id, uhd)
        }

    private fun launchOnTv(tv: Device, id: String, apps: Map<String, CatalogApp>): LaunchResult {
        val result = tv.launch(id, apps)
        if (
            result.confirmed &&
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
        return result
    }

    private fun Selection.playbackSource(): JSONObject? {
        val row = row("tv")
        val paired = state.rows("devices").first { it.string("id") == row.id }
        return playbackProfile(state, paired.string("last_jellyfin")) { tv.currentApp() }
    }

    fun playing(target: String): PlayingSession? {
        val s = selection(target)
        val profile = s.playbackSource() ?: return null
        return Jellyfin.playing(profile) { s.row("tv").endpoint.host }
            ?.copy(profileId = profile.string("id"))
    }

    fun playback(
        target: String,
        action: String,
        position: Double?,
        expected: PlayingSession,
    ): PlayingSession {
        val s = selection(target)
        val profile = s.playbackSource()
        require(profile != null && profile.string("id") == expected.profileId) {
            "The active Jellyfin server changed."
        }
        return Jellyfin.control(profile, s.row("tv").endpoint.host, action, position, expected.id)
            .copy(profileId = expected.profileId)
    }

    fun homeChoices(): HomeChoices {
        val s = Selection(store.snapshot())
        val options =
            s.apps()
                .map { (id, app) ->
                    HomeApp(
                        id,
                        app.name,
                        app.payload.message.takeIf { app.payload.webPage }.orEmpty(),
                    )
                }
                .sortedBy { it.label.lowercase() }
        return HomeChoices(s.state.string("home_app"), options)
    }

    fun chooseHome(id: String) =
        store.update { state ->
            require(id.isEmpty() || id in launchable(catalog.apps(), state)) {
                "Choose an available TV app."
            }
            state.put("home_app", id)
            Unit
        }

    fun monitor() {
        val s = Selection(store.snapshot())
        if (s.linked())
            volume.monitor(s.tv, s.bar) {
                val latest = Selection(store.snapshot())
                latest.linked() && latest.members == s.members
            }
        else volume.monitor(null, null) { false }
        val shortcut = s.state.string("home_app")
        if (shortcut.isEmpty() || SystemClock.elapsedRealtime() < nextHome) return
        nextHome = SystemClock.elapsedRealtime() + 4000
        val tv = runCatching { s.tv }.getOrNull() ?: return
        val apps = s.apps()
        if (shortcut !in apps) return
        synchronized(launchLock) {
            val app = tv.currentApp()
            val page = app.string("MESSAGE").toUri()
            if (
                app.string("NAME_SPACE") != "4" ||
                    app.string("APP_ID") != "1" ||
                    page.encodedAuthority != "127.0.0.1:12345" ||
                    page.path != "/scfs/sctv/main.html" ||
                    page.fragment.orEmpty() !in listOf("", "/", "/home")
            )
                return
            if (tv.inputs().any { it.id == "cast" && it.selected }) {
                val latest = Selection(store.snapshot())
                if (latest.state.string("home_app") != shortcut || latest.members != s.members)
                    return
                val confirmed = launchOnTv(tv, shortcut, latest.apps()).confirmed
                nextHome = SystemClock.elapsedRealtime() + if (confirmed) 4000 else 30000
            }
        }
    }
}

internal data class TvState(
    val inputs: List<TvInput>,
    val selected: String?,
    val app: String?,
    val appName: String,
)
