# 来源与授权记录

## 项目自身

新增 Kotlin 源码、文档、原生 Canvas 小龙、矢量图标以及模拟音节生成代码采用 [MIT](LICENSE)。便于应用开发者修改、集成和再分发，分发时保留版权和许可文本。角色由几何路径和渐变绘制，使用系统字体。截图来自本项目的 Android 模拟运行，使用预设聊天内容。音节由代码生成，未加入录音、音乐或第三方人物素材。

## WhiteDragonPet 的边界

来源为项目发起人提供的 WhiteDragonPet 1.2.0。原主目录没有发现项目级开源许可。本次以兼容协议和行为为边界，重新实现独立模块，原工程和候选副本保留在各自位置。新许可仅适用于本项目有权授权的部分。

| 查到的源文件 | 本次采用的行为 |
| --- | --- |
| `app/src/main/java/cn/whitedragon/pet/EmotionTagParser.kt` | 六个情绪键、大小写和空白容忍、整段首个有效情绪。原解析器遇未知标签会保留余文，Kit 改为过滤保留控制块 |
| `PetOverlayService.kt`、`PetService.java` | 旧入口接收整段、主线程切换表情和朗读。Kit 分离文字、表现、播放和服务，并提供整段兼容函数 |
| `PetAudio.java`、`AudioLipSyncController.kt` | 离线中文语音选择、PCM 振幅门限和指数平滑。按播放头采样，避免提前使用合成回调 |
| `build/ai-chat-review/candidate/app/src/main/java/cn/whitedragon/pet/LlmChatClient.kt` | 候选副本的 HTTPS 校验、禁用重定向与按请求取消思路。主工程没有这个客户端。新适配器读取流式事件 |

原工程中的小赖字体及其 OFL、角色图片、Live2D 模型和二进制库、配音、签名文件均未随本项目分发。若将来引入这些内容，逐项核实许可并随附归属。旧宿主的实际迁移仍待完成。

## 悬浮窗交互参考

示例通知栏的「回到原位」参考 [dsh-pet-android 的长按菜单](https://github.com/kyo615/dsh-pet-android/blob/d64157fdb2bf5a5b93ceb1b374a1c8a6378a4156/README.md#特性)。WhiteDragonKit 使用现有 Kotlin 悬浮服务独立实现位置记忆与复位。上游授权分别覆盖 MIT 代码与有使用限制的素材，本仓库仅链接上游说明。[上游授权记录](https://github.com/kyo615/dsh-pet-android/blob/d64157fdb2bf5a5b93ceb1b374a1c8a6378a4156/NOTICE.md)

## 工具与依赖

版本从 Gradle 配置、实际解析结果与 Maven POM 核对。工具链沿用原工程已验证的版本，生产适配器仅用 Android 平台和 Kotlin 标准库。

| 组件 | 版本与用途 | 来源及许可 |
| --- | --- | --- |
| Gradle Wrapper | 8.13，脚本和 JAR 随源码分发 | [Gradle LICENSE](gradle/LICENSE) 与 [NOTICE](gradle/NOTICE)，Apache-2.0 和随附声明。Wrapper JAR SHA-256 与[官方值](https://services.gradle.org/distributions/gradle-8.13-wrapper.jar.sha256)一致，分发包另有[官方校验值](https://services.gradle.org/distributions/gradle-8.13-bin.zip.sha256) |
| Android Gradle Plugin | 8.13.0，构建 | [Android Tools](https://android.googlesource.com/platform/tools/base/)，Apache-2.0。通过 Google Maven 解析 |
| Kotlin 插件与 stdlib | 2.2.0，编译及运行时 | [Kotlin](https://github.com/JetBrains/kotlin/blob/master/license/LICENSE.txt)，Apache-2.0，标准库运行时依赖的 JetBrains annotations 13.0 同许可 |
| JDK / Android SDK | 本机 JDK 21.0.13.1+2，Java/Kotlin 字节码 17，SDK 36、Build Tools 35.0.0 | 使用者本机安装，不含在项目中。[Android SDK 条款](https://developer.android.com/studio/terms) |
| JUnit / Hamcrest Core | 4.13.2 / 1.3，仅 JVM 测试 | [JUnit 4](https://github.com/junit-team/junit4/blob/main/LICENSE)，EPL-1.0。Hamcrest 父 POM 列为 New BSD |
| org.json:json | 20261213，仅在 JVM 模拟平台 JSON，运行时用 Android 的 org.json | [Maven POM](https://repo.maven.apache.org/maven2/org/json/json/20261213/json-20261213.pom) 声明 Public Domain |

线上模型由使用者自行配置，供应商服务、凭据和音色不随源码提供。
