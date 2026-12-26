package cn.whitedragon.kit.android

import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Handler
import android.os.HandlerThread
import cn.whitedragon.kit.AudioClip
import cn.whitedragon.kit.AudioPlayer
import cn.whitedragon.kit.Cancel
import cn.whitedragon.kit.Fault
import cn.whitedragon.kit.PlaybackCallback
import cn.whitedragon.kit.Segment
import java.util.concurrent.atomic.AtomicBoolean

/** A single playback lane. All MediaPlayer calls, including release, run on the same Looper. */
class AndroidPlayer : AudioPlayer {
    private val thread = HandlerThread("Dragon-Playback").apply { start() }
    private val worker = Handler(thread.looper)
    private val closed = AtomicBoolean()
    private var active: Playback? = null

    override fun play(segment: Segment, clip: AudioClip, callback: PlaybackCallback): Cancel {
        val bytes = (clip as? EncodedAudio)?.data
        if (closed.get() || bytes == null || bytes.isEmpty()) {
            callback.failed(Fault.PLAYBACK)
            return Cancel {}
        }
        val playback = Playback(bytes, callback)
        worker.post {
            if (closed.get() || playback.cancelled.get()) return@post
            active?.release()
            active = playback
            playback.prepare()
        }
        return Cancel {
            if (playback.cancelled.compareAndSet(false, true) && !closed.get()) {
                worker.post { playback.release() }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        worker.post {
            active?.release()
            thread.quitSafely()
        }
    }

    private inner class Playback(
        private val bytes: ByteArray,
        private val callback: PlaybackCallback
    ) : Runnable {
        val cancelled = AtomicBoolean()
        private var media: MediaPlayer? = null
        private var envelope: WaveEnvelope? = null
        private var lastPosition = 0L
        private val valid get() = active === this && !cancelled.get() && !closed.get()

        fun prepare() {
            try {
                envelope = WaveEnvelope.parse(bytes)
                val player = MediaPlayer()
                media = player
                player.setAudioAttributes(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                )
                player.setOnErrorListener { _, _, _ ->
                    finish(success = false)
                    true
                }
                player.setOnCompletionListener { finish(success = true) }
                player.setOnPreparedListener { ready ->
                    if (!valid) return@setOnPreparedListener
                    try {
                        ready.start()
                        worker.post(this)
                    } catch (_: RuntimeException) {
                        finish(success = false)
                    }
                }
                player.setDataSource(MemorySource(bytes))
                player.prepareAsync()
            } catch (_: Exception) {
                finish(success = false)
            }
        }

        override fun run() {
            if (!valid) return
            val player = media ?: return
            try {
                // Synthesis may run far ahead of output. Sample only an advancing playback clock.
                val position = player.currentPosition.toLong()
                if (position > lastPosition && player.isPlaying && valid) {
                    lastPosition = position
                    // A valid WAV clock may be rounded just past EOF. The tail is silent.
                    callback.progress(position, envelope?.let { it.rms(position) ?: 0f })
                }
                if (valid) worker.postDelayed(this, 32)
            } catch (_: RuntimeException) {
                finish(success = false)
            }
        }

        private fun finish(success: Boolean) {
            if (!valid) return
            release()
            if (cancelled.get() || closed.get()) return
            if (success) callback.ended() else callback.failed(Fault.PLAYBACK)
        }

        fun release() {
            if (active !== this) return
            active = null
            worker.removeCallbacks(this)
            val old = media
            media = null
            runCatching { old?.release() }
        }
    }
}

private class MemorySource(private val data: ByteArray) : MediaDataSource() {
    override fun getSize(): Long = data.size.toLong()

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0 || position >= data.size) return -1
        val start = position.toInt()
        val count = minOf(data.size - start, size)
        data.copyInto(buffer, offset, start, start + count)
        return count
    }

    override fun close() = Unit
}
