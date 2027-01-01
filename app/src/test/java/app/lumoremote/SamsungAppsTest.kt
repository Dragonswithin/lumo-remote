/**
 * Checks which apps Lumo offers on a Samsung TV and how it opens one, against an in-memory TV: the
 * TV's own list, the common apps it has, both ways to open an app, and what is reported when the TV
 * does not confirm it. Synchronous JVM tests with no real waiting and no network.
 */
package app.lumoremote

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SamsungAppsTest {
    private var own = emptyList<SamsungApp>()
    private var installed = setOf("111299001912", "11101200001")
    private var shown: String? = null

    /** The ways of asking that this TV obeys. */
    private var obeys = setOf("https", "channel")
    private var answers = true
    private var httpsFails = false
    private val steps = mutableListOf<String>()
    private val questions = mutableListOf<String>()

    private val television =
        object : SamsungTv {
            override val seenFingerprint: String? = null

            override fun info(timeoutMs: Int) = error("The app list needs no description.")

            override fun appState(id: String, timeoutMs: Int): SamsungAppState? {
                questions += id
                return when {
                    !answers -> throw IOException()
                    id !in installed -> SamsungAppState.MISSING
                    id == shown -> SamsungAppState.SHOWN
                    else -> SamsungAppState.HIDDEN
                }
            }

            override fun openApp(id: String, timeoutMs: Int) {
                if (httpsFails) throw IOException()
                ask("https", id)
            }

            override fun pair(name: String, timeoutMs: Int) = error("Apps never pair.")

            override fun cancel() = Unit

            override fun open(name: String, token: String?, timeoutMs: Int) = error("The remote owns the channel.")

            override fun wake(mac: String) = error("Apps wake no TV.")
        }

    private val apps = SamsungApps({ own }, { _, app -> ask("channel", app.id) }, { television }, pause = {})
    private val tv = PairedDevice("tv", "tv", "QN00TEST", Endpoint("10.0.2.9", 8002, "p", "t", DeviceMaker.SAMSUNG))
    private val youtube = SamsungApp("111299001912", "YouTube", deepLink = true)

    private fun ask(way: String, id: String) {
        steps += way
        if (way in obeys && id in installed) shown = id
    }

    @Test
    fun leavingATvEndsCommonAppChecksAndPreventsTheFallbackLaunch() {
        val changed = Guidance(R.string.issue_remote_changed)
        val probe = assertThrows(Exception::class.java) { apps.list(tv) { questions.isEmpty() } }
        assertEquals(changed, probe.userMessage())
        assertEquals(1, questions.size)
        obeys = emptySet()
        val error = assertThrows(Exception::class.java) { apps.open(tv, youtube) { tv.takeIf { steps.isEmpty() } } }
        assertEquals(changed, error.userMessage())
        assertEquals(listOf("https"), steps)
        assertEquals(1, questions.size)
        assertThrows(Exception::class.java) { apps.open(tv, youtube.copy(id = "..")) }
        assertEquals(listOf("https"), steps)
    }

    @Test
    fun aTvsOwnListIsCompleteAndNeedsNoFurtherQuestions() {
        own = listOf(SamsungApp("2", "video", true), SamsungApp("1", "Browser", false), SamsungApp("2", "Video", true))
        val list = apps.list(tv)
        assertTrue(list.complete)
        assertEquals(listOf("Browser", "video"), list.apps.map { it.name })
        assertTrue(questions.isEmpty())
    }

    @Test
    fun aSilentTvIsAskedAndOnlyTheCommonAppsItHasAreOffered() {
        val list = apps.list(tv)
        assertFalse(list.complete)
        // This TV knows Netflix by its older ID.
        assertEquals(listOf(SamsungApp("11101200001", "Netflix", true), youtube), list.apps)
        installed = setOf("org.tizen.browser")
        assertEquals(listOf(SamsungApp("org.tizen.browser", "Internet", deepLink = false)), apps.list(tv).apps)
    }

    @Test
    fun everyCommonAppIsOfferedWhenTheAnswersAreOfNoUse() {
        answers = false
        assertEquals(commonSamsungApps.keys.toList(), apps.list(tv).apps.map { it.name })
        assertEquals("One failed question is enough", 1, questions.size)
        answers = true
        installed = emptySet()
        assertEquals(commonSamsungApps.size, apps.list(tv).apps.size)
    }

    @Test
    fun aChannelLaunchUsesTheCurrentTokenAndCanConfirmAfterAnotherRefresh() {
        val renewed = tv.copy(endpoint = tv.endpoint.copy(auth = "renewed"))
        val after = tv.copy(endpoint = tv.endpoint.copy(auth = "latest"))
        var live = tv
        val opener = SamsungApps({ emptyList() }, { target, app ->
            assertEquals(renewed, target)
            ask("channel", app.id)
            live = after
        }, { television }, pause = { if (live == tv) live = renewed })
        obeys = setOf("channel")
        assertTrue(opener.open(tv, youtube) { live })
        assertEquals(after, live)
        assertEquals(listOf("https", "channel"), steps)
    }

    @Test
    fun anAppOpensEitherWayAndTheSecondIsOnlyTriedWhenTheFirstDidNothing() {
        assertTrue(apps.open(tv, youtube))
        assertEquals(listOf("https"), steps)
        for (refusesHttps in listOf(false, true)) {
            shown = null
            steps.clear()
            obeys = setOf("channel")
            httpsFails = refusesHttps
            assertTrue(apps.open(tv, youtube))
            assertEquals("channel", steps.last())
        }
    }

    @Test
    fun anAppThatNeverAppearsIsReported() {
        obeys = emptySet()
        assertFalse(apps.open(tv, youtube))
        assertEquals(listOf("https", "channel"), steps)
        installed = emptySet()
        val missing = assertThrows(Exception::class.java) { apps.open(tv, youtube) }
        assertEquals(Guidance(R.string.samsung_no_app), missing.userMessage())
        // Without an answer the app may well be open, so both ways are used and nothing is claimed.
        steps.clear()
        answers = false
        assertFalse(apps.open(tv, youtube))
        assertEquals(listOf("https", "channel"), steps)
    }

    @Test
    fun commonAppsAreSortedAndHaveUsableIdsOfTheirOwn() {
        val names = commonSamsungApps.keys.toList()
        assertEquals(names.sortedBy { it.lowercase() }, names)
        val ids = commonSamsungApps.values.flatten()
        assertEquals(ids.toSet().size, ids.size)
        ids.forEach(SamsungProtocol::appPath)
    }

    @Test
    fun aSmartCastDeviceIsRefused() {
        val vizio = PairedDevice("v", "tv", "", Endpoint("10.0.2.8", 7345, "p", "a"))
        for (action in listOf({ apps.list(vizio) }, { apps.open(vizio, youtube) })) {
            val refused = assertThrows(Exception::class.java) { action() }
            assertEquals(Guidance(R.string.issue_unknown_device), refused.userMessage())
        }
        assertTrue(steps.isEmpty() && questions.isEmpty())
    }
}
