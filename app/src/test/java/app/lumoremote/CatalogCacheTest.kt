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
    private val files = mutableMapOf<String, MemoryFile>()
    private var time = 1_000_000.0
    private var name = "App"
    private var icon = "https://image-api-prod.smartcasttv.com/first"
    private var offline = false
    private var fetches = 0

    private fun catalog(before: () -> Unit = {}) =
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
        )

    @Test
    fun catalogAndIconCachesRefreshExpireAndSurviveOfflineRestart() {
        val catalog = catalog()
        assertTrue(catalog.list().apps.isEmpty())
        assertEquals("vizio", catalog.refresh(false).source)
        assertEquals("cache", catalog.refresh(false).source)
        assertEquals(2, fetches)
        fun image() = catalog.icon("42", emptyList())!!.first.decodeToString()
        assertEquals("RIFF/first", image())
        assertEquals("RIFF/first", image())
        assertEquals(3, fetches)
        name = "Updated"
        icon = icon.replace("first", "second")
        catalog.refresh(true)
        assertEquals("RIFF/second", image())
        time += 86401
        offline = true
        assertTrue(catalog.refresh(false).updateFailed)
        assertEquals("RIFF/second", image())
        val attempts = fetches
        assertEquals("RIFF/second", image())
        assertEquals(attempts, fetches)
        val restored = catalog()
        assertEquals("Updated", restored.list().apps.single().name)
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
            val task = pool.submit { catalog.refresh(true) }
            assertTrue(entered.await(1, TimeUnit.SECONDS))
            assertEquals(
                "empty",
                pool.submit<String> { catalog.list().source }.get(1, TimeUnit.SECONDS),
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
            { path ->
                object : SavedFile {
                    override fun read() = path.readBytes()
                    override fun replace(bytes: ByteArray) = path.writeBytes(bytes)
                }
            },
            { address, _, _, _ ->
                val url = URL(address)
                val data = if (address.endsWith("favicon.ico")) {
                    beforeWrite()
                    "RIFF-icon"
                } else ""
                Download(data.toByteArray(), url)
            },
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
            )
        fun icon(address: String) =
            catalog.icon("custom", listOf(CustomShortcut("custom", "Custom", address, "phone")))
        assertNull(icon("http://server.example/player"))
        assertEquals("RIFF-icon", icon(page)!!.first.decodeToString())
        assertEquals(listOf(page, "https://server.example:8443/art"), downloaded)
    }
}
