/**
 * Models a paired receiver, virtual clock and unreliable replies on the JVM. No I/O, stored
 * identities or Android clock. An unanswered request can be lost before or after execution.
 */
package app.lumoremote

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PointerStreamTest {
    @Test
    fun onlyAPairedTvWithAnExplicitVersionOneOfferGetsAPad() {
        val peer = Endpoint("fixture", 1, "pin", "paired")
        var item = json("VERSION" to 1, "AVAILABLE" to true)
        var calls = 0
        val network = DeviceTransport { _, verb, path, body ->
            calls++
            assertEquals("GET", verb)
            assertEquals("/lumo/pointer", path)
            assertNull(body)
            DeviceReply(json("ITEM" to item), "pin")
        }
        assertEquals(PointerStatus.UNSUPPORTED, Device(network, peer.copy(auth = null)).pointerStatus())
        assertEquals(PointerStatus.UNSUPPORTED, Device(network, peer.copy(pin = null)).pointerStatus())
        assertEquals(0, calls)
        val device = Device(network, peer)
        assertEquals(PointerStatus.AVAILABLE, device.pointerStatus())
        for (screen in listOf(json("VERSION" to 1), json("VERSION" to 1, "AVAILABLE" to false),
            json("VERSION" to 1, "AVAILABLE" to "true"))) {
            item = screen
            assertEquals(PointerStatus.UNAVAILABLE, device.pointerStatus())
        }
        for (invalid in listOf(json(), json("AVAILABLE" to true), json("VERSION" to 2, "AVAILABLE" to true))) {
            item = invalid
            assertEquals(PointerStatus.UNSUPPORTED, device.pointerStatus())
        }
        val old = Device(DeviceTransport { _, _, _, _ -> throw RemoteException("", "URI_NOT_FOUND") }, peer)
        assertEquals(PointerStatus.UNSUPPORTED, old.pointerStatus())
    }

    @Test
    fun neverMergeAcrossEdgesOrWheelAndSplitAtThirtyTwo() {
        val queue = PointerStream { -1 }
        queue.add(PointerEvent.Move(1, 4))
        queue.add(PointerEvent.Move(3, -2))
        queue.add(PointerEvent.Down(2))
        queue.add(PointerEvent.Move(-4, -2))
        queue.add(PointerEvent.Wheel(1, -40))
        queue.add(PointerEvent.Wheel(-1, -80))
        queue.add(PointerEvent.Up(2))
        repeat(40) { queue.add(PointerEvent.Cancel) }
        val body = queue.next(0)!!.body()
        assertEquals(1, body.getInt("VERSION"))
        assertEquals(4294967295L, body.getLong("VISIT"))
        assertEquals(1L, body.getLong("SEQ"))
        val events = body.rows("EVENTS")
        assertEquals(32, events.size)
        assertEquals(listOf("M", "D", "M", "W", "U", "X"), events.take(6).map { it.getString("T") })
        assertEquals(4, events.first().getInt("DX"))
        assertEquals(2, events.first().getInt("DY"))
        assertEquals(2, events[1].getInt("B"))
        assertEquals(-120, events[3].getInt("DY"))
        assertNull(queue.next(500))
        queue.answered(true)
        val rest = queue.next(501)!!
        assertEquals(2L, rest.sequence)
        assertEquals(13, rest.events.size)
    }

    @Test
    fun heldButtonUsesSendTimeAndLostReplyStartsWithReleaseEvenWithoutMoreMotion() {
        val queue = PointerStream { 15 }
        queue.add(PointerEvent.Down(1))
        val first = queue.next(7)!!
        queue.answered(true)
        assertEquals(357L, queue.wakeAt())
        assertNull(queue.next(356))
        assertTrue(queue.next(357)!!.events.isEmpty())
        queue.answered(false)
        val reset = queue.next(380)!!
        assertNotEquals(first.visit, reset.visit)
        assertEquals(1L, reset.sequence)
        assertEquals(listOf(PointerEvent.Cancel), reset.events)
        queue.answered(false)
        assertNull(queue.next(1400))
        queue.add(PointerEvent.Up(1))
        queue.add(PointerEvent.Move(3, 4))
        val next = queue.next(1500)!!
        assertNotEquals(reset.visit, next.visit)
        assertEquals(listOf(PointerEvent.Cancel, PointerEvent.Move(3, 4)), next.events)
        queue.close()
        assertNull(queue.next(1600))
        queue.answered(true)
        assertEquals(listOf(PointerEvent.Cancel), queue.next(1610)!!.events)
        queue.answered(true)
        assertTrue(queue.finished)
        assertNull(queue.wakeAt())
    }

    @Test
    fun refusedDragReleasesBeforeAReadAndCannotBringQueuedInputIntoAnotherScreen() {
        val stream = PointerStream { 1 }
        stream.add(PointerEvent.Down(1))
        val held = stream.next(0)!!
        assertTrue(stream.holding)
        stream.add(PointerEvent.Move(5, 0))
        stream.add(PointerEvent.Up(1))
        stream.add(PointerEvent.Down(2))
        stream.answered(false)
        stream.close()
        val release = stream.next(10)!!
        assertTrue(release.body().isPointerRelease())
        assertNotEquals(held.visit, release.visit)
        assertFalse(stream.holding)
        stream.answered(false)
        assertTrue(stream.finished)
        assertNull(stream.next(500))
    }

    @Test
    fun cancellingADragAndThenBackgroundingNeedsOnlyOneRelease() {
        val queue = PointerStream()
        queue.add(PointerEvent.Down(1))
        val press = queue.next(0)!!
        assertFalse(press.body().isPointerRelease())
        queue.answered(true)
        queue.add(PointerEvent.Cancel)
        assertTrue(queue.next(30)!!.body().isPointerRelease())
        queue.close()
        queue.answered(true)
        assertTrue(queue.finished)
        assertNull(queue.next(60))
        assertNull(queue.wakeAt())
    }

    @Test
    fun lostDownAbandonsItsReleaseButKeepsLaterMotionAndANewClick() {
        val queue = PointerStream()
        queue.add(PointerEvent.Down(1))
        val lost = queue.next(0)!!
        queue.add(PointerEvent.Up(1))
        queue.add(PointerEvent.Move(4, 1))
        queue.add(PointerEvent.Down(2))
        queue.add(PointerEvent.Up(2))
        queue.answered(false)
        val next = queue.next(100)!!
        assertNotEquals(lost.visit, next.visit)
        assertEquals(1L, next.sequence)
        assertFalse(next.body().isPointerRelease())
        assertEquals(
            listOf(PointerEvent.Cancel, PointerEvent.Move(4, 1), PointerEvent.Down(2), PointerEvent.Up(2)),
            next.events,
        )
    }

    @Test
    fun fourMillisecondSamplesRespectTheFrameBudgetAndTheFinalFractionOfAFrameDrains() {
        val queue = PointerStream()
        val times = mutableListOf<Long>()
        var x = 0
        var y = 0
        for (now in 0L..1020L) {
            if (now < 1000 && now % 4 == 0L) queue.add(PointerEvent.Move(1, -3))
            val batch = queue.next(now) ?: continue
            times.add(now)
            val move = batch.events.single() as PointerEvent.Move
            x += move.dx
            y += move.dy
            queue.answered(true)
        }
        assertTrue(times.size in 57..62)
        assertTrue(times.zipWithNext().all { (a, b) -> b - a >= 16 })
        assertEquals(250, x)
        assertEquals(-750, y)
        assertNull(queue.wakeAt())
    }

    @Test
    fun clickScrollStartAndReleaseFlushEarlyWithoutReorderingOrSlowingBluetooth() {
        val queue = PointerStream()
        val move = PointerEvent.Move(1, 2)
        val wheel = PointerEvent.Wheel(0, 12)
        queue.add(move)
        assertNotNull(queue.next(0))
        queue.answered(true, sentAt = 2)
        queue.add(move)
        assertNull(queue.next(4))
        assertEquals(19L, queue.wakeAt())
        queue.add(PointerEvent.Down(1))
        assertEquals(listOf(move, PointerEvent.Down(1)), queue.next(6)!!.events)
        queue.answered(true)
        queue.add(PointerEvent.Up(1))
        assertEquals(listOf(PointerEvent.Up(1)), queue.next(8)!!.events)
        queue.answered(true)
        queue.add(wheel)
        assertEquals(listOf(wheel), queue.next(10)!!.events)
        queue.answered(true)
        queue.add(wheel)
        assertNull(queue.next(12))
        queue.add(PointerEvent.Cancel)
        assertEquals(listOf(wheel, PointerEvent.Cancel), queue.next(14)!!.events)
        queue.add(move)
        assertNull(queue.next(40))
        queue.answered(true)
        assertEquals(listOf(move), queue.next(64)!!.events)
        queue.answered(true)
        queue.add(move)
        queue.close()
        assertEquals(listOf(PointerEvent.Cancel), queue.next(66)!!.events)
    }

    @Test
    fun thousandGesturesWithJitterAndLossBeforeAndAfterReceipt() {
        val rng = Random(7281)
        val queue = PointerStream { rng.nextInt() }
        val expected = IntArray(4)
        val received = IntArray(4)
        val actions = mutableListOf<PointerEvent.Down>()
        val delivered = mutableListOf<PointerEvent.Down>()
        val requests = mutableSetOf<Pair<Long, Long>>()
        var held = 0
        var now = 0L
        var answerAt: Long? = null
        var success = true
        var recovery = false
        var previous = -1L
        var losses = 0
        var uncertain = 0

        fun count(event: PointerEvent, totals: IntArray, sign: Int) {
            when (event) {
                is PointerEvent.Move -> { totals[0] += sign * event.dx; totals[1] += sign * event.dy }
                is PointerEvent.Wheel -> { totals[2] += sign * event.dx; totals[3] += sign * event.dy }
                else -> Unit
            }
        }

        fun tick() {
            if (answerAt == now) {
                queue.answered(success)
                answerAt = null
            }
            val batch = queue.next(now) ?: return
            assertNull(answerAt)
            assertTrue(requests.add(batch.visit to batch.sequence))
            assertTrue(batch.events.size <= 32)
            if (recovery) {
                assertNotEquals(previous, batch.visit)
                assertEquals(1L, batch.sequence)
                assertEquals(PointerEvent.Cancel, batch.events.first())
            }
            previous = batch.visit
            val loss = if (batch.events == listOf(PointerEvent.Cancel)) 2 else rng.nextInt(16)
            success = loss >= 2
            recovery = !success
            answerAt = now + rng.nextInt(1, 28) * 10L
            if (loss == 0) {
                losses++
                batch.events.forEach { count(it, expected, -1) }
                return
            }
            if (loss == 1) uncertain++
            for (event in batch.events) {
                count(event, received, 1)
                when (event) {
                    is PointerEvent.Down -> {
                        assertEquals(0, held)
                        held = event.button
                        delivered.add(event)
                    }
                    is PointerEvent.Up -> { assertEquals(held, event.button); held = 0 }
                    PointerEvent.Cancel -> held = 0
                    else -> Unit
                }
            }
        }

        val pad = TouchpadGestures(5f, 500L, 300L) { event ->
            if (event is PointerEvent.Down) actions.add(event)
            count(event, expected, 1)
            queue.add(event)
            tick()
        }
        fun advance(steps: Int) {
            repeat(steps) {
                now += 10
                tick()
            }
        }

        repeat(1000) {
            advance(rng.nextInt(2, 55))
            var x = rng.nextInt(40, 100).toFloat()
            var y = rng.nextInt(40, 100).toFloat()
            pad.touch(now, 1, x, y)
            advance(rng.nextInt(1, 8))
            val kind = rng.nextInt(6)
            if (kind >= 4) {
                pad.lift(now)
                advance(10)
                pad.touch(now, 1, x, y)
            }
            if (kind == 1 || kind >= 4) {
                advance(50)
                pad.hold(now)
            }
            if (kind >= 2) {
                val fingers = if (kind == 2) 2 else 1
                repeat(rng.nextInt(6, 25)) {
                    advance(rng.nextInt(1, 5))
                    x += rng.nextInt(-6, 7)
                    y += rng.nextInt(-6, 7)
                    pad.touch(now, fingers, x, y)
                }
            }
            if (kind >= 4) advance(80)
            if (kind == 5) pad.cancel() else pad.lift(now)
        }
        advance(200)
        assertEquals(0, held)
        queue.close()
        advance(50)
        assertTrue(queue.finished)
        assertTrue(losses > 50 && uncertain > 50)
        assertArrayEquals(expected, received)
        assertTrue(delivered.isNotEmpty())
        val source = actions.iterator()
        for (button in delivered) {
            do { assertTrue("Every click must have a distinct source, in order", source.hasNext()) }
            while (source.next() !== button)
        }
        assertEquals(0, held)
    }
}
