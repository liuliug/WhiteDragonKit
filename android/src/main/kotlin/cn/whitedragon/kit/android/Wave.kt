package cn.whitedragon.kit.android

import cn.whitedragon.kit.AudioClip
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Transfers ownership of encoded audio to the player. Do not mutate the array after construction. */
class EncodedAudio(bytes: ByteArray) : AudioClip {
    @Volatile
    internal var data: ByteArray? = bytes
        private set

    override fun close() {
        data = null
    }
}

/** Only linear PCM16 WAV has a known mapping from media position to samples. */
internal class WaveEnvelope private constructor(
    private val bytes: ByteBuffer,
    private val rate: Int,
    private val frameBytes: Int,
    private val start: Int,
    private val end: Int
) {
    fun rms(positionMs: Long): Float? {
        if (positionMs !in 0..Int.MAX_VALUE.toLong()) return null
        val first = start + positionMs * rate / 1000 * frameBytes
        if (first >= end) return null
        val limit = minOf(first.toInt() + rate / 40 * frameBytes, end)
        var energy = 0.0
        val count = (limit - first.toInt()) / 2
        for (offset in first.toInt() until limit step 2) {
            val value = bytes.getShort(offset) / 32768.0
            energy += value * value
        }
        return sqrt(energy / count).toFloat()
    }

    companion object {
        fun parse(audio: ByteArray): WaveEnvelope? {
            if (audio.size < 44) return null
            val bytes = ByteBuffer.wrap(audio).order(ByteOrder.LITTLE_ENDIAN)
            if (bytes.getInt(0) != 0x46464952 || bytes.getInt(8) != 0x45564157) return null // RIFF, WAVE
            val riffSize = bytes.getInt(4)
            if (riffSize !in 36..audio.size - 8) return null
            val end = riffSize + 8
            var rate = 0
            var frameBytes = 0
            var cursor = 12
            while (cursor <= end - 8) {
                val type = bytes.getInt(cursor)
                val size = bytes.getInt(cursor + 4)
                cursor += 8
                if (size !in 0..end - cursor) return null
                when (type) {
                    0x20746d66 -> { // fmt
                        if (size < 16 || bytes.getShort(cursor).toInt() != 1) return null
                        val channels = bytes.getShort(cursor + 2).toInt()
                        rate = bytes.getInt(cursor + 4)
                        frameBytes = bytes.getShort(cursor + 12).toInt()
                        if (channels !in 1..2 || rate !in 4000..192000 ||
                            bytes.getShort(cursor + 14).toInt() != 16 || frameBytes != channels * 2 ||
                            bytes.getInt(cursor + 8) != rate * frameBytes
                        ) return null
                    }
                    0x61746164 -> { // data
                        if (frameBytes == 0 || size == 0 || size % frameBytes != 0) return null
                        return WaveEnvelope(bytes, rate, frameBytes, cursor, cursor + size)
                    }
                }
                cursor += size + (size and 1) // RIFF pads odd-sized chunks.
            }
            return null
        }
    }
}
