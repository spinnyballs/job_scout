package com.jobscout.android.network

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicInteger

/** Pairing from a QR code: try the PC's addresses in turn, but never send a code twice. */
class PairWithFirstReachableTest {

    // A stand-in for the PC: answers every request to /api/sync/pair with [status] and [body].
    // (Plain sockets, because the JDK's HttpServer isn't on Android's unit-test classpath.)
    private lateinit var server: ServerSocket
    private val hits = AtomicInteger()
    @Volatile private var status = 200
    @Volatile private var body = """{"ok":true,"token":"tok-123","device_id":"d1","device_name":"Pixel"}"""
    @Volatile private var lastRequest = ""

    private val serverUrl get() = "http://127.0.0.1:${server.localPort}"

    /** An address on this machine where nothing is listening, like a PC address on another network. */
    private val deadUrl: String = ServerSocket(0).use { "http://127.0.0.1:${it.localPort}" }

    @Before
    fun startPc() {
        server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (true) {
                val socket = try { server.accept() } catch (e: SocketException) { break }
                socket.use { s ->
                    val input = s.getInputStream().bufferedReader()
                    val requestLine = input.readLine().orEmpty()
                    var length = 0
                    while (true) {
                        val header = input.readLine().orEmpty()
                        if (header.isEmpty()) break
                        if (header.startsWith("Content-Length:", ignoreCase = true)) {
                            length = header.substringAfter(':').trim().toInt()
                        }
                    }
                    val chars = CharArray(length)
                    var read = 0
                    while (read < length) read += input.read(chars, read, length - read).takeIf { it > 0 } ?: break
                    if (requestLine.startsWith("POST /api/sync/pair ")) {
                        hits.incrementAndGet()
                        lastRequest = String(chars)
                    }
                    val bytes = body.toByteArray()
                    val reason = if (status == 200) "OK" else "Error"
                    val out = s.getOutputStream()
                    out.write(
                        ("HTTP/1.1 $status $reason\r\nContent-Type: application/json\r\n" +
                            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray()
                    )
                    out.write(bytes)
                    out.flush()
                }
            }
        }.apply { isDaemon = true }.start()
    }

    @After
    fun stopPc() = server.close()

    @Test
    fun skipsAnAddressThatDoesNotAnswer() = runBlocking {
        val (url, token) = SyncClient.pairWithFirstReachable(listOf(deadUrl, serverUrl), "123456", "Pixel 8")
        assertEquals(serverUrl, url)
        assertEquals("tok-123", token)
        assertEquals(1, hits.get())
        assertTrue(lastRequest.contains("\"code\":\"123456\"") && lastRequest.contains("\"device_name\":\"Pixel 8\""))
    }

    @Test
    fun stopsAtThePcsAnswerEvenWhenItIsNo() {
        status = 401
        body = """{"detail":"Wrong pairing code."}"""
        val e = assertThrows(IllegalStateException::class.java) {
            runBlocking { SyncClient.pairWithFirstReachable(listOf(serverUrl, serverUrl), "123456", "Pixel 8") }
        }
        assertEquals("Pairing failed: Wrong pairing code.", e.message)
        assertEquals(1, hits.get())
    }

    @Test
    fun saysWhichAddressesItTriedWhenNoneAnswer() {
        val e = assertThrows(DesktopUnreachableException::class.java) {
            runBlocking { SyncClient.pairWithFirstReachable(listOf(deadUrl), "123456", "Pixel 8") }
        }
        assertTrue(e.message!!.contains(deadUrl.removePrefix("http://")))
        assertTrue(e.message!!.contains("same Wi-Fi"))
    }
}
