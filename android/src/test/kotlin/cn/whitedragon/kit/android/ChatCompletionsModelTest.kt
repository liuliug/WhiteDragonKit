package cn.whitedragon.kit.android

import cn.whitedragon.kit.Fault
import cn.whitedragon.kit.ModelCallback
import cn.whitedragon.kit.TurnId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.SocketTimeoutException
import java.net.URL
import java.security.cert.Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection

class ChatCompletionsModelTest {
    private val turn = TurnId("test", 1, 1)
    private val endpoint = "https://relay.example/stream"
    private val first = """data: {"choices":[{"index":0,"delta":{"content":"你好"}}]}""" + "\n\n"
    private val end = """data: {"choices":[{"delta":{},"finish_reason":"stop"}]}""" + "\n\ndata: [DONE]\n\n"

    @Test fun firstDeltaArrivesBeforeTheServerSendsItsEndMarker() {
        val pipe = PipedInputStream()
        val connection = FakeHttps(pipe)
        val recorded = Recorded()
        PipedOutputStream(pipe).use { server ->
            ChatCompletionsModel(endpoint, "model", { "temporary" }) { connection }.use { model ->
                model.stream(turn, "request", recorded)
                server.write(first.toByteArray())
                server.flush()
                assertTrue(recorded.firstDelta.await(3, TimeUnit.SECONDS))
                assertEquals(listOf("0:你好"), recorded.events)
                server.write(end.toByteArray())
                server.flush()
                assertEquals(listOf("0:你好", "done:1"), recorded.await())
            }
        }
    }

    @Test fun requestAndStreamOnlyExposeOrderedSpokenContent() {
        val source = ": keep-alive\r\n\r\n" +
            """data: {"choices":[{"delta":{"role":"assistant","reasoning_content":"private"}}]}""" +
            "\r\n\r\n" + first +
            "data: {\"choices\":\r\ndata: [{\"delta\":{\"content\":\"！\"}}]}\r\n\r\n" + end
        val connection = FakeHttps(source.byteInputStream())
        val result = run(connection, "https://api.deepseek.com/chat/completions")
        assertEquals(listOf("0:你好", "1:！", "done:2"), result)
        assertFalse(connection.instanceFollowRedirects)
        assertEquals("POST", connection.requestMethod)
        assertEquals("text/event-stream", connection.getRequestProperty("Accept"))
        assertEquals("Bearer temporary", connection.getRequestProperty("Authorization"))
        val request = JSONObject(connection.sent.toString("UTF-8"))
        assertTrue(request.getBoolean("stream"))
        assertEquals("disabled", request.getJSONObject("thinking").getString("type"))
        assertEquals("deepseek-flash", request.getString("model"))
        assertEquals("一行\n两行", request.getJSONArray("messages").getJSONObject(1).getString("content"))
        assertFalse(request.toString().contains("temporary"))
    }

    @Test fun relayKeepsItsPathAndFetchesFreshCredentialsPerCall() {
        val ids = AtomicInteger()
        val urls = CopyOnWriteArrayList<String>()
        val connections = CopyOnWriteArrayList<FakeHttps>()
        ChatCompletionsModel(endpoint, "relay-model", { "short-${ids.incrementAndGet()}" }) { url ->
            urls += url.toString()
            FakeHttps((first + end).byteInputStream()).also { connections += it }
        }.use { model ->
            repeat(2) { i ->
                val recorded = Recorded()
                model.stream(turn.copy(number = i + 1L), "request", recorded)
                assertEquals(listOf("0:你好", "done:1"), recorded.await())
            }
        }
        assertEquals(listOf(endpoint, endpoint), urls)
        assertEquals(listOf("Bearer short-1", "Bearer short-2"),
            connections.map { it.getRequestProperty("Authorization") })
        assertTrue(connections.all { !JSONObject(it.sent.toString("UTF-8")).has("thinking") })
    }

    @Test fun missingTerminatorOrFinishAndMalformedFramesFailClosed() {
        for (source in listOf(
            first, first + "data: [DONE]\n\n", end,
            first + "data: {bad\n\n",
            first + end.substringBefore("data: [DONE]") + first + end,
            "data: " + "x".repeat(65_537) + "\n\n",
            first.replace("你好", "x".repeat(16_385)) + end
        )) {
            assertEquals("error:PROTOCOL", run(FakeHttps(source.byteInputStream())).last())
        }
        val invalidUtf8 = byteArrayOf(0xc3.toByte(), 0x28)
        assertEquals(listOf("error:PROTOCOL"), run(FakeHttps(invalidUtf8.inputStream())))
    }

    @Test fun serviceErrorsAndTruncationNeverCountAsCompletion() {
        for (source in listOf(
            first + end.replace("stop", "length"),
            first + "data: {\"error\":{\"message\":\"private\"},\"choices\":[]}\n\n"
        )) {
            assertEquals(listOf("0:你好", "error:MODEL"), run(FakeHttps(source.byteInputStream())))
        }
        for ((status, fault) in mapOf(302 to Fault.MODEL, 401 to Fault.AUTH, 429 to Fault.RATE_LIMIT)) {
            val response = FakeHttps((first + end).byteInputStream(), status)
            assertEquals(listOf("error:$fault"), run(response))
        }
        val timeout = FakeHttps(object : InputStream() {
            override fun read(): Int = throw SocketTimeoutException("private")
        })
        assertEquals(listOf("error:TIMEOUT"), run(timeout))
    }

    @Test fun invalidConfigNeverOpensAConnection() {
        val opened = AtomicInteger()
        for ((url, secret) in listOf(
            "http://relay.example/path" to "ok",
            "https://user@relay.example/path" to "ok",
            "https://relay.example/path?q=v" to "ok",
            "https://relay.example/path/../next" to "ok",
            endpoint to "bad\r\nvalue",
            endpoint to ""
        )) {
            ChatCompletionsModel(url, "model", { secret }) {
                opened.incrementAndGet()
                FakeHttps(first.byteInputStream())
            }.use { model ->
                val recorded = Recorded()
                model.stream(turn, "request", recorded)
                assertEquals(listOf("error:CONFIG"), recorded.await())
            }
        }
        assertEquals(0, opened.get())
    }

    @Test fun cancelledReadCannotBlockOrAffectNewTurnEvenIfSocketIgnoresInterrupt() {
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val input = object : ByteArrayInputStream((first + end).toByteArray()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                reading.countDown()
                while (release.count > 0) {
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) return -1
                    } catch (_: InterruptedException) {
                        // Simulate a vendor socket that ignores interrupts and returns stale data.
                    }
                }
                return super.read(b, off, len)
            }
            override fun close() { closed.countDown() }
        }
        val old = FakeHttps(input)
        val next = FakeHttps((first + end).byteInputStream())
        val connections = listOf(old, next).iterator()
        val model = ChatCompletionsModel(endpoint, "model", { "temporary" }) { connections.next() }
        val stale = Recorded()
        try {
            val call = model.stream(turn, "old", stale)
            assertTrue(reading.await(3, TimeUnit.SECONDS))
            call.cancel()
            call.cancel()
            assertTrue(old.disconnected.await(3, TimeUnit.SECONDS))
            val current = Recorded()
            model.stream(TurnId("test", 2, 2), "next", current)
            assertEquals(listOf("0:你好", "done:1"), current.await())
        } finally {
            release.countDown()
            model.close()
            model.close()
        }
        assertTrue(closed.await(3, TimeUnit.SECONDS))
        assertTrue(stale.events.isEmpty())
        assertEquals(1, old.disconnectCount.get())
        val afterClose = Recorded()
        model.stream(turn, "too late", afterClose)
        assertEquals(listOf("error:MODEL"), afterClose.await())
    }

    private fun run(connection: FakeHttps, url: String = endpoint): List<String> {
        val recorded = Recorded()
        ChatCompletionsModel(url, "deepseek-flash", { "temporary" }) { connection }.use { model ->
            model.stream(turn, "一行\n两行", recorded)
            recorded.await()
        }
        assertTrue(connection.disconnected.await(3, TimeUnit.SECONDS))
        return recorded.events
    }

    private class Recorded : ModelCallback {
        val events = CopyOnWriteArrayList<String>()
        val firstDelta = CountDownLatch(1)
        private val terminal = CountDownLatch(1)
        override fun delta(sequence: Int, text: String) {
            events += "$sequence:$text"
            firstDelta.countDown()
        }
        override fun completed(nextSequence: Int) {
            events += "done:$nextSequence"
            terminal.countDown()
        }
        override fun failed(error: Fault) {
            events += "error:$error"
            terminal.countDown()
        }
        fun await(): List<String> {
            assertTrue(terminal.await(3, TimeUnit.SECONDS))
            return events.toList()
        }
    }

    private class FakeHttps(private val body: InputStream, private val status: Int = 200) :
        HttpsURLConnection(URL("https://relay.example/stream")) {
        val sent = ByteArrayOutputStream()
        val disconnected = CountDownLatch(1)
        val disconnectCount = AtomicInteger()
        override fun getInputStream() = body
        override fun getOutputStream() = sent
        override fun getResponseCode() = status
        override fun getContentType() = "text/event-stream; charset=utf-8"
        override fun disconnect() {
            disconnectCount.incrementAndGet()
            disconnected.countDown()
        }
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = ""
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }
}
