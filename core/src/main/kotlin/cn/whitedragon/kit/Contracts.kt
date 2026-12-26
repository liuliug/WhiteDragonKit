package cn.whitedragon.kit

/** Each handle belongs to exactly one operation. Cancel must be fast, idempotent and non-blocking. */
fun interface Cancel {
    fun cancel()
}

/** Calls are serialized on the owner thread. post must always enqueue, even on that thread. */
interface SessionLoop {
    fun checkOwner()
    fun post(block: () -> Unit)
    fun after(delayMs: Long, block: () -> Unit): Cancel
    fun nowMs(): Long
}

data class TurnId(val session: String, val number: Long, val generation: Long)
data class Segment(val turn: TurnId, val index: Int, val text: String, val mood: Mood)

enum class Mood { PROUD, SHY, HAPPY, ANGRY, SLEEPY, NEUTRAL }
enum class Fault {
    NETWORK, AUTH, RATE_LIMIT, PROTOCOL, TIMEOUT, CONFIG, MODEL, TTS_UNAVAILABLE, SYNTHESIS,
    PLAYBACK, CHARACTER, QUEUE_FULL, LIMIT
}

interface Model : AutoCloseable {
    fun stream(turn: TurnId, prompt: String, callback: ModelCallback): Cancel
    override fun close() {}
}

/** Sequence starts at zero and increments once per delta. Calls may come from any thread. */
interface ModelCallback {
    fun delta(sequence: Int, text: String)
    fun completed(nextSequence: Int)
    fun failed(error: Fault)
}

interface AudioClip : AutoCloseable

interface SpeechSynthesizer : AutoCloseable {
    fun synthesize(segment: Segment, callback: SynthesisCallback): Cancel
    override fun close() {}
}

interface SynthesisCallback {
    /** Transfer sole ownership to the runtime. Submit a given clip exactly once. */
    fun ready(clip: AudioClip)
    fun failed(error: Fault)
}

interface AudioPlayer : AutoCloseable {
    fun play(segment: Segment, clip: AudioClip, callback: PlaybackCallback): Cancel
    override fun close() {}
}

interface PlaybackCallback {
    /** Report the playback cursor in ms. Supply normalized RMS at that cursor only when known. */
    fun progress(positionMs: Long, rms: Float?)
    fun ended()
    fun failed(error: Fault)
}

interface ExpressionDriver : AutoCloseable {
    fun show(turn: TurnId, mood: Mood)
    fun reset(turn: TurnId)
    override fun close() {}
}

fun interface MouthDriver : AutoCloseable {
    fun set(turn: TurnId, openness: Float)
    override fun close() {}
}
