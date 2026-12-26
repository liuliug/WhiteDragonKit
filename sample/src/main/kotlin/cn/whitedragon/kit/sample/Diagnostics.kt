package cn.whitedragon.kit.sample

import android.os.Build
import cn.whitedragon.kit.*
import java.util.ArrayDeque

/** Only metadata enters the bounded history. Visible deltas live in the chat bubble. */
internal class Diagnostics {
    private val history = ArrayDeque<String>()
    private var event: Event? = null
    private var cancellations = 0
    private var lastError: Fault? = null
    private var currentMode = LipMode.CLOSED
    private val emotions = ArrayDeque<Mood>()

    fun newSession() {
        event = null
        currentMode = LipMode.CLOSED
        emotions.clear()
    }

    fun accept(e: Event) {
        event = e
        val label = when (val s = e.signal) {
            Signal.Started -> {
                emotions.clear()
                "开始"
            }
            is Signal.Text -> "增量 +${s.value.length}"
            is Signal.Emotion -> {
                if (emotions.size >= 6) emotions.removeFirst()
                emotions.add(s.mood)
                "表情 ${s.mood}"
            }
            Signal.ModelDone -> "模型完成"
            is Signal.Queued -> "入队 ${s.index}"
            is Signal.Synthesizing -> "合成 ${s.index}"
            is Signal.Playing -> {
                currentMode = s.mode
                "播放 ${s.index} · ${s.mode}"
            }
            is Signal.Played -> "播完 ${s.index}"
            is Signal.Failed -> {
                lastError = s.fault
                "失败 ${s.fault}"
            }
            Signal.Cancelled -> {
                cancellations++
                "取消"
            }
            Signal.Finished -> "完成"
        }
        if (e.signal is Signal.Played || e.pending == 0) currentMode = LipMode.CLOSED
        if (history.size >= 30) history.removeFirst()
        history.add("${e.turn.session.take(4)}/${e.turn.number} #${e.order} +${e.elapsedMs}ms ${e.origin} · $label")
    }

    fun describe(mode: String, cleanText: String): String = buildString {
        val state = event
        appendLine("$mode · ${Build.MODEL} / API ${Build.VERSION.SDK_INT}")
        if (state != null) {
            appendLine("会话 ${state.turn.session.take(4)} · 第 ${state.turn.number} 轮 · 代次 ${state.turn.generation} · ${state.phase}")
            appendLine("语音 ${state.pending}/8（含当前段） · 口型 $currentMode")
            appendLine("情绪 ${emotions.joinToString(" → ").ifEmpty { "—" }}")
            appendLine("增量正文  ${cleanText.takeLast(160).ifBlank { "—" }}")
            appendLine("发送 → 首段正文  ${state.firstTextMs?.let { "$it ms" } ?: "—"}")
            appendLine("发送 → 首次播放进度  ${state.firstPlaybackMs?.let { "$it ms" } ?: "—"}")
        }
        appendLine("共取消 $cancellations 次 · 最近错误 ${lastError ?: "无"}")
        appendLine("最近事件（从新到旧）")
        history.descendingIterator().forEach { appendLine(it) }
    }
}

internal fun Fault.message(): String = when (this) {
    Fault.NETWORK -> "连接中断，检查网络后重试"
    Fault.AUTH -> "认证失败，请检查临时凭据"
    Fault.RATE_LIMIT -> "请求过于频繁，请稍后再试"
    Fault.PROTOCOL -> "回复乱序、残缺或没有可朗读的正文，请重试"
    Fault.TIMEOUT -> "等待超时，已停止本轮，可以重新发送"
    Fault.CONFIG -> "请检查 HTTPS 地址、模型名和临时凭据"
    Fault.MODEL -> "模型没有正常完成，请重试"
    Fault.TTS_UNAVAILABLE -> "缺少离线中文语音，请安装语音包或切换到模拟音节"
    Fault.SYNTHESIS -> "语音合成失败，请切换音源后重试"
    Fault.PLAYBACK -> "音频无法播放，请检查设备后重试"
    Fault.CHARACTER -> "角色显示异常，请重建会话"
    Fault.QUEUE_FULL -> "回复分段过多，已停止播报。请尝试更短的问题"
    Fault.LIMIT -> "回复超出容量限制，请重试"
}
