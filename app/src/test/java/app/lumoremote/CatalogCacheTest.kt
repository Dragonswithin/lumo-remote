/**
 * Checks catalog and icon refresh, offline recovery and nonblocking reads with a fake clock and
 * in-memory storage. Tests use bounded waits and never contact external servers.
 */
package app.lumoremote

import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CatalogCacheTest {
    @get:Rule val directory = TemporaryFolder()
    private fun diskFile(path: java.io.File) = object : SavedFile {
        override fun read() = path.readBytes()
        override fun replace(bytes: ByteArray) = path.writeBytes(bytes)
    }

    private val files = mutableMapOf<String, MemoryFile>()
    private var time = 1_000_000.0
    private var name = "App"
    private var icon = "https://image-api-prod.smartcasttv.com/first"
    private var offline = false
    private var fetches = 0

    private fun catalog(options: ArtworkOptions = ArtworkOptions(), before: () -> Unit = {}) =
        Catalog(
            directory.root,
            { files.getOrPut(it.name) { MemoryFile() } },
            { address, _, _, allowed ->
                before()
                fetches++
                if (offline) error("Offline")
                val url = URL(address)
                assertTrue(allowed(url))
                assertFalse(allowed(URL("https://example.net/redirect")))
                val payload = json("NAME_SPACE" to 4, "APP_ID" to "1", "MESSAGE" to null)
                val data =
                    when {
                        address.endsWith("vizio_apps_prod.json") ->
                            JSONArray()
                                .put(
                                    json(
                                        "id" to 42,
                                        "name" to name,
                                        "country" to JSONArray().put("USA"),
                                        "mobileAppInfo" to json("app_icon_image_url" to icon),
                                    )
                                )
                                .toString()
                        address.endsWith("app_availability_prod.json") ->
                            JSONArray()
                                .put(
                                    json(
                                        "id" to 42,
                                        "chipsets" to
                                            json(
                                                "*" to
                                                    JSONArray()
                                                        .put(
                                                            json(
                                                                "app_type_payload" to
                                                                    payload.toString()
                                                            )
                                                        )
                                            ),
                                    )
                                )
                                .toString()
                        else -> "RIFF" + url.path
                    }
                Download(data.toByteArray(), url)
            },
            { time },
            options,
        )

    @Test
    fun everyBuiltInCommandIsLocalUniqueListedAndRecognizable() {
        val catalog = catalog()
        val apps = catalog.apps()
        assertEquals(167, apps.size)
        val listed = catalog.list().apps
        val installed = listed.filter { it.installed }
        assertEquals(listOf("Apple TV+", "Netflix", "YouTube", "YouTube TV"), installed.map { it.name })
        val webApps = webAppCategories(listed).values.flatten()
        assertEquals(listed.toSet() + jellyfinListing, installed.toSet() + webApps)
        assertEquals(listed.size + 1, installed.size + webApps.size)
        for ((id, app) in apps) {
            assertTrue(id.all(Char::isDigit))
            assertTrue(app.payload.appId.all(Char::isDigit))
            assertNull(app.payload.message)
            assertNull(app.icon)
            assertNotNull(categoryById[id])
            assertEquals(id, identifyApp(app.payload.toWire(), apps))
            assertTrue(listed.any { it.id == id && it.name == app.name })
        }
        assertEquals(0, fetches)
    }

    @Test
    fun clearingDownloadsRestoresBuiltInsAndOnlyDeletesManagedFiles() {
        val root = directory.root
        val data = root.resolve("app-catalog.json")
        val replacement = CatalogApp("Replacement", AppPayload(2, "998", null))
        val entries = json("44" to replacement.toCache(), "9999" to replacement.toCache())
        data.writeText(json("apps" to entries, "fetched" to time).toString())
        val icons = root.resolve("app-icons").apply { mkdirs() }
        val retained = icons.resolve("unrelated").apply { writeText("keep") }
        for (name in listOf("44", "9999.new", "site-" + "a".repeat(24) + ".bak")) {
            icons.resolve(name).writeText("cached")
        }
        fun read() = Catalog(root, ::diskFile)
        val catalog = read()
        assertEquals(replacement, catalog.apps()["44"])
        assertEquals(replacement, catalog.apps()["9999"])
        catalog.clearDownloads()
        assertEquals(builtInApps, catalog.apps())
        assertEquals(builtInApps, read().apps())
        assertFalse(data.exists())
        assertEquals(listOf(retained), icons.listFiles()!!.toList())
    }

    @Test
    fun revokingSiteAccessDuringPageFetchPreventsFollowUpRequests() {
        lateinit var catalog: Catalog
        var calls = 0
        catalog = Catalog(
            directory.root,
            { MemoryFile() },
            { address, _, _, allowed ->
                calls++
                val url = URL(address)
                assertTrue(allowed(url))
                catalog.setArtwork(ArtworkOptions())
                assertFalse(allowed(url))
                Download(ByteArray(0), url)
            },
            options = ArtworkOptions(sites = true),
        )
        val site = CustomShortcut("site", "Site", "https://example.org/page", "phone")
        assertNull(catalog.icon(site.id, listOf(site)))
        assertEquals(1, calls)
    }

    @Test
    fun offlineDirectoryAndStaleDownloadsNeverContactServersWithoutConsent() {
        val fresh = catalog()
        val site = CustomShortcut("custom", "Site", "https://example.org/page", "phone")
        for (pin in shortcuts(org.json.JSONObject()).pins) {
            val app = fresh.apps().getValue(pin.app)
            assertEquals(pin.label, app.name)
            assertEquals(pin.app, identifyApp(app.payload.toWire(), fresh.apps()))
            assertNull(fresh.icon(pin.app, emptyList()))
        }
        assertNull(fresh.icon(site.id, listOf(site)))
        assertEquals(0, fetches)
        fresh.downloadList()
        assertNull(fresh.icon("42", emptyList()))
        assertEquals(2, fetches)
        fresh.setArtwork(ArtworkOptions(apps = true))
        assertNull(fresh.icon(site.id, listOf(site)))
        assertNotNull(fresh.icon("42", emptyList()))
        time += 86401
        val restored = catalog()
        assertNotNull(restored.list().fetched)
        assertNotNull(restored.icon("42", emptyList()))
        assertNull(restored.icon(site.id, listOf(site)))
        assertEquals(3, fetches)
        restored.setArtwork(ArtworkOptions(sites = true))
        assertNotNull(restored.icon("42", emptyList()))
        assertEquals(3, fetches)
    }

    @Test
    fun catalogAndIconCachesRefreshExpireAndSurviveOfflineRestart() {
        val catalog = catalog(ArtworkOptions(apps = true))
        assertNull(catalog.list().fetched)
        assertEquals(time, catalog.downloadList().fetched)
        assertEquals(time, catalog.list().fetched)
        assertEquals(2, fetches)
        fun image() = catalog.icon("42", emptyList())!!.first.decodeToString()
        assertEquals("RIFF/first", image())
        assertEquals("RIFF/first", image())
        assertEquals(3, fetches)
        name = "Updated"
        icon = icon.replace("first", "second")
        catalog.downloadList()
        assertEquals("RIFF/second", image())
        time += 86401
        offline = true
        assertTrue(catalog.downloadList().updateFailed)
        assertEquals("RIFF/second", image())
        val attempts = fetches
        assertEquals("RIFF/second", image())
        assertEquals(attempts, fetches)
        val restored = catalog()
        assertEquals("Updated", restored.list().apps.single { it.id == "42" }.name)
        assertEquals("RIFF/second", restored.icon("42", emptyList())!!.first.decodeToString())
        time += 1801
        offline = false
        assertEquals("RIFF/second", image())
        assertTrue(fetches > attempts)
    }

    @Test
    fun readsCanContinueDuringASlowCatalogDownload() {
        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val catalog = catalog {
            entered.countDown()
            finish.await(5, TimeUnit.SECONDS)
        }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val task = pool.submit { catalog.downloadList() }
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            assertEquals(
                builtInApps.size,
                pool.submit<Int> { catalog.list().apps.size }.get(1, TimeUnit.SECONDS),
            )
            finish.countDown()
            task.get(2, TimeUnit.SECONDS)
        } finally {
            finish.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun customArtworkSurvivesSharingAndCannotReturnAfterDeletionOrEditing() {
        fun cache(beforeWrite: () -> Unit = {}) = Catalog(
            directory.root,
            ::diskFile,
            { address, _, _, _ ->
                val url = URL(address)
                val data = if (address.endsWith("favicon.ico")) {
                    beforeWrite()
                    "RIFF-icon"
                } else ""
                Download(data.toByteArray(), url)
            },
            options = ArtworkOptions(sites = true),
        )
        val folder = directory.root.resolve("app-icons")
        val shortcut = CustomShortcut("site", "Cinema", "https://media.example/player", "phone")
        val second = shortcut.copy(id = "shared", url = shortcut.url + "?view=2")
        val original = listOf(shortcut, second)
        val catalog = cache()
        catalog.refreshArtwork { original }
        assertNotNull(catalog.icon(shortcut.id, original))
        val icon = folder.listFiles()!!.single()
        assertFalse(icon.readText().contains("media.example"))
        catalog.refreshArtwork { listOf(second) }
        assertTrue(icon.exists())
        assertNotNull(catalog.icon(second.id, listOf(second)))
        val edited = second.copy(url = "https://new.example/player")
        catalog.refreshArtwork { listOf(edited) }
        assertFalse(icon.exists())
        assertNull(catalog.icon(second.id, original))
        assertNotNull(catalog.icon(edited.id, listOf(edited)))
        val catalogArt = folder.resolve("123").apply { writeText("catalog") }
        cache().refreshArtwork { emptyList() }
        assertEquals(listOf(catalogArt), folder.listFiles()!!.toList())
        lateinit var racing: Catalog
        racing = cache { racing.refreshArtwork { emptyList() } }
        racing.refreshArtwork { original }
        assertNull(racing.icon(shortcut.id, original))
        assertEquals(listOf(catalogArt), folder.listFiles()!!.toList())
    }

    @Test
    fun customArtworkStaysOnTheSavedHttpsOrigin() {
        val page = "https://server.example:8443/player"
        val downloaded = mutableListOf<String>()
        val catalog =
            Catalog(
                directory.root,
                { MemoryFile() },
                { address, _, _, allowed ->
                    val url = URL(address)
                    assertTrue(allowed(url))
                    for (other in
                        listOf(
                            "https://elsewhere.example/icon",
                            "https://server.example/icon",
                            "http://server.example:8443/icon",
                            "https://user@server.example:8443/icon",
                        )) assertFalse(allowed(URL(other)))
                    downloaded.add(address)
                    val content =
                        if (address == page)
                            """<link rel="apple-touch-icon" href="https://elsewhere.example/skip">""" +
                                """<link rel="icon" href="/art">"""
                        else "RIFF-icon"
                    Download(content.toByteArray(), url)
                },
                options = ArtworkOptions(sites = true),
            )
        fun icon(address: String) =
            catalog.icon("custom", listOf(CustomShortcut("custom", "Custom", address, "phone")))
        assertNull(icon("http://server.example/player"))
        assertEquals("RIFF-icon", icon(page)!!.first.decodeToString())
        assertEquals(listOf(page, "https://server.example:8443/art"), downloaded)
    }
}
