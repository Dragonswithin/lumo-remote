/**
 * Discovers installed programs on a paired TV. All device calls block on workers. Only public
 * program identities and labels leave this reader. A pin stores its typed ID and label through
 * Shortcuts. Pickers check the list before sending. The TV checks the live installation and
 * locks for every launch, including direct taps on saved programs.
 */
package app.lumoremote

import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** Delay from completion. Only retry a lost connection or an explicit request to wait. */
internal fun PollInterval.nextAppRead(error: Throwable? = null): Long? {
    val retry = when (error) {
        null -> return next(true)
        is RemoteException -> error.result == "BUSY"
        is ConnectionProblem -> error.reason.id == R.string.issue_connect_lan
        is EOFException, is SocketException, is SocketTimeoutException, is UnknownHostException -> true
        else -> false
    }
    return if (retry) next(false) else null
}

internal const val APP_LIST_PATH = "/app/list"
private const val LUMO = "lumo:"
private const val INPUT_APP = "input:"
private const val STOCK = "stock:"
// One Player, twelve Hub packages, eight Web apps and 200 streaming apps. The TV sends no more.
private const val MOST_LUMO_APPS = 1 + 12 + 8 + 200
private val inputName = Regex("[a-zA-Z][a-zA-Z0-9_-]{0,47}")
private val stockProgram = Regex("[35]/[0-9]{1,10}")

internal data class InstalledApp(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val locked: Boolean = false,
    val tvOnly: Boolean = false,
) {
    val problem: Guidance?
        get() = when {
            tvOnly -> guidance(R.string.installed_app_tv_only, name)
            !enabled -> Guidance(R.string.installed_app_disabled)
            locked -> Guidance(R.string.installed_app_locked)
            else -> null
        }

    val available get() = problem == null

    // Web titles allow 32 characters. The remote accepts at most 30 per button.
    val pinLabel: String
        get() {
            val count = name.codePointCount(0, name.length)
            return name.substring(0, name.offsetByCodePoints(0, minOf(30, count))).trimEnd()
        }
}

internal data class InstalledApps(
    val programs: List<InstalledApp>,
    val lumo: Boolean,
    val complete: Boolean,
    val active: String? = null,
    val seen: List<InstalledApp> = emptyList(),
) {
    /** Keep the remote's own labels and order. An input and an app may share a name. */
    fun belowSaved(shown: Set<String>): InstalledApps = copy(
        programs = programs.filterNot { it.id in shown },
        seen = seen.filterNot { it.id in shown },
    )

    /** A partial answer cannot establish removal or authorize a missing button. */
    fun pinProblem(id: String): Guidance? {
        programs.firstOrNull { it.id == id }?.let { return it.problem }
        if (lumo && isLumoAppId(id))
            return Guidance(if (complete) R.string.installed_app_missing else R.string.app_list_partial)
        return null
    }

    /** Keep unavailable Lumo rows for explaining a saved pin, never as a new choice. */
    val offered get() = if (lumo) programs.filter { it.available } else programs

    /** A short sample of the current report. Keep history and catalog suggestions on the full page. */
    fun preview(): String? {
        val foreground = seen.firstOrNull { it.id == active }
        return (listOfNotNull(foreground) + offered)
            .map { it.name }
            .distinct()
            .joinToString(" · ", limit = 3, truncated = "…")
            .ifEmpty { null }
    }

    fun suggestions(listing: List<ListedApp>): List<ListedApp> {
        if (lumo || complete) return emptyList()
        // A stock input can have any owner-chosen name, including a catalog title.
        val known = seen.map { it.id }.toSet()
        return listing.filter { it.installed && it.id !in known }
    }
}

// These prefixes cannot be assigned to a website, catalog entry or Cast shortcut.
internal fun isLumoAppId(id: String) = id.startsWith(LUMO) && lumoProgram(id.removePrefix(LUMO)) != null

internal fun isTvAppId(id: String) =
    when {
        id.startsWith(LUMO) -> isLumoAppId(id)
        id.startsWith(INPUT_APP) -> inputName.matches(id.removePrefix(INPUT_APP))
        id.startsWith(STOCK) -> stockProgram.matches(id.removePrefix(STOCK))
        else -> false
    }

private fun TvInput.program(): InstalledApp? {
    if (!appInput || smartCast || id == HUB_INPUT || !visible || !inputName.matches(id)) return null
    if (id.startsWith("hdmi", ignoreCase = true)) return null
    val title = label.trim().takeIf { it.length <= 64 && shortcutNameError(it) == null } ?: id
    return InstalledApp(INPUT_APP + id, title, enabled, tvOnly = tvOnly)
}

/** Active is separate from the SmartCast app used for Jellyfin playback and automatic Home. */
internal val TvState.shortcut: String?
    get() {
        if (selected?.id == HUB_INPUT) {
            val id = foregroundApp?.substringAfter('/') ?: return null
            val program = lumoProgram(id) ?: return null
            return (LUMO + id).takeIf { foregroundApp == "${program.namespace}/$id" }
        }
        if (!smartCast) return selected?.program()?.id
        return app ?: foregroundApp?.takeIf(stockProgram::matches)?.let { STOCK + it }
    }

private fun invalidList(): Nothing = unavailable(Guidance(R.string.app_list_invalid))

// Web app titles use Unicode alphabetic and numeric characters. The digit
// test alone leaves out number forms such as superscripts and fractions.
private fun webTitleCharacter(code: Int): Boolean =
    Character.isAlphabetic(code) || Character.isDigit(code) ||
        Character.getType(code) == Character.OTHER_NUMBER.toInt() ||
        code in 0..127 && code.toChar() in " ._+-()"

private fun lumoApps(data: JSONObject): InstalledApps {
    val complete = data.opt("COMPLETE") as? Boolean ?: invalidList()
    val items = data.optJSONArray("ITEMS") ?: invalidList()
    if (items.length() > MOST_LUMO_APPS) invalidList()
    val rows = List(items.length()) { index ->
        val row = items.optJSONObject(index) ?: invalidList()
        val value = row.optJSONObject("VALUE") ?: invalidList()
        val id = value.opt("APP_ID") as? String ?: invalidList()
        val payload = lumoProgram(id) ?: invalidList()
        val name = row.opt("NAME") as? String ?: invalidList()
        if (row.opt("TYPE") != "T_APP_V1" || value.opt("NAME_SPACE") != payload.namespace ||
            value.opt("MESSAGE") !== JSONObject.NULL || name.isBlank() || name.trim() != name
        ) invalidList()
        val named = when {
            id == "lumoplayer" -> name == "Lumo Player"
            payload.namespace == 3 -> name.length <= 24 && name.all { it in ' '..'~' }
            else -> name.codePointCount(0, name.length) <= 32 &&
                name.codePoints().allMatch(::webTitleCharacter)
        }
        if (!named) invalidList()
        InstalledApp(
            LUMO + id,
            name,
            row.opt("ENABLED") as? Boolean ?: invalidList(),
            row.opt("LOCKED") as? Boolean ?: invalidList(),
        )
    }
    if (rows.distinctBy { it.id }.size != rows.size) invalidList()
    return InstalledApps(rows, lumo = true, complete = complete)
}

/**
 * A SmartCast TV can identify a running program even when it has no list. Remember just its
 * numeric namespace and app ID per pairing for this process. Never cache a title, URL or MESSAGE.
 */
internal class StockPrograms {
    private val sessions = mutableMapOf<String, MutableSet<String>>()

    // A service may be launched as 2 and reported as 4. Keep only IDs with
    // a known message-free catalog launch. Home and the browser share no
    // such identity. Never turn these services into generic native pins.
    private val services = builtInApps.entries
        .filter { (_, row) -> row.payload.namespace == 2 && row.payload.message == null }
        .associate { (id, row) -> "2/${row.payload.appId}" to id }

    @Synchronized
    fun observe(tv: String, app: JSONObject): String? {
        val namespace = app.string("NAME_SPACE")
        val number = app.string("APP_ID")
        val raw = "$namespace/$number"
        val key = when {
            stockProgram.matches(raw) -> raw
            namespace != "2" && namespace != "4" -> return null
            number == "1" || number == "17" -> return null
            else -> "2/$number".takeIf { it in services } ?: return null
        }
        val known = sessions.getOrPut(tv) { linkedSetOf() }
        if (known.size >= 64 && key !in known) known.remove(known.first())
        known.add(key)
        return key
    }

    @Synchronized
    fun forget(tv: String) {
        sessions.remove(tv)
    }

    @Synchronized
    fun keys(tv: String) = sessions[tv].orEmpty().toList()

    fun directory(
        tv: String,
        inputs: List<TvInput>,
        foreground: JSONObject,
        catalog: Map<String, CatalogApp>,
    ): InstalledApps {
        val sources = inputs.mapNotNull { it.program() }
        val unique = sources.filter { app -> sources.count { it.id == app.id } == 1 }
        val selected = inputs.singleOrNull { it.selected }
        val running = if (selected?.smartCast == true) observe(tv, foreground) else null
        val programs = buildMap {
            for (key in keys(tv)) {
                val service = services[key]
                if (service != null) {
                    val row = catalog[service] ?: continue
                    if (row.payload == builtInApps.getValue(service).payload) {
                        put(key, InstalledApp(service, row.name))
                    }
                    continue
                }
                val entry = catalog.entries.find {
                    val app = it.value.payload
                    app.installed && "${app.namespace}/${app.appId}" == key
                }
                val row = entry?.let { InstalledApp(it.key, it.value.name) }
                put(key, row ?: InstalledApp(STOCK + key, "#$key"))
            }
        }
        // A source and a native app are different launch targets even when the labels match.
        val active = selected?.program()?.id ?: programs[running]?.id
        return InstalledApps(unique, lumo = false, complete = false, active, programs.values.toList())
    }
}

private inline fun optionalAppReport(read: () -> JSONObject): JSONObject? =
    try {
        read()
    } catch (e: RemoteException) {
        // Some versions of SmartCast answer an unknown app request with FAILURE.
        if (e.result !in setOf("URI_NOT_FOUND", "INVALID_PARAMETER", "NOT_SUPPORTED", "FAILURE")) throw e
        null
    }

private fun Device.report() = optionalAppReport { get(APP_LIST_PATH) }

/** Buttons on the handset need only this one read, with no foreground or input polling. */
internal fun Device.lumoPrograms() =
    report()?.let(::lumoApps) ?: InstalledApps(emptyList(), lumo = true, complete = false)

/** Never ask for current app data on HDMI, where the last SmartCast app may still be reported. */
internal fun Device.installedApps(
    tv: String,
    stock: StockPrograms,
    catalog: Map<String, CatalogApp>,
    checkList: Boolean = true,
    knownLumo: Boolean = false,
): InstalledApps {
    val inputs = inputs()
    val hub = inputs.any { it.id == HUB_INPUT }
    if (hub || knownLumo) return lumoPrograms().copy(active = hubState(inputs)?.shortcut)
    if (checkList) report()?.let { return lumoApps(it) }
    // A stock TV can support app inputs without reporting the foreground program.
    val running = optionalAppReport { visibleApp(inputs) } ?: JSONObject()
    return stock.directory(tv, inputs, running, catalog)
}

/**
 * A Web app may draw its first frame after Phone Control's four-second wait. Allow the
 * same four seconds as a normal confirmation. Only read the app while waiting, then
 * recheck the Hub input. A different app or input leaves the original refusal intact.
 */
private fun Device.finishWebLaunch(id: String, busy: Exception): Boolean {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
    val initial = inputs()
    while (System.nanoTime() < deadline) {
        val shown = hubState(initial) ?: throw busy
        if (shown.foregroundApp != null) {
            if (shown.shortcut != id || inputs().selectedHub() == null) throw busy
            return true
        }
        val remaining = deadline - System.nanoTime()
        if (remaining > 0) TimeUnit.NANOSECONDS.sleep(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(500)))
    }
    throw busy
}

/** Only a rejected launch warrants a fresh list. Power and presentation reads can fail separately. */
internal class SavedLaunchRefused(val reply: RemoteException) : Exception(reply)

/** A saved Lumo button goes straight to the TV's checked launch. Never replay a saved payload. */
internal fun Device.openInstalled(id: String, savedLumoButton: Boolean = false, ready: () -> Boolean): Boolean {
    fun missing(): Nothing = unavailable(Guidance(R.string.installed_app_missing))
    fun checkChoice() = requireInput(ready()) { Guidance(R.string.issue_remote_changed) }
    if (!isTvAppId(id)) missing()
    if (id.startsWith(LUMO)) {
        if (!savedLumoButton) lumoPrograms().pinProblem(id)?.let { unavailable(it) }
        val payload = lumoProgram(id.removePrefix(LUMO)) ?: missing()
        checkChoice()
        try {
            put("/app/launch", json("VALUE" to payload.toWire()))
        } catch (e: RemoteException) {
            val refusal = if (savedLumoButton) SavedLaunchRefused(e) else e
            if (payload.namespace != 4 || e.result != "BUSY") throw refusal
            return whileActive(ready).finishWebLaunch(id, refusal)
        }
        return awaitPresentation(4) { hubState(inputs())?.shortcut == id }
    }
    val sources = inputs()
    if (sources.any { it.id == HUB_INPUT }) missing()
    if (id.startsWith(INPUT_APP)) {
        val input = sources.singleOrNull { it.id == id.removePrefix(INPUT_APP) } ?: missing()
        if (input.program()?.available != true) missing()
        return switchInput(input) {
            checkChoice()
            true
        }
    }
    // Unknown stock native program observed on this TV. Never replay a message from the TV.
    val key = id.removePrefix(STOCK)
    val payload = AppPayload(key.substringBefore('/').toInt(), key.substringAfter('/'), null)
    checkChoice()
    put("/app/launch", json("VALUE" to payload.toWire()))
    return awaitApp(4, payload::matches)
}
