/**
 * Hosts Compose screens, shortcuts, permissions, window display options and the service lifecycle.
 * Device and preference I/O runs on workers. Saves the open page and permission request history.
 * Web links go to a browser or a separate Cast display. The app picker restores the pending
 * TV ID and consent step. Disabled apps or a changed remote invalidate sharing. An opted-in
 * Lumo TV can use Bluetooth for controls while Cast and LAN setup still require network access.
 * Leaving the activity forgets desktop input and releases the TV touchpad before closing its link.
 * A pending Player start follows the selected TV across pages only while the activity is visible.
 * Unavailable dimming leaves Android in control.
 * Feedback is handed to an email app or clipboard only from an explicit preview action.
 */
package app.lumoremote

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.StrictMode
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.util.concurrent.Executors

internal val LocalTvBluetooth = staticCompositionLocalOf { false }
internal val LocalLumoTv = staticCompositionLocalOf { false }

class MainActivity : ComponentActivity() {
    private val shell by lazy { ViewModelProvider(this)[RemoteShellModel::class.java] }
    private val remote by lazy { ViewModelProvider(this)[DeviceRemoteModel::class.java] }
    private val bluetooth by lazy { ViewModelProvider(this)[BluetoothModel::class.java] }
    private val pins by lazy { ViewModelProvider(this)[RemotePinsModel::class.java] }
    private val samsung by lazy { ViewModelProvider(this)[SamsungRemoteModel::class.java] }
    private val feedback by lazy { ViewModelProvider(this)[FeedbackModel::class.java] }
    private val setup by lazy { ViewModelProvider(this)[SetupModel::class.java] }
    private val codeSetup by lazy { ViewModelProvider(this)[CodeSetupModel::class.java] }
    private val volumeSettings by lazy { ViewModelProvider(this)[VolumeSettingsModel::class.java] }
    private val privacy by lazy { ViewModelProvider(this)[PrivacySettingsModel::class.java] }
    private val monitor by lazy { ViewModelProvider(this)[MonitorSettingsModel::class.java] }
    private val jellyfin by lazy { ViewModelProvider(this)[JellyfinSettingsModel::class.java] }
    private val apps by lazy { ViewModelProvider(this)[AppsModel::class.java] }
    private val library by lazy { ViewModelProvider(this)[LibraryModel::class.java] }
    private val menu by lazy { ViewModelProvider(this)[MenuSettingsModel::class.java] }
    private val documents by lazy { ViewModelProvider(this)[BackupDocuments::class.java] }
    private val saveCopies = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        it?.let(documents::exportTo)
    }
    private val loadCopies = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        // The file can change app settings, so read the saved choices again.
        if (it != null) documents.importFrom(it) { shell.resume {} }
    }
    private val backups by lazy {
        WifiDevice.entries.associateWith { type ->
            val factory = viewModelFactory { initializer { BackupModel(application, type, documents) } }
            ViewModelProvider(this, factory)[type.backupRoute, BackupModel::class.java]
        }
    }
    private val picture by lazy { ViewModelProvider(this)[PictureScreenModel::class.java] }
    private var casting by mutableStateOf<TvPageRequest?>(null)
    private var remoteTop by mutableStateOf<Float?>(null)
    private val platformWorker = Executors.newSingleThreadExecutor()
    private val picker = AppCastPicker(this, platformWorker, { shell.roster != null }) { target ->
        shell.roster?.current?.takeIf {
            appCastAvailable(Build.VERSION.SDK_INT) && casting == null && localAccess() &&
                !usingBluetooth && it.allowsAppCast(target)
        }
    }
    private var route by mutableStateOf("remote")
    private var inForeground by mutableStateOf(false)
    private var ready by mutableStateOf(false)
    private val opening = AppOpening(SystemClock::elapsedRealtime)
    private var opened = false
    private var resumeSetup: String? = null
    private var interruptedSetup = false
    private var settingsRequired by mutableStateOf(false)
    private var lanAllowed by mutableStateOf(false)
    private var bluetoothAllowed by mutableStateOf(false)
    private val usingBluetooth: Boolean
        get() = bluetoothAllowed && bluetooth.state?.let {
            it.id == shell.roster?.selected && it.enabled && it.status == BluetoothStatus.CONNECTED
        } == true

    private val requestLan =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            updateAccess()
            if (it && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                RemoteMonitor.attach(this)
        }
    private val requestNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            monitor.notificationsChanged()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build()
            )
        super.onCreate(savedInstanceState)
        // Android's app-sharing picker can launch a second copy above its own consent activity.
        // Return to the existing remote without clearing the pending permission result.
        if (!isTaskRoot && intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            finish()
            return
        }
        route = savedInstanceState?.getString("route") ?: "remote"
        picker.restore(savedInstanceState)
        resumeSetup = savedInstanceState?.getString("setupStep")
        interruptedSetup = savedInstanceState?.getBoolean("interruptedSetup") == true
        if (savedInstanceState?.containsKey("leftAt") == true)
            opening.restore(savedInstanceState.getLong("leftAt"), savedInstanceState.getBoolean("leftLocked"))
        handleShortcut(intent)
        // Android 15 and newer draw behind the system bars by themselves. Do the same on earlier
        // versions, so the insets and the keyboard report the same values everywhere.
        if (Build.VERSION.SDK_INT < 35) {
            enableEdgeToEdge(
                SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
                SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            )
        }
        setContent {
            // Keep the window black until the worker has read the saved appearance.
            val appearance = shell.roster?.appearance ?: RemoteAppearance(trueBlack = true)
            val colors = remember(appearance) { appearance.colors() }
            LaunchedEffect(appearance.light) {
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                bars.isAppearanceLightStatusBars = appearance.light
                bars.isAppearanceLightNavigationBars = appearance.light
            }
            MaterialTheme(colorScheme = colors) {
                Column(
                    Modifier.fillMaxSize()
                        .background(colors.surface)
                        .then(if (route == "remote") Modifier.remoteLandscape(appearance) { remoteTop } else Modifier)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .imePadding()
                ) {
                    AppCastPanel()
                    picker.SoundNotice()
                    CompositionLocalProvider(
                        LocalFeedback provides ::openFeedback,
                        LocalTvBluetooth provides usingBluetooth,
                        LocalLumoTv provides (shell.lumoTv ||
                            remote.target == shell.roster?.selected &&
                            remote.tv?.inputs?.any { it.id == HUB_INPUT } == true ||
                            bluetooth.state?.let { it.id == shell.roster?.selected && it.lumo } == true),
                        LocalControlsFlipped provides (shell.roster?.placement?.flipped == true),
                    ) {
                        Box(Modifier.weight(1f)) { Screens() }
                    }
                    FeedbackDialog(feedback, ::composeFeedback, ::copyFeedback, remote::dismissFeedback)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        feedback.close()
        setIntent(intent)
        handleShortcut(intent)
        load()
    }

    private fun handleShortcut(intent: Intent) {
        when (intent.action?.removePrefix("app.lumoremote.shortcut.")) {
            "apps" -> {
                apps.start()
                route = "apps"
            }
            "controls" -> route = "monitor"
            "devices" -> route = "welcome"
        }
        intent.action = Intent.ACTION_MAIN
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("route", route)
        picker.save(outState)
        // Android saves the state after onStop, so this is the time the user left.
        opening.left?.let { outState.putLong("leftAt", it) }
        outState.putBoolean("leftLocked", opening.locked)
        if (route.substringBefore('/') in setupPages) {
            val resume = setup.resumedStep()
            outState.putString("setupStep", resume.name)
            outState.putBoolean("interruptedSetup", resume != setup.step)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        inForeground = true
        opened = opening.opened()
        updateAccess()
        load()
    }

    override fun onResume() {
        super.onResume()
        updateBluetoothAccess()
        picker.resume()
        if (lanAllowed) RemoteMonitor.attach(this)
    }

    override fun onPause() {
        remote.desktop.leave()
        remote.pointer.close()
        // The launcher can take focus well before onStop. Invalidate in-flight Home and volume
        // work immediately. An opted-in background service keeps its own monitor ownership.
        RemoteMonitor.detach(this)
        super.onPause()
    }

    private fun load() {
        shell.resume {
            val roster = shell.roster ?: return@resume
            if (!roster.complete && route.substringBefore('/') !in setupPages && route != "apps")
                route = "welcome"
            ready = true
            if (opened && lanAllowed && roster.complete) shell.openDevices()
            opened = false
        }
    }

    override fun onStop() {
        inForeground = false
        opening.leave(getSystemService(PowerManager::class.java).isInteractive)
        shell.leave()
        library.stop(isChangingConfigurations)
        remote.leave()
        pins.stopReadingApps()
        samsung.leave()
        super.onStop()
    }

    override fun onDestroy() {
        // Let the queued light sensor cleanup finish without waiting on the UI thread.
        platformWorker.shutdown()
        super.onDestroy()
    }

    private fun updateBluetoothAccess() {
        bluetoothAllowed = Build.VERSION.SDK_INT >= BLUETOOTH_MIN_API &&
            checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }

    private fun updateAccess() {
        updateBluetoothAccess()
        lanAllowed = localAccess()
        // Only Android 17 and newer can refuse local network access.
        if (lanAllowed || Build.VERSION.SDK_INT < LOCAL_ACCESS_API) return
        AppCastService.stop(this)
        RemoteMonitor.detach(this)
        stopService(Intent(this, MonitorService::class.java))
        val permission = android.Manifest.permission.ACCESS_LOCAL_NETWORK
        platformWorker.execute {
            val asked =
                getSharedPreferences("setup", MODE_PRIVATE).getBoolean("askedForNetwork", false)
            runOnUiThread {
                if (!isDestroyed && !lanAllowed)
                    settingsRequired = asked && !shouldShowRequestPermissionRationale(permission)
            }
        }
    }

    private fun askForLan() {
        if (Build.VERSION.SDK_INT < LOCAL_ACCESS_API || localAccess()) return
        if (settingsRequired) {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri())
            )
        } else {
            platformWorker.execute {
                getSharedPreferences("setup", MODE_PRIVATE).edit {
                    putBoolean("askedForNetwork", true)
                }
            }
            requestLan.launch(android.Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
    }

    private fun askForNotifications() {
        // Android before 13 shows notifications without asking.
        if (
            Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
        )
            requestNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun openPhone(address: String): Boolean {
        if (webAddressError(address) != null) return false
        val uri = address.toUri()
        if (uri.scheme != "https" || uri.host.isNullOrBlank()) return false
        val opened = try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!opened) Toast.makeText(this, getString(R.string.missing_browser), Toast.LENGTH_SHORT).show()
        return opened
    }

    private fun openFeedback() {
        val inSetup = route.substringBefore('/') in setupPages
        val roster = if (inSetup) setup.roster else shell.roster
        val row = roster?.current.takeUnless { inSetup && setup.step != SetupStep.CONNECTED }
        val scope = when {
            row?.kind == "tv" -> FeedbackScope.TV
            row?.kind == "soundbar" -> FeedbackScope.SOUNDBAR
            !inSetup && roster?.selected == "all" -> FeedbackScope.GROUP
            else -> FeedbackScope.SETUP
        }
        val number = when {
            scope == FeedbackScope.TV -> row?.model
            inSetup && setup.step == SetupStep.PIN -> setup.tv?.model
            else -> null
        }
        feedback.open(
            FeedbackContext(
                scope, lanAllowed, android.os.Build.VERSION.SDK_INT,
                number?.let(::feedbackTvModel), row?.volume?.output,
                if (inSetup) setup.diagnosticSnapshot() else remote.diagnosticSnapshot(row?.id),
            )
        )
    }

    private fun navigate(to: String) {
        if (route.substringBefore('/') in setupPages && to !in setupPages) {
            ready = false
            route = to
            load()
        } else {
            if (route == "remote") apps.castReviewed()
            // The remote's grid opens the first page, or the editor for one of its buttons.
            if (route == "remote" && to.substringBefore('/') in setOf("apps", "jellyfin"))
                apps.start(to.substringAfter("apps/edit/", ""))
            route = to.takeUnless { it.startsWith("apps/") } ?: "apps"
        }
    }

    /** Cast settings opened from Add shortcut return there. */
    private fun leaveMenu(to: String) {
        val back = to == "remote" && apps.reviewingCast
        apps.castReviewed()
        navigate(if (back) "apps" else to)
    }

    @Composable
    private fun Reconnect(selected: String, device: RemoteDevice) {
        LifecycleStartEffect(selected, device.id, device.host) {
            val search = shell.findMovedDevice(selected, device) {
                if (device.smartCast) remote.addressChanged(selected, device.id)
            }
            onStopOrDispose { search.close() }
        }
    }

    @Composable
    private fun Screens() {
        val roster = shell.roster
        if (roster?.fullScreen == true && fullScreenAvailable(Build.VERSION.SDK_INT))
            DisposableEffect(window) {
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                val previous = bars.systemBarsBehavior
                bars.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                bars.hide(WindowInsetsCompat.Type.systemBars())
                onDispose {
                    bars.show(WindowInsetsCompat.Type.systemBars())
                    bars.systemBarsBehavior = previous
                }
            }
        if (!ready || roster == null) {
            NativeSettingsPage(stringResource(R.string.app_name), back = null) {
                if (shell.message.isEmpty()) Text(stringResource(R.string.loading_remotes))
                else {
                    StatusMessage(shell.message)
                    SettingsNote(stringResource(R.string.recovery_help))
                    SettingsButton(
                        stringResource(R.string.try_again),
                        ::load,
                        Modifier.fillMaxWidth(),
                    )
                    AboutLink()
                    FeedbackLink()
                }
            }
            return
        }
        var lightSensorAvailable by remember { mutableStateOf(true) }
        var dimmer by remember { mutableStateOf<AutoDimSession?>(null) }
        // The resume effect outlives the roster it was composed with.
        val dimLevel by rememberUpdatedState(roster.autoDimLevel)
        if (roster.autoDim)
            LifecycleResumeEffect(window) {
                val session =
                    AutoDimSession(window, platformWorker, dimLevel) { lightSensorAvailable = it }
                session.start()
                dimmer = session
                onPauseOrDispose {
                    if (dimmer === session) dimmer = null
                    session.stop()
                }
            }
        LaunchedEffect(dimmer, dimLevel) { dimmer?.show(dimLevel, false) }
        val row = roster.current
        val id = roster.selected.orEmpty()
        // A Samsung TV has its own remote model and Apps page, and none of the SmartCast pages below.
        val samsungTv = row?.maker == DeviceMaker.SAMSUNG
        val tv = row?.kind == "tv" && row.smartCast
        val page = route.substringBefore('/').substringBefore('?')
        // The TV has one phone link. Scan Code needs it even if this phone already controls the TV.
        val scanning = page in setupPages && setup.step == SetupStep.CODE
        val connection = if (tv && !scanning && Build.VERSION.SDK_INT >= BLUETOOTH_MIN_API) {
            WatchBluetooth(bluetooth, id, page, remote.pointer)
            bluetooth.state?.takeIf { it.id == id && it.lumo }
        } else null
        val bluetoothAccess = connection?.enabled == true && bluetoothAllowed
        val controlAccess = lanAllowed || bluetoothAccess
        val bluetoothStatus = when {
            connection?.enabled != true -> null
            !bluetoothAllowed -> BluetoothStatus.PERMISSION
            else -> connection.status
        }
        val overBluetooth = LocalTvBluetooth.current
        val controlVolume = row?.volume?.forControl(
            overBluetooth,
            connection?.volume ?: BluetoothVolume.CHECKING,
            roster.devices.firstOrNull { it.kind == "soundbar" }?.id,
        )
        val canCast = lanAllowed && !overBluetooth
        val sharing = AppCastService.state.session
        LaunchedEffect(sharing, id, row?.appsAllowed, canCast) {
            if (sharing?.active == true && (!canCast || !row.allowsAppCast(sharing.target))) {
                AppCastService.stop(this@MainActivity)
            }
        }
        // Capture the visible remote. A delayed tap from a previous layout cannot follow a
        // subsequent selection to a different TV.
        val web = remember(id, tv, canCast) {
            WebsiteActions({ openPhone(it) }) { shortcut ->
                val current = shell.roster?.current
                if (tv && current?.id == id && current.appsAllowed && lanAllowed) {
                    when {
                        !canCast -> Toast.makeText(this, R.string.bluetooth_limitations, Toast.LENGTH_SHORT).show()
                        shell.castReading(current)?.allowed == false -> {
                            navigate("apps")
                            apps.show(AppsPage.ADD)
                        }
                        AppCastService.state.session != null || shortcut == CAST_APP_ID && casting != null ->
                            Toast.makeText(this, R.string.cast_app_busy, Toast.LENGTH_SHORT).show()
                        shortcut == CAST_APP_ID -> picker.open(current)
                        else -> {
                            casting = TvPageRequest(id, shortcut)
                            navigate("remote")
                        }
                    }
                }
            }
        }
        val backupPage = WifiDevice.entries.find { it.backupRoute == page }
        val fullRemote = page == "remote"
        val website = rememberTvPage(casting, row?.takeIf { canCast && page !in setupPages },
            page == "remote") { casting = null }
        val observePower =
            fullRemote || row != null && (page == "settings" || backupPage?.kind == row.kind) ||
                tv && (page == "apps" || page in tvSettingsPages)
        val samsungPage = samsungTv && (fullRemote || page == "apps")
        LaunchedEffect(
            id, row?.kind, controlVolume, inForeground, fullRemote, observePower, controlAccess, samsungTv, samsungPage,
        ) {
            if (inForeground && observePower && controlAccess && !samsungTv)
                remote.enter(id, row?.kind.orEmpty(), controlVolume, powerOnly = !fullRemote)
            else remote.leave()
            if (inForeground && samsungPage && lanAllowed) samsung.enter(id) else samsung.leave()
            if (inForeground && fullRemote && controlAccess && tv) pins.enter(id) else pins.leave()
        }
        // Retain editor state during the power check on resume, until the route or device changes.
        val settings =
            when (page) {
                "picture" -> picture
                in menuPages -> menu
                else -> null
            }
        DisposableEffect(settings, route, id) {
            onDispose { if (!isChangingConfigurations) settings?.leave() }
        }
        val positions = key(route, id) { rememberSaveableStateHolder() }
        val appPositions = key(id) { rememberSaveableStateHolder() }
        val power = if (remote.target == id) remote.power else DevicePower.UNKNOWN
        val libraryTv = id.takeIf { tv && controlAccess && row?.appsAllowed == true }
        LaunchedEffect(inForeground, libraryTv, library.notice) {
            if (inForeground) library.watchTv(libraryTv)?.let {
                Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show()
            }
        }
        LaunchedEffect(id, tv, inForeground, controlAccess, power, page) {
            if (tv && inForeground && controlAccess &&
                (power == DevicePower.ON || page == "monitor" || page == "jellyfin")
            ) shell.checkSoftware(id)
        }
        // Look for the network address of a TV that was set up over Bluetooth, even while it answers.
        if (row != null && inForeground && lanAllowed && samsungPage && samsung.target == id &&
            samsung.unreachable && !samsung.changingPower
        ) Reconnect(id, row)
        else if (row != null && inForeground && fullRemote && lanAllowed && !row.hasAddress) Reconnect(id, row)
        else if (row != null && inForeground && observePower && lanAllowed && !overBluetooth && remote.target == id) {
            if (power == DevicePower.UNKNOWN && !remote.checkingPower && !remote.changingPower)
                Reconnect(id, row)
            if (fullRemote && remote.volumeOffline) roster.volumeBar?.let { Reconnect(id, it) }
        }
        val appPage = page == "remote" || page == "apps"
        if (tv && inForeground && controlAccess && power == DevicePower.ON && appPage)
            WatchTvApps(shell, row, page, remote.tv)
        val tvNotice =
            when {
                !tv -> null
                !controlAccess -> stringResource(R.string.tv_needs_access)
                remote.target == id && remote.removedByTv -> stringResource(R.string.issue_pair_again)
                else -> power.tvControlsNotice
            }
        val backupReady = row?.smartCast == true && inForeground && lanAllowed && !overBluetooth &&
            power == DevicePower.ON && casting == null && sharing == null
        val pictureOpen = tv && page == "picture" && !picture.busy
        if ((fullRemote || pictureOpen) && backupReady) {
            val backup = backups.getValue(if (tv) WifiDevice.TV else WifiDevice.SOUNDBAR)
            val input = if (tv) remote.tv?.selected?.id.orEmpty() else ""
            val mode = if (pictureOpen) picture.context?.mode ?: picture.overview?.selection?.mode
                else remote.mode.entry?.value
            LifecycleStartEffect(id, input, mode) {
                backup.watch(id, input)
                onStopOrDispose { backup.leave() }
            }
            if (fullRemote && tv && !remote.volumeOffline) roster.volumeBar?.let { bar ->
                val linked = backups.getValue(WifiDevice.SOUNDBAR)
                LifecycleStartEffect(id, bar.id, bar.host) {
                    linked.watch(bar.id, "", volumeFor = id)
                    onStopOrDispose { linked.leave() }
                }
            }
            if (fullRemote) BackupOffer(backup, roster.label(row), ::navigate)
        }
        val parent =
            when {
                page == "privacy" || page == "appearance" || backupPage != null -> "settings"
                else -> "remote"
            }
        BackHandler(enabled = page != "remote" && page !in setupPages) {
            navigate(
                when (page) {
                    "jellyfin" -> "apps"
                    "monitor", "power" -> pageOrigin(route)
                    else -> parent
                }
            )
        }
        when {
            page in setupPages -> {
                DisposableEffect(route) {
                    setup.enter(if (lanAllowed) route else page, resumeSetup, interruptedSetup)
                    resumeSetup = null
                    interruptedSetup = false
                    onDispose { if (!isChangingConfigurations) setup.leave() }
                }
                LaunchedEffect(setup.roster) { setup.roster?.let(shell::accept) }
                SetupScreen(
                    setup,
                    lanAllowed,
                    settingsRequired,
                    inForeground,
                    ::askForLan,
                    { startActivity(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)) },
                    ::navigate,
                    ::finish,
                    codeSetup,
                ) {
                    openPhone("https://github.com/Dragonswithin/lumo-tv")
                }
            }
            !controlAccess && page in devicePages && roster.devices.isNotEmpty() -> {
                val remotePage = page == "remote"
                NativeSettingsPage(
                    if (remotePage)
                        row?.let { roster.label(it) } ?: stringResource(R.string.label_all_devices)
                    else stringResource(R.string.label_nearby_devices),
                    back = if (remotePage) null else ({ navigate("remote") }),
                    card = true,
                ) {
                    if (bluetoothStatus == BluetoothStatus.PERMISSION || bluetoothStatus == BluetoothStatus.RADIO_OFF)
                        BluetoothHelp(bluetoothStatus)
                    else NearbyAccess(
                        if (tv || samsungTv) stringResource(R.string.device_tv)
                        else if (row != null) stringResource(R.string.nearby_soundbar)
                        else stringResource(R.string.nearby_devices),
                        settingsRequired,
                        ::askForLan,
                    )
                    if (remotePage) {
                        if (tv) SettingsNote(stringResource(R.string.phone_links_access))
                        SettingsLink(
                            stringResource(if (tv) R.string.label_shortcuts else R.string.shortcut_apps),
                            { navigate("apps") },
                        )
                        SettingsLink(
                            stringResource(R.string.label_settings),
                            { navigate("settings") },
                        )
                    }
                }
            }
            page == "apps" && samsungTv -> SamsungAppsScreen(samsung, lanAllowed, ::navigate)
            page == "apps" && !tv -> {
                NativeSettingsPage(
                    stringResource(R.string.shortcut_apps),
                    back = { navigate("remote") },
                    card = true,
                ) {
                    val pairedTvs = roster.devices.filter { it.kind == "tv" }
                    Text(
                        stringResource(
                            if (pairedTvs.isEmpty()) R.string.apps_add_tv_help else R.string.label_apps_need_tv
                        )
                    )
                    StatusMessage(shell.message)
                    for (device in pairedTvs.sortedBy { it.id != roster.lastTv }) {
                        SettingsLink(
                            roster.label(device),
                            { shell.selectDevice(device.id) },
                            detail = stringResource(R.string.label_switch_to_this_tv_remote),
                            enabled = !shell.switching,
                        )
                    }
                }
            }
            page == "apps" && tv -> {
                DisposableEffect(id, inForeground) {
                    if (inForeground) apps.enter(id)
                    onDispose { if (!isChangingConfigurations) apps.leave() }
                }
                appPositions.SaveableStateProvider("apps") {
                    AppsScreen(
                        apps,
                        library,
                        tvNotice,
                        row,
                        shell,
                        roster.label(row),
                        ::navigate,
                        web,
                    )
                }
            }
            tvNotice != null &&
                page in tvSettingsPages &&
                !(settings === menu && menu.resetResult != null) -> {
                UnavailableTvSettings(
                    RemoteAction.titleFor(route) ?: tvSettingsPages.getValue(page),
                    tvNotice,
                    parent,
                    ::navigate,
                )
            }
            page == "volume" && overBluetooth -> {
                NativeSettingsPage(stringResource(R.string.label_volume_controls), { navigate("remote") }) {
                    SettingsNote(stringResource(R.string.bluetooth_needs_wifi))
                }
            }
            page == "volume" && tv -> {
                DisposableEffect(id) {
                    volumeSettings.enter(row, roster.devices)
                    onDispose { if (!isChangingConfigurations) volumeSettings.leave() }
                }
                val back = { navigate("remote") }
                LaunchedEffect(volumeSettings.saved) {
                    volumeSettings.saved?.let {
                        shell.accept(it)
                        back()
                    }
                }
                VolumeSettings(volumeSettings, roster, row, back)
            }
            backupPage != null && row != null && row.smartCast && row.kind == backupPage.kind -> {
                val backup = backups.getValue(backupPage)
                LifecycleStartEffect(route, id, backupReady) {
                    backup.enter(id, backupReady, route.substringAfter('/', "").ifBlank { null })
                    onStopOrDispose { backup.leave() }
                }
                key(id) {
                    BackupScreen(
                        backup, roster.label(row),
                        save = { saveCopies.launch(it) },
                        load = {
                            loadCopies.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                        },
                    ) { navigate("settings") }
                }
            }
            page == "privacy" && tv -> {
                DisposableEffect(id) {
                    privacy.enter(id)
                    onDispose { if (!isChangingConfigurations) privacy.leave() }
                }
                PrivacySettingsScreen(privacy, roster.label(row), { openPhone(it) }, ::navigate)
            }
            page == "jellyfin" && tv ->
                key(route) {
                    val profile =
                        route.substringAfter("jellyfin/edit/", "").takeIf(String::isNotEmpty)
                    DisposableEffect(Unit) {
                        jellyfin.enter(profile, route == "jellyfin/pin")
                        onDispose { if (!isChangingConfigurations) jellyfin.leave() }
                    }
                    JellyfinSettingsScreen(
                        jellyfin,
                        ::navigate,
                        editingServer = profile != null,
                        saved = {
                            apps.serverSaved(it)
                            navigate("apps")
                        },
                    ) {
                        openPhone(
                            "https://github.com/Dragonswithin/lumo-remote/blob/main/docs/jellyfin-tv-helper.md"
                        )
                    }
                }
            page == "monitor" && !samsungTv -> {
                val origin = pageOrigin(route)
                // Holding Home opens the Home choice for the selected TV. Other entries show background controls.
                val editHome = tv && route == RemoteAction.HOME.route
                DisposableEffect(inForeground, id, editHome) {
                    if (inForeground) monitor.enter(id, editHome)
                    onDispose { if (!isChangingConfigurations) monitor.leave() }
                }
                MonitorSettingsScreen(
                    monitor,
                    lanAllowed,
                    ::askForNotifications,
                    {
                        startActivity(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        )
                    },
                    ::navigate,
                    origin,
                    editHome,
                )
            }
            page == "picture" && tv -> {
                LaunchedEffect(id, inForeground) { if (inForeground) picture.enter(id) }
                positions.SaveableStateProvider("picture") {
                    PictureScreen(picture, roster.label(row), ::navigate)
                }
            }
            row != null && row.smartCast && WifiDevice.entries.any { it.kind == row.kind && it.ownsMenu(page) } -> {
                LaunchedEffect(route, id, inForeground) {
                    if (inForeground) menu.enter(id, row.kind, route)
                }
                positions.SaveableStateProvider("menu") {
                    MenuSettingsScreen(menu, roster.label(row), ::leaveMenu, row, shell::updateTerms) {
                        openPhone(GOOGLE_POLICY_URL)
                    }
                }
            }
            page == "groups" && roster.groupAvailable -> DeviceGroupsScreen(roster, shell) { navigate("remote") }
            page == "groups" -> LaunchedEffect(Unit) { navigate("remote") }
            page == "power" && row != null -> {
                val origin = pageOrigin(route)
                val label = if (origin == "settings") R.string.label_settings else R.string.label_remote
                PowerScreen(roster, row, shell, stringResource(label)) { navigate(origin) }
            }
            page == "appearance" ->
                AppearanceScreen(
                    roster,
                    shell,
                    lightSensorAvailable,
                    { level, preview -> dimmer?.show(level, preview) },
                ) { navigate("settings") }
            page == "settings" || backupPage != null ->
                SettingsDirectory(
                    roster,
                    shell,
                    tvNotice,
                    {
                        if (tv) {
                            if (Build.VERSION.SDK_INT >= BLUETOOTH_MIN_API) BluetoothControlRow(
                                connection, id, bluetooth::change, bluetoothAllowed, ::updateBluetoothAccess,
                                optional = row?.hasAddress != false,
                            ) else BluetoothVersionNote(bluetooth, id)
                        }
                    },
                    ::navigate,
                ) { picker.SoundPreference() }
            else ->
                DeviceRemoteScreen(roster, remote, pins, samsung, shell, ::navigate, web, website, controlVolume) {
                    remoteTop = it
                }
        }
    }

    companion object {
        private val menuPages =
            setOf("tv-menu", "bar-menu", "audio", "bar-tuning", "tv-tuning")
        private val tvSettingsPages =
            mapOf(
                "picture" to R.string.label_picture,
                "privacy" to R.string.label_tv_privacy,
                "tv-menu" to R.string.label_more_tv_settings,
                "audio" to R.string.label_audio,
                "tv-tuning" to R.string.label_tv_tuning,
            )
        private val devicePages =
            tvSettingsPages.keys + setOf("remote", "bar-menu", "bar-tuning", "volume")
        private val setupPages = setOf("welcome", "tv-setup", "setup")
    }

    /** A page opened by holding a key or from a launcher shortcut returns to the remote, others to Settings. */
    private fun pageOrigin(route: String) =
        route.substringAfter('/', "remote").takeIf { it == "settings" } ?: "remote"
}
