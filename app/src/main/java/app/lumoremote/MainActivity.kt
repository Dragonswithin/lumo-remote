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
                if (MonitorPreferences(applicationContext).read().background)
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
            Toast.makeText(this, "Install a browser to open this link.", Toast.LENGTH_SHORT)
                .show()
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
            NativeSettingsPage(
                "Lumo Remote",
                false,
                {},
                showBack = false,
                showTabs = false,
            ) {
                Text(shell.message.ifEmpty { "Loading remotes…" })
                if (shell.message.isNotEmpty()) Button(onClick = ::load) { Text("Try again") }
            }
            return
        }
        val row = roster.devices.find { it.id == roster.selected }
        val id = roster.selected.orEmpty()
        val tv = row?.kind == "tv"
        val page = route.substringBefore('/')
        BackHandler(enabled = page != "remote" && page !in setupPages) {
            navigate(if (page in listOf("settings", "apps")) "remote" else "settings")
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
                AppsScreen(apps, ::navigate, ::openPhone)
            }
            page == "privacy" && tv -> {
                DisposableEffect(id) {
                    privacy.enter(id)
                    onDispose { privacy.leave() }
                }
                PrivacySettingsScreen(privacy, ::navigate)
            }
            page == "jellyfin" -> {
                DisposableEffect(Unit) {
                    jellyfin.enter()
                    onDispose { jellyfin.leave() }
                }
                JellyfinSettingsScreen(jellyfin, tv, ::navigate) {
                    openPhone("https://github.com/Dragonswithin/lumo-remote/blob/main/docs/jellyfin-tv-helper.md")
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
                DisposableEffect(page, id, inForeground) {
                    if (inForeground && page == "audio") remote.enter(id, row.kind)
                    onDispose { if (page == "audio") remote.leave() }
                }
                MenuSettingsScreen(menu, remote, ::navigate)
            }
            page == "settings" -> {
                var off by remember(id) { mutableStateOf(false) }
                DisposableEffect(id, inForeground) {
                    var active = true
                    if (tv && inForeground)
                        RemoteWorker.READ.executor.execute {
                            val standby =
                                runCatching {
                                        RemoteBackend.get(applicationContext)
                                            .device(id, "tv")
                                            .power() == "off"
                                    }
                                    .getOrDefault(false)
                            runOnUiThread { if (active) off = standby }
                        }
                    onDispose { active = false }
                }
                NativeSettingsPage("Settings", tv, ::navigate, showBack = false) {
                    if (off)
                        Text(
                            "The TV is off. Turn it on from the Remote tab to change its settings."
                        )
                    for ((path, name) in
                        listOf(
                            "picture" to "Picture",
                            "audio" to "Audio",
                            "privacy" to "Privacy",
                            "tv-menu" to "TV settings",
                            "bar-menu" to "Soundbar settings",
                            "monitor" to "Background controls",
                            "jellyfin" to "Jellyfin playback",
                            "welcome" to "Paired devices",
                        )) {
                        if (
                            (path in listOf("picture", "privacy", "tv-menu") && !tv) ||
                                (path == "bar-menu" && row?.kind != "soundbar") ||
                                (path == "audio" && row == null)
                        )
                            continue
                        OutlinedButton(
                            onClick = { navigate(path) },
                            modifier = Modifier.fillMaxWidth(),
                            enabled =
                                !off || path !in listOf("picture", "audio", "privacy", "tv-menu"),
                        ) {
                            Text(name)
                        }
                    }
                }
            }
            else -> {
                DisposableEffect(id, inForeground) {
                    if (inForeground) remote.enter(id, row?.kind.orEmpty())
                    onDispose { remote.leave() }
                }
                DeviceRemoteScreen(roster, remote, shell, ::navigate, ::openPhone)
            }
        }
    }

    companion object {
        private val setupPages = setOf("welcome", "tv-setup", "setup")
    }
}
