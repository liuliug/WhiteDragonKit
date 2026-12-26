package cn.whitedragon.kit.example

import cn.whitedragon.kit.AudioClip
import cn.whitedragon.kit.AudioPlayer
import cn.whitedragon.kit.Cancel
import cn.whitedragon.kit.Event
import cn.whitedragon.kit.ExpressionDriver
import cn.whitedragon.kit.InteractionSession
import cn.whitedragon.kit.MockModel
import cn.whitedragon.kit.Mood
import cn.whitedragon.kit.MouthDriver
import cn.whitedragon.kit.PlaybackCallback
import cn.whitedragon.kit.Segment
import cn.whitedragon.kit.SessionLoop
import cn.whitedragon.kit.Signal
import cn.whitedragon.kit.SpeechSynthesizer
import cn.whitedragon.kit.SynthesisCallback
import cn.whitedragon.kit.TurnId
import java.util.PriorityQueue

/** A single-threaded simulated clock for an offline example with deterministic output. */
private class DemoLoop : SessionLoop {
    private class Task(val dueAt: Long, val order: Long, val run: () -> Unit) {
        var cancelled = false
    }

    private val owner = Thread.currentThread()
    private val tasks = PriorityQueue(compareBy<Task> { it.dueAt }.thenBy { it.order })
    private var clock = 0L
    private var nextOrder = 0L

    override fun checkOwner() = check(Thread.currentThread() === owner)
    override fun nowMs(): Long = clock

    override fun post(block: () -> Unit) {
        after(0, block)
    }

    override fun after(delayMs: Long, block: () -> Unit): Cancel {
        checkOwner()
        val task = Task(clock + delayMs, nextOrder++, block)
        tasks.add(task)
        return Cancel { task.cancelled = true }
    }

    fun runUntilIdle() {
        checkOwner()
        while (tasks.isNotEmpty()) {
            val task = tasks.remove()
            if (task.cancelled) continue
            clock = task.dueAt
            task.run()
        }
    }
}

private class SimulatedClip : AudioClip {
    override fun close() {}
}

fun main() {
    val loop = DemoLoop()
    val model = MockModel(loop, MockModel.Scenario.LATE)
    val speech = object : SpeechSynthesizer {
        override fun synthesize(segment: Segment, callback: SynthesisCallback): Cancel =
            loop.after(40) { callback.ready(SimulatedClip()) }
    }
    val player = object : AudioPlayer {
        override fun play(segment: Segment, clip: AudioClip, callback: PlaybackCallback): Cancel {
            val progress = loop.after(20) { callback.progress(20, 0.25f) }
            val end = loop.after(140) { callback.ended() }
            return Cancel {
                progress.cancel()
                end.cancel()
            }
        }
    }
    val expression = object : ExpressionDriver {
        override fun show(turn: TurnId, mood: Mood) {}
        override fun reset(turn: TurnId) {}
    }
    val events = mutableListOf<Event>()
    lateinit var session: InteractionSession
    lateinit var first: TurnId
    var replacement: TurnId? = null
    session = InteractionSession(loop, model, speech, player, expression, MouthDriver { _, _ -> }) { event ->
        events += event
        if (event.signal is Signal.Playing && event.turn == first) {
            // The runtime serializes commands outside the observer.
            loop.post {
                model.scenario = MockModel.Scenario.NORMAL
                replacement = session.send("晚安")
            }
        }
    }
    session.use {
        first = session.send("讲个故事")
        loop.runUntilIdle()
        val second = checkNotNull(replacement)
        val oldSignals = events.filter { it.turn == first }.map { it.signal }
        val newSignals = events.filter { it.turn == second }.map { it.signal }
        val reply = newSignals.filterIsInstance<Signal.Text>().joinToString("") { it.value }
        check(oldSignals.last() == Signal.Cancelled)
        check(newSignals.any { it is Signal.Played } && newSignals.last() == Signal.Finished)
        check("晚安" in reply && "[mood:" !in reply && events.none {
            (it.signal as? Signal.Text)?.value?.contains("过期内容") == true
        })
        System.out.bufferedWriter(Charsets.UTF_8).apply {
            appendLine("First turn: cancelled after simulated playback started")
            appendLine("Second turn: finished, reply = $reply")
            flush()
        }
    }
}
