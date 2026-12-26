package cn.whitedragon.kit.android

import cn.whitedragon.kit.Cancel
import cn.whitedragon.kit.Fault
import cn.whitedragon.kit.Segment
import cn.whitedragon.kit.SpeechSynthesizer
import cn.whitedragon.kit.SynthesisCallback
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import kotlin.math.PI
import kotlin.math.sin

/** Offline demo only. Produces voiced pulses, not intelligible speech. */
class ToneSpeech : SpeechSynthesizer {
    private val worker = ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "Dragon-Tone")
    }.apply { removeOnCancelPolicy = true }

    override fun synthesize(segment: Segment, callback: SynthesisCallback): Cancel {
        val task = try {
            worker.submit {
                val bytes = renderTone(segment.text) ?: return@submit
                if (!Thread.currentThread().isInterrupted) callback.ready(EncodedAudio(bytes))
            }
        } catch (_: RejectedExecutionException) {
            callback.failed(Fault.SYNTHESIS)
            return Cancel {}
        }
        return Cancel { task.cancel(true) }
    }

    override fun close() {
        worker.shutdownNow()
    }
}

internal fun renderTone(text: String): ByteArray? {
    val rate = 16_000
    val syllables = text.codePointCount(0, text.length).coerceIn(3, 22)
    val period = rate * 155 / 1000
    val length = syllables * period * 2
    val output = ByteBuffer.allocate(44 + length).order(ByteOrder.LITTLE_ENDIAN)
    output.put("RIFF".toByteArray()).putInt(36 + length).put("WAVEfmt ".toByteArray())
    output.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2)
    output.putShort(2).putShort(16).put("data".toByteArray()).putInt(length)
    for (syllable in 0 until syllables) {
        if (Thread.currentThread().isInterrupted) return null
        val pitch = 238.0 + 26.0 * sin(syllable * 1.3)
        var phase = 0.0
        for (sample in 0 until period) {
            val progress = sample.toDouble() / period
            val envelope = sin(PI * (progress * 1.2).coerceAtMost(1.0))
            phase += 2 * PI * (pitch - 30 * progress) / rate
            val voice = sin(phase) + 0.33 * sin(phase * 2) + 0.18 * sin(phase * 3)
            output.putShort((voice * envelope * 6800).toInt().toShort())
        }
    }
    return output.array()
}
