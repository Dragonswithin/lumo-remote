/**
 * The far end of a Bluetooth channel for JVM tests: fragmented in-memory pipes, a TLS server with a
 * certificate made for the run, and minimal HTTP framing. Server jobs run on daemon threads and
 * report through their task. No sockets, Android services or devices.
 */
package app.lumoremote

import java.io.DataInputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

internal enum class Stage { CONNECT, WRITE, READ }

/** Hangs in one phase until it is closed, as a radio without an answer does. */
internal class BlockedLink(private val stage: Stage) : BluetoothLink {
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

internal class MemoryLink(override val transmitSize: Int) : BluetoothLink {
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
        val engine = BluetoothFixture.serverContext.createSSLEngine().apply {
            useClientMode = false
            enabledProtocols = arrayOf(protocol)
        }
        return PinnedStream(engine, toServer, serverOutput, 97)
    }

    fun serve(protocol: String = "TLSv1.3", handle: (PinnedStream) -> Unit) = BluetoothFixture.background {
        serverOutput.use { handle(server(protocol)) }
    }
}

internal object BluetoothFixture {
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
