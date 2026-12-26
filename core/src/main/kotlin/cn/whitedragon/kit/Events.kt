package cn.whitedragon.kit

enum class Phase { STREAMING, SYNTHESIZING, PLAYING, COMPLETED, FAILED, CANCELLED }
enum class Origin { SESSION, MODEL, SYNTH, PLAYER, CHARACTER }
enum class LipMode { CLOSED, RMS, SIMPLIFIED }

sealed interface Signal {
    data object Started : Signal
    data class Text(val value: String) : Signal {
        override fun toString() = "Text(length=${value.length})"
    }
    data class Emotion(val mood: Mood) : Signal
    data object ModelDone : Signal
    data class Queued(val index: Int) : Signal
    data class Synthesizing(val index: Int) : Signal
    data class Playing(val index: Int, val mode: LipMode) : Signal
    data class Played(val index: Int) : Signal
    data class Failed(val fault: Fault) : Signal
    data object Cancelled : Signal
    data object Finished : Signal
}

/** Durations relative to send() on the same monotonic clock, including dispatch time. */
data class Event(
    val turn: TurnId,
    val order: Long,
    val origin: Origin,
    val signal: Signal,
    val phase: Phase,
    val elapsedMs: Long,
    val pending: Int,
    val firstTextMs: Long?,
    val firstPlaybackMs: Long?
)

data class Limits(
    val queueCapacity: Int = 8,
    val segmentChars: Int = 90,
    val modelIdleMs: Long = 30_000,
    val synthMs: Long = 20_000,
    val playbackMs: Long = 60_000,
    val maxReplyChars: Int = 16_384,
    val maxPendingDeltas: Int = 256
) {
    init {
        require(queueCapacity in 1..128 && segmentChars in 2..2048)
        require(modelIdleMs > 0 && synthMs > 0 && playbackMs > 0)
        require(maxReplyChars in 1..1_048_576 && maxPendingDeltas in 1..4096)
    }
}
