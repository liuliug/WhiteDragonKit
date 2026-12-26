package cn.whitedragon.kit

import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.sin

/**
 * One writer: the owner of [loop]. Each callback captures a Turn and, for speech, a Segment.
 * The public operations are synchronous on the owner. Post follow-up commands from observers.
 */
class InteractionSession(
    private val loop: SessionLoop,
    private val model: Model,
    private val synth: SpeechSynthesizer,
    private val player: AudioPlayer,
    private val expression: ExpressionDriver,
    private val mouth: MouthDriver,
    private val limits: Limits = Limits(),
    private val observe: (Event) -> Unit = {}
) : AutoCloseable {
    val sessionId: String = UUID.randomUUID().toString()
    private var number = 0L
    private var generation = 0L
    private var order = 0L
    private var active: Turn? = null
    private var closed = false
    private var dispatching = false

    private fun checkCommand() {
        loop.checkOwner()
        check(!dispatching) { "Post commands from event observers to the next loop iteration" }
    }

    fun send(prompt: String): TurnId {
        checkCommand()
        check(!closed) { "Session closed" }
        require(prompt.isNotBlank() && prompt.length <= 8192)
        active?.terminate(Signal.Cancelled)
        val turn = Turn(TurnId(sessionId, ++number, ++generation))
        active = turn
        turn.start(prompt)
        return turn.id
    }

    fun interrupt() {
        checkCommand()
        active?.terminate(Signal.Cancelled)
    }

    /** Gate for a host's own delayed render/animation callbacks, checked on the owner thread. */
    fun isCurrent(turn: TurnId): Boolean {
        loop.checkOwner()
        return active?.id == turn
    }

    override fun close() {
        checkCommand()
        if (closed) return
        closed = true
        active?.terminate(Signal.Cancelled)
        listOf(model, synth, player, expression, mouth).forEach { resource -> safely { resource.close() } }
    }

    private inner class Turn(val id: TurnId) : ModelCallback {
        private val started = loop.nowMs()
        private var firstText: Long? = null
        private var firstAudio: Long? = null
        private var modelDone = false
        private var nextSequence = 0
        // Reserve payload capacity before posting. Only ingress counters cross the owner boundary.
        private var admittedChars = 0
        private var ingressClosed = false
        private val pendingCallbacks = AtomicInteger()
        @Volatile private var retired = false
        private var phase = Phase.STREAMING
        private var request: Cancel? = null
        private var modelTimer: Cancel? = null
        private var audioTimer: Cancel? = null
        private var operation: Cancel? = null
        private var clip: AudioClip? = null
        private val queue = ArrayDeque<Segment>()
        private var segmentNumber = 0
        private var mood = Mood.NEUTRAL
        private val buffer = SentenceBuffer(limits.segmentChars, ::enqueue)
        private val parser = MoodStream(::acceptText, ::acceptMood)

        fun start(prompt: String) {
            emit(Origin.SESSION, Signal.Started)
            resetModelTimer()
            try {
                request = model.stream(id, prompt, this)
            } catch (_: Exception) {
                fail(Origin.MODEL, Fault.MODEL)
            }
        }

        private fun resetModelTimer() {
            modelTimer?.cancel()
            modelTimer = loop.after(limits.modelIdleMs) {
                if (active === this && !modelDone) fail(Origin.MODEL, Fault.TIMEOUT)
            }
        }

        private fun emit(origin: Origin, signal: Signal) {
            val event = Event(id, ++order, origin, signal, phase, loop.nowMs() - started,
                queue.size, firstText, firstAudio)
            dispatching = true
            try {
                safely { observe(event) }
            } finally {
                dispatching = false
            }
        }

        @Synchronized override fun delta(sequence: Int, text: String) {
            if (retired || ingressClosed) return
            if (text.length > limits.maxReplyChars - admittedChars ||
                pendingCallbacks.get() >= limits.maxPendingDeltas) {
                return failed(Fault.LIMIT)
            }
            admittedChars += text.length
            pendingCallbacks.incrementAndGet()
            loop.post {
                pendingCallbacks.decrementAndGet()
                if (active !== this || modelDone) return@post
                if (sequence != nextSequence) return@post fail(Origin.MODEL, Fault.PROTOCOL)
                nextSequence++
                if (text.isNotEmpty()) {
                    resetModelTimer()
                    parser.feed(text)
                }
            }
        }

        @Synchronized override fun completed(nextSequence: Int) {
            if (retired || ingressClosed) return
            ingressClosed = true
            loop.post {
                if (active !== this || modelDone) return@post
                if (nextSequence != this.nextSequence) return@post fail(Origin.MODEL, Fault.PROTOCOL)
                modelDone = true
                modelTimer?.cancel()
                request = null
                parser.finish()
                buffer.flush()
                if (retired) return@post
                if (segmentNumber == 0) return@post fail(Origin.MODEL, Fault.PROTOCOL)
                emit(Origin.MODEL, Signal.ModelDone)
                if (queue.isEmpty()) terminate(Signal.Finished)
            }
        }

        @Synchronized override fun failed(error: Fault) {
            if (retired || ingressClosed) return
            ingressClosed = true
            loop.post { if (active === this && !modelDone) fail(Origin.MODEL, error) }
        }

        private fun acceptText(text: String) {
            if (retired) return
            if (firstText == null) firstText = loop.nowMs() - started
            emit(Origin.MODEL, Signal.Text(text))
            buffer.append(text)
        }

        private fun acceptMood(value: Mood) {
            if (retired) return
            buffer.flush()
            if (retired) return
            mood = value
            emit(Origin.MODEL, Signal.Emotion(value))
            if (queue.isEmpty()) drive { expression.show(id, value) }
        }

        private fun enqueue(text: String) {
            if (retired) return
            if (queue.size >= limits.queueCapacity) return fail(Origin.SYNTH, Fault.QUEUE_FULL)
            val segment = Segment(id, ++segmentNumber, text, mood)
            queue.addLast(segment)
            emit(Origin.SYNTH, Signal.Queued(segment.index))
            if (queue.size == 1) beginSynthesis(segment)
        }

        private fun current(segment: Segment, expected: Phase) =
            active === this && queue.peekFirst() === segment && phase == expected

        private fun beginSynthesis(segment: Segment) {
            phase = Phase.SYNTHESIZING
            emit(Origin.SYNTH, Signal.Synthesizing(segment.index))
            audioTimer = loop.after(limits.synthMs) {
                if (current(segment, Phase.SYNTHESIZING)) fail(Origin.SYNTH, Fault.TIMEOUT)
            }
            try {
                operation = synth.synthesize(segment, object : SynthesisCallback {
                    override fun ready(clip: AudioClip) {
                        if (retired) return safely { clip.close() }
                        loop.post {
                            if (current(segment, Phase.SYNTHESIZING)) beginPlayback(segment, clip)
                            else if (clip !== this@Turn.clip) safely { clip.close() }
                        }
                    }

                    override fun failed(error: Fault) {
                        loop.post { if (current(segment, Phase.SYNTHESIZING)) fail(Origin.SYNTH, error) }
                    }
                })
            } catch (_: Exception) {
                fail(Origin.SYNTH, Fault.SYNTHESIS)
            }
        }

        private fun beginPlayback(segment: Segment, audio: AudioClip) {
            audioTimer?.cancel()
            clip = audio
            operation = null
            phase = Phase.PLAYING
            audioTimer = loop.after(limits.playbackMs) {
                if (current(segment, Phase.PLAYING)) fail(Origin.PLAYER, Fault.TIMEOUT)
            }
            try {
                operation = player.play(segment, audio, Playback(segment))
            } catch (_: Exception) {
                fail(Origin.PLAYER, Fault.PLAYBACK)
            }
        }

        private inner class Playback(val segment: Segment) : PlaybackCallback {
            private var lastPosition = -1L
            private var mode = LipMode.CLOSED
            private var opening = 0f

            override fun progress(positionMs: Long, rms: Float?) {
                if (retired) return
                loop.post {
                    if (!current(segment, Phase.PLAYING) || positionMs <= lastPosition) return@post
                    val measured = rms != null && rms.isFinite() && rms in 0f..1f
                    val nextMode = if (measured) LipMode.RMS else LipMode.SIMPLIFIED
                    if (lastPosition < 0) {
                        if (firstAudio == null) firstAudio = loop.nowMs() - started
                        drive { expression.show(id, segment.mood) }
                        if (retired) return@post
                    }
                    if (nextMode != mode) {
                        mode = nextMode
                        emit(Origin.PLAYER, Signal.Playing(segment.index, mode))
                    }
                    lastPosition = positionMs
                    // Adapted from WhiteDragonPet: gate and smooth measured audio only.
                    val target = if (measured) ((rms!! - 0.035f) * 3.2f).coerceIn(0f, 1f)
                        else (0.12 + 0.58 * abs(sin(positionMs / 88.0))).toFloat()
                    opening += (target - opening) * if (target > opening) 0.42f else 0.22f
                    drive { mouth.set(id, opening) }
                }
            }

            override fun ended() {
                if (retired) return
                loop.post {
                    if (!current(segment, Phase.PLAYING)) return@post
                    audioTimer?.cancel()
                    operation = null
                    releaseClip()
                    queue.removeFirst()
                    phase = Phase.STREAMING
                    drive { mouth.set(id, 0f) }
                    if (retired) return@post
                    emit(Origin.PLAYER, Signal.Played(segment.index))
                    val next = queue.peekFirst()
                    when {
                        next != null -> beginSynthesis(next)
                        modelDone -> terminate(Signal.Finished)
                        else -> drive { expression.show(id, mood) }
                    }
                }
            }

            override fun failed(error: Fault) {
                loop.post { if (current(segment, Phase.PLAYING)) fail(Origin.PLAYER, error) }
            }
        }

        private fun releaseClip() {
            val audio = clip
            clip = null
            safely { audio?.close() }
        }

        private fun drive(action: () -> Unit) {
            try {
                action()
            } catch (_: Exception) {
                fail(Origin.CHARACTER, Fault.CHARACTER)
            }
        }

        private fun fail(origin: Origin, error: Fault) = terminate(Signal.Failed(error), origin)

        fun terminate(signal: Signal, origin: Origin = Origin.SESSION) {
            if (active !== this) return
            // Retire before touching adapters. Even synchronous callbacks from cancel are stale.
            retired = true
            active = null
            phase = when (signal) {
                Signal.Finished -> Phase.COMPLETED
                Signal.Cancelled -> { generation++; Phase.CANCELLED }
                else -> { generation++; Phase.FAILED }
            }
            queue.clear()
            safely { modelTimer?.cancel() }
            safely { audioTimer?.cancel() }
            safely { request?.cancel() }
            safely { operation?.cancel() }
            releaseClip()
            safely { mouth.set(id, 0f) }
            safely { expression.reset(id) }
            emit(origin, signal)
        }
    }

    private fun safely(action: () -> Unit) {
        try {
            action()
        } catch (_: Exception) {
            // Isolate observer/disposal failures. Never retain adapter messages or credentials.
        }
    }
}
