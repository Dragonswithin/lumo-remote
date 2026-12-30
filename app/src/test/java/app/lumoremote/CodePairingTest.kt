/**
 * Drives the whole exchange of a first pairing against a scripted TV, including every refusal and
 * each point where the link can end. In-memory only, with short waits. A pairing may be returned
 * for saving only after the TV answered PAIRED.
 */
package app.lumoremote

import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CodePairingTest {
    private val timing = CodeTiming(reach = 150, link = 50, reply = 1_000, retry = 5, poll = 5, answer = 2_000)
    private val log = mutableListOf<String>()
    private val numbers = mutableListOf<String>()
    private var claiming: () -> Unit = {}

    /** Each step answers one message of one connection. Null means that the link ends instead. */
    private inner class Tv(vararg links: List<Any?>) {
        val waiting = ArrayDeque(links.toList())
        var opened = 0

        fun connect(): SetupConnection = object : SetupConnection {
            val steps = ArrayDeque(waiting.removeFirstOrNull() ?: listOf(IOException()))
            var closed = false
            val index = ++opened

            override fun open(timeoutMs: Int) {
                (steps.firstOrNull() as? Exception)?.let { throw it }
            }

            override fun exported() = ByteArray(32) { index.toByte() }

            override fun exchange(body: JSONObject, auth: String?, timeoutMs: Int): JSONObject {
                if (closed) throw IOException("Closed")
                assertEquals(1, body.get("VERSION"))
                log.add(listOfNotNull(body.getString("OP"), auth).joinToString(" "))
                if (body.getString("OP") == "PROVE") {
                    val bound = SetupCode.bind(exported(), body.getString("DEVICE_ID"), body.getString("DEVICE_NAME"))
                    assertEquals(setupCode().proof(bound), body.getString("PROOF"))
                }
                return when (val step = steps.removeFirst()) {
                    null -> throw IOException("Link lost")
                    is String -> throw RemoteException("Refused", step)
                    else -> step as JSONObject
                }
            }

            override fun claim(auth: String, timeoutMs: Int) {
                log.add("CLAIM $auth")
                claiming()
            }

            override fun close() {
                closed = true
            }
        }
    }

    private fun state(name: String) = json("VERSION" to 1, "STATE" to name)
    private val asking = state("ASKING")
    private val allowed = state("ALLOWED").put("AUTH_TOKEN", "key-1")
    private val paired = state("PAIRED").put("NAME", "Living room").put("MODEL", "M1").put("SERIAL", "S-9")

    private fun pairing(tv: Tv) = CodePairing(setupCode(), "phone", "Lumo Remote", timing, tv::connect)

    private fun CodePairing.run(question: (String) -> Unit = { numbers.add(it) }) =
        run(question, { log.add("FINISHING") }) { it.also { log.add("SAVE") } }

    private fun run(vararg links: List<Any?>) = pairing(Tv(*links)).run()

    private fun refusal(vararg links: List<Any?>): Int {
        val failure = assertThrows(IllegalStateException::class.java) { run(*links) }
        assertFalse(failure is CancellationException)
        return (failure as GuidedFailure).reason.id
    }

    @Test
    fun provesWaitsAndFinishesOnOneConnection() {
        val tv = run(listOf(asking, asking, asking, allowed, paired))
        assertEquals(listOf("PROVE", "WAIT", "WAIT", "WAIT", "FINISHING", "FINISH key-1", "SAVE", "CLAIM key-1"), log)
        val bound = SetupCode.bind(ByteArray(32) { 1 }, "phone", "Lumo Remote")
        assertEquals(listOf(setupCode().number(bound)), numbers)
        assertEquals(listOf("key-1", "M1", "S-9"), listOf(tv.auth, tv.model, tv.serial))
        assertEquals("CodeTv(redacted)", tv.toString())
    }

    @Test
    fun unusableNamesAndSerialNumbersAreLeftOut() {
        val tv = run(listOf(asking, allowed, state("PAIRED").put("MODEL", "a\nb").put("SERIAL", "0000")))
        assertEquals("" to "", tv.model to tv.serial)
    }

    @Test
    fun everyRefusalHasItsOwnText() {
        val texts = mapOf(
            "BLOCKED" to R.string.code_ended,
            "CHALLENGE_INCORRECT" to R.string.code_ended,
            "MAX_CHALLENGES_EXCEEDED" to R.string.code_ended,
            "TOO_MANY_PAIRED_DEVICES" to R.string.code_full,
        )
        for ((result, text) in texts) assertEquals(result, text, refusal(listOf(result)))
        assertEquals(R.string.code_denied, refusal(listOf(asking, asking, "PAIRING_DENIED")))
        assertTrue(log.none { it.startsWith("FINISH") })
    }

    @Test
    fun anotherTelevisionStopsAtOnceAndAMissingOneAfterTheTimeToReachIt() {
        val other = Tv(listOf(OtherTelevision()), listOf(asking))
        val failure = assertThrows(IllegalStateException::class.java) { pairing(other).run() }
        assertEquals(R.string.code_other_tv, (failure as GuidedFailure).reason.id)
        assertEquals(1, other.opened)
        val none = Tv()
        val silence = assertThrows(IllegalStateException::class.java) { pairing(none).run() }
        assertEquals(R.string.code_unreachable, (silence as GuidedFailure).reason.id)
        assertTrue(none.opened > 2)
        assertEquals(R.string.bluetooth_permission, refusal(listOf(SecurityException())))
        assertTrue(log.isEmpty() && numbers.isEmpty())
    }

    @Test
    fun aLinkLostBeforeTheAnswerToTheProofIsReplacedOnce() {
        run(listOf(null), listOf(asking, allowed, paired))
        assertEquals(listOf("PROVE", "PROVE", "WAIT", "FINISH key-1"), log.take(3) + log[4])
        // The number belongs to the connection that the TV is asking about.
        val bound = SetupCode.bind(ByteArray(32) { 2 }, "phone", "Lumo Remote")
        assertEquals(listOf(setupCode().number(bound)), numbers)
        assertEquals(R.string.code_lost, refusal(listOf(null), listOf(null), listOf(asking)))
        // The TV had taken the first proof, so its secret is used up.
        assertEquals(R.string.code_ended, refusal(listOf(null), listOf("BLOCKED")))
    }

    @Test
    fun aCodeThatTheTvReplacedAfterALostLinkIsRefusedOnceAndThenGivenUp() {
        // The TV shows a new code by itself when its Bluetooth ended. This phone still has the old one.
        val accepts = listOf(asking, allowed, paired)
        for ((links, opened) in listOf(
            listOf(listOf(null), listOf("CHALLENGE_INCORRECT"), accepts) to 2,
            listOf(listOf("CHALLENGE_INCORRECT"), accepts) to 1,
            listOf(listOf(asking, null), accepts) to 1,
        )) {
            log.clear()
            val tv = Tv(*links.toTypedArray())
            val failure = assertThrows(IllegalStateException::class.java) { pairing(tv).run() }
            assertTrue(failure is GuidedFailure)
            assertEquals(opened, tv.opened)
            assertEquals(opened, log.count { it == "PROVE" })
            assertTrue(log.none { it.startsWith("FINISH") })
        }
    }

    @Test
    fun aLinkLostDuringTheQuestionEndsTheAttempt() {
        assertEquals(R.string.code_lost, refusal(listOf(asking, asking, null), listOf(asking)))
        assertEquals(R.string.code_lost, refusal(listOf(asking, state("PAIRED"))))
        assertEquals(R.string.code_lost, refusal(listOf(asking, state("ALLOWED"))))
        assertEquals(R.string.code_lost, refusal(listOf(asking, state("ALLOWED").put("AUTH_TOKEN", "a\nb"))))
        assertTrue(log.none { it.startsWith("FINISH") })
    }

    @Test
    fun finishIsRepeatedWithTheSameKey() {
        val tv = run(listOf(asking, allowed, null), listOf(paired))
        assertEquals("key-1", tv.auth)
        assertEquals(List(2) { "FINISH key-1" }, log.filter { it.startsWith("FINISH ") })
        val lost = listOf(null)
        assertEquals("key-1", run(listOf(asking, allowed, null), lost, lost, listOf(paired)).auth)
        assertEquals(R.string.code_lost, refusal(listOf(asking, allowed, null), lost, lost, lost, listOf(paired)))
        assertEquals(R.string.code_lost, refusal(listOf(asking, allowed, "BLOCKED"), listOf(paired)))
        assertEquals(R.string.code_unreachable, refusal(listOf(asking, allowed, null)))
    }

    @Test
    fun aBusyTvIsAskedAgainWhetherOrNotItEndsTheLink() {
        val tv = run(listOf(asking, "BUSY", asking, allowed, "FAILURE", "BUSY", null), listOf(paired))
        assertEquals("key-1", tv.auth)
        assertEquals(List(3) { "WAIT" }, log.filter { it == "WAIT" })
        assertEquals(List(4) { "FINISH key-1" }, log.filter { it.startsWith("FINISH ") })
        assertEquals(1, numbers.size)
    }

    @Test
    fun theNewKeyIsUsedOnlyAfterItIsSavedAndALostFirstUseDoesNotMatter() {
        for (failure in listOf(IOException(), RemoteException("Busy", "BUSY"))) {
            claiming = { throw failure }
            assertEquals("key-1", run(listOf(asking, allowed, paired)).auth)
        }
        log.clear()
        // Without the claim the TV keeps this phone's earlier key.
        assertThrows(IllegalStateException::class.java) {
            pairing(Tv(listOf(asking, allowed, paired))).run({}, {}) { error("The file can't be written.") }
        }
        assertEquals("FINISH key-1", log.last())
    }

    @Test
    fun aQuestionWithoutAnAnswerEndsOnThePhoneToo() {
        val silent = CodeTiming(reach = 150, link = 50, reply = 1_000, retry = 5, poll = 5, answer = 60)
        val tv = Tv(List(1_000) { asking })
        val failure = assertThrows(IllegalStateException::class.java) {
            CodePairing(setupCode(), "phone", "Lumo Remote", silent, tv::connect).run()
        }
        assertEquals(R.string.code_lost, (failure as GuidedFailure).reason.id)
    }

    @Test
    fun cancellingTheQuestionTellsTheTv() {
        val asked = CountDownLatch(1)
        val attempt = pairing(Tv(List(1_000) { asking }))
        val task = FutureTask { attempt.run { asked.countDown() } }
        Thread(task).start()
        assertTrue(asked.await(5, TimeUnit.SECONDS))
        attempt.cancel()
        val failure = assertThrows(ExecutionException::class.java) { task.get(5, TimeUnit.SECONDS) }
        assertTrue(failure.cause is CancellationException)
        assertEquals("CANCEL", log.last())
    }

    @Test
    fun cancellingBeforeTheProofSendsNothingAndAfterFinishChangesNothing() {
        val early = pairing(Tv(listOf(asking)))
        early.cancel()
        assertThrows(CancellationException::class.java) { early.run() }
        assertTrue(log.isEmpty())

        lateinit var late: CodePairing
        val tv = Tv(listOf(asking, allowed, null), listOf(paired))
        late = CodePairing(setupCode(), "phone", "Lumo Remote", timing) {
            // The link was lost during FINISH, when the TV may already have saved the key.
            if (tv.opened == 1) late.cancel()
            tv.connect()
        }
        assertEquals("key-1", late.run().auth)
    }
}
