package cn.whitedragon.kit.android

import cn.whitedragon.kit.Cancel
import cn.whitedragon.kit.Fault
import cn.whitedragon.kit.Model
import cn.whitedragon.kit.ModelCallback
import cn.whitedragon.kit.TurnId
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.nio.charset.CharacterCodingException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection

/**
 * One independent HTTPS request per turn. Pass a complete URL and a credential provider
 * that can run on a worker thread. In distributed apps, use a trusted relay with short-lived tokens.
 */
class ChatCompletionsModel internal constructor(
    private val endpoint: String,
    private val model: String,
    private val credential: () -> String,
    private val open: (URL) -> HttpsURLConnection
) : Model {
    constructor(endpoint: String, model: String, credential: () -> String) :
        this(endpoint, model, credential, { it.openConnection() as HttpsURLConnection })

    // A slow socket close must not hold up the next request or the Android main thread.
    private val workers = ThreadPoolExecutor(
        0, 4, 20, TimeUnit.SECONDS, SynchronousQueue(),
        { job -> Thread(job, "WDKit-model").apply { isDaemon = true } }
    )
    private val disconnects = ThreadPoolExecutor(
        0, 2, 20, TimeUnit.SECONDS, ArrayBlockingQueue(4),
        { job -> Thread(job, "WDKit-disconnect").apply { isDaemon = true } }
    )
    private val calls = mutableSetOf<Call>()
    private var closed = false

    override fun stream(turn: TurnId, prompt: String, callback: ModelCallback): Cancel {
        val call = Call(prompt, callback)
        synchronized(calls) {
            if (!closed) {
                calls.add(call)
                try {
                    workers.execute(call.work)
                    return call
                } catch (_: RejectedExecutionException) {
                    calls.remove(call)
                }
            }
        }
        callback.failed(Fault.MODEL)
        return Cancel {}
    }

    override fun close() {
        val active = synchronized(calls) {
            if (closed) return
            closed = true
            calls.toList()
        }
        active.forEach { it.cancel() }
        workers.shutdownNow()
        disconnects.shutdown()
    }

    // The session gives each call a callback bound to its own TurnId.
    private inner class Call(private val prompt: String, private val callback: ModelCallback) : Cancel {
        private val stopped = AtomicBoolean()
        private val connection = AtomicReference<HttpsURLConnection?>()
        val work = FutureTask<Unit> { execute() }

        override fun cancel() {
            if (!stopped.compareAndSet(false, true)) return
            work.cancel(true)
            synchronized(calls) { calls.remove(this) }
            if (connection.get() != null) {
                try {
                    disconnects.execute { disconnect() }
                } catch (_: RejectedExecutionException) {
                    // The request worker also disconnects in finally, including during shutdown.
                }
            }
        }

        private fun disconnect() {
            val http = connection.getAndSet(null) ?: return
            try {
                http.disconnect()
            } catch (_: RuntimeException) {
                // Some Android HTTP implementations throw when a socket is already closed.
            }
        }

        private fun checkActive() {
            if (stopped.get()) throw InterruptedException()
        }

        private fun execute() {
            try {
                val count = request()
                if (stopped.compareAndSet(false, true)) callback.completed(count)
            } catch (failure: Exception) {
                if (stopped.compareAndSet(false, true)) callback.failed(classify(failure))
            } finally {
                synchronized(calls) { calls.remove(this) }
                disconnect()
            }
        }

        private fun request(): Int {
            checkActive()
            val url = validatedEndpoint(endpoint)
            val body = requestBody(url, model, prompt)
            val token = try {
                credential()
            } catch (_: Exception) {
                throw Failure(Fault.CONFIG)
            }
            if (token.isEmpty() || token.length > 4096 || token.any { it !in '!'..'~' }) {
                throw Failure(Fault.CONFIG)
            }
            checkActive()
            val http = open(url)
            connection.set(http)
            checkActive()
            http.instanceFollowRedirects = false
            http.useCaches = false
            http.connectTimeout = 8_000
            http.readTimeout = 20_000
            http.requestMethod = "POST"
            http.doOutput = true
            http.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            http.setRequestProperty("Accept", "text/event-stream")
            http.setRequestProperty("Authorization", "Bearer " + token)
            http.setFixedLengthStreamingMode(body.size)
            checkActive()
            http.outputStream.use { it.write(body) }
            checkActive()
            when (http.responseCode) {
                200 -> Unit
                401, 403 -> throw Failure(Fault.AUTH)
                408, 504 -> throw Failure(Fault.TIMEOUT)
                429 -> throw Failure(Fault.RATE_LIMIT)
                else -> throw Failure(Fault.MODEL)
            }
            if (!http.contentType?.substringBefore(';')?.trim().equals("text/event-stream", true)) {
                throw Failure(Fault.PROTOCOL)
            }
            return http.inputStream.use { input ->
                CompletionStream { index, text ->
                    checkActive()
                    callback.delta(index, text)
                }.read(input)
            }
        }
    }
}

private class Failure(val fault: Fault) : IOException()

private fun classify(failure: Exception): Fault = when (failure) {
    is Failure -> failure.fault
    is SocketTimeoutException -> Fault.TIMEOUT
    is CharacterCodingException, is JSONException -> Fault.PROTOCOL
    is IOException -> Fault.NETWORK
    else -> Fault.MODEL
}

private fun validatedEndpoint(raw: String): URL {
    if (raw.length > 2048) throw Failure(Fault.CONFIG)
    val uri = try {
        URI(raw)
    } catch (_: java.net.URISyntaxException) {
        throw Failure(Fault.CONFIG)
    }
    val path = uri.rawPath.orEmpty()
    if (!uri.scheme.equals("https", true) || uri.host.isNullOrBlank() ||
        uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
        uri.port == 0 || uri.port > 65535 || uri.normalize().rawPath != path ||
        path.isBlank() || '%' in path || "//" in path
    ) throw Failure(Fault.CONFIG)
    return uri.toURL()
}

private fun requestBody(url: URL, model: String, prompt: String): ByteArray {
    if (model.isBlank() || model.length > 256 || model.any { it.isISOControl() } ||
        prompt.isBlank() || prompt.length > 8192
    ) throw Failure(Fault.CONFIG)
    val directions = "请用简短、适合朗读的自然语言回复。每次情绪变化时在句首使用一个标签，" +
        "例如 [mood:happy]，可选 proud、shy、happy、angry、sleepy、neutral。"
    val messages = JSONArray()
        .put(JSONObject().put("role", "system").put("content", directions))
        .put(JSONObject().put("role", "user").put("content", prompt))
    val body = JSONObject().put("model", model).put("messages", messages).put("stream", true)
    if (url.host.equals("api.deepseek.com", true)) {
        body.put("thinking", JSONObject().put("type", "disabled"))
    }
    return body.toString().toByteArray(Charsets.UTF_8)
}

/** Bounded SSE decoder. Only assistant content can reach speech, never reasoning or tool arguments. */
private class CompletionStream(private val emit: (Int, String) -> Unit) {
    private var stopped = false
    private var nextSequence = 0
    private var textLength = 0

    fun read(input: InputStream): Int {
        val reader = InputStreamReader(input, Charsets.UTF_8.newDecoder()).buffered()
        val line = StringBuilder()
        val data = StringBuilder()
        var previousWasCr = false
        // Bound data before allocating a full line, even on a connection without a Content-Length.
        repeat(2 * 1024 * 1024) { position ->
            val code = reader.read()
            if (code == -1) throw Failure(Fault.PROTOCOL)
            val ch = code.toChar()
            if (position == 0 && ch == '\uFEFF') return@repeat
            val skipLf = previousWasCr && ch == '\n'
            previousWasCr = ch == '\r'
            if (skipLf) return@repeat
            if (ch != '\n' && ch != '\r') {
                if (line.length + data.length >= 65_536) throw Failure(Fault.PROTOCOL)
                line.append(ch)
            } else {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (line.isEmpty() && data.isNotEmpty()) {
                    if (consume(data.toString())) return nextSequence
                    data.clear()
                } else if (line.startsWith("data:")) {
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(line.substring(5).removePrefix(" "))
                }
                line.clear()
            }
        }
        throw Failure(Fault.PROTOCOL)
    }

    private fun consume(data: String): Boolean {
        if (data.trim() == "[DONE]") {
            if (!stopped || nextSequence == 0) throw Failure(Fault.PROTOCOL)
            return true
        }
        val chunk = JSONObject(data)
        if (!chunk.isNull("error")) throw Failure(Fault.MODEL)
        val choices = chunk.getJSONArray("choices")
        if (choices.length() == 0 && chunk.optJSONObject("usage") != null) return false
        if (stopped || choices.length() != 1) throw Failure(Fault.PROTOCOL)
        val choice = choices.getJSONObject(0)
        if (choice.has("index") && choice.getInt("index") != 0) throw Failure(Fault.PROTOCOL)
        if (!choice.isNull("finish_reason")) {
            if (choice.getString("finish_reason") != "stop") throw Failure(Fault.MODEL)
            stopped = true
        }
        val delta = choice.getJSONObject("delta")
        if (!delta.isNull("content")) {
            val text = delta.opt("content") as? String ?: throw Failure(Fault.PROTOCOL)
            textLength += text.length
            if (textLength > 16_384) throw Failure(Fault.PROTOCOL)
            if (text.isNotEmpty()) emit(nextSequence++, text)
        }
        return false
    }
}
