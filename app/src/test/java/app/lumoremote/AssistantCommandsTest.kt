/**
 * Tests what a phone assistant may request, and that the file Android indexes matches the code.
 * Runs on the JVM with in-memory devices and reads the packaged asset and manifest from source.
 */
package app.lumoremote

import android.app.appfunctions.AppFunctionException
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

class AssistantCommandsTest {
    private fun parse(path: String) =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/$path")).documentElement

    private fun Element.children(tag: String) =
        (0 until childNodes.length).map(childNodes::item).filterIsInstance<Element>().filter { it.tagName == tag }

    private fun Element.text(tag: String) = children(tag).single().textContent

    private val declared = parse("assets/assistant_functions.xml").children("appfunction")

    private fun parameters(function: AssistantFunction) =
        declared.single { it.text("functionId") == function.id }.children("parameters")

    private fun choices(function: AssistantFunction) =
        parameters(function).first().children("dataTypeMetadata").single().children("enumValues").map { it.textContent }

    private fun reason(action: () -> Unit) = assertThrows(IllegalArgumentException::class.java, action).userMessage()

    private val inputs = listOf(
        TvInput("hdmi1", "HDMI-1", "Game Console", enabled = true, selected = true),
        TvInput("hdmi2", "HDMI-2", "", enabled = true, selected = false),
        TvInput("hdmi3", "HDMI-3", "Hidden", enabled = true, selected = false, visible = false),
        TvInput("cast", "SMARTCAST", "", enabled = true, selected = false),
    )

    @Test
    fun everyDeclaredFunctionExistsStartsOffAndMatchesItsArguments() {
        assertEquals(AssistantFunction.entries.map { it.id }, declared.map { it.text("functionId") })
        for (function in declared) {
            assertEquals(function.text("functionId"), function.text("id"))
            assertEquals("false", function.text("enabledByDefault"))
            assertTrue(function.text("description").isNotBlank())
        }
        for (function in AssistantFunction.entries) {
            val required = parameters(function).filter { it.text("isRequired") == "true" }.map { it.text("name") }
            assertEquals(listOfNotNull(function.argument), required)
            val optional = parameters(function).map { it.text("name") } - required.toSet()
            assertEquals(if (function == AssistantFunction.VOLUME) listOf(ASSISTANT_STEPS) else emptyList(), optional)
        }
    }

    @Test
    fun offeredKeysAreRealAndCannotOpenTheTvMenuOrBypassPower() {
        assertEquals(assistantKeys, choices(AssistantFunction.PRESS))
        assistantKeys.forEach(TvKey::codes)
        for (blocked in listOf("menu", "power-off", "power-on", "volume-up", "mute"))
            assertFalse(blocked in assistantKeys)
        assertEquals(volumeActions, choices(AssistantFunction.VOLUME).toSet())
        assertEquals(listOf("on", "off"), choices(AssistantFunction.POWER))
    }

    @Test
    fun onlyAndroidCanBindTheServiceAndItNamesTheIndexedFiles() {
        val app = parse("AndroidManifest.xml").children("application").single()
        val service = app.children("service").single { it.getAttribute("android:name") == ".AssistantService" }
        assertEquals("android.permission.BIND_APP_FUNCTION_SERVICE", service.getAttribute("android:permission"))
        val files = service.children("property").map { it.getAttribute("android:value") }
        assertEquals(listOf("app_functions_schema.xsd", "assistant_functions.xml"), files)
        for (file in files) assertTrue(File("src/main/assets/$file").isFile)
    }

    @Test
    fun inputsMatchTheirNamesAndHiddenOrUnclearOnesAreRefused() {
        assertEquals("hdmi1", pickInput(inputs, "game console").id)
        assertEquals("hdmi1", pickInput(inputs, "HDMI 1").id)
        assertEquals("hdmi1", pickInput(inputs, "console").id)
        assertEquals("cast", pickInput(inputs, "SmartCast").id)
        for (wanted in listOf("hidden", "HDMI-3", "", "!?"))
            assertEquals(R.string.issue_select_input, reason { pickInput(inputs, wanted) }.id)
        val unclear = reason { pickInput(inputs, "hdmi") }
        assertEquals(guidance(R.string.assistant_ambiguous, "Game Console, HDMI-2"), unclear)
    }

    @Test
    fun anExactAppNameWinsOverLongerNames() {
        val apps = listOf(HomeApp("1", "YouTube"), HomeApp("2", "YouTube TV"), HomeApp("3", "YouTube Kids"))
        fun pick(name: String) = pickByName(apps, name, Guidance(R.string.issue_select_app)) { listOf(it.label) }.id
        assertEquals("1", pick("youtube"))
        assertEquals("3", pick("kids"))
        assertEquals(R.string.assistant_ambiguous, reason { pick("you") }.id)
        assertEquals(R.string.issue_select_app, reason { pick("Netflix") }.id)
    }

    @Test
    fun statusNamesTheAppOnlyOnSmartCastAndLeavesOutHiddenInputs() {
        val console = assistantStatus(TvState(inputs, null, "HDMI1", null, null))
        assertEquals("Game Console", console.getString("input"))
        assertTrue(console.isNull("app"))
        assertEquals("""["Game Console","HDMI-2","SMARTCAST"]""", console.getJSONArray("inputs").toString())
        val casting = inputs.map { it.copy(selected = it.smartCast) }
        assertEquals("Netflix", assistantStatus(TvState(casting, "34", "Netflix", null, "3/1")).getString("app"))
    }

    @Test
    fun volumeStepsAreBoundedAndMuteIsNeverRepeated() {
        assertEquals(1, volumeSteps("up", 0))
        assertEquals(5, volumeSteps("down", 5))
        assertEquals(1, volumeSteps("mute", 4))
        for (steps in listOf(-1L, 6L, Long.MAX_VALUE))
            assertEquals(R.string.assistant_steps, reason { volumeSteps("up", steps) }.id)
        assertEquals(R.string.issue_volume_action, reason { volumeSteps("max", 1) }.id)
    }

    @Test
    fun aVolumePressTheDeviceIgnoredIsNotConfirmed() {
        fun level(value: Int?, muted: Boolean = false) = VolumeReading(value, 35, muted)
        assertTrue(volumeConfirmed("up", 1, level(9), level(10)))
        assertTrue(volumeConfirmed("down", 3, level(9), level(6)))
        assertFalse(volumeConfirmed("down", 1, level(10), level(10)))
        assertFalse(volumeConfirmed("up", 3, level(9), level(11)))
        // Nothing further to do at either end of the range.
        assertTrue(volumeConfirmed("up", 5, level(33), level(35)))
        assertTrue(volumeConfirmed("down", 1, level(0), level(0)))
        assertTrue(volumeConfirmed("mute", 1, level(9), level(9, muted = true)))
        assertFalse(volumeConfirmed("mute", 1, level(9), level(9)))
        assertFalse(volumeConfirmed("up", 1, null, level(9)))
        assertFalse(volumeConfirmed("up", 1, level(null), level(9)))
        assertFalse(volumeConfirmed("up", 1, level(9), null))
    }

    @Test
    fun onlyOneSelectedTvCanBeControlled() {
        val devices = listOf("tv", "soundbar").map { RemoteDevice(it, it, "", "Example", false, null, null) }
        fun roster(selected: String?) = DeviceRoster(devices, selected, true, null, showAllDevices = true)
        assertEquals("tv", assistantTv(roster("tv")).id)
        for (other in listOf("soundbar", "all", null))
            assertEquals(R.string.assistant_choose_tv, reason { assistantTv(roster(other)) }.id)
    }

    @Test
    fun aCallEndsWhenItIsCancelledOrWakesTooLate() {
        var now = 7_000L
        var wanted = true
        val active = callWindow({ now }) { wanted }
        now += 19_999
        assertTrue(active())
        wanted = false
        assertFalse(active())
        wanted = true
        now += 1
        assertFalse(active())
    }

    @Test
    fun powerSaysWhetherTheLinkedSoundbarFollowed() {
        assertEquals("ok", soundbarAnswer { true })
        assertEquals("busy", soundbarAnswer { false })
        assertEquals("failed", soundbarAnswer { throw IOException() })
    }

    @Test
    fun failuresKeepTheirAndroidCategory() {
        val invalid = assertThrows(IllegalArgumentException::class.java) {
            invalidInput(Guidance(R.string.issue_tv_off))
        }
        assertEquals(AppFunctionException.ERROR_INVALID_ARGUMENT, invalid.assistantCode())
        assertEquals(AppFunctionException.ERROR_CANCELLED, CancellationException().assistantCode())
        assertEquals(AppFunctionException.ERROR_APP_UNKNOWN_ERROR, IOException().assistantCode())
    }

    @Test
    fun accessIsReportedOnceAfterEveryFunctionAnswers() {
        val reports = mutableListOf<List<Boolean?>>()
        val answers = AssistantAnswers<Boolean>(3) { reports += it }
        answers.receiver().onResult(true)
        answers.receiver().onError(IllegalStateException())
        assertTrue(reports.isEmpty())
        answers.receiver().onResult(false)
        assertEquals(listOf(listOf(true, null, false)), reports)
    }
}
