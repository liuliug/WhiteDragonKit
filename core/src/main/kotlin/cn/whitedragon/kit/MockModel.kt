package cn.whitedragon.kit

/** Deterministic local deltas. No network, key or service latency is involved. */
class MockModel(private val loop: SessionLoop, var scenario: Scenario = Scenario.NORMAL) : Model {
    enum class Scenario { NORMAL, TIMEOUT, BROKEN, OUT_OF_ORDER, LATE }
    private val timers = mutableSetOf<Cancel>()
    private var closed = false

    private fun schedule(delay: Long, action: () -> Unit): Cancel {
        lateinit var handle: Cancel
        handle = loop.after(delay) {
            timers.remove(handle)
            if (!closed) action()
        }
        timers.add(handle)
        return Cancel { if (timers.remove(handle)) handle.cancel() }
    }

    override fun stream(turn: TurnId, prompt: String, callback: ModelCallback): Cancel {
        loop.checkOwner()
        check(!closed)
        val script = scenario
        val tasks = mutableListOf<Cancel>()
        val fragments = when {
            "故事" in prompt -> listOf("[mo", "od:proud]", "我小时候，", "把一颗星星藏进了角里。",
                "[mood:", "shy]后来每次害羞，", "它都会偷偷发光。", "你看，又亮了")
            "睡" in prompt || "晚安" in prompt -> listOf("[mood:sle", "epy]嘘，", "月亮已经睡着啦。",
                "我把尾巴借给你当枕头，", "晚安")
            "生气" in prompt -> listOf("[mood:angry]", "哼，谁把我的饼干吃光啦？",
                "[mood:shy]", "啊，原来是我自己。")
            else -> listOf("[mo", "od:happy]", "我听见啦！", "今天的云像一团棉花糖。",
                "[mood:shy]", "要一起去云上", "看星星吗？")
        }
        when (script) {
            Scenario.TIMEOUT -> Unit // Let the session's actual idle watchdog fire.
            Scenario.BROKEN -> {
                tasks += schedule(120) { callback.delta(0, "[mood:happy]刚刚听到一半") }
                tasks += schedule(680) { callback.failed(Fault.NETWORK) }
            }
            Scenario.OUT_OF_ORDER -> {
                tasks += schedule(120) { callback.delta(0, "这一段之后") }
                tasks += schedule(600) { callback.delta(2, "错序片段") }
            }
            Scenario.LATE -> {
                // Keep the model request open throughout the first long playback.
                val steps = listOf("[mood:happy]听见风吹过云朵的声音了吗？", "我要数到三，",
                    "一，", "二，", "三！", "你可以随时打断我。")
                steps.forEachIndexed { index, text ->
                    tasks += schedule(120L + 1_500L * index) { callback.delta(index, text) }
                }
                tasks += schedule(9_120) { callback.completed(steps.size) }
            }
            Scenario.NORMAL -> {
                fragments.forEachIndexed { index, text ->
                    tasks += schedule(140L + 285L * index) { callback.delta(index, text) }
                }
                tasks += schedule(140L + 285L * fragments.size) { callback.completed(fragments.size) }
            }
        }
        var cancelled = false
        return Cancel {
            if (!cancelled) {
                cancelled = true
                tasks.forEach { it.cancel() }
                if (!closed && script == Scenario.LATE) {
                    schedule(500) {
                        callback.delta(0, "[mood:angry]过期内容")
                        callback.failed(Fault.MODEL)
                    }
                }
            }
        }
    }

    override fun close() {
        loop.checkOwner()
        closed = true
        timers.forEach { it.cancel() }
        timers.clear()
    }
}
