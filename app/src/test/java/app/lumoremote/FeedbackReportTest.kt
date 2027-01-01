/**
 * Exercises report privacy, validation, editing and the consent boundary on the JVM. Synthetic
 * failures stay in memory and fake callbacks replace Android email and clipboard actions.
 * JUnit reports extra fields, leaked values or an unreviewed handoff.
 */
package app.lumoremote

import java.io.IOException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import org.json.JSONException
import org.junit.Assert.*
import org.junit.Test

class FeedbackReportTest {
    private val number = "D39-A9"
    private val privateText = "private name · 192.168.1.7 · https://example.invalid · serial=example · PIN 1234"
    private val context = FeedbackContext(
        FeedbackScope.TV, true, 37, number, VolumeOutput.SOUNDBAR,
        mapOf(RemoteCheck.POWER_READ to CheckResult.OK, RemoteCheck.VOLUME to CheckResult.TIMEOUT),
    )
    private val worked = FeedbackDraft(context, result = TvResult.WORKED)

    @Test
    fun tvReportRequiresAnExplicitAnswerAndSharesOnlyModelAndResultByDefault() {
        assertEquals(R.string.feedback_need_result, FeedbackDraft(context).issue())
        assertNull(FeedbackDraft(context).preview())
        for (result in TvResult.entries) {
            val draft = worked.copy(result = result, model = "vizio d39‑a9")
            val report = checkNotNull(draft.preview())
            assertEquals(number, report.model)
            assertEquals("TV model — $number\nResult — ${result.reported}", report.body)
            assertEquals("Lumo Remote TV report · $number · ${result.reported}", report.subject)
            assertFalse(draft.includeLog)
        }
    }

    @Test
    fun samsungReportsWorkBeforeAndAfterPairingAndKeepTheSamePrivacyChecks() {
        val model = "UN50AU8000FXZA"
        for (scope in listOf(FeedbackScope.SETUP, FeedbackScope.TV)) {
            val paired = model.takeIf { scope == FeedbackScope.TV }
            val draft = FeedbackDraft(FeedbackContext(scope, true, 37, paired), result = TvResult.PARTLY)
            val answer = if (paired == null) draft.copy(model = model.lowercase()) else draft
            val preview = checkNotNull(answer.preview())
            assertEquals("TV model — $model\nResult — Partly worked", preview.body)
            assertEquals(model, preview.model)
            assertNull(answer.copy(note = "PIN 1234").preview())
            assertNull(answer.copy(note = "serial: example").preview())
            assertNull(answer.copy(model = "Samsung TV").preview())
        }
    }

    @Test
    fun generalFeedbackDoesNotIncludeAnyTvDetailsUnlessLogIsChosen() {
        assertEquals(R.string.feedback_need_text, worked.copy(tv = false, note = " \n ").issue())
        for (scope in FeedbackScope.entries) {
            val draft = FeedbackDraft(FeedbackContext(scope, false, 37))
            assertEquals(scope == FeedbackScope.TV || scope == FeedbackScope.SETUP, draft.tv)
        }
        val draft = worked.copy(tv = false, note = "  An idea\nTry a larger button.  ")
        val report = checkNotNull(draft.preview())
        assertNull(report.model)
        assertEquals("Lumo Remote feedback", report.subject)
        assertEquals("An idea\nTry a larger button.", report.body)
        val withLog = checkNotNull(draft.copy(includeLog = true).preview())
        assertFalse(withLog.body.contains(number))
        assertFalse(withLog.body.contains("Worked"))
        assertTrue(withLog.body.contains("Diagnostic log"))
        assertFalse(draft.toString().contains("An idea"))
        assertFalse(report.toString().contains("An idea"))
    }

    @Test
    fun diagnosticsUseOnlyFixedLabelsAndNeverFollowAnEditedModel() {
        val answer = worked.copy(includeLog = true, note = "Volume lagged.")
        val text = checkNotNull(answer.preview()).body
        assertEquals(
            listOf(
                "TV model — $number", "Result — Worked", "", "Volume lagged.", "", "Diagnostic log",
                "Lumo Remote ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                "Android API 37", "Nearby devices permission granted", "Screen — TV",
                "Volume controls — Soundbar", "Power status — OK", "Volume control — Timed out",
            ),
            text.lines(),
        )
        val other = checkNotNull(answer.copy(model = "V42-G8").preview()).body
        assertFalse(other.contains(number))
        assertFalse(other.contains("Soundbar"))
        assertFalse(other.contains("Power status"))
        assertFalse(other.contains("Volume control"))
        assertTrue(other.contains("Android API"))
        assertTrue(other.contains("V42-G8"))
        for ((output, label) in listOf(VolumeOutput.TV to "TV", VolumeOutput.BOTH to "TV and soundbar")) {
            assertTrue(FeedbackContext(FeedbackScope.TV, true, 37, number, output).log(number)
                .contains("Volume controls — $label"))
        }
    }

    @Test
    fun androidBefore17ReportsThatItHasNoNearbyDevicesPermission() {
        val earlier = FeedbackContext(FeedbackScope.TV, true, LOCAL_ACCESS_API - 1, number).log(number).lines()
        assertTrue("Android API 36" in earlier)
        assertTrue("Nearby devices permission not needed" in earlier)
        assertFalse(earlier.any { it.endsWith("granted") || it.endsWith("missing") })
        val current = FeedbackContext(FeedbackScope.TV, false, LOCAL_ACCESS_API, number).log(number).lines()
        assertTrue("Nearby devices permission missing" in current)
    }

    @Test
    fun unpairedOwnerCanReportFailureWithoutPairingDataOrAccess() {
        val log = RemoteDiagnostics()
        log.failed(RemoteCheck.PIN_REQUEST, SocketTimeoutException(privateText))
        val setup = FeedbackContext(FeedbackScope.SETUP, false, 37, checks = log.snapshot())
        val draft = FeedbackDraft(setup, result = TvResult.FAILED, includeLog = true)
        assertEquals(R.string.feedback_invalid_model, draft.issue())
        assertNull(draft.preview())
        val body = checkNotNull(draft.copy(model = number).preview()).body
        assertTrue(body.contains("Did not work"))
        assertTrue(body.contains("Nearby devices permission missing"))
        assertTrue(body.contains("Pairing request — Timed out"))
        assertFalse(body.contains("private"))
        assertFalse(body.contains("1234"))
    }

    @Test
    fun resultsAreBoundedAndIsolatedAndCannotContainTextFromErrors() {
        val diagnostics = RemoteDiagnostics()
        diagnostics.select("first-$privateText")
        for ((error, expected) in listOf(
            CertificateException(privateText) to CheckResult.TRUST,
            SSLException(privateText) to CheckResult.TRUST,
            SecurityException(privateText) to CheckResult.ACCESS,
            SocketTimeoutException(privateText) to CheckResult.TIMEOUT,
            RemoteException(privateText, privateText) to CheckResult.REJECTED,
            IOException(privateText) to CheckResult.CONNECTION,
            JSONException(privateText) to CheckResult.INVALID,
            IllegalArgumentException(privateText) to CheckResult.FAILED,
        )) {
            diagnostics.failed(RemoteCheck.KEYS, error)
            assertEquals(expected, checkFailure(error))
            val snapshot = diagnostics.snapshot("first-$privateText")
            assertEquals(mapOf(RemoteCheck.KEYS to expected), snapshot)
            val text = FeedbackContext(FeedbackScope.TV, true, 37, number, checks = snapshot).log(number)
            assertEquals("Remote controls — ${expected.label}", text.lines().last())
            for (hidden in listOf("first", "private", "192.", "http", "example", "1234"))
                assertFalse(text.contains(hidden))
        }
        val frozen = diagnostics.snapshot("first-$privateText")
        for (check in RemoteCheck.entries) repeat(50) { diagnostics.record(check, false) }
        diagnostics.record(RemoteCheck.POWER)
        assertEquals(mapOf(RemoteCheck.KEYS to CheckResult.FAILED), frozen)
        assertTrue(diagnostics.snapshot(null).isEmpty())
        assertTrue(diagnostics.snapshot("other").isEmpty())
        diagnostics.select("first-$privateText")
        val all = diagnostics.snapshot("first-$privateText")
        assertEquals(RemoteCheck.entries.size, all.size)
        assertEquals(CheckResult.OK, all[RemoteCheck.POWER])
        assertEquals(CheckResult.UNCONFIRMED, all[RemoteCheck.SCREEN])
        diagnostics.select("other")
        assertTrue(diagnostics.snapshot("other").isEmpty())
        diagnostics.select("first-$privateText")
        assertTrue(diagnostics.snapshot("first-$privateText").isEmpty())
    }

    @Test
    fun commonPrivatePastesAndUnsafeDraftsStayOutOfPreviews() {
        for (value in listOf(
            privateText, "Person@example.invalid", "https://example.invalid/page", "10.0.0.4", "fe80::1234",
            "01:02:fe:dc:ba:ab", "11-22-ff-dd-ee-00", "PIN 4721", "secret\r\nBCC", "key\u202e", "serial: ABC",
            "api_key=secret", "password=secret", "AUTH: secret", "a".repeat(32), "token: example",
            "SSID: example", "serial number: test", "serial #example", "authToken=sample", "password is example",
            "API key was example",
        )) {
            val draft = worked.copy(note = value)
            assertEquals(R.string.feedback_private_text, draft.issue())
            assertNull(draft.preview())
        }
        assertNull(worked.copy(model = privateText).preview())
        assertNull(worked.copy(model = "D39-A9\nBcc:test").preview())
        assertNull(worked.copy(note = "a ".repeat(FEEDBACK_LIMIT)).preview())
        assertNotNull(worked.copy(note = "a ".repeat(FEEDBACK_LIMIT / 2)).preview())
        assertNotNull(worked.copy(note = "1080p at 120 Hz works.\nI never saw the PIN.").preview())
    }

    @Test
    fun modelSuffixesCanBeMentionedWithoutAllowingPairingCodesInComments() {
        val draft = worked.copy(model = "V4K39C-0804", note = "The V4K39C-0804 worked, including volume.")
        assertTrue(checkNotNull(draft.preview()).body.endsWith(draft.note))
        for (pin in listOf("PIN 0804", "code 1748", "4721")) {
            assertNull(draft.copy(note = "${draft.note} $pin").preview())
        }
    }

    @Test
    fun previewIsFrozenAndOnlyTheCurrentPreviewCanBeShared() {
        val model = FeedbackModel()
        val sent = mutableListOf<FeedbackReport>()
        val finished = mutableListOf<String>()
        fun handoff(preview: FeedbackReport, copy: Boolean, accepted: Boolean) =
            model.share(preview, copy, {
                sent.add(it)
                accepted
            }, finished::add)
        model.open(context)
        model.review()
        assertNull(model.report)
        assertEquals(R.string.feedback_need_result, model.message)
        model.change(worked.copy(note = "a".repeat(FEEDBACK_LIMIT + 1)))
        assertEquals(R.string.feedback_too_long, model.message)
        model.change(worked.copy(model = "x".repeat(MODEL_LIMIT + 1)))
        assertEquals(R.string.feedback_invalid_model, model.message)
        model.change(worked)
        model.review()
        val first = checkNotNull(model.report)
        model.change(worked.copy(note = "unexpected"))
        assertEquals("", model.draft?.note)
        assertTrue(sent.isEmpty())
        model.edit()
        handoff(first, false, true)
        assertTrue(sent.isEmpty())
        model.change(worked.copy(note = "Tried power."))
        model.review()
        val preview = checkNotNull(model.report)
        assertTrue(preview.body.endsWith("Tried power."))
        handoff(preview, false, false)
        assertEquals(R.string.feedback_email_missing, model.message)
        handoff(preview, true, false)
        assertEquals(R.string.feedback_copy_failed, model.message)
        assertTrue(finished.isEmpty())
        handoff(preview, true, true)
        assertEquals(R.string.feedback_copied, model.message)
        handoff(preview, false, true)
        assertEquals(R.string.feedback_draft_opened, model.message)
        assertTrue(sent.all { it === preview })
        assertEquals(listOf(number, number), finished)
        model.close()
        handoff(preview, false, true)
        assertNull(model.report)
        assertNull(model.message)
        assertNull(model.draft)
        assertEquals(4, sent.size)
        model.open(FeedbackContext(FeedbackScope.GROUP, false, 37))
        model.change(worked)
        assertFalse(checkNotNull(model.draft).tv)
        assertFalse(checkNotNull(model.draft).includeLog)
    }
}
