/**
 * Runs real TLS between two JVM engines over fragmented in-memory pipes. Synthetic keys and
 * tokens stay in memory. No sockets, Android services or devices. Bounded waits fail the test
 * on stalled handshakes, repeated writes or cancellation that fails to release a worker.
 */
package app.lumoremote

import java.io.DataInputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import org.junit.Assert.*
import org.junit.Test

class BluetoothChannelTest {
    private val peer = Endpoint("192.168.3.4", 7345, SmartCastProtocol.sha256Hex(identity.peer.encoded), "test-token")

    @Test
    fun aKeyOvertakesAWaitingAppListWithoutInterruptingTheCurrentExchange() {
        checkPriority("GET", APP_LIST_PATH)
    }

    @Test
    fun keysOvertakeLibraryCommandsAndPolls() {
        checkPriority("PUT", LIBRARY_PATH)
        checkPriority("GET", "$LIBRARY_PATH?VISIT=${"a".repeat(32)}&SEQ=1")
    }

    private fun checkPriority(deferredMethod: String, deferredPath: String) {
        val link = MemoryLink(512)
        val firstRequest = CountDownLatch(1)
        val release = CountDownLatch(1)
        val received = mutableListOf<String>()
        val server = link.serve { tls ->
            repeat(3) { index ->
                received.add(request(tls).substringBefore(" HTTP/1.1"))
                if (index == 0) {
                    firstRequest.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                }
                tls.send(reply("""{"STATUS":{"RESULT":"SUCCESS"}}"""))
            }
        }
        // The first active check holds the queue lock. Each caller must enter the queue
        // before the following caller or the finishing exchange can acquire that lock.
        val joining = ThreadLocal<CountDownLatch>()
        val workers = Executors.newFixedThreadPool(3)
        val channel = BluetoothChannel(peer, active = {
            joining.get()?.countDown()
            true
        }) { link }
        try {
            fun enqueue(method: String, path: String) = CountDownLatch(1).let { entered ->
                val task = workers.submit<DeviceReply> {
                    joining.set(entered)
                    val body = when {
                        method == "GET" -> null
                        path == LIBRARY_PATH -> json("OP" to "LIST")
                        else -> json("key" to 1)
                    }
                    channel.exchange(method, path, body, TIMEOUT)
                }
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                task
            }
            val first = enqueue("GET", "/state")
            assertTrue(firstRequest.await(5, TimeUnit.SECONDS))
            assertThrows(ChannelBusy::class.java) { channel.exchange("GET", APP_LIST_PATH, null, 10) }
            val deferred = enqueue(deferredMethod, deferredPath)
            val key = enqueue("PUT", KEY_COMMAND)
            release.countDown()
            for (request in listOf(first, key, deferred, server)) request.get(5, TimeUnit.SECONDS)
            assertEquals(listOf("GET /state", "PUT $KEY_COMMAND", "$deferredMethod $deferredPath"), received)
            assertFalse(channel.closed)
        } finally {
            release.countDown()
            channel.close()
            workers.shutdownNow()
        }
    }

    @Test
    fun onlyTheLatestTouchpadStateIsAppliedWhenTheLinkConnects() {
        for (open in listOf(true, false)) {
            val link = MemoryLink(512)
            val server = link.serve { tls ->
                request(tls)
                tls.send(reply("""{"STATUS":{"RESULT":"SUCCESS"}}"""))
            }
            var created = false
            val channel = BluetoothChannel(peer) {
                created = true
                link
            }
            channel.use {
                channel.pointer(!open)
                assertFalse(created)
                link.connecting = {
                    channel.pointer(open)
                    assertTrue(link.hints.isEmpty())
                }
                channel.open(TIMEOUT)
                assertEquals(if (open) listOf(true) else emptyList<Boolean>(), link.hints)
                channel.pointer(true)
                channel.exchange("GET", "/state", null, TIMEOUT)
                channel.pointer(false)
            }
            channel.pointer(true)
            assertEquals(listOf(true, false), link.hints)
            server.get(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun fragmentedRequestsAndRepliesKeepOnePinnedChannelUntilTheServerCloses() {
        val link = MemoryLink(61)
        val opened = CountDownLatch(1)
        val body = json("VALUE" to "é".repeat(350))
        val server = link.serve { tls ->
            assertTrue(opened.await(5, TimeUnit.SECONDS))
            val get = request(tls)
            assertTrue(get.startsWith("GET /state HTTP/1.1\r\nHost: 192.168.3.4:7345\r\n"))
            assertTrue(get.contains("\r\nAUTH: test-token\r\n"))
            val refusal = """{"STATUS":{"RESULT":"URI_NOT_FOUND"}}"""
            tls.send(reply(refusal))
            val put = request(tls)
            assertTrue(put.startsWith("PUT /key_command/ HTTP/1.1\r\n"))
            assertTrue(put.endsWith("\r\n\r\n$body"))
            val result = json("STATUS" to json("RESULT" to "SUCCESS"), "label" to "x".repeat(18_000))
            tls.send(reply(result.toString(), close = true))
        }
        var created = 0
        BluetoothChannel(peer) {
            created++
            link
        }.use { channel ->
            channel.open(TIMEOUT)
            channel.open(TIMEOUT)
            opened.countDown()
            val error = assertThrows(RemoteException::class.java) {
                channel.exchange("GET", "/state", null, TIMEOUT)
            }
            assertTrue(error.notOffered)
            assertFalse(channel.closed)
            val response = channel.exchange("PUT", "/key_command/", body, TIMEOUT)
            assertEquals(18_000, response.data.getString("label").length)
            assertEquals(peer.pin, response.pin)
            assertTrue(channel.closed)
            assertThrows(IOException::class.java) { channel.open(TIMEOUT) }
        }
        server.get(5, TimeUnit.SECONDS)
        assertEquals(1, created)
        assertEquals(61, link.largestWrite)
    }

    @Test
    fun aChangedCertificateFailsBeforeTheFirstRequestAndCannotBeRetried() {
        val link = MemoryLink(2048)
        val server = background {
            try {
                val tls = link.server()
                tls.read()
                fail("Unexpected application data after pin rejection")
            } catch (_: IOException) {
                // The client closes the raw transport during the handshake.
            } finally {
                link.serverOutput.close()
            }
        }
        val wrong = peer.copy(pin = SmartCastProtocol.sha256Hex(identity.root.encoded))
        BluetoothChannel(wrong) { link }.use { channel ->
            assertThrows(SSLException::class.java) { channel.exchange("GET", "/state", null, TIMEOUT) }
            assertThrows(IOException::class.java) { channel.open(TIMEOUT) }
        }
        server.get(5, TimeUnit.SECONDS)
    }

    @Test
    fun midReplyEofNeverReplaysAPutAndLargeSdusAreCapped() {
        val link = MemoryLink(2048)
        val server = link.serve("TLSv1.2") { tls ->
            val put = request(tls)
            assertTrue(put.startsWith("PUT /change "))
            tls.send("HTTP/1.1 200 OK\r\nContent-Length: 42\r\n\r\n{".toByteArray())
        }
        var created = 0
        BluetoothChannel(peer) {
            created++
            link
        }.use { channel ->
            assertThrows(EOFException::class.java) {
                channel.exchange("PUT", "/change", json("name" to "a".repeat(1200)), TIMEOUT)
            }
            assertThrows(IOException::class.java) { channel.exchange("GET", "/state", null, TIMEOUT) }
        }
        server.get(5, TimeUnit.SECONDS)
        assertEquals(1, created)
        assertEquals(512, link.largestWrite)
    }

    @Test
    fun missingOrMalformedCredentialsAndOtherMakersNeverReachTheLink() {
        val invalid = listOf(
            peer.copy(pin = null), peer.copy(pin = "x".repeat(64)), peer.copy(auth = null), peer.copy(auth = " "),
            peer.copy(auth = "x\r\nHost: example.com"), peer.copy(maker = DeviceMaker.SAMSUNG),
            peer.copy(host = "example.com"), peer.copy(host = "8.8.8.8"), peer.copy(port = 0),
        )
        for (device in invalid) {
            assertThrows(IllegalArgumentException::class.java) {
                BluetoothChannel(device) { error("Invalid endpoint reached Bluetooth") }.use { it.open(TIMEOUT) }
            }
        }
        assertThrows(IllegalArgumentException::class.java) { PinnedTls(null).streamEngine() }
    }

    @Test
    fun concurrentCloseInterruptsConnectHandshakeWriteAndHandshakeRead() {
        for (stage in Stage.entries) {
            val link = BlockedLink(stage)
            BluetoothChannel(peer) { link }.use { channel ->
                val opening = background { channel.open(TIMEOUT) }
                assertTrue("Waiting for $stage", link.blocked.await(5, TimeUnit.SECONDS))
                // A caller still in the queue can time out without interfering with this exchange.
                assertThrows(SocketTimeoutException::class.java) { channel.open(10) }
                assertEquals(1L, link.closed.count)
                channel.close()
                val failure = assertThrows(ExecutionException::class.java) { opening.get(2, TimeUnit.SECONDS) }
                assertTrue(failure.cause is IOException)
                assertThrows(IOException::class.java) { channel.open(TIMEOUT) }
            }
        }
    }

    @Test
    fun closingDuringAllocationDiscardsTheLinkBeforeItCanConnect() {
        val creating = CountDownLatch(1)
        val allocated = CountDownLatch(1)
        val link = BlockedLink(Stage.CONNECT)
        BluetoothChannel(peer) {
            creating.countDown()
            check(allocated.await(5, TimeUnit.SECONDS))
            link
        }.use { channel ->
            val opening = background { channel.open(TIMEOUT) }
            assertTrue(creating.await(5, TimeUnit.SECONDS))
            channel.close()
            allocated.countDown()
            val failure = assertThrows(ExecutionException::class.java) { opening.get(2, TimeUnit.SECONDS) }
            assertTrue(failure.cause is IOException)
            assertEquals(1L, link.blocked.count)
            assertEquals(0L, link.closed.count)
        }
    }

    @Test
    fun aDeadlineClosesTheRawChannelAndLaterCallsFail() {
        val link = BlockedLink(Stage.READ)
        BluetoothChannel(peer) { link }.use { channel ->
            assertThrows(SocketTimeoutException::class.java) { channel.open(500) }
            assertTrue(link.closed.await(2, TimeUnit.SECONDS))
            assertThrows(IOException::class.java) { channel.open(TIMEOUT) }
        }
    }

    private enum class Stage { CONNECT, WRITE, READ }

    private class BlockedLink(private val stage: Stage) : BluetoothLink {
        val blocked = CountDownLatch(1)
        val closed = CountDownLatch(1)
        override val transmitSize = 512
        override fun connect() {
            if (stage == Stage.CONNECT) block()
        }
        override val input = object : InputStream() {
            override fun read(): Int = block()
        }
        override val output = object : OutputStream() {
            override fun write(value: Int) {
                if (stage == Stage.WRITE) block()
            }
        }
        private fun block(): Nothing {
            blocked.countDown()
            check(closed.await(5, TimeUnit.SECONDS))
            throw IOException("Closed")
        }
        override fun close() = closed.countDown()
    }

    private class MemoryLink(override val transmitSize: Int) : BluetoothLink {
        private val toClient = PipedInputStream(65536)
        private val toServer = PipedInputStream(65536)
        val serverOutput = PipedOutputStream(toClient)
        var largestWrite = 0
        override val input = object : FilterInputStream(toClient) {
            override fun read(bytes: ByteArray, offset: Int, length: Int) =
                super.read(bytes, offset, minOf(13, length))
        }
        override val output = object : FilterOutputStream(PipedOutputStream(toServer)) {
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                largestWrite = maxOf(largestWrite, length)
                out.write(bytes, offset, length)
            }
        }

        val hints = mutableListOf<Boolean>()
        var connecting: () -> Unit = {}
        override fun connect() = connecting()
        override fun pointer(open: Boolean) {
            hints.add(open)
        }
        override fun close() {
            output.close()
            input.close()
        }

        fun server(protocol: String = "TLSv1.3"): PinnedStream {
            val engine = serverContext.createSSLEngine().apply {
                useClientMode = false
                enabledProtocols = arrayOf(protocol)
            }
            return PinnedStream(engine, toServer, serverOutput, 97)
        }

        fun serve(protocol: String = "TLSv1.3", handle: (PinnedStream) -> Unit) = background {
            serverOutput.use { handle(server(protocol)) }
        }
    }

    private companion object {
        const val TIMEOUT = 10_000
        val identity = TestCastIdentity()
        val serverContext: SSLContext = run {
            val secret = CharArray(0)
            val keys = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                setKeyEntry("test", identity.tls.private, secret, arrayOf(identity.peer, identity.root))
            }
            val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            managers.init(keys, secret)
            SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
        }

        fun background(job: () -> Unit): FutureTask<Unit> {
            val task = FutureTask { job() }
            Thread(task).apply { isDaemon = true }.start()
            return task
        }

        fun request(input: InputStream): String {
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                check(head.length < 8192)
                head.append(input.read().toChar())
            }
            val size = head.toString().lineSequence().firstOrNull { it.startsWith("Content-Length: ") }
                ?.substringAfter(": ")?.toInt() ?: 0
            val body = ByteArray(size)
            DataInputStream(input).readFully(body)
            return head.toString() + body.decodeToString()
        }

        fun reply(body: String, close: Boolean = false): ByteArray {
            val bytes = body.toByteArray()
            val end = if (close) "Connection: close\r\n" else ""
            return "HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\n$end\r\n".toByteArray() + bytes
        }
    }
}
