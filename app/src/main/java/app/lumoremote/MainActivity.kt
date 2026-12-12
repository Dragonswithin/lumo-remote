/**
 * Hosts Compose screens, launcher shortcuts, LAN permission requests and the service lifecycle.
 * Device and preference I/O runs on workers. The activity saves the open page and permission
 * request history. It reports browser launch failures on screen.
 */
package app.lumoremote

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.StrictMode
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private val shell by lazy { ViewModelProvider(this)[RemoteShellModel::class.java] }
    private val remote by lazy { ViewModelProvider(this)[DeviceRemoteModel::class.java] }
    private val setup by lazy { ViewModelProvider(this)[SetupModel::class.java] }
    private val privacy by lazy { ViewModelProvider(this)[PrivacySettingsModel::class.java] }
    private val monitor by lazy { ViewModelProvider(this)[MonitorSettingsModel::class.java] }
    private val jellyfin by lazy { ViewModelProvider(this)[JellyfinSettingsModel::class.java] }
    private val apps by lazy { ViewModelProvider(this)[AppsModel::class.java] }
    private val menu by lazy { ViewModelProvider(this)[MenuSettingsModel::class.java] }
    private val picture by lazy { ViewModelProvider(this)[PictureScreenModel::class.java] }
    private val platformWorker = Executors.newSingleThreadExecutor()
    private var route by mutableStateOf("remote")
    private var inForeground by mutableStateOf(false)
    private var ready by mutableStateOf(false)
    private var appsShortcut = false
    private var lanAllowed by mutableStateOf(false)
    private val requestLan =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            lanAllowed = localAccess()
            if (it && inForeground) RemoteMonitor.attach(this)
        }
    private val requestNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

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
        route = savedInstanceState?.getString("route") ?: "remote"
        handleShortcut(intent)
        setContent {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                Screens()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShortcut(intent)
        load()
    }

    private fun handleShortcut(intent: Intent) {
        when (intent.action?.removePrefix("app.lumoremote.shortcut.")) {
            "apps" -> {
                appsShortcut = true
                route = "apps"
            }
            "devices" -> route = "welcome"
        }
        intent.action = Intent.ACTION_MAIN
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("route", route)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        inForeground = true
        lanAllowed = localAccess()
        load()
        if (lanAllowed) {
            RemoteMonitor.attach(this)
            MonitorPreferences.worker.execute {
                if (MonitorPreferences(applicationContext).backgroundEnabled())
                    runOnUiThread {
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
                            startForegroundService(Intent(this, MonitorService::class.java))
                    }
            }
        }
    }

    private fun load() {
        val pickTv = appsShortcut
        shell.resume(pickTv) {
            appsShortcut = false
            val roster = shell.roster ?: return@resume
            if (!roster.complete && route !in setupPages) route = "welcome"
            if (
                route == "apps" &&
                    roster.devices.none { it.kind == "tv" && it.id == roster.selected }
            )
                route = "remote"
            ready = true
        }
    }

    override fun onStop() {
        inForeground = false
        shell.leave()
        remote.leave()
        RemoteMonitor.detach(this)
        super.onStop()
    }

    override fun onDestroy() {
        platformWorker.shutdownNow()
        super.onDestroy()
    }

    private fun localAccess() =
        Build.VERSION.SDK_INT < 37 ||
            checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK) ==
                PackageManager.PERMISSION_GRANTED

    private fun askForLan() {
        if (Build.VERSION.SDK_INT < 37 || localAccess()) return
        val permission = android.Manifest.permission.ACCESS_LOCAL_NETWORK
        val rationale = shouldShowRequestPermissionRationale(permission)
        platformWorker.execute {
            val prefs = getSharedPreferences("setup", MODE_PRIVATE)
            val ask = !prefs.getBoolean("askedForNetwork", false) || rationale
            if (ask) prefs.edit { putBoolean("askedForNetwork", true) }
            runOnUiThread {
                if (!isDestroyed && inForeground) {
                    if (ask) requestLan.launch(permission)
                    else
                        startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                "package:$packageName".toUri(),
                            )
                        )
                }
            }
        }
    }

    private fun askForNotifications() {
        if (
            Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
        )
            requestNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun openPhone(address: String) {
        val uri = address.toUri()
        if (uri.scheme !in listOf("http", "https") || uri.host.isNullOrBlank()) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Install a browser to open this link.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun navigate(to: String) {
        if (route in setupPages && to !in setupPages) {
            ready = false
            route = to
            load()
        } else route = to
    }

    @Composable
    private fun Screens() {
        val roster = shell.roster
        if (!ready || roster == null) {
            NativeSettingsPage("Lumo Remote", false, {}, showBack = false, showTabs = false) {
                Text(shell.message.ifEmpty { "Loading remotes…" })
                if (shell.message.isNotEmpty()) Button(onClick = ::load) { Text("Try again") }
            }
            return
        }
        val row = roster.devices.find { it.id == roster.selected }
        val id = roster.selected.orEmpty()
        val tv = row?.kind == "tv"
        val page = route.substringBefore('/')
        val fullRemote = page == "remote" || page == "audio"
        val observePower =
            fullRemote || tv && (page == "apps" || page == "settings" || page in tvSettingsPages)
        LaunchedEffect(id, row?.kind, inForeground, fullRemote, observePower) {
            if (inForeground && observePower)
                remote.enter(id, row?.kind.orEmpty(), powerOnly = !fullRemote)
            else remote.leave()
        }
        val power = if (remote.target == id) remote.power else DevicePower.UNKNOWN
        val tvNotice = if (tv) power.tvControlsNotice else null
        BackHandler(enabled = page != "remote" && page !in setupPages) {
            navigate(
                when (page) {
                    "settings",
                    "apps" -> "remote"
                    "jellyfin" -> "apps"
                    else -> "settings"
                }
            )
        }
        when {
            page in setupPages -> {
                DisposableEffect(Unit) {
                    setup.enter(page)
                    onDispose { setup.leave() }
                }
                LaunchedEffect(setup.roster) { setup.roster?.let(shell::accept) }
                SetupScreen(
                    setup,
                    lanAllowed,
                    inForeground,
                    ::askForLan,
                    { startActivity(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)) },
                    ::navigate,
                    ::finish,
                )
            }
            page == "apps" && tv -> {
                DisposableEffect(id, inForeground) {
                    if (inForeground) apps.enter(id)
                    onDispose { apps.leave() }
                }
                AppsScreen(apps, tvNotice, ::navigate, ::openPhone)
            }
            tvNotice != null && page in tvSettingsPages -> {
                NativeSettingsPage(tvSettingsPages.getValue(page), true, ::navigate, card = true) {
                    SettingsNote(tvNotice)
                    SettingsButton("Go to Remote", { navigate("remote") })
                }
            }
            page == "privacy" && tv -> {
                DisposableEffect(id) {
                    privacy.enter(id)
                    onDispose { privacy.leave() }
                }
                PrivacySettingsScreen(privacy, ::navigate)
            }
            page == "jellyfin" && tv ->
                key(route) {
                    val profile =
                        route.substringAfter("jellyfin/edit/", "").takeIf(String::isNotEmpty)
                    DisposableEffect(Unit) {
                        jellyfin.enter(profile, route == "jellyfin/pin")
                        onDispose { jellyfin.leave() }
                    }
                    JellyfinSettingsScreen(jellyfin, ::navigate, editingServer = profile != null) {
                        openPhone(
                            "https://github.com/Dragonswithin/lumo-remote/blob/main/docs/jellyfin-tv-helper.md"
                        )
                    }
                }
            page == "monitor" -> {
                DisposableEffect(inForeground) {
                    if (inForeground) monitor.enter()
                    onDispose { monitor.leave() }
                }
                MonitorSettingsScreen(monitor, tv, ::localAccess, ::askForNotifications, ::navigate)
            }
            page == "picture" && tv -> {
                DisposableEffect(id) {
                    picture.enter(id)
                    onDispose { picture.leave() }
                }
                PictureScreen(picture, ::navigate)
            }
            page in listOf("tv-menu", "bar-menu", "bar-wifi", "audio", "bar-tuning", "tv-tuning") &&
                row != null -> {
                DisposableEffect(route, id) {
                    menu.enter(id, row.kind, route)
                    onDispose { menu.leave() }
                }
                MenuSettingsScreen(menu, remote, ::navigate)
            }
            page == "settings" -> SettingsDirectory(row?.kind, tvNotice, ::navigate)
            else -> {
                DeviceRemoteScreen(roster, remote, shell, ::navigate, ::openPhone)
            }
        }
    }

    companion object {
        private val tvSettingsPages =
            mapOf(
                "picture" to "Picture",
                "privacy" to "Privacy",
                "tv-menu" to "TV settings",
                "audio" to "Audio",
                "tv-tuning" to "TV tuning",
            )
        private val setupPages = setOf("welcome", "tv-setup", "setup")
    }
}
