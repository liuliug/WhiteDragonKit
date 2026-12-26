# 接入已有角色项目

先保留宿主现有的角色渲染和页面，再用一个 `InteractionSession` 串联文本、情绪与语音。Android 宿主依赖 `:android`，它会带入 `:core`。仅需在 JVM 上编排会话时，直接依赖 `:core` 并实现 `SessionLoop`。[Gradle 接入与可运行示例](quickstart.md)

| 宿主接入点 | 最小接法 |
| --- | --- |
| 页面生命周期 | 在主线程创建 `MainLoop` 和 `InteractionSession`。页面或服务结束时调用 `close()`。下次进入重新创建一套适配器。 |
| 输入和打断 | 发送动作调用 `send(prompt)`，停止动作调用 `interrupt()`。直接发送下一句也会取消正在进行的轮次。 |
| 气泡 | 在 `Signal.Started` 为 `event.turn` 创建气泡，再把同轮 `Signal.Text.value` 追加进去。收到终态即可标记气泡已结束。 |
| 表情和嘴型 | 由 `ExpressionDriver.show/reset` 和 `MouthDriver.set` 更新已有角色。宿主主动启动的延时动画携带完整 `TurnId`。 |
| 声音 | 首次接入使用 `ToneSpeech` 和 `AndroidPlayer` 验证事件流。已有朗读入口在接入会话播放器后只负责更新画面，避免同一句被播放两次。 |

会话接管构造时传入的模型、合成器、播放器和角色驱动。模型的请求和语音的每次操作各有自己的取消句柄。合成器调用 `ready(clip)` 后将载荷交给会话，播放器在取消后应尽快结束输出。适配器负责停止自己的工作，核心负责拒绝过期的结果。宿主若另有延时更新，可在最终写入角色前用同一个主线程循环检查轮次。

```kotlin
fun postCharacterUpdate(
    loop: SessionLoop,
    session: InteractionSession,
    turn: TurnId,
    apply: () -> Unit
) = loop.post {
    if (session.isCurrent(turn)) apply()
}
```

该检查只用于延时的活跃轮次更新。角色清理由 `reset` 完成，因为会话会先标记旧轮次已失效，再执行复位。观察者需要触发新的会话命令时同样先排队到下一次循环。[线程和资源约定](runtime.md)

## JVM 示例

运行 `./gradlew :jvm-example:run`（Windows 用 `gradlew.bat`）。示例只依赖 `:core`，运行时无需设备、模型 API 或语音服务。第一轮开始模拟播放后，示例发送“晚安”替换旧轮，并检查旧轮的取消终态和新轮的完成终态。模拟时钟与模拟音频用于验证事件顺序。[示例源码](../examples/jvm/src/main/kotlin/cn/whitedragon/kit/example/HeadlessDemo.kt)

## 可重复验收

1. 按 README 构建并启动 `:sample`。确认标题下显示“模拟模型 · 模拟音节”，点“讲个故事”。核对中文气泡、分段播出的合成音节、角色表情和嘴型。合成音节用于测试播放链路。
2. 在“调试”里点“迟到”，等到 `PLAYING` 后点“立即换轮”。旧模拟模型会在取消约 500 ms 后再次回调，界面只应推进新轮的“晚安”回复。打开事件历史，核对旧轮有取消终态且新轮有完成终态。
3. 用 `./gradlew :core:test --tests "*quickstartAdapter*"` 跑最小可替换模型用例。该用例将拆开的情绪标签传给会话，检查只有正文到达显示与语音分段、情绪为 HAPPY、播放结束后发出完成事件。完整回归请执行贡献文档中的任务。
4. 需要悬浮宿主时，在示例设置里开启悬浮，按系统提示赋权。拖动后关闭并重新开启，核对位置恢复。旋转时检查桌宠仍在安全区，展开桌宠通知并点“回到原位”检查默认位置。示例的悬浮服务只用模拟模型与模拟音节。

已安装的离线中文 TTS、真实模型和 Live2D 宿主按各自环境单独验收。[演示用例与失败判据](demo.md) · [设备测试与已知边界](testing.md)
