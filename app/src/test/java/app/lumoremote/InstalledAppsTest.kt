/**
 * Drives the paired app list, pin and launch paths on a fake worker transport. No device, network
 * or persistent files are used. Each unexpected request fails the test immediately.
 */
package app.lumoremote

import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLHandshakeException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class InstalledAppsTest {
    private val stock = StockPrograms()
    private val calls = mutableListOf<String>()
    private val writes = mutableListOf<JSONObject>()
    private var selected = "hdmi1"
    private var quickName: String? = null
    private var foreground = JSONObject()
    private var failure: RemoteException? = null
    private var foregroundFailure: RemoteException? = null
    private var afterLaunch: (() -> Unit)? = null
    private var pendingPictures = 0
    private var sources = listOf(source("hdmi1"), source("cast"), source(HUB_INPUT))
    private val player = program(3, "lumoplayer", "Lumo Player")
    private val notes = program(3, "app.notes", "Notes")
    private val weather = program(4, "web.weather-2", "Weather")
    private var report = report(player, notes, weather)

    private fun program(space: Int, id: String, name: String) =
        json(
            "TYPE" to "T_APP_V1",
            "NAME" to name,
            "ENABLED" to true,
            "LOCKED" to false,
            "VALUE" to AppPayload(space, id, null).toWire(),
        )

    private fun report(vararg entries: JSONObject) =
        json("ITEMS" to JSONArray(entries.toList()), "URI" to "/app/list", "COMPLETE" to true)

    private fun source(id: String, type: Int = 0, name: String = id) =
        json("CNAME" to id, "INPUT_TYPE" to type, "NAME" to name, "ENABLED" to true)

    private val device = Device(
        DeviceTransport { _, method, path, body ->
            val call = "$method $path"
            calls.add(call)
            if (method == "PUT") writes.add(checkNotNull(body)) else assertNull(body)
            val data = when (call) {
                "GET ${INPUT}s" -> {
                    val ports = sources.map { it.put("SELECTED", it.string("CNAME") == selected) }
                    json("ITEMS" to JSONArray().put(json("VALUE" to JSONArray(ports))))
                }
                "GET /app/list" -> failure?.let { throw it } ?: report
                "GET /app/current" -> foregroundFailure?.let { throw it }
                    ?: json(
                        "ITEM" to json(
                            "TYPE" to "T_APP_V1",
                            "VALUE" to if (pendingPictures > 0) {
                                pendingPictures--
                                JSONObject.NULL
                            } else foreground,
                        ),
                    )
                "PUT /app/launch" -> {
                    val value = body!!.getJSONObject("VALUE")
                    selected = if (value.string("APP_ID").all(Char::isDigit)) "cast" else HUB_INPUT
                    foreground = value
                    afterLaunch?.invoke()
                    JSONObject()
                }
                "GET $INPUT" ->
                    json("ITEMS" to JSONArray().put(json("HASHVAL" to 41, "VALUE" to (quickName ?: selected))))
                "PUT $INPUT" -> {
                    assertEquals(41, body!!.getInt("HASHVAL"))
                    selected = body.getString("VALUE")
                    JSONObject()
                }
                else -> error(call)
            }
            DeviceReply(data, "")
        },
        Endpoint("tv.invalid", 7345),
    )

    private fun read(id: String = "a", probe: Boolean = true) =
        device.installedApps(id, stock, builtInApps, probe)

    private fun open(id: String) = device.openInstalled(id) { true }

    @Test
    fun onlyVisibleAppListsReadFromAnAvailableTv() {
        for (page in AppsPage.entries) {
            assertFalse(page.showsInstalledApps(loaded = false, tvReady = true))
            assertFalse(page.showsInstalledApps(loaded = true, tvReady = false))
        }
        assertEquals(
            setOf(AppsPage.SHORTCUTS, AppsPage.ADD, AppsPage.INSTALLED),
            AppsPage.entries.filter { it.showsInstalledApps(loaded = true, tvReady = true) }.toSet(),
        )
    }

    @Test
    fun shortcutsFollowsInstallationWithoutMovingOrRenamingSavedButtons() {
        val saved = listOf(PinnedShortcut("lumo:app.notes", "Things"), PinnedShortcut("website", "Notes"))
        val shown = saved.map { it.app }.toSet()
        fun names() = read().belowSaved(shown).programs.map { it.name }

        assertEquals(listOf("Lumo Player", "Weather"), names())
        report = report(notes, program(3, "app.clock", "Things"))
        assertEquals(listOf("Things"), names())
        report = report(player, notes)
        assertEquals(listOf("Lumo Player"), names())
        assertEquals(listOf("Things", "Notes"), saved.map { it.label })
        assertTrue(writes.isEmpty())
    }

    @Test
    fun aSavedProgramExplainsAConfirmedProblemButKeepsItsPin() {
        val id = "lumo:lumoplayer"
        assertNull(read().pinProblem(id))
        player.put("LOCKED", true)
        assertEquals(R.string.installed_app_locked, read().pinProblem(id)?.id)
        player.put("ENABLED", false)
        assertEquals(R.string.installed_app_disabled, read().pinProblem(id)?.id)
        report = report(notes)
        assertEquals(R.string.installed_app_missing, read().pinProblem(id)?.id)
        assertNull(read().pinProblem("website"))
        report.put("COMPLETE", false)
        assertEquals(R.string.app_list_partial, read().pinProblem(id)?.id)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun stockShortcutsKeepRealInputsAndSeenProgramsSeparate() {
        onStock()
        sources.single { it.string("CNAME") == "music" }.put("CUSTOM_NAME", "Netflix")
        selected = "cast"
        foreground = AppPayload(3, "1", null).toWire()
        val rows = read()
        assertEquals(listOf("34"), rows.belowSaved(setOf("input:music")).seen.map { it.id })
        assertTrue(rows.belowSaved(setOf("34")).seen.isEmpty())
        assertEquals("Netflix", rows.belowSaved(setOf("34")).programs.first().name)
        assertEquals(R.string.installed_app_disabled, rows.pinProblem("input:player")?.id)
        assertNull(rows.pinProblem("stock:3/901"))
        assertTrue(writes.isEmpty())
    }

    @Test
    fun addShortcutNamesPlayerBeforeOpeningTheFullListAndFollowsChanges() {
        assertEquals("Lumo Player · Notes · Weather", read().preview())
        notes.put("ENABLED", false)
        weather.put("LOCKED", true)
        report = report(player, notes, weather, program(3, "app.score", "Score"))
        val list = read()
        assertEquals("Lumo Player · Score", list.preview())
        assertEquals(4, list.programs.size)
        report = report(notes, weather)
        assertNull(read().preview())
        report = report()
        assertNull(read().preview())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun knownLumoWithoutHubNeverFallsBackToStockAppsOrSuggestions() {
        onStock()
        selected = "cast"
        foreground = AppPayload(3, "1", null).toWire()
        assertTrue(read().seen.isNotEmpty())
        val missing = device.installedApps("a", stock, builtInApps, checkList = false, knownLumo = true)
        assertTrue(missing.lumo)
        assertFalse(missing.complete)
        assertTrue(missing.seen.isEmpty() && missing.offered.isEmpty())
        assertTrue(missing.suggestions(listOf(ListedApp("34", "Netflix", 0, true))).isEmpty())
        assertNull(missing.preview())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun pinReadsUseOneRequestAndOnlyOfferExplicitUnlockedRowsEvenOnPartialReplies() {
        report = report(player.put("LOCKED", true), notes.put("ENABLED", false), weather).put("COMPLETE", false)
        val list = device.lumoPrograms()
        assertEquals(listOf("GET /app/list"), calls)
        assertEquals(listOf("lumo:web.weather-2"), list.offered.map { it.id })
        assertNull(list.pinProblem("lumo:web.weather-2"))
        assertEquals(R.string.installed_app_locked, list.pinProblem("lumo:lumoplayer")?.id)
        assertEquals(R.string.installed_app_disabled, list.pinProblem("lumo:app.notes")?.id)
        assertEquals(R.string.app_list_partial, list.pinProblem("lumo:app.other")?.id)
        failure = RemoteException("Unavailable", "URI_NOT_FOUND")
        assertTrue(device.lumoPrograms().offered.isEmpty())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun thePreviewNeverFillsGapsWithStockSuggestionsOrOldForegroundReports() {
        onStock()
        assertEquals("Music · Player", read().preview())
        selected = "cast"
        foreground = AppPayload(3, "1", null).toWire()
        assertEquals("Netflix · Music · Player", read().preview())
        selected = "hdmi1"
        val later = read()
        assertEquals("Netflix", later.seen.single().name)
        assertEquals("Music · Player", later.preview())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun aBusyTvRecoversWithoutPinningOrOpeningAnything() {
        val interval = PollInterval(10_000)
        failure = RemoteException("Wait", "BUSY")
        val busy = assertThrows(RemoteException::class.java) { read() }
        assertEquals(20_000L, interval.nextAppRead(busy))
        assertEquals(30_000L, interval.nextAppRead(busy))
        failure = null
        assertEquals("lumo:lumoplayer", read().programs.first().id)
        assertEquals(10_000L, interval.nextAppRead())
        assertEquals(20_000L, interval.nextAppRead(busy))
        assertTrue(writes.isEmpty())
    }

    @Test
    fun retryOnlyWhenTheDeviceOrNetworkMayRecover() {
        val interval = PollInterval(10_000)
        for (error in listOf(
            SocketTimeoutException(), SocketException(), EOFException(), UnknownHostException(),
            ConnectionProblem(Guidance(R.string.issue_connect_lan)),
        )) {
            interval.reset()
            assertEquals(20_000L, interval.nextAppRead(error))
        }
        report.remove("COMPLETE")
        val malformed = assertThrows(IllegalStateException::class.java) { read() }
        for (error in listOf(
            malformed, CancellationException(), SecurityException(), SSLHandshakeException("Untrusted"),
            UnreadableRemotes(), ConnectionProblem(Guidance(R.string.issue_join_setup_wifi)),
            RemoteException("Pair", "REQUIRES_PAIRING"), RemoteException("Denied", "BLOCKED"),
            RemoteException("Unknown"),
        )) {
            assertNull(interval.nextAppRead(error))
        }
        assertTrue(writes.isEmpty())
    }

    @Test
    fun coldListIncludesEveryKindAndRemovalsWithoutCatalogOrCurrentApp() {
        notes.put("LOCKED", true)
        weather.put("ENABLED", false)
        val list = read()
        assertEquals(listOf("GET ${INPUT}s", "GET /app/list"), calls)
        assertTrue(list.lumo && list.complete)
        assertEquals(listOf("lumo:lumoplayer", "lumo:app.notes", "lumo:web.weather-2"), list.programs.map { it.id })
        assertTrue(list.programs.first().available)
        assertTrue(list.programs[1].locked && !list.programs[1].available)
        assertFalse(list.programs[2].available)
        assertNull(list.active)
        val netflix = ListedApp("34", "Netflix", 0, true)
        assertTrue(list.suggestions(listOf(netflix)).isEmpty())
        report = report(notes).put("COMPLETE", false)
        val partial = read()
        assertFalse(partial.complete)
        assertEquals("Notes", partial.programs.single().name)
        assertTrue(partial.suggestions(listOf(netflix)).isEmpty())
        report = report()
        assertTrue(read().programs.isEmpty())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun numericWebTitlesDoNotHidePlayerOrOtherApps() {
        val title = "Étage Ⅳ (m²) + ½"
        val longTitle = "𝟙".repeat(32)
        report = report(player, program(4, "web.tiles", title), program(4, "web.clock", longTitle))
        val list = read()
        assertEquals(listOf("Lumo Player", title, longTitle), list.programs.map { it.name })
        assertEquals("𝟙".repeat(30), list.programs.last().pinLabel)
        assertTrue(open("lumo:lumoplayer"))
        assertTrue(open("lumo:web.tiles"))
    }

    @Test
    fun aTvWithManyStreamingAppsStillListsAndOpensThem() {
        for (count in listOf(80, 220)) {
            report = report(player, *Array(count) { program(4, "web.a$it", "Service $it") })
            val list = read()
            assertEquals(count + 1, list.offered.size)
            assertTrue(list.complete)
        }
        assertTrue(open("lumo:web.a79"))
    }

    @Test
    fun privateAndMalformedReportsAreNeverReplayed() {
        val bad = listOf(
            report(player, player),
            report(*Array(222) { program(3, "app.n$it", "N") }),
            report(program(3, HUB_INPUT, "Home")),
            report(program(4, "web.screen", "Browser")),
            report(program(3, "web.notes", "Wrong type")),
            report(program(4, "lumoplayer", "Lumo Player")),
            report(program(3, "lumoplayer", "Other app")),
            report(program(3, "app.a", "a\nsecret")),
            report(program(4, "web.work", "https://tv.invalid")),
            report(program(4, "web.work", "Ⅳ".repeat(33))),
            report(program(4, "web.work", "Work\u202e")),
            report(program(4, "web.work", "Work!")),
            report(program(4, "web.work", "Work").put("ENABLED", "TRUE")),
            report(program(3, "app.a", "A").put("LOCKED", JSONObject.NULL)),
            report(program(3, "app.a", "A").put("TYPE", "other")),
            report().put("COMPLETE", "true"),
            report(player.copyJson().apply { getJSONObject("VALUE").remove("MESSAGE") }),
            report(player.copyJson().apply { getJSONObject("VALUE").put("MESSAGE", "private") }),
        )
        for (invalid in bad) {
            report = invalid
            assertThrows(IllegalStateException::class.java) { read() }
        }
        assertTrue(writes.isEmpty())
    }

    @Test
    fun aSavedButtonWorksBeforeTheFirstReportAndSendsNoListRequestOfItsOwn() {
        val id = "lumo:lumoplayer"
        assertNull(AppListUse.BUTTONS.problem(null, id, failed = false))
        assertEquals(R.string.label_loading_apps, AppListUse.DIRECTORY.problem(null, id, failed = false)?.id)
        failure = RemoteException("List is busy", "BUSY")
        assertTrue(device.openInstalled(id, savedLumoButton = true) { true })
        assertEquals(listOf("PUT /app/launch", "GET ${INPUT}s", "GET /app/current"), calls)
        val app = writes.single().getJSONObject("VALUE")
        assertEquals("lumoplayer", app.getString("APP_ID"))
        assertSame(JSONObject.NULL, app.get("MESSAGE"))
    }

    @Test
    fun failedReadsKeepSavedProgramsUsableAndPreserveConfirmedRestrictionsOnlyForThisVisit() {
        val id = "lumo:web.weather-2"
        val buttons = AppListUse.BUTTONS
        val good = device.lumoPrograms()
        failure = RemoteException("No list", "BUSY")
        val missed = runCatching { device.lumoPrograms() }.getOrNull()
        assertNull(missed)
        assertNull(buttons.problem(missed, id, failed = true))
        val retained = buttons.update(good, missed)
        assertSame(good, retained)
        assertNull(buttons.problem(retained, id, failed = true))
        assertTrue(device.openInstalled(id, savedLumoButton = true) { true })
        assertEquals(1, writes.size)
        assertNull(AppListUse.DIRECTORY.update(good, missed))
        assertThrows(RemoteException::class.java) { open(id) }
        failure = null
        weather.put("LOCKED", true)
        val locked = buttons.update(good, device.lumoPrograms())
        assertEquals(R.string.installed_app_locked, buttons.problem(buttons.update(locked, null), id, true)?.id)
        assertNull(buttons.problem(buttons.update(null, null), id, true))
        assertEquals(1, writes.size)
    }

    @Test
    fun aPartialReplyCannotDisableAnUnknownButtonOrClearAnEarlierLock() {
        val id = "lumo:app.notes"
        val buttons = AppListUse.BUTTONS
        val directory = AppListUse.DIRECTORY
        notes.put("LOCKED", true)
        val locked = device.lumoPrograms()
        report = report(player).put("COMPLETE", false)
        val partial = device.lumoPrograms()
        assertNull(buttons.problem(partial, id, false))
        assertEquals(R.string.app_list_partial, directory.problem(partial, id, false)?.id)
        val kept = buttons.update(locked, partial)
        assertEquals(R.string.installed_app_locked, buttons.problem(kept, id, false)?.id)
        report = report(notes.put("LOCKED", false)).put("COMPLETE", false)
        assertNull(buttons.problem(buttons.update(kept, device.lumoPrograms()), id, false))
        report = report(notes.put("ENABLED", false))
        assertEquals(R.string.installed_app_disabled, buttons.problem(device.lumoPrograms(), id, false)?.id)
        report = report()
        assertEquals(R.string.installed_app_missing, buttons.problem(device.lumoPrograms(), id, false)?.id)
    }

    @Test
    fun buttonRefreshesWaitOneMinuteEvenWhenAReportFailsAndPickersKeepTheirCadence() {
        val interval = PollInterval(10_000)
        assertEquals(60_000L, AppListUse.BUTTONS.delay(interval))
        assertEquals(60_000L, AppListUse.BUTTONS.delay(interval, SocketTimeoutException()))
        assertEquals(10_000L, AppListUse.DIRECTORY.delay(interval))
        assertEquals(20_000L, AppListUse.DIRECTORY.delay(interval, SocketTimeoutException()))
    }

    @Test
    fun aSavedButtonStillChecksSelectionAndForwardsTheSingleRefusal() {
        val id = "lumo:lumoplayer"
        assertThrows(IllegalArgumentException::class.java) {
            device.openInstalled(id, savedLumoButton = true) { false }
        }
        assertTrue(calls.isEmpty())
        val refused = RemoteException("Unavailable", "BLOCKED")
        afterLaunch = { throw refused }
        assertSame(refused, assertThrows(SavedLaunchRefused::class.java) {
            device.openInstalled(id, savedLumoButton = true) { true }
        }.reply)
        assertEquals(listOf("PUT /app/launch"), calls)
    }

    @Test
    fun aFailedConfirmationIsNotALaunchRefusal() {
        val failure = RemoteException("No confirmation", "BUSY")
        foregroundFailure = failure
        assertSame(failure, assertThrows(RemoteException::class.java) {
            device.openInstalled("lumo:lumoplayer", savedLumoButton = true) { true }
        })
        assertEquals(1, writes.size)
    }

    @Test
    fun threeTypesLaunchWithNullMessagesAndConfirmOnTheHub() {
        for (entry in read().programs) {
            assertTrue(open(entry.id))
            val body = writes.last()
            val payload = body.getJSONObject("VALUE")
            val id = entry.id.substringAfter(':')
            assertEquals(1, body.length())
            assertEquals(3, payload.length())
            assertEquals(id, payload.getString("APP_ID"))
            assertEquals(if (id.startsWith("web.")) 4 else 3, payload.getInt("NAME_SPACE"))
            assertSame(JSONObject.NULL, payload.get("MESSAGE"))
            assertEquals(entry.id, read().active)
        }
        assertEquals(3, writes.size)
    }

    @Test
    fun aWebPictureCanArriveAfterBusyWithoutLaunchingTwice() {
        afterLaunch = {
            pendingPictures = 1
            throw RemoteException("Still opening", "BUSY")
        }
        assertTrue(open("lumo:web.weather-2"))
        assertEquals(1, writes.size)
        assertEquals(
            listOf("GET /app/list", "PUT /app/launch", "GET ${INPUT}s", "GET /app/current",
                "GET /app/current", "GET ${INPUT}s"),
            calls,
        )
    }

    @Test
    fun aBusyWebLaunchCannotAcceptADifferentAppOrInput() {
        val busy = RemoteException("Busy", "BUSY")
        afterLaunch = {
            foreground = AppPayload(4, "web.other", null).toWire()
            throw busy
        }
        assertSame(busy, assertThrows(RemoteException::class.java) { open("lumo:web.weather-2") })
        afterLaunch = {
            selected = "hdmi1"
            throw busy
        }
        assertSame(busy, assertThrows(RemoteException::class.java) { open("lumo:web.weather-2") })
        assertEquals(1, calls.count { it == "GET /app/current" })
        assertEquals(2, writes.size)
    }

    @Test
    fun blockedWebAndBusyNativeLaunchesNeverEnterTheWait() {
        for ((id, result) in listOf("web.weather-2" to "BLOCKED", "lumoplayer" to "BUSY")) {
            val failure = RemoteException("Refused", result)
            afterLaunch = { throw failure }
            assertSame(failure, assertThrows(RemoteException::class.java) { open("lumo:$id") })
        }
        assertEquals(listOf("GET /app/list", "PUT /app/launch").let { it + it }, calls)
    }

    @Test
    fun aWebWaitStopsWhenTheSelectionOrPairingChanges() {
        val busy = RemoteException("Busy", "BUSY")
        afterLaunch = { throw busy }
        assertThrows(CancellationException::class.java) {
            device.openInstalled("lumo:web.weather-2") { writes.isEmpty() }
        }
        assertEquals(listOf("GET /app/list", "PUT /app/launch"), calls)
        val denied = RemoteException("Pair again", "REQUIRES_PAIRING")
        foregroundFailure = denied
        assertSame(denied, assertThrows(RemoteException::class.java) { open("lumo:web.weather-2") })
        assertEquals(2, writes.size)
        assertEquals(1, calls.count { it == "GET /app/current" })
    }

    @Test
    fun aLockRemovalOrChangedSelectionStopsALaunchFromThePicker() {
        val id = read().programs.first().id
        player.put("LOCKED", true)
        assertThrows(IllegalStateException::class.java) { open(id) }
        player.put("LOCKED", false).put("ENABLED", false)
        assertThrows(IllegalStateException::class.java) { open(id) }
        player.put("ENABLED", true)
        assertThrows(IllegalArgumentException::class.java) { device.openInstalled(id) { false } }
        report = report()
        assertThrows(IllegalStateException::class.java) { open(id) }
        assertTrue(writes.isEmpty())
    }

    @Test
    fun aPartialListCannotConfirmRemovalOrAuthorizeAnUnlistedPin() {
        val pin = "lumo:lumoplayer"
        fun reason() = assertThrows(IllegalStateException::class.java) { open(pin) }.userMessage().id

        report = report(notes).put("COMPLETE", false)
        assertEquals(R.string.app_list_partial, reason())
        failure = RemoteException("List unavailable", "FAILURE")
        assertEquals(R.string.app_list_partial, reason())
        failure = null
        report = report(notes)
        assertEquals(R.string.installed_app_missing, reason())
        report = report(player.put("LOCKED", true)).put("COMPLETE", false)
        assertEquals(R.string.installed_app_locked, reason())
        assertEquals(List(4) { "GET /app/list" }, calls)
        assertTrue(writes.isEmpty())

        player.put("LOCKED", false)
        assertTrue(open(pin))
        assertEquals(1, writes.size)
    }

    private fun onStock() {
        sources = listOf(
            source("hdmi1"), source("cecbox", 2), source("cast", 1),
            source("music", 1, "Music"), source("hidden", 1).put("VISIBLE", false),
            source("player", 1, "Player").put("ENABLED", false),
        )
        failure = RemoteException("Unavailable", "URI_NOT_FOUND")
    }

    @Test
    fun stockOnlyOffersRealAppInputsAndRechecksVisibility() {
        onStock()
        val rows = read()
        assertFalse(rows.lumo)
        assertEquals(listOf("input:music", "input:player"), rows.programs.map { it.id })
        assertFalse(rows.programs.last().available)
        assertFalse("GET /app/current" in calls)
        assertTrue(open("input:music"))
        assertEquals("input:music", read(probe = false).active)
        assertEquals("music", writes.single().getString("VALUE"))
        for (id in listOf("input:player", "input:hidden", "input:hdmi1", "input:cecbox", "input:cast"))
            assertThrows(IllegalStateException::class.java) { open(id) }
        sources = listOf(source("music", 0))
        assertThrows(IllegalStateException::class.java) { open("input:music") }
        assertEquals(1, writes.size)
    }

    @Test
    fun stockReportsVisibleTvOnlyAppsWithoutOfferingAnInputSwitch() {
        onStock()
        sources += listOf(source("watchfree", 1, "WatchFree+"), source("AirPlay", 1))
        selected = "watchfree"
        val list = read()
        assertEquals("input:watchfree", list.active)
        assertEquals(listOf("WatchFree+", "AirPlay"), list.programs.filter { it.tvOnly }.map { it.name })
        for (app in list.programs.filter { it.tvOnly }) {
            assertFalse(app.available)
            assertThrows(IllegalStateException::class.java) { open(app.id) }
        }
        sources = listOf(source("AirPlay", 1).put("VISIBLE", false), source("watchfree", 2))
        assertTrue(read(probe = false).programs.isEmpty())
        assertTrue(writes.isEmpty())
        assertFalse("GET /app/current" in calls)
    }

    @Test
    fun stockAppInputsStillAppearWhenASetCannotNameTheCurrentApp() {
        onStock()
        selected = "cast"
        for (result in listOf("URI_NOT_FOUND", "NOT_SUPPORTED", "INVALID_PARAMETER", "FAILURE")) {
            foregroundFailure = RemoteException("No foreground entry", result)
            val rows = read()
            assertFalse(rows.lumo || rows.complete)
            assertEquals(listOf("input:music", "input:player"), rows.programs.map { it.id })
            assertTrue(rows.seen.isEmpty())
            assertNull(rows.active)
        }
        for (result in listOf("REQUIRES_PAIRING", "AUTH_TOKEN_INVALID", "BLOCKED", "BUSY")) {
            foregroundFailure = RemoteException("Unavailable", result)
            assertEquals(result, assertThrows(RemoteException::class.java) { read() }.result)
        }
        assertTrue(writes.isEmpty())
    }

    @Test
    fun anAppOpeningAfterHdmiUsesSelectedEvenWhileTheQuickNameIsStale() {
        onStock()
        val hdmi = device.currentInputs(null)
        quickName = "hdmi1"
        selected = "cast"
        foreground = AppPayload(3, "1", null).toWire()
        calls.clear()

        val running = device.currentInputs(hdmi)
        val shown = device.visibleApp(running)
        assertEquals("34", stock.directory("a", running, shown, builtInApps).active)
        assertEquals(listOf("GET ${INPUT}s", "GET /app/current"), calls)
        assertSame(running, device.currentInputs(running))

        // A later return to HDMI must not attribute a stale app report to this input.
        selected = "hdmi1"
        quickName = "cast"
        foreground = AppPayload(3, "901", null).toWire()
        calls.clear()
        val restored = device.currentInputs(running)
        val result = stock.directory("a", restored, device.visibleApp(restored), builtInApps)
        assertEquals(hdmi, restored)
        assertEquals(listOf("GET ${INPUT}s"), calls)
        assertNull(result.active)
        assertEquals(listOf("34"), result.seen.map { it.id })
        assertTrue(writes.isEmpty())
    }

    @Test
    fun aHubKeepsTheShortReadEvenWithAnAppTypeCastInput() {
        sources = listOf(source("hdmi1"), source("cast", 1), source(HUB_INPUT, 1))
        val cached = device.currentInputs(null)
        calls.clear()
        assertSame(cached, device.currentInputs(cached))
        assertEquals(listOf("GET $INPUT"), calls)
    }

    @Test
    fun stockOnlyRemembersNativeProgramsSeenOnThisPairing() {
        onStock()
        foreground = AppPayload(3, "1", null).toWire()
        assertTrue(read().seen.isEmpty())
        selected = "cast"
        val list = read()
        assertEquals("34", list.active)
        assertEquals("Netflix", list.seen.single().name)
        val netflix = ListedApp("34", "Netflix", 0, true)
        val youtube = ListedApp("44", "YouTube", 0, true)
        assertEquals(listOf(youtube), list.suggestions(listOf(netflix, youtube, ListedApp("76", "Web", 0))))
        foreground = AppPayload(4, "17", "https://tv.invalid/").toWire()
        assertEquals(list.seen, read().seen)
        selected = "hdmi1"
        assertNull(read().active)
        assertTrue(read("b").seen.isEmpty())
        assertEquals(list.seen, read().seen)
        stock.forget("a")
        assertTrue(read().seen.isEmpty())
    }

    @Test
    fun stockShowsAKnownStreamingServiceOnlyAsSeenAndUsesItsCatalogButton() {
        onStock()
        foreground = AppPayload(2, "75", "unused").toWire()
        assertTrue(read().seen.isEmpty())
        selected = "cast"
        val service = InstalledApp("76", "Disney+")
        for (space in listOf(2, 4)) {
            foreground = AppPayload(space, "75", "ignored").toWire()
            val list = read()
            assertEquals(service.id, list.active)
            assertEquals(listOf(service), list.seen)
            assertFalse(list.complete || list.lumo || service in list.programs)
            assertTrue(list.belowSaved(setOf(service.id)).seen.isEmpty())
        }
        assertEquals(listOf("2/75"), stock.keys("a"))
        assertFalse(isTvAppId("stock:2/75"))
        selected = "hdmi1"
        val previous = read()
        assertEquals(listOf(service), previous.seen)
        assertNull(previous.active)
        assertTrue(read("b").seen.isEmpty())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun stockServicesNeverUseAnArbitrarySiteOrChangedLaunchTarget() {
        onStock()
        selected = "cast"
        for (app in listOf(
            AppPayload(4, "1", null),
            AppPayload(4, "17", "https://tv.invalid/"),
            AppPayload(2, "900001", null),
            AppPayload(0, "75", null),
        )) {
            foreground = app.toWire()
            assertTrue(read().seen.isEmpty())
        }
        assertTrue(stock.keys("a").isEmpty())
        // A regular screen status poll can recognize a service before the list opens.
        stock.observe("a", AppPayload(4, "75", "ignored").toWire())
        selected = "hdmi1"
        val changed = builtInApps + ("76" to CatalogApp("Another", AppPayload(2, "75", "other")))
        assertTrue(device.installedApps("a", stock, changed).seen.isEmpty())
        assertEquals("76", read().seen.single().id)
        stock.forget("a")
        assertTrue(read().seen.isEmpty())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun aRenamedAppInputCannotHideTheActualSmartCastProgram() {
        onStock()
        sources.single { it.string("CNAME") == "music" }.put("CUSTOM_NAME", "Netflix")
        val netflix = ListedApp("34", "Netflix", 0, true)
        assertEquals(listOf(netflix), read().suggestions(listOf(netflix)))

        selected = "cast"
        foreground = AppPayload(3, "1", null).toWire()
        val rows = read()
        assertEquals("34", rows.active)
        assertEquals("34", rows.seen.single().id)
        assertEquals("input:music", rows.programs.single { it.name == "Netflix" }.id)
        assertTrue(rows.suggestions(listOf(netflix)).isEmpty())

        selected = "music"
        val selectedInput = read()
        assertEquals("input:music", selectedInput.active)
        assertEquals(rows.seen, selectedInput.seen)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun unknownStockNumericAppsDoNotReplayMessages() {
        onStock()
        selected = "cast"
        foreground = AppPayload(3, "901", "private").toWire()
        val list = read()
        assertEquals("stock:3/901", list.active)
        assertTrue(open(list.seen.single().id))
        assertSame(JSONObject.NULL, writes.single().getJSONObject("VALUE").get("MESSAGE"))
        assertTrue(TvState(device.inputs(), null, "", null, "3/901").shortcut == list.active)
        for (bad in listOf("stock:4/17", "lumo:web.screen", "input:../bad", "lumo:lumohub", "3/1"))
            assertFalse(isTvAppId(bad))
    }

    @Test
    fun buttonsSurviveReorderingAndNeverBecomeWebsites() {
        val item = read().programs.first()
        val state = json("selected" to "a", "devices" to JSONArray().put(json("kind" to "tv", "id" to "a")))
        val draft = shortcuts(state).toggled(item.id, item.pinLabel)
        val saved = saveShortcuts(state, draft, setOf(item.id))
        assertEquals(ShortcutKind.INSTALLED, saved.kind(item.id, emptySet()))
        assertNull(saved.phoneUrl(item.id))
        val changed = saved.copy(pins = saved.pins.reversed())
        assertEquals(changed.pins, saveShortcuts(state, changed, emptySet()).pins)
        assertTrue(shortcuts(state).pins.any { it.app == item.id })
        assertEquals(30, item.copy(name = "X".repeat(32)).pinLabel.length)
    }

    @Test
    fun unsupportedFirmwareIsSeparateFromPairingAndCancellation() {
        failure = RemoteException("Older TV", "NOT_SUPPORTED")
        assertTrue(read().lumo)
        assertFalse(read().complete)
        failure = RemoteException("New pairing needed", "REQUIRES_PAIRING")
        assertThrows(RemoteException::class.java) { read() }
        calls.clear()
        val stale = device.whileActive { calls.isEmpty() }
        assertThrows(CancellationException::class.java) { stale.installedApps("a", stock, builtInApps) }
        assertEquals(listOf("GET ${INPUT}s"), calls)
    }
}
