# WhiteDragonKit

一个供 Android 开发者使用的 AI 角色交互框架。输入一句话，模型按片段回复，角色按情绪切换表情，语音逐段合成并播放。随时发送下一句，会话会撤销旧轮次，防止迟到的文字、音频和动作影响新回复。

**0.1.0-dev · 开发预览版**　最低 Android 8.0（API 26），编译与目标 API 36。默认使用模拟模型和非语言模拟音节，演示无需账号、网络或 API 密钥。示例名为「白龙小栖」。

<p>
  <img src="docs/images/demo.png" width="285" alt="模拟音节播放时的原创小白龙、聊天和打断按钮">
  <img src="docs/images/diagnostics.png" width="285" alt="同轮完成后的播放位置、首段延迟和事件顺序">
</p>

## 启动示例

准备 JDK 21、Android SDK Platform 36、Build Tools 35.0.0 和 Platform Tools。设置 `JAVA_HOME` 与 `ANDROID_HOME`，或让 Android Studio 生成指向本地 SDK 的 `local.properties`。Windows 建议在英文路径下构建。首次执行 Wrapper 和依赖解析需要联网，下载会校验 Gradle 分发包 SHA-256。

在含 `settings.gradle` 的目录打开终端，连接已开启 USB 调试的设备或启动模拟器。

```powershell
.\gradlew.bat :sample:assembleDebug :core:test :android:testDebugUnitTest
.\gradlew.bat :sample:installDebug
& "$env:ANDROID_HOME\platform-tools\adb.exe" shell am start -n cn.whitedragon.kit.sample/.MainActivity
```

macOS / Linux 用 `./gradlew`，ADB 使用 `"$ANDROID_HOME/platform-tools/adb"`。也可以在 Android Studio 运行 `sample`。直接安装的调试包位于 `sample/build/outputs/apk/debug/sample-debug.apk`。

点 **讲个故事**，等“模拟音节播放中”出现后点 **晚安** 或直接发送新消息。旧气泡应停止增长，小龙转入新回复。点 **调试 → 迟到**，等播放开始后点 **立即换轮**，可验证旧回调隔离。点 **设置** 切换中文 TTS、在线模型或开启独立模拟悬浮窗。

示例悬浮窗在松手后记住相对位置，重开或旋转时按屏幕的可移动范围定位。展开桌宠通知，点「回到原位」可恢复到右侧中间。复位交互参考了 [dsh-pet-android 的悬浮桌宠菜单](https://github.com/kyo615/dsh-pet-android/blob/d64157fdb2bf5a5b93ceb1b374a1c8a6378a4156/README.md#特性)，由本项目的 Android 示例实现。

## 结构

| 模块 | 已实现的边界 | 接入点 |
| --- | --- | --- |
| `:core` | 纯 Kotlin/JVM。轮次、取消代次、流式标签、分段、有限队列、计时、调试事件和模拟模型 | [InteractionSession](core/src/main/kotlin/cn/whitedragon/kit/InteractionSession.kt) · [接口](core/src/main/kotlin/cn/whitedragon/kit/Contracts.kt) |
| `:android` | 主线程事件循环、HTTPS Chat Completions 流、离线中文合成、模拟音节、系统播放器与 WAV 振幅采样 | [适配器目录](android/src/main/kotlin/cn/whitedragon/kit/android) |
| `:sample` | 原生 View/Canvas 角色、聊天、故障注入、临时模型配置和可关闭的悬浮服务 | [MainActivity](sample/src/main/kotlin/cn/whitedragon/kit/sample/MainActivity.kt) · [PetOverlayService](sample/src/main/kotlin/cn/whitedragon/kit/sample/PetOverlayService.kt) |

运行时按单线程顺序处理模型与音频回调。情绪事件来自隐藏的 `[mood:...]`，分段时保留情绪快照。每段独占合成和播放通道，首个有效播放进度触发口型。优先按当前 PCM16 WAV 样本计算 RMS，缺少可靠样本时采用标明模式的节奏动画。默认语音队列最多 8 段，超出后明确报错并停止本轮。

## 验证范围

32 项 JVM 测试通过。Android 12 系列 MuMu（API 32）横竖屏均跑通模拟播放、打断换轮、错误恢复和页面重建，也验证了悬浮位置恢复与复位。当前环境缺少中文语音服务，已测试缺失提示。远端模型仅做本地传输替身测试。尚待真实密钥、离线中文音色、Android 16 和物理设备验收。模拟音节没有语言内容，RMS 只用于嘴部开合。示例按单轮发送，不保存长期对话。详见[测试报告](docs/testing.md)。

## 开发与维护

- [宿主接入与验收清单](docs/integration.md) · [快速接入及可运行的模型替换例子](docs/quickstart.md) · [真实模型配置](docs/model.md)
- [事件、线程、取消与资源所有权](docs/runtime.md) · [可重复演示](docs/demo.md)
- [贡献方式](CONTRIBUTING.md) · [实际变更](CHANGELOG.md) · [开发进度](docs/progress.md) · [后续计划](docs/roadmap.md)

新增代码和原创角色使用 [MIT 许可](LICENSE)。第三方依赖和 WhiteDragonPet 的授权范围见[许可与来源](THIRD_PARTY.md)。
