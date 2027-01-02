/**
 * Simulates distinct days, model confirmation and atomic phone storage on the JVM. The fixtures
 * use only in-memory data and explicit dates. No clock, installed pairing, disk or TV is changed.
 * JUnit reports repeat prompts, activity on the wrong remote or preference corruption.
 */
package app.lumoremote

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class TvFeedbackPromptTest {
    private val file = MemoryFile()
    private var notifications = 0
    private val store = open()
    private val number = "D39-A9"
    private val first = add(number, "one")

    private fun open() = DeviceStore(file, { "phone" }, { null }, {}, updated = { notifications++ })

    private fun add(model: String, id: String, kind: String = "tv") = store.update {
        remember(it, kind, json("serial" to id, "host" to id, "model" to model, "pin" to "fixture", "auth" to "test"))
    }

    @Test
    fun acceptsProductCodesAndRejectsNamesIdentifiersAndAddresses() {
        for (model in listOf("D39-A9", "V4K39C-0804", "M53Q6M-K12", "OLED67-H8", "PX63-G4", "D39FX-F9")) {
            assertEquals(model, feedbackTvModel("  vizio ${model.lowercase().replace('-', '‑')}  "))
        }
        for (model in listOf(
            "", "Vizio", "SmartCast TV", "Office TV", "D39-A9 · address", "D39-A9 upstairs", "D39-A9\n",
            "https://example.invalid", "192.168.1.47", "de:ad:be:ef:00:00", "1234", "123456789012",
            "D39-A9\u202e", "TV123-SECRET", "D39-A9#123", "D39-A9\r\nBcc: hidden", "D39-A99999",
        )) {
            assertNull(model, feedbackTvModel(model))
            assertNull(model, unconfirmedTvModel(model))
        }
    }

    @Test
    fun recognisesSamsungRetailCodesForReportsWithoutChangingSmartCastPrompts() {
        for (model in listOf(
            "UN50AU8000FXZA", "UA50MU7000", "UE32K5600", "GQ65Q7FNG", "GU65TU7079UXZG", "QA65LS03BAWXXY",
            "QE55Q80TATXXC", "TQ50LS03FAUXXC", "QN50LS03BAGXZD", "QN65S90DAFXZA", "QN98QN90D", "UN100U8000F",
            "KQ48SF90AEXKR", "UE55LS003", "UN55MU650D", "QN65S95HAFXZA", "TQ55S90DAEXXC", "UE48JU6400",
        )) {
            assertEquals(model, feedbackTvModel(model))
            assertEquals(model, feedbackTvModel(" samsung ${model.lowercase()} "))
            assertNull(unconfirmedTvModel(model))
        }
        for (value in listOf(
            "Samsung TV", "S90D", "KQ48SF", "Samsung 1234", "QN00TEST", "Samsung D39-A9", "Vizio UN50AU8000FXZA",
            "UN50AU8000FXZA upstairs", "QN65S90D\n", "QN65S90D\u202e", "QN65S90D 1234", "UN50123456789",
            "QN65S90DAFXZA123456789", "QE55Q80TATXXC#1234", "QN65S90D · address",
        )) assertNull(value, feedbackTvModel(value))
    }

    @Test
    fun everyConfirmedModelInThisBuildSkipsCountingAndAsking() {
        val confirmed = BuildConfig.CONFIRMED_TVS.split(',')
        assertTrue(confirmed.isNotEmpty())
        for ((i, model) in confirmed.withIndex()) {
            val display = "VIZIO ${model.lowercase().replace('-', '‐')}"
            assertEquals(model, feedbackTvModel(display))
            assertNull(unconfirmedTvModel(display))
            val id = add(display, "confirmed$i")
            val bytes = file.read()
            for (day in 30L..37L) assertNull(store.recordTvUse(id, day))
            store.finishTvPrompt(model)
            assertArrayEquals(bytes, file.read())
        }
    }

    @Test
    fun countsOnlyIncreasingDistinctDaysAndWaitsForVisibilityBeforeRetiring() {
        val version = store.revision
        val before = notifications
        assertNull(store.recordTvUse(first, 10))
        val dayOne = file.read()
        repeat(20) { assertNull(store.recordTvUse(first, 10)) }
        assertNull(store.recordTvUse(first, 8))
        assertArrayEquals(dayOne, file.read())
        assertNull(store.recordTvUse(first, 17))
        assertEquals(number, store.recordTvUse(first, 31))
        assertEquals(number, open().recordTvUse(first, 45))
        val due = store.snapshot().getJSONObject(TV_FEEDBACK).getJSONObject(number)
        assertFalse(due.has("last_day"))
        store.finishTvPrompt(number)
        val finished = store.snapshot().getJSONObject(TV_FEEDBACK).getJSONObject(number)
        assertTrue(finished.getBoolean("shown"))
        assertEquals(1, finished.length())
        val asked = file.read()
        assertNull(store.recordTvUse(first, 32))
        assertNull(open().recordTvUse(first, 99))
        store.finishTvPrompt(number)
        assertArrayEquals(asked, file.read())
        assertEquals(version, store.revision)
        assertEquals(before, notifications)
    }

    @Test
    fun answeringThroughTheGuideRetiresOnlyTheReportedModel() {
        val other = add("D37-B7", "second")
        for (day in 1L..3L) {
            store.update { selectDevice(it, first) }
            store.recordTvUse(first, day)
            store.update { selectDevice(it, other) }
            store.recordTvUse(other, day)
        }
        store.finishTvPrompt(number)
        assertEquals("D37-B7", store.recordTvUse(other, 4))
        store.update { selectDevice(it, first) }
        assertNull(open().recordTvUse(first, 4))
    }

    @Test
    fun progressFollowsTheModelOnlyAndManualReportSkipsTheLaterQuestion() {
        assertNull(store.recordTvUse(first, 1))
        val other = add("  vizio d39‑a9 ", "two")
        assertNull(store.recordTvUse(other, 2))
        assertEquals(number, store.recordTvUse(other, 3))
        store.finishTvPrompt(number)
        store.update { selectDevice(it, first) }
        assertNull(store.recordTvUse(first, 4))
        store.update {
            removeDevice(it, first)
            removeDevice(it, other)
        }
        val replaced = add(number, "three")
        for (day in 5L..10L) assertNull(store.recordTvUse(replaced, day))
        val another = add("M42-A9", "four")
        assertNull(store.recordTvUse(another, 1))
        store.finishTvPrompt("M42-A9")
        for (day in 2L..8L) assertNull(store.recordTvUse(another, day))
        val different = add("M42-A8", "five")
        assertNull(store.recordTvUse(different, 1))
        assertNull(store.recordTvUse(different, 2))
        assertEquals("M42-A8", store.recordTvUse(different, 3))
    }

    @Test
    fun staleActionsGroupsSoundbarsMissingModelsAndArbitraryDraftsCannotStartTracking() {
        val bar = add(number, "sound", "soundbar")
        assertNull(store.recordTvUse(first, 1))
        assertNull(store.recordTvUse(bar, 1))
        val unknown = add("Living room", "other")
        assertNull(store.recordTvUse(unknown, 1))
        store.saveGroupVisible(true)
        store.update { selectDevice(it, "all") }
        assertNull(store.recordTvUse("all", 1))
        store.finishTvPrompt("D39-B1")
        store.finishTvPrompt("Not a model")
        assertFalse(store.snapshot().has(TV_FEEDBACK))
    }

    @Test
    fun failedWritesNeverConsumeADayOrSilentlyRetireAnUnseenPrompt() {
        file.fail = true
        assertThrows(IOException::class.java) { store.recordTvUse(first, 1) }
        file.fail = false
        assertNull(store.recordTvUse(first, 2))
        assertNull(store.recordTvUse(first, 3))
        assertEquals(number, store.recordTvUse(first, 4))
        file.fail = true
        assertThrows(IOException::class.java) { store.finishTvPrompt(number) }
        file.fail = false
        assertEquals(number, open().recordTvUse(first, 4))
    }

    @Test
    fun malformedProgressDoesNotProduceAnInvitation() {
        for (bad in listOf(
            "unexpected", json(), json("days" to 2), json("days" to -1), json("days" to 12),
            json("days" to 2, "last_day" to 1.2), json("days" to 3, "last_day" to 1),
            json("days" to 3, "shown" to true),
        )) {
            store.update { it.put(TV_FEEDBACK, json(number to bad)) }
            for (day in 1L..4L) assertNull(store.recordTvUse(first, day))
        }
        store.update { it.put(TV_FEEDBACK, "unrecognized") }
        for (day in 1L..4L) assertNull(store.recordTvUse(first, day))
    }
}
