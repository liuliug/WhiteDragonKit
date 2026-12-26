package cn.whitedragon.kit.android

import cn.whitedragon.kit.AudioClip
import cn.whitedragon.kit.Fault
import cn.whitedragon.kit.Mood
import cn.whitedragon.kit.Segment
import cn.whitedragon.kit.SynthesisCallback
import cn.whitedragon.kit.TurnId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class WaveTest {
    @Test fun samplesTrackThePlaybackCursorAndIgnorePadding() {
        val source = checkNotNull(renderTone("测试"))
        // Insert an odd-length metadata chunk with its required pad byte before the data chunk.
        val wav = ByteBuffer.allocate(source.size + 10).order(ByteOrder.LITTLE_ENDIAN)
        wav.put(source, 0, 36).put("JUNK".toByteArray()).putInt(1).putShort(0)
        wav.put(source, 36, source.size - 36).putInt(4, wav.capacity() - 8)
        val envelope = checkNotNull(WaveEnvelope.parse(wav.array()))
        assertTrue(checkNotNull(envelope.rms(55)) > 0.08f)
        assertEquals(0f, checkNotNull(envelope.rms(130)), 0.001f)
        assertTrue(checkNotNull(envelope.rms(205)) > 0.08f)
        assertNull(envelope.rms(-1))
        assertNull(envelope.rms(465))
    }

    @Test fun truncatedAndUnsupportedEncodingsHaveNoEnvelope() {
        val samples = checkNotNull(renderTone("音量"))
        for (n in 0..52) assertNull(WaveEnvelope.parse(samples.copyOf(n)))
        assertNull(WaveEnvelope.parse(samples.copyOf(samples.size - 1)))
        fun invalid(offset: Int, value: Int): ByteArray =
            ByteBuffer.wrap(samples.clone()).order(ByteOrder.LITTLE_ENDIAN).putInt(offset, value).array()
        assertNull(WaveEnvelope.parse(invalid(16, Int.MAX_VALUE)))
        assertNull(WaveEnvelope.parse(invalid(20, 0x00010003))) // IEEE float
        assertNull(WaveEnvelope.parse(invalid(24, 0)))
        assertNull(WaveEnvelope.parse(invalid(40, -1)))
    }

    @Test fun rmsNormalizesFullScaleAndStereoChannels() {
        val bytes = checkNotNull(renderTone("左右声道"))
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        data.putShort(22, 2).putInt(28, 64_000).putShort(32, 4)
        for (i in 44 until bytes.size step 4) {
            data.putShort(i, Short.MIN_VALUE).putShort(i + 2, 0)
        }
        val envelope = checkNotNull(WaveEnvelope.parse(bytes))
        assertEquals(0.7071f, checkNotNull(envelope.rms(10)), 0.0001f)
    }

    @Test fun offlineAdapterDeliversBoundedCloseableClipsAndRejectsUseAfterClose() {
        val speech = ToneSpeech()
        val segment = Segment(TurnId("test", 1, 1), 0, "一".repeat(1000), Mood.NEUTRAL)
        val result = CompletableFuture<EncodedAudio>()
        val failure = CompletableFuture<Fault>()
        val listener = object : SynthesisCallback {
            override fun ready(clip: AudioClip) {
                result.complete(clip as EncodedAudio)
            }
            override fun failed(error: Fault) {
                failure.complete(error)
            }
        }
        try {
            speech.synthesize(segment, listener)
            val clip = result.get(3, TimeUnit.SECONDS)
            val bytes = checkNotNull(clip.data)
            assertTrue(bytes.size < 120_000)
            assertNotNull(WaveEnvelope.parse(bytes))
            clip.close()
            clip.close()
            assertNull(clip.data)
        } finally {
            speech.close()
            speech.close()
        }
        speech.synthesize(segment, listener)
        assertEquals(Fault.SYNTHESIS, failure.get(1, TimeUnit.SECONDS))
    }
}
