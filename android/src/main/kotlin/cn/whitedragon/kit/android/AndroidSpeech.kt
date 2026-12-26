package cn.whitedragon.kit.android

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import cn.whitedragon.kit.Cancel
import cn.whitedragon.kit.Fault
import cn.whitedragon.kit.Segment
import cn.whitedragon.kit.SpeechSynthesizer
import cn.whitedragon.kit.SynthesisCallback
import java.io.DataInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One outstanding synthesis at a time. Engine setup, binder calls and file access stay off the UI.
 * Uses only installed offline Chinese voices. The host must declare TTS_SERVICE in <queries>.
 */
class AndroidSpeech(context: Context) : SpeechSynthesizer {
    private val app = context.applicationContext
    private val thread = HandlerThread("Dragon-TTS").apply { start() }
    private val worker = Handler(thread.looper)
    private val closed = AtomicBoolean()
    private var engine: TextToSpeech? = null
    private var ready = false
    private var active: Request? = null
    private var sequence = 0L

    private class Request(val segment: Segment, val callback: SynthesisCallback) {
        val cancelled = AtomicBoolean()
        lateinit var id: String
        var file: File? = null
    }

    override fun synthesize(segment: Segment, callback: SynthesisCallback): Cancel {
        val request = Request(segment, callback)
        if (closed.get() || !worker.post { begin(request) }) {
            callback.failed(Fault.TTS_UNAVAILABLE)
            return Cancel {}
        }
        return Cancel {
            if (request.cancelled.compareAndSet(false, true) && !closed.get()) {
                worker.post { if (active === request) discardActive() }
            }
        }
    }

    private fun begin(request: Request) {
        if (closed.get() || request.cancelled.get()) return
        if (active != null) {
            request.callback.failed(Fault.SYNTHESIS)
            return
        }
        request.id = "dragon-${++sequence}"
        active = request
        if (ready) {
            synthesizeFile(request)
            return
        }
        try {
            // A failed initialization may call back before the constructor has returned.
            engine = TextToSpeech(app) { status ->
                if (!closed.get()) worker.post { initialized(request, status) }
            }
        } catch (_: RuntimeException) {
            finish(request.id, Fault.TTS_UNAVAILABLE)
        }
    }

    private fun initialized(request: Request, status: Int) {
        if (active !== request || closed.get() || request.cancelled.get()) return
        val tts = engine
        ready = try {
            tts != null && status == TextToSpeech.SUCCESS &&
                tts.setOnUtteranceProgressListener(listener) == TextToSpeech.SUCCESS &&
                selectOfflineChinese(tts)
        } catch (_: RuntimeException) {
            false
        }
        if (ready) {
            synthesizeFile(request)
        } else {
            releaseEngine()
            finish(request.id, Fault.TTS_UNAVAILABLE)
        }
    }

    // Preserves WhiteDragonPet's local voice policy, preferring mainland Mandarin.
    private fun selectOfflineChinese(tts: TextToSpeech): Boolean {
        val local = tts.voices.orEmpty().filter { voice ->
            !voice.isNetworkConnectionRequired && voice.locale.language == "zh" &&
                voice.locale.country != "HK" && voice.locale.variant != "yue" &&
                voice.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
        }.sortedByDescending { it.quality + if (it.locale.country == "CN") 1000 else 0 }
        return local.any { tts.setVoice(it) == TextToSpeech.SUCCESS && tts.voice == it }
    }

    private fun synthesizeFile(request: Request) {
        if (closed.get() || request.cancelled.get()) return
        try {
            val tts = checkNotNull(engine)
            if (tts.voice?.isNetworkConnectionRequired != false || tts.voice?.locale?.language != "zh") {
                releaseEngine()
                finish(request.id, Fault.TTS_UNAVAILABLE)
                return
            }
            val file = File.createTempFile("dragon-voice-", ".wav", app.cacheDir)
            request.file = file
            val status = tts.synthesizeToFile(request.segment.text, Bundle(), file, request.id)
            if (status != TextToSpeech.SUCCESS) finish(request.id, Fault.SYNTHESIS)
        } catch (_: Exception) {
            finish(request.id, Fault.SYNTHESIS)
        }
    }

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String) = Unit
        override fun onDone(utteranceId: String) = dispatch(utteranceId, null)

        @Deprecated("Platform callback on older engines")
        override fun onError(utteranceId: String) = dispatch(utteranceId, Fault.SYNTHESIS)
        override fun onError(utteranceId: String, errorCode: Int) = dispatch(utteranceId, Fault.SYNTHESIS)
        override fun onStop(utteranceId: String, interrupted: Boolean) = dispatch(utteranceId, Fault.SYNTHESIS)

        private fun dispatch(id: String, fault: Fault?) {
            if (!closed.get()) worker.post { finish(id, fault) }
        }
    }

    private fun finish(id: String, fault: Fault?) {
        val request = active?.takeIf { it.id == id } ?: return
        active = null
        val bytes = try {
            if (fault != null || closed.get() || request.cancelled.get()) null
            else checkNotNull(request.file).inputStream().use { input ->
                val size = input.channel.size()
                require(size in 1L..8L * 1024 * 1024)
                ByteArray(size.toInt()).also { DataInputStream(input).readFully(it) }
            }
        } catch (_: Exception) {
            null
        } finally {
            request.file?.delete()
        }
        if (closed.get() || request.cancelled.get()) return
        if (bytes == null) request.callback.failed(fault ?: Fault.SYNTHESIS)
        else request.callback.ready(EncodedAudio(bytes))
    }

    private fun discardActive() {
        val request = active ?: return
        active = null
        // The init callback belongs to this request. A replacement must initialize its own engine.
        if (ready) runCatching { engine?.stop() } else releaseEngine()
        request.file?.delete()
    }

    private fun releaseEngine() {
        ready = false
        runCatching { engine?.shutdown() }
        engine = null
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        worker.post {
            discardActive()
            releaseEngine()
            thread.quitSafely()
        }
    }
}
