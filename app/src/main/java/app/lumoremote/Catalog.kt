/**
 * Owns manual catalog and opt-in artwork downloads and disk caches. Run on workers. Failed refreshes retain the
 * last usable copy. Refreshing shortcut references removes unused custom artwork and expires old
 * files without waiting for any in-flight downloads. Custom cache metadata uses page digests.
 */
package app.lumoremote

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

internal data class Download(val bytes: ByteArray, val url: URL)

private fun downloadHttp(
    address: String,
    limit: Int,
    timeout: Int,
    allowed: (URL) -> Boolean,
): Download {
    var url = URL(address)
    repeat(6) {
        require(url.protocol == "https" && allowed(url)) { "Unsupported download address." }
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = timeout
            connection.readTimeout = timeout
            connection.setRequestProperty("User-Agent", "lumo-remote")
            when (connection.responseCode) {
                in 200..299 ->
                    return Download(connection.inputStream.use { it.limited(limit) }, url)
                in listOf(301, 302, 303, 307, 308) ->
                    url =
                        URL(
                            url,
                            connection.getHeaderField("Location")
                                ?: error("Missing redirect address."),
                        )
                else -> error("Download failed (HTTP ${connection.responseCode}).")
            }
        } finally {
            connection.disconnect()
        }
    }
    error("Too many redirects.")
}

internal class Catalog(
    directory: File,
    private val openFile: (File) -> SavedFile = ::PrivateFile,
    private val download: (String, Int, Int, (URL) -> Boolean) -> Download = ::downloadHttp,
    private val epoch: () -> Double = { System.currentTimeMillis() / 1000.0 },
    options: ArtworkOptions = ArtworkOptions(),
) {
    private fun fresh(time: Double, age: Int) = (epoch() - time).let { it >= 0 && it < age }

    private val path = File(directory, "app-catalog.json")
    private val file = openFile(path)
    private val iconDir = File(directory, "app-icons")
    @Volatile private var artwork = options

    private data class Snapshot(val apps: Map<String, CatalogApp>, val fetched: Double?)

    @Volatile
    private var snapshot =
        runCatching {
                val saved = JSONObject(file.read().toString(Charsets.UTF_8))
                Snapshot(
                    builtInApps + saved.getJSONObject("apps").let { rows ->
                        rows
                            .keys()
                            .asSequence()
                            .mapNotNull { id ->
                                rows.optJSONObject(id)?.let(CatalogApp::fromCache)?.let { id to it }
                            }
                            .toMap()
                            .also { require(it.isNotEmpty()) }
                    },
                    saved.getDouble("fetched"),
                )
            }
            .getOrElse { Snapshot(builtInApps, null) }

    // Published snapshots are immutable. Reading controls during a download never acquires the
    // refresh lock.
    fun apps() = snapshot.apps

    private fun listing(data: Snapshot, failed: Boolean = false) =
        CatalogListing(
            artwork,
            data.fetched,
            failed,
            data.apps
                .map { (id, app) ->
                    ListedApp(
                        id, app.name, categoryById[id] ?: R.string.category_other,
                        installed = app.payload.installed, webPage = app.payload.webPage,
                    )
                }
                .sortedBy { it.name.lowercase() },
        )

    fun list() = listing(snapshot)

    @Synchronized
    fun downloadList(): CatalogListing {
        val data = snapshot
        fun fetch(file: String) =
            JSONArray(
                download("https://scfs.vizio.com/appservice/$file", 4 * 1024 * 1024, 10000) {
                        it.protocol == "https" &&
                            it.host.equals("scfs.vizio.com", true) &&
                            it.userInfo == null &&
                            it.port in setOf(-1, 443)
                    }
                    .bytes
                    .toString(Charsets.UTF_8)
            )
        return try {
            val names = fetch("vizio_apps_prod.json")
            val availability = fetch("app_availability_prod.json")
            val entries = parseCatalog(names, availability)
            require(entries.isNotEmpty()) { "Catalog had no usable apps." }
            val updated = Snapshot(builtInApps + entries, epoch())
            file.replace(
                json(
                        "apps" to JSONObject(entries.mapValues { it.value.toCache() }),
                        "fetched" to updated.fetched,
                    )
                    .toString()
                    .toByteArray()
            )
            snapshot = updated
            listing(updated)
        } catch (_: Exception) {
            listing(data, true)
        }
    }

    private val locks = Array(32) { Any() }
    private val failedIcons = ConcurrentHashMap<Pair<String, String>, Double>()
    private val artworkLock = Any()
    private var activeArtwork: Set<String>? = null

    fun setArtwork(options: ArtworkOptions) {
        synchronized(artworkLock) {
            artwork = options
            failedIcons.clear()
        }
    }

    /** Serialize with manual updates. Old icon requests cannot repopulate a cleared cache. */
    @Synchronized
    fun clearDownloads() {
        synchronized(artworkLock) {
            check(!artwork.apps && !artwork.sites)
            val managed = Regex("""(?:[0-9]+|site-[0-9a-f]{24})(?:\.(?:new|bak))?""")
            val icons = if (iconDir.exists()) checkNotNull(iconDir.listFiles()).toList() else emptyList()
            for (item in icons) {
                if (item.isFile && managed.matches(item.name)) check(item.delete() || !item.exists())
            }
            for (suffix in listOf(".new", ".bak", "")) {
                val item = File(path.path + suffix)
                check(!item.exists() || item.delete())
            }
            snapshot = Snapshot(builtInApps, null)
            failedIcons.clear()
        }
    }

    private fun siteKey(url: String) = "site-" + SmartCastProtocol.sha256Hex(url.toByteArray()).take(24)

    /** Only managed, unreferenced or expired site files may be removed. Catalog IDs are numeric. */
    fun refreshArtwork(shortcuts: () -> List<CustomShortcut>) {
        synchronized(artworkLock) {
            val keep = shortcuts().mapNotNull { shortcutIconPage(it.url)?.let(::siteKey) }.toSet()
            activeArtwork = keep
            failedIcons.entries.removeIf { (key, time) ->
                !fresh(time, 1800) || key.first.startsWith("site-") && key.first !in keep
            }
            val managed = Regex("""site-[0-9a-f]{24}(?:\.(?:new|bak))?""")
            for (item in iconDir.listFiles().orEmpty()) {
                if (!managed.matches(item.name) || !item.isFile) continue
                if (item.name.substringBefore('.') !in keep || !fresh(item.lastModified() / 1000.0, 30 * 86400))
                    item.delete()
            }
        }
    }

    fun icon(id: String, custom: List<CustomShortcut>): Pair<ByteArray, String>? {
        val consent = artwork
        val catalog = id.matches(Regex("[0-9]+"))
        fun permitted() = consent === artwork && (if (catalog) consent.apps else consent.sites)
        val url =
            if (catalog) apps()[id]?.icon
            else custom.find { it.id == id }?.url?.let(::shortcutIconPage)
        if (url.isNullOrBlank()) return null
        fun allowed(address: URL) =
            address.protocol == "https" &&
                address.host.equals("image-api-prod.smartcasttv.com", true) &&
                address.userInfo == null &&
                address.port in setOf(-1, 443)
        if (catalog && !allowed(URL(url))) return null
        val key = if (catalog) id else siteKey(url)
        val reference = if (catalog) url else key
        fun removed() = !catalog && activeArtwork?.contains(key) == false
        synchronized(artworkLock) {
            if (removed()) return null
            failedIcons.entries.removeIf { !fresh(it.value, 1800) }
        }
        synchronized(locks[Math.floorMod(key.hashCode(), locks.size)]) {
            val file = openFile(File(iconDir, key))
            var old: Pair<ByteArray, String>? = null
            runCatching {
                val raw = file.read()
                val pos = raw.indexOf(10)
                val legacy = imageMime(raw)
                if (legacy != null) old = raw to legacy
                else if (pos > 0) {
                    val meta = JSONObject(String(raw, 0, pos, Charsets.UTF_8))
                    val image = raw.copyOfRange(pos + 1, raw.size)
                    old = imageMime(image)?.let { image to it }
                    if (
                        old != null &&
                            meta.string("url") in setOf(url, reference) &&
                            fresh(meta.getDouble("fetched"), 86400)
                    )
                        return old
                }
            }
            if (!permitted()) return old
            val cacheKey = key to reference
            if (fresh(failedIcons[cacheKey] ?: 0.0, 1800)) return old
            try {
                val data =
                    if (catalog) download(url, 262144, 8000) { permitted() && allowed(it) }.bytes
                    else siteIcon(url, ::permitted)
                val mime = imageMime(data) ?: error("Unsupported image.")
                synchronized(artworkLock) {
                    if (removed() || !permitted()) return null
                    iconDir.mkdirs()
                    val meta = json("url" to reference, "fetched" to epoch()).toString() + "\n"
                    file.replace(meta.toByteArray() + data)
                    failedIcons.remove(cacheKey)
                }
                return data to mime
            } catch (_: Exception) {
                synchronized(artworkLock) {
                    if (removed() || !permitted()) return null
                    failedIcons[cacheKey] = epoch()
                }
                return old
            }
        }
    }

    private fun siteIcon(page: String, permitted: () -> Boolean): ByteArray {
        val origin = URL(page)
        require(origin.protocol == "https" && origin.userInfo == null) {
            "Use an HTTPS address for shortcut artwork."
        }
        val root = URL(origin, "/").toString()
        fun sameSite(url: URL) =
            permitted() && origin.protocol == url.protocol &&
                origin.host.equals(url.host, true) &&
                (origin.port.takeIf { it >= 0 } ?: origin.defaultPort) ==
                    (url.port.takeIf { it >= 0 } ?: url.defaultPort) &&
                url.userInfo == null
        val links = mutableListOf<String>()
        for (source in listOf(page, root).distinct()) {
            check(permitted())
            val response =
                runCatching { download(source, 1024 * 1024, 8000, ::sameSite) }.getOrNull()
                    ?: continue
            val tags = Regex("""<link\b[^>]*>""", RegexOption.IGNORE_CASE)
            val attrs = Regex("""([-\w]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")
            val icons =
                tags
                    .findAll(response.bytes.toString(Charsets.UTF_8))
                    .mapNotNull { tag ->
                        val a =
                            attrs.findAll(tag.value).associate {
                                it.groupValues[1].lowercase() to
                                    it.groupValues.drop(2).firstOrNull(String::isNotEmpty).orEmpty()
                            }
                        val rel = a["rel"].orEmpty().lowercase().split(Regex("""\s+"""))
                        val touch = "apple-touch-icon" in rel
                        val href = a["href"] ?: return@mapNotNull null
                        if (!touch && "icon" !in rel) return@mapNotNull null
                        val size =
                            Regex("""(\d+)x\d+""")
                                .findAll(a["sizes"].orEmpty())
                                .mapNotNull { it.groupValues[1].toIntOrNull() }
                                .maxOrNull() ?: if (touch) 180 else 16
                        val link =
                            runCatching { URL(response.url, href.replace("&amp;", "&")) }
                                .getOrNull()
                        if (link == null || !sameSite(link)) return@mapNotNull null
                        Triple(touch, size, link.toString())
                    }
                    .sortedWith(
                        compareByDescending<Triple<Boolean, Int, String>> { it.first }
                            .thenByDescending { it.second }
                    )
                    .toList()
            links.addAll(icons.map { it.third })
            if (links.isNotEmpty()) break
        }
        for (url in links + (root + "favicon.ico")) {
            check(permitted())
            val image =
                runCatching { download(url, 262144, 8000, ::sameSite).bytes }.getOrNull()
                    ?: continue
            if (imageMime(image) != null) return image
        }
        error("No usable site icon.")
    }
}

private fun imageMime(bytes: ByteArray): String? {
    fun starts(vararg prefix: Int) =
        bytes.size >= prefix.size && prefix.indices.all { bytes[it].toInt() and 255 == prefix[it] }
    return when {
        starts(82, 73, 70, 70) -> "image/webp"
        starts(137, 80, 78, 71) -> "image/png"
        starts(255, 216, 255) -> "image/jpeg"
        starts(0, 0, 1, 0) -> "image/x-icon"
        else -> null
    }
}

internal fun parseCatalog(names: JSONArray, availability: JSONArray): Map<String, CatalogApp> {
    val payloads = mutableMapOf<String, AppPayload>()
    for (row in availability.rows()) {
        val text =
            row.optJSONObject("chipsets")
                ?.optJSONArray("*")
                ?.optJSONObject(0)
                ?.string("app_type_payload") ?: continue
        val payload = runCatching { JSONObject(text) }.getOrNull() ?: continue
        payloads[row.string("id")] = AppPayload.fromCatalog(payload) ?: continue
    }
    val apps = linkedMapOf<String, CatalogApp>()
    for (row in names.rows()) {
        val id = row.string("id")
        val payload = payloads[id] ?: continue
        val name = (row.opt("name") as? String)?.trim().orEmpty()
        val countries = row.optJSONArray("country")?.values().orEmpty()
        if (name.isEmpty() || countries.none { it == "*" || it == "USA" }) continue
        val icon =
            row.optJSONObject("mobileAppInfo")?.string("app_icon_image_url")?.takeIf {
                it.startsWith("https://")
            }
        apps[id] = CatalogApp(name, payload, icon)
    }
    return apps
}
