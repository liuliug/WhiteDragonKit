package cn.whitedragon.kit

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class InteractionSessionTest {
    @Test fun quickstartAdapterCanReplySynchronouslyWithoutReenteringTheSession() {
        val rig = Rig(replacement = GreetingModel())
        rig.session.send("你好")
        assertEquals(listOf(Signal.Started), rig.signals)
        rig.loop.drain()
        assertEquals("你好！", rig.text)
        assertEquals(Mood.HAPPY, rig.synthesized.single().mood)
        rig.ready()
        rig.players.single().callback.ended()
        rig.loop.drain()
        assertEquals(Signal.Finished, rig.signals.last())
        rig.session.close()
    }

    @Test fun lateMockActuallyReturnsAfterCancelButNotAfterClose() {
        val loop = ManualLoop()
        val model = MockModel(loop, MockModel.Scenario.LATE)
        val calls = mutableListOf<String>()
        val listener = object : ModelCallback {
            override fun delta(sequence: Int, text: String) { calls.add(text) }
            override fun completed(nextSequence: Int) { calls.add("done") }
            override fun failed(error: Fault) { calls.add(error.name) }
        }
        val id = TurnId("demo", 1, 1)
        val request = model.stream(id, "测试", listener)
        loop.advance(200)
        request.cancel()
        loop.advance(499)
        assertEquals(1, calls.size)
        loop.advance(1)
        assertEquals(listOf("[mood:angry]过期内容", "MODEL"), calls.takeLast(2))
        model.stream(id.copy(number = 2), "测试", listener).cancel()
        model.close()
        loop.advance(10000)
        assertEquals(3, calls.size)
        assertEquals(0, loop.pending)
    }

    @Test fun completeTurnPreservesOrderAndUsesPlaybackClock() {
        val rig = Rig()
        val turn = rig.session.send("说两句")
        val model = rig.requests.single().callback
        rig.loop.advance(7)
        model.delta(0, "[mood:happy]你好！[mood:sh")
        model.delta(1, "y]尾句")
        model.completed(2)
        rig.loop.drain()

        assertEquals("你好！尾句", rig.text)
        assertEquals(listOf(Mood.HAPPY, Mood.SHY), rig.signals.filterIsInstance<Signal.Emotion>().map { it.mood })
        assertEquals(listOf(Segment(turn, 1, "你好！", Mood.HAPPY)), rig.synthesized)
        assertEquals(2, rig.events.last().pending)
        assertEquals(Signal.ModelDone, rig.signals.last())
        assertEquals(Mood.HAPPY, rig.expressions.last().second)
        assertTrue(rig.openings.isEmpty())

        rig.loop.advance(5)
        val clip1 = rig.ready()
        assertTrue(rig.openings.isEmpty())
        rig.loop.advance(8)
        val first = rig.players.single().callback
        first.progress(12, .6f)
        rig.loop.drain()
        assertEquals(.42f, rig.openings.single().second, .0001f)
        assertEquals(Signal.Playing(1, LipMode.RMS), rig.signals.last())
        first.ended()
        rig.loop.drain()
        assertEquals(1, clip1.closes)
        assertEquals(0f, rig.openings.last().second)
        assertEquals(Segment(turn, 2, "尾句", Mood.SHY), rig.synthesized.last())

        val clip2 = rig.ready()
        val second = rig.players.last().callback
        second.progress(6, null)
        rig.loop.drain()
        assertEquals(Signal.Playing(2, LipMode.SIMPLIFIED), rig.signals.last())
        assertEquals(turn to Mood.SHY, rig.expressions.last())
        second.ended()
        rig.loop.drain()

        assertEquals(rig.synthesized, rig.played)
        assertEquals(listOf(1, 2), rig.signals.filterIsInstance<Signal.Played>().map { it.index })
        assertEquals(1, clip2.closes)
        assertEquals(Signal.Finished, rig.signals.last())
        val end = rig.events.last()
        assertEquals(Phase.COMPLETED, end.phase)
        assertEquals(7L, end.firstTextMs)
        assertEquals(20L, end.firstPlaybackMs)
        assertEquals((1L..end.order).toList(), rig.events.map { it.order })
        assertTrue(rig.events.all { it.turn == turn })
        rig.assertReset(turn)
        rig.session.interrupt()
        rig.session.close()
        assertEquals(listOf(turn), rig.resets)
        assertEquals(0, rig.loop.pending)
    }

    @Test fun interruptedSynthesisDiscardsQueuedSynchronousAndLateResults() {
        val rig = Rig()
        val old = rig.startSpeech("旧句。积压句。")
        val request = rig.requests.single()
        val synthesis = rig.syntheses.single()
        val queued = Clip()
        val synchronous = Clip()
        val delayed = Clip()
        synthesis.callback.ready(queued)
        synthesis.onCancel = { synthesis.callback.ready(synchronous) }
        request.onCancel = {
            request.callback.delta(1, "取消时返回")
            request.callback.completed(2)
        }
        val fresh = rig.session.send("下一轮")
        assertFalse(rig.session.isCurrent(old))
        assertTrue(rig.session.isCurrent(fresh))
        assertEquals(1, request.cancels)
        assertEquals(1, synthesis.cancels)
        assertTrue(fresh.generation > old.generation)
        assertEquals(listOf(old), rig.resets)
        val boundary = rig.events.size
        synthesis.callback.ready(delayed)
        synthesis.callback.failed(Fault.SYNTHESIS)
        request.callback.failed(Fault.NETWORK)
        rig.requests.last().callback.delta(0, "新消息。")
        rig.loop.drain()
        assertEquals(listOf(1, 1, 1), listOf(queued, synchronous, delayed).map { it.closes })
        assertTrue(rig.players.isEmpty())
        assertEquals(listOf("旧句。", "新消息。"), rig.synthesized.map { it.text })
        assertTrue(rig.events.drop(boundary).all { it.turn == fresh })
        assertEquals("新消息。", rig.text)
    }

    @Test fun userInterruptionStopsPlaybackBeforeNewTurnEvenIfCancelThrows() {
        val rig = Rig()
        val old = rig.startSpeech("[mood:angry]旧手势。不要再播。")
        val clip = rig.ready()
        val oldPlayer = rig.players.single()
        val oldRequest = rig.requests.single()
        oldPlayer.callback.progress(10, .5f)
        rig.loop.drain()
        oldRequest.onCancel = { error("model cancellation failed") }
        oldPlayer.onCancel = {
            oldPlayer.callback.ended()
            error("player cleanup failed")
        }
        rig.session.interrupt()
        rig.session.interrupt()
        rig.assertReset(old)
        assertEquals(1, oldPlayer.cancels)
        assertEquals(1, clip.closes)
        assertEquals(1, rig.signals.count { it == Signal.Cancelled })

        val next = rig.startSpeech("[mood:proud]新手势。")
        rig.ready()
        rig.players.last().callback.progress(20, .2f)
        rig.loop.drain()
        val state = rig.observedState()
        oldRequest.callback.delta(1, "[mood:angry]过期内容")
        oldPlayer.callback.progress(300, .99f)
        oldPlayer.callback.ended()
        oldPlayer.callback.failed(Fault.PLAYBACK)
        rig.loop.drain()
        assertEquals(state, rig.observedState())
        assertEquals(next to Mood.PROUD, rig.expressions.last())
        assertEquals(listOf("旧手势。", "新手势。"), rig.played.map { it.text })
    }

    @Test fun previousSegmentCannotCompleteOrAlterCurrentSegment() {
        val rig = Rig()
        rig.startSpeech("第一段。第二段。")
        val firstSynthesis = rig.syntheses.single().callback
        rig.ready()
        val firstPlayer = rig.players.single().callback
        firstPlayer.progress(0, null)
        firstPlayer.ended()
        rig.loop.drain()
        val current = rig.ready()
        rig.players.last().callback.progress(4, .5f)
        rig.loop.drain()
        val state = rig.observedState()
        val unused = Clip()
        firstSynthesis.ready(unused)
        firstSynthesis.failed(Fault.SYNTHESIS)
        firstPlayer.progress(1_000, null)
        firstPlayer.failed(Fault.PLAYBACK)
        firstPlayer.ended()
        rig.loop.drain()
        assertEquals(1, unused.closes)
        assertEquals(0, current.closes)
        assertEquals(state, rig.observedState())
    }

    @Test fun replacementRejectsAllLateAdaptersFromTheSameTurnAndFinishes() {
        val rig = Rig()
        val old = rig.startSpeech("[mood:angry]旧的第一句。旧的第二句。")
        val oldModel = rig.requests.single().callback
        val oldSynth = rig.syntheses.single().callback
        val oldClip = rig.ready()
        val oldPlayer = rig.players.single().callback
        oldPlayer.progress(12, .4f)
        rig.loop.drain()

        oldModel.delta(1, "已入队的旧文字。")
        oldPlayer.progress(20, .8f)
        val fresh = rig.session.send("换一个问题")
        rig.requests.last().callback.apply {
            delta(0, "[mood:happy]新回答。")
            completed(1)
        }
        rig.loop.drain()
        val freshClip = rig.ready()
        val freshPlayer = rig.players.last().callback
        freshPlayer.progress(15, .3f)
        rig.loop.drain()
        assertEquals(1, oldClip.closes)
        assertEquals(listOf(old), rig.events.filter { it.signal == Signal.Cancelled }.map { it.turn })
        assertTrue(rig.session.isCurrent(fresh))
        assertEquals(Signal.Playing(1, LipMode.RMS), rig.signals.last())
        val beforeLateCallbacks = rig.observedState()

        // Keep the real runtime callbacks after cancel and deliver them from a worker
        // that has already captured them, while the replacement is in playback.
        val lateClip = Clip()
        val callbackError = AtomicReference<Throwable?>()
        thread {
            callbackError.set(runCatching {
                oldModel.delta(2, "[mood:sleepy]迟到的旧文字。")
                oldModel.completed(3)
                oldModel.failed(Fault.NETWORK)
                oldSynth.ready(lateClip)
                oldSynth.failed(Fault.SYNTHESIS)
                oldPlayer.progress(500, .99f)
                oldPlayer.ended()
                oldPlayer.failed(Fault.PLAYBACK)
            }.exceptionOrNull())
        }.join()
        assertEquals(null, callbackError.get())
        rig.loop.drain()

        assertEquals(beforeLateCallbacks, rig.observedState())
        assertEquals(1, lateClip.closes)
        assertEquals(0, freshClip.closes)
        assertEquals(listOf("旧的第一句。", "新回答。"), rig.played.map { it.text })
        assertEquals(fresh to Mood.HAPPY, rig.expressions.last())
        freshPlayer.progress(30, .5f)
        freshPlayer.ended()
        rig.loop.drain()

        val freshEvents = rig.events.filter { it.turn == fresh }
        assertEquals("新回答。", freshEvents.mapNotNull { (it.signal as? Signal.Text)?.value }.joinToString(""))
        assertEquals(listOf(Signal.Played(1), Signal.Finished), freshEvents.takeLast(2).map { it.signal })
        assertEquals(Phase.COMPLETED, freshEvents.last().phase)
        assertEquals(1, freshClip.closes)
        assertFalse(rig.session.isCurrent(fresh))
        assertEquals(0, rig.loop.pending)
        rig.session.close()
    }

    @Test fun burstOfTurnsDropsInFlightWorkAndSerializesWorkerCallbacks() {
        val rig = Rig()
        val turns = List(30) {
            val turn = rig.session.send("第 $it 轮")
            rig.requests.last().callback.delta(0, "积压数据。")
            turn
        }
        val finalTurn = rig.session.send("最终问题")
        val error = AtomicReference<Throwable>()
        thread {
            error.set(runCatching { rig.session.interrupt() }.exceptionOrNull())
            rig.requests.dropLast(1).forEach { it.callback.failed(Fault.NETWORK) }
            rig.requests.last().callback.delta(0, "有效数据。")
            rig.requests.last().callback.completed(1)
        }.join()
        assertTrue(error.get() is IllegalStateException)
        assertTrue(rig.synthesized.isEmpty())
        rig.loop.drain()
        assertEquals(turns, rig.resets)
        assertEquals(turns, rig.events.filter { it.signal == Signal.Cancelled }.map { it.turn })
        assertEquals(listOf(finalTurn), rig.synthesized.map { it.turn })
        assertEquals("有效数据。", rig.text)
        assertEquals(31L, finalTurn.number)
        assertEquals(31, rig.requests.size)
        assertTrue(rig.requests.dropLast(1).all { it.cancels == 1 })
    }

    @Test fun invalidSequenceEmptyResponseAndUnexpectedEofFailOnceThenRecover() {
        val rig = Rig()
        val invalid: List<(ModelCallback) -> Unit> = listOf(
            { it.delta(1, "缺少首片") },
            { it.delta(0, "重复"); it.delta(0, "重复") },
            { it.delta(0, "早停"); it.completed(2) },
            { it.delta(0, "[mood:happy]"); it.completed(1) }
        )
        for (publish in invalid) {
            val id = rig.session.send("协议错误")
            val callback = rig.requests.last().callback
            publish(callback)
            callback.failed(Fault.NETWORK)
            rig.loop.drain()
            rig.assertFailure(id, Origin.MODEL, Fault.PROTOCOL)
        }
        rig.startSpeech("恢复。")
        assertEquals("恢复。", rig.synthesized.single().text)
    }

    @Test fun modelTimeoutResetsOnDataButNotOnEmptyHeartbeat() {
        val rig = Rig(Limits(modelIdleMs = 10))
        val turn = rig.session.send("慢回复")
        val request = rig.requests.single()
        rig.loop.advance(7)
        request.callback.delta(0, "正在")
        rig.loop.advance(7)
        request.callback.delta(1, "")
        rig.loop.advance(2)
        assertEquals(0, request.cancels)
        rig.loop.advance(1)
        assertEquals(1, request.cancels)
        rig.assertFailure(turn, Origin.MODEL, Fault.TIMEOUT)
        assertEquals(17L, rig.events.last().elapsedMs)
    }

    @Test fun synthesisAndPlaybackHaveIndependentDeadlines() {
        val rig = Rig(Limits(modelIdleMs = 4, synthMs = 10, playbackMs = 20))
        val first = rig.startSpeech("合成故障。")
        rig.requests.last().callback.completed(1)
        rig.loop.advance(10)
        rig.assertFailure(first, Origin.SYNTH, Fault.TIMEOUT)
        assertEquals(1, rig.syntheses.single().cancels)
        val second = rig.startSpeech("播放故障。")
        rig.requests.last().callback.completed(1)
        rig.loop.advance(8)
        val clip = rig.ready()
        rig.players.single().callback.progress(2, null)
        rig.loop.advance(19)
        assertEquals(0, clip.closes)
        rig.loop.advance(1)
        rig.assertFailure(second, Origin.PLAYER, Fault.TIMEOUT)
        assertEquals(1, clip.closes)
        assertEquals(1, rig.players.single().cancels)
        assertEquals(0, rig.loop.pending)
    }

    @Test fun queueLimitIncludesCurrentWorkAndDisposesOnOverflow() {
        val rig = Rig(Limits(queueCapacity = 2))
        val turn = rig.startSpeech("一。二。")
        val clip = rig.ready()
        assertEquals(2, rig.events.maxOf { it.pending })
        rig.requests.single().callback.delta(1, "三。四。")
        rig.loop.drain()
        rig.assertFailure(turn, Origin.SYNTH, Fault.QUEUE_FULL)
        assertTrue(rig.events.all { it.pending in 0..2 })
        assertEquals(1, rig.syntheses.size)
        assertEquals(1, rig.players.single().cancels)
        assertEquals(1, clip.closes)
    }

    @Test fun replyAndCallbackBacklogsAreBounded() {
        val rig = Rig(Limits(maxReplyChars = 4, maxPendingDeltas = 2))
        val first = rig.session.send("长度")
        val callback = rig.requests.single().callback
        callback.delta(0, "四个汉字")
        rig.loop.drain()
        assertEquals("四个汉字", rig.text)
        callback.delta(1, "溢出")
        rig.loop.drain()
        rig.assertFailure(first, Origin.MODEL, Fault.LIMIT)
        val second = rig.session.send("积压")
        repeat(200) { rig.requests.last().callback.delta(it, "片") }
        // At most two chunks, one failure and the idle deadline can be pending.
        assertTrue(rig.loop.pending <= 4)
        rig.loop.drain()
        rig.assertFailure(second, Origin.MODEL, Fault.LIMIT)
        val third = rig.session.send("先限流再入队")
        val stream = rig.requests.last().callback
        repeat(50) {
            stream.delta(it, "A".repeat(1000))
            stream.completed(it + 1)
            stream.failed(Fault.NETWORK)
        }
        assertEquals(2, rig.loop.pending) // deadline + one limit error, no queued payload
        rig.loop.drain()
        rig.assertFailure(third, Origin.MODEL, Fault.LIMIT)
    }

    @Test fun nonMonotonicProgressIsIgnoredAndInvalidRmsSelectsFallback() {
        val rig = Rig()
        rig.startSpeech("口型。")
        rig.ready()
        val playback = rig.players.single().callback
        playback.progress(4, Float.NaN)
        playback.progress(4, .8f)
        playback.progress(2, .8f)
        rig.loop.drain()
        assertEquals(1, rig.openings.size)
        assertEquals(Signal.Playing(1, LipMode.SIMPLIFIED), rig.signals.last())
        playback.progress(14, 0f)
        rig.loop.drain()
        assertEquals(Signal.Playing(1, LipMode.RMS), rig.signals.last())
        assertTrue(rig.openings[1].second < rig.openings[0].second)
        assertTrue(rig.openings.all { it.second in 0f..1f })
    }

    @Test fun asynchronousFailuresCancelTheOtherBranchAndReleaseAudio() {
        val rig = Rig()
        val synthesis = rig.startSpeech("合成失败。")
        rig.syntheses.single().callback.failed(Fault.TTS_UNAVAILABLE)
        rig.loop.drain()
        rig.assertFailure(synthesis, Origin.SYNTH, Fault.TTS_UNAVAILABLE)
        assertEquals(1, rig.requests.last().cancels)

        val player = rig.startSpeech("播放失败。")
        val clip = rig.ready()
        rig.players.last().callback.failed(Fault.PLAYBACK)
        rig.loop.drain()
        rig.assertFailure(player, Origin.PLAYER, Fault.PLAYBACK)
        assertEquals(1, clip.closes)

        val model = rig.startSpeech("网络中断。")
        val interrupted = rig.ready()
        rig.requests.last().callback.failed(Fault.NETWORK)
        rig.loop.drain()
        rig.assertFailure(model, Origin.MODEL, Fault.NETWORK)
        assertEquals(1, interrupted.closes)
        assertEquals(1, rig.players.last().cancels)
    }

    @Test fun synchronousAdapterExceptionsAreSanitizedAndRolledBack() {
        val rig = Rig()
        for ((source, fault) in listOf(
            Origin.MODEL to Fault.MODEL, Origin.SYNTH to Fault.SYNTHESIS,
            Origin.PLAYER to Fault.PLAYBACK, Origin.CHARACTER to Fault.CHARACTER
        )) {
            rig.throwAt = source
            val turn = rig.session.send("异常")
            if (source != Origin.MODEL) {
                rig.requests.last().callback.delta(0, "[mood:proud]很高兴！")
                rig.loop.drain()
            }
            if (source == Origin.PLAYER) assertEquals(1, rig.ready().closes)
            rig.assertFailure(turn, source, fault)
        }
        assertFalse(rig.events.toString().contains("PRIVATE_TEST_VALUE"))
    }

    @Test fun closingAnActiveSessionIsIdempotentAndRejectsNewWork() {
        val rig = Rig()
        val turn = rig.startSpeech("关闭中。")
        val clip = rig.ready()
        val playback = rig.players.single().callback
        playback.progress(2, .3f)
        rig.loop.drain()
        rig.session.close()
        val state = rig.observedState()
        assertFalse(rig.session.isCurrent(turn))
        rig.session.close()
        rig.session.interrupt()
        playback.progress(6, .8f)
        playback.ended()
        rig.requests.single().callback.delta(1, "关闭后")
        rig.loop.advance(100_000)
        rig.assertReset(turn)
        assertEquals(state, rig.observedState())
        assertEquals(1, clip.closes)
        assertEquals(1, rig.players.single().cancels)
        assertEquals(1, rig.requests.single().cancels)
        assertEquals(listOf("model", "synth", "player", "expression", "mouth").sorted(), rig.closed.sorted())
        assertEquals(0, rig.loop.pending)
        assertThrows(IllegalStateException::class.java) { rig.session.send("已关闭") }
    }

    private class ManualLoop : SessionLoop {
        private val owner = Thread.currentThread()
        private class Task(val due: Long, val block: () -> Unit)
        private val tasks = ConcurrentLinkedQueue<Task>()
        @Volatile private var now = 0L
        val pending get() = tasks.size
        override fun checkOwner() = check(Thread.currentThread() === owner)
        override fun nowMs() = now
        override fun post(block: () -> Unit) {
            tasks.add(Task(now, block))
        }
        override fun after(delayMs: Long, block: () -> Unit): Cancel {
            val task = Task(now + delayMs, block)
            tasks.add(task)
            return Cancel { tasks.remove(task) }
        }
        fun drain() = advance(0)
        fun advance(deltaMs: Long) {
            checkOwner()
            val target = now + deltaMs
            // minByOrNull preserves FIFO order when two tasks have equal deadlines.
            while (true) {
                val next = tasks.minByOrNull { it.due } ?: break
                if (next.due > target) break
                tasks.remove(next)
                now = next.due
                next.block()
            }
            now = target
        }
    }

    private class Clip : AudioClip {
        var closes = 0
        override fun close() { closes++ }
    }

    private class Call<T>(val callback: T) : Cancel {
        var cancels = 0
        var onCancel: () -> Unit = {}
        override fun cancel() {
            cancels++
            onCancel()
        }
    }

    private class Rig(limits: Limits = Limits(), replacement: Model? = null) {
        val loop = ManualLoop()
        val requests = mutableListOf<Call<ModelCallback>>()
        val syntheses = mutableListOf<Call<SynthesisCallback>>()
        val players = mutableListOf<Call<PlaybackCallback>>()
        val synthesized = mutableListOf<Segment>()
        val played = mutableListOf<Segment>()
        val events = mutableListOf<Event>()
        val expressions = mutableListOf<Pair<TurnId, Mood>>()
        val openings = mutableListOf<Pair<TurnId, Float>>()
        val resets = mutableListOf<TurnId>()
        val closed = mutableListOf<String>()
        var throwAt: Origin? = null

        val signals get() = events.map { it.signal }
        val text get() = events.filter { it.turn == events.last().turn }
            .mapNotNull { (it.signal as? Signal.Text)?.value }.joinToString("")

        private fun checkAdapter(origin: Origin) {
            loop.checkOwner()
            if (throwAt == origin) error("PRIVATE_TEST_VALUE")
        }

        val session = InteractionSession(loop, replacement ?: object : Model {
            override fun stream(turn: TurnId, prompt: String, callback: ModelCallback): Cancel {
                checkAdapter(Origin.MODEL)
                return Call(callback).also { requests.add(it) }
            }
            override fun close() {
                closed.add("model")
                error("A faulty adapter must not prevent later cleanup")
            }
        }, object : SpeechSynthesizer {
            override fun synthesize(segment: Segment, callback: SynthesisCallback): Cancel {
                checkAdapter(Origin.SYNTH)
                synthesized.add(segment)
                return Call(callback).also { syntheses.add(it) }
            }
            override fun close() { closed.add("synth") }
        }, object : AudioPlayer {
            override fun play(segment: Segment, clip: AudioClip, callback: PlaybackCallback): Cancel {
                checkAdapter(Origin.PLAYER)
                played.add(segment)
                return Call(callback).also { players.add(it) }
            }
            override fun close() { closed.add("player") }
        }, object : ExpressionDriver {
            override fun show(turn: TurnId, mood: Mood) {
                checkAdapter(Origin.CHARACTER)
                expressions.add(turn to mood)
            }
            override fun reset(turn: TurnId) { resets.add(turn) }
            override fun close() { closed.add("expression") }
        }, object : MouthDriver {
            override fun set(turn: TurnId, openness: Float) { openings.add(turn to openness) }
            override fun close() { closed.add("mouth") }
        }, limits) { event ->
            loop.checkOwner()
            events.add(event)
        }

        fun startSpeech(text: String): TurnId {
            val turn = session.send("测试")
            requests.last().callback.delta(0, text)
            loop.drain()
            return turn
        }

        fun ready(): Clip {
            val clip = Clip()
            syntheses.last().callback.ready(clip)
            loop.drain()
            return clip
        }

        fun observedState() = listOf(events.size, expressions.size, openings.size, resets.size,
            synthesized.size, played.size)

        fun assertReset(turn: TurnId) {
            assertEquals(turn to 0f, openings.last())
            assertEquals(1, resets.count { it == turn })
            assertEquals(0, events.last().pending)
        }

        fun assertFailure(turn: TurnId, origin: Origin, fault: Fault) {
            val failure = events.single { it.turn == turn && it.phase == Phase.FAILED }
            assertEquals(origin, failure.origin)
            assertEquals(Signal.Failed(fault), failure.signal)
            assertReset(turn)
        }
    }
}
