# 快速接入

将本仓库的 `core` 和 `android` 放到宿主根目录，在 `settings.gradle` 包含两个项目，在应用的 `dependencies` 添加 `implementation project(':android')`。适配层用 `api project(':core')` 暴露核心。沿用本仓库插件版本、Java 17 目标与最低 API 26。仅需 JVM 运行时的项目可只依赖 `:core`，自行提供 `SessionLoop`。本地 AAR 没有内嵌核心 JAR，直接拷贝产物需同时依赖两者与 Kotlin 标准库。

## 用原生 View 接入

以下代码可放入 Android 应用。每个屏幕创建独立实例。主线程在 `onStart` 创建，按钮调用 `runtime.send("你好")` 或 `runtime.interrupt()`，`onStop` 调用 `runtime.close()` 并释放引用。下次回到前台重新创建。示例的 `MainActivity.connect` 与 `PetOverlayService.attach` 分别展示页面和悬浮窗两种宿主。

```kotlin
import android.widget.TextView
import cn.whitedragon.kit.*
import cn.whitedragon.kit.android.*

fun attach(face: TextView, line: TextView, lips: (Float) -> Unit): InteractionSession {
    val loop = MainLoop()
    val expression = object : ExpressionDriver {
        override fun show(turn: TurnId, mood: Mood) {
            face.text = mood.name
        }
        override fun reset(turn: TurnId) {
            face.text = Mood.NEUTRAL.name
        }
    }
    return InteractionSession(
        loop, MockModel(loop), ToneSpeech(), AndroidPlayer(),
        expression, MouthDriver { _, value -> lips(value) }
    ) { event ->
        when (val signal = event.signal) {
            Signal.Started -> line.text = ""
            is Signal.Text -> line.append(signal.value)
            is Signal.Failed -> line.append(" (${signal.fault})")
            else -> Unit
        }
    }
}
```

会话接管模型、合成器、播放器和两个驱动的生命周期。避免把同一个可关闭实例交给两个会话。默认模拟音节可在没有 TTS 服务的设备上工作。

## 替换模型

把上例的 `MockModel(loop)` 换成 `GreetingModel()`。完整示例也在 [GreetingModel.kt](../core/src/test/kotlin/cn/whitedragon/kit/GreetingModel.kt) 中编译并测试。

```kotlin
class GreetingModel : Model {
    override fun stream(turn: TurnId, prompt: String, callback: ModelCallback): Cancel {
        callback.delta(0, "[mo")
        callback.delta(1, "od:happy]你好！")
        callback.completed(2)
        return Cancel {}
    }
}
```

预期只显示并朗读“你好！”，表情为 HAPPY。此同步示例在返回前已交付全部分片。异步请求应立即返回按请求取消的句柄，网络和解码放在工作线程，取消中断读取并释放连接。运行 `./gradlew :core:test --tests "*quickstartAdapter*"` 验证示例。实际 HTTPS 接入见[模型配置](model.md)。

## 替换语音与角色

- 将 `ToneSpeech()` 换成 `AndroidSpeech(context)` 即可请求本机已安装的离线中文语音。适配模块清单自动合并 TTS 服务可见性。没有语音时处理 `TTS_UNAVAILABLE`，显示切换入口。
- 若已有音频生成服务，实现 `SpeechSynthesizer`，每段交付一次 `callback.ready(EncodedAudio(bytes))`，失败传递分类错误。字节必须是系统播放器支持的完整音频文件。传递后不再改动，取消时中止生成。换用裸 PCM 等其他载荷时，配套实现 `AudioClip` 和 `AudioPlayer`。
- 自定义播放器要从播放头回传 `progress(positionMs, rms)`，没有同一时间窗的样本时传 `null`。播放结束前停止读取载荷，发出一次 `ended()` 或 `failed(...)`。取消必须让当前输出停止，避免异步操作影响下一次播放。
- 角色可将 `Mood` 映射成贴图或骨骼参数。延迟动画携带 `TurnId`，在所属线程回到会话循环后用 `runtime.isCurrent(turn)` 判断，`reset` 主动终止旧动作并清零。示例角色的待机动画独立于语音时钟。
- 旧工程整段回复可调用 `parseReply(raw)`，得到首个有效情绪、`hasTag` 和清理后的文本。再用 `EmotionMood.fromTagKey(parsed.mood.name)` 接回原枚举。若要保留后续表情变化，逐片走会话。旧 `PetOverlayService.speakAiReply()` 会自行朗读，接入 Kit 播放器后应由宿主只更新显示，避免重复发声。
