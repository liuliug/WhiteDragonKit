package cn.whitedragon.kit.sample

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import android.widget.TextView
import java.util.concurrent.FutureTask

/** Platform-only smoke test. Uses local scripted data and reports stage names only. */
class SmokeInstrumentation : Instrumentation() {
    @Volatile private var screen: MainActivity? = null
    private var stage = "launch"

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun callActivityOnResume(activity: Activity) {
        super.callActivityOnResume(activity)
        if (activity is MainActivity) screen = activity
    }

    override fun onStart() {
        val failure = runCatching {
            startActivitySync(Intent(targetContext, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            })
            await("mock page") { main { has("模拟模型 · 模拟音节") && has("轻点小白打招呼") } }
            main { click("讲个故事") }
            awaitPlayback()
            val (oldReply, frozen) = main {
                val reply = labels().single { it.text.startsWith("我小时候，") }
                val snapshot = reply.text.toString()
                click("晚安")
                reply to snapshot
            }
            awaitPlayback()
            await("new reply completed", 15_000) {
                main { has("等你说话") && has(GOOD_NIGHT) }
            }
            main {
                check(oldReply.isAttachedToWindow && oldReply.text.toString() == frozen)
                check(labels().none { "[mood:" in it.text })
                click("调试")
            }
            passed("MediaPlayer progress, interruption and final text")

            for ((button, notice) in listOf(
                "超时" to "等待超时", "断流" to "连接中断", "乱序" to "回复乱序"
            )) {
                dialogClick(button)
                await("error $button") {
                    main { has("本轮已停止") && labels().any { it.text.startsWith(notice) } }
                }
            }
            dialogClick("迟到")
            awaitPlayback()
            dialogClick("立即换轮")
            await("recovery after late callbacks", 15_000) {
                main { has("等你说话") && labels().count { it.text.toString() == GOOD_NIGHT } == 2 }
            }
            main { check(labels().none { "过期内容" in it.text || "错序片段" in it.text }) }
            passed("timeout, broken stream, sequence gap and late callback recovery")

            dialogClick("立即换轮")
            awaitPlayback()
            val previous = checkNotNull(screen)
            val workers = audioWorkers()
            check(workers.any { it.name == "Dragon-Playback" } && workers.any { it.name == "Dragon-Tone" })
            dialogClick("重建页面")
            await("recreation during playback") {
                main {
                    screen !== previous && previous.isDestroyed &&
                        has("轻点小白打招呼") && !has("打断") && !has(GOOD_NIGHT)
                } && workers.none { it.isAlive }
            }
            main { click("讲个故事") }
            awaitPlayback()
            val last = checkNotNull(screen)
            main { last.finish() }
            await("worker shutdown") { main { last.isDestroyed } && audioWorkers().isEmpty() }
            passed("recreate and finish during playback, old workers exited")
        }.exceptionOrNull()
        if (failure != null) {
            runCatching { main { screen?.finish() } }
            finish(Activity.RESULT_CANCELED, report("FAIL at $stage " + failure.javaClass.simpleName))
        } else {
            finish(Activity.RESULT_OK, report("PASS WhiteDragonKit sample"))
        }
    }

    private fun audioWorkers() = Thread.getAllStackTraces().keys.filter {
        it.isAlive && (it.name == "Dragon-Playback" || it.name == "Dragon-Tone")
    }

    private fun report(value: String) = Bundle().apply { putString("stream", "\n$value\n") }
    private fun passed(value: String) = sendStatus(1, report("PASS $value"))

    private fun <T> main(block: () -> T): T {
        // Capture assertion errors so the runner can report the stage without crashing the UI.
        val task = FutureTask<T> { block() }
        runOnMainSync(task)
        return task.get()
    }

    private fun awaitPlayback() = await("advancing MediaPlayer position") {
        main { has("模拟音节播放中") && has("打断") }
    }

    private fun await(label: String, timeout: Long = 8_000, ready: () -> Boolean) {
        stage = label
        val deadline = SystemClock.uptimeMillis() + timeout
        while (!ready()) {
            check(SystemClock.uptimeMillis() < deadline) { label }
            SystemClock.sleep(40)
        }
    }

    private fun labels(): List<TextView> = screen?.window?.decorView?.labels().orEmpty()
    private fun View.labels(): List<TextView> {
        if (!isShown) return emptyList()
        if (this is TextView) return listOf(this)
        if (this !is ViewGroup) return emptyList()
        return (0 until childCount).flatMap { getChildAt(it).labels() }
    }
    private fun has(label: String) = labels().any { it.text.toString() == label }
    private fun click(label: String) {
        check(labels().single { it.isClickable && it.text.toString() == label }.performClick())
    }

    private fun dialogClick(label: String) {
        await("dialog $label") {
            if (Build.VERSION.SDK_INT >= 29) {
                main {
                    WindowInspector.getGlobalWindowViews()
                        .filter { it !== screen?.window?.decorView && it.hasWindowFocus() }
                        .flatMap { it.labels() }
                        .firstOrNull { it.isClickable && it.text.toString() == label }
                        ?.performClick() == true
                }
            } else {
                val root = uiAutomation.rootInActiveWindow ?: return@await false
                root.packageName == targetContext.packageName &&
                    root.findAccessibilityNodeInfosByText(label)
                        .firstOrNull { it.isClickable && it.text.toString() == label }
                        ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }
        }
    }

    private companion object {
        const val GOOD_NIGHT = "嘘，月亮已经睡着啦。我把尾巴借给你当枕头，晚安"
    }
}
