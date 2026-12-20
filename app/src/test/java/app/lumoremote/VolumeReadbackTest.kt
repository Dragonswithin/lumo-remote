/**
 * Exercises the handset and panel read schedule on a single JVM thread with a manual timer.
 * Only simulated SmartCast traffic is permitted. No network or persistence. JUnit checks the
 * exact output, key order, failure handling and number of reads.
 */
package app.lumoremote

import java.io.IOException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class VolumeReadbackTest {
    private val bar = PairedDevice("bar", "soundbar", "", Endpoint("speaker", 9000, "pin"))
    private val tv = Device({ _, _, _, _ -> throw AssertionError("Unexpected TV request") }, Endpoint("tv", 7345))
    private val controls = VolumeControls()
    private val route = VolumeRoute(VolumeOutput.SOUNDBAR, bar.id)
    private val tasks = ArrayDeque<Pair<Long, Runnable>>()
    private val reads = ArrayDeque<VolumeReadback.Read>()
    private val levels = VolumeReadback(::schedule, reads::addLast)

    private fun schedule(task: Runnable, delay: Long) {
        tasks.addLast(delay to task)
    }

    private fun runTimer(delay: Long) {
        val (actual, task) = tasks.removeFirst()
        assertEquals(delay, actual)
        task.run()
    }

    @Test
    fun rapidLinkedTapsSendOnlyOrderedVolumeKeysThenOneLiveBarRead() {
        val sent = mutableListOf<Int>()
        val requests = mutableListOf<String>()
        val network = DeviceTransport { peer, method, path, body ->
            assertEquals(bar.endpoint, peer)
            if (method == "PUT") {
                assertEquals("/key_command/", path)
                val key = body!!.rows("KEYLIST").single()
                assertEquals(5, key.getInt("CODESET"))
                assertEquals("KEYPRESS", key.string("ACTION"))
                sent += key.getInt("CODE")
                DeviceReply(json(), "pin")
            } else {
                assertEquals("GET", method)
                assertNull(body)
                requests += path
                val values = JSONArray()
                if (path.contains("/static/"))
                    values.put(json("CNAME" to "volume", "MAXIMUM" to 48))
                else {
                    values.put(json("CNAME" to "volume", "VALUE" to (12 + sent.size / 2)))
                    values.put(json("CNAME" to "mute", "VALUE" to if (sent.isEmpty()) "On" else "Off"))
                }
                DeviceReply(json("ITEMS" to values), "pin")
            }
        }
        var meter: DeviceVolume? = null
        val feedback = VolumeReadback(::schedule) { read ->
            val next = bar.meter(network, meter)
            if (read.accept()) meter = next
        }
        feedback.refresh()
        assertEquals(VolumeReading(12, 48, true), meter?.reading)
        assertEquals(2, requests.size)
        requests.clear()
        val keys = List(12) { if (it % 4 == 3) "down" else "up" }
        for (action in keys) {
            feedback.beginWrite()
            val result = controls.adjust(action, tv, bar.connect(network), false, route)
            assertEquals(VolumeResult(null, null), result)
            feedback.endWrite()
            feedback.refresh() // A regular poll during the burst cannot start a competing read.
        }
        assertEquals(keys.map { if (it == "up") 1 else 0 }, sent)
        repeat(keys.size - 1) { runTimer(250) }
        assertTrue(requests.isEmpty())
        runTimer(250)
        assertEquals(listOf(BAR_AUDIO + "audio"), requests)
        assertEquals(VolumeReading(18, 48, false), meter?.reading)
        assertTrue(tasks.isEmpty())
    }

    @Test
    fun aSlowReadingNeverOverlapsAnotherAndCannotDisconnectTheBarAfterAPress() {
        levels.refresh()
        repeat(4) { levels.refresh() }
        val first = reads.single()
        reads.clear()
        repeat(3) { levels.beginWrite() }
        repeat(2) { levels.endWrite() }
        assertTrue(tasks.isEmpty())
        levels.endWrite()
        runTimer(250)
        assertTrue(reads.isEmpty())
        assertFalse(first.accept(SocketTimeoutException()))
        assertTrue(reads.single().accept())
        assertFalse(first.accept())
        assertTrue(tasks.isEmpty())
    }

    @Test
    fun theLastWriteMustSettleEvenIfThePreviousReadFinishedEarly() {
        levels.refresh()
        levels.beginWrite()
        assertFalse(reads.removeFirst().accept())
        levels.refresh()
        assertTrue(reads.isEmpty())
        levels.endWrite()
        levels.refresh()
        assertTrue(reads.isEmpty())
        runTimer(250)
        assertTrue(reads.single().accept())
    }

    @Test
    fun aChangedAddressWaitsForThePreviousReadAndLeavingCancelsRechecks() {
        levels.refresh()
        val old = reads.removeFirst()
        assertFalse(old.obsolete)
        levels.refresh(fresh = true)
        assertTrue(old.obsolete)
        assertTrue(reads.isEmpty())
        assertFalse(old.accept())
        val current = reads.removeFirst()
        assertFalse(current.accept(IOException()))
        levels.clear()
        runTimer(750)
        assertTrue(reads.isEmpty())
        levels.refresh()
        val obsolete = reads.removeFirst()
        levels.clear()
        levels.refresh()
        assertFalse(obsolete.accept())
        assertTrue(reads.single().accept())
    }

    @Test
    fun briefErrorsGetOneReadOnlyConfirmationAndDoNotLoop() {
        for (error in listOf(IOException(), RemoteException("Busy", "BUSY"))) {
            levels.refresh()
            assertFalse(reads.removeFirst().accept(error))
            levels.refresh()
            assertTrue(reads.isEmpty())
            runTimer(750)
            assertTrue(reads.removeFirst().accept(error))
            assertTrue(tasks.isEmpty())
        }
        levels.refresh()
        assertFalse(reads.removeFirst().accept(IOException()))
        runTimer(750)
        assertTrue(reads.single().accept())
    }

    @Test
    fun deniedOrExpiredRequestsNeverGetAnImmediateRetry() {
        for (error in listOf(
            SSLException("TLS"), CertificateException(), SecurityException(), RemoteException("Denied", "UNAUTHORIZED"),
            ConnectionProblem(Guidance(R.string.issue_connect_lan)), SocketTimeoutException(),
            IOException(SSLException("TLS")), IOException(CertificateException()),
        )) {
            levels.refresh()
            assertTrue(reads.removeFirst().accept(error))
            assertTrue(tasks.isEmpty())
        }
    }

    @Test
    fun aLostKeyReplyAndRecheckCannotTriggerASecondWriteOrAnOldRetry() {
        var writes = 0
        val network = DeviceTransport { _, method, _, _ ->
            assertEquals("PUT", method)
            writes++
            throw IOException()
        }
        levels.refresh()
        assertFalse(reads.removeFirst().accept(IOException()))
        levels.beginWrite()
        val result = controls.adjust("down", tv, bar.connect(network), false, route)
        assertNotNull(result.soundbarError)
        levels.endWrite()
        runTimer(750)
        assertTrue(reads.isEmpty())
        runTimer(250)
        assertTrue(reads.single().accept())
        assertEquals(1, writes)
    }
}
