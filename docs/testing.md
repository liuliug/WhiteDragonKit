# 测试与验收记录

本地工作记录为 2026-12-26 至 2026-12-27。Windows、PowerShell 7.6.9，JDK 21.0.13.1+2，Gradle Wrapper 8.13，AGP 8.13.0，Kotlin 2.2.0，SDK Platform 36，Build Tools 35.0.0。示例应用目标 36，最低 26。所有真实网络模型调用和外部服务部署均留待单独验收。

## 基线与构建

原 WhiteDragonPet 主工程为 1.2.0，单一 `:app` 模块，目录没有 Git 仓库，无法通过 Git 比对历史未提交内容。执行原目录工具链的 `.\.tools\gradle-8.13\bin\gradle.bat --console=plain --offline :app:assembleDebug`，结果 BUILD SUCCESSFUL，36 个任务中 1 个执行、35 个最新。基线存在实验性 `android.overridePathCheck` 提示。未将原工程的构建产物、密钥和缓存纳入源码。

以下为新工程实际运行的命令。环境变量分别指向本机 JDK、SDK、Android 用户目录和 Gradle 缓存。首次运行已联网解析依赖。离线命令需要已有缓存。

```powershell
.\gradlew.bat --console=plain --offline :core:test :android:testDebugUnitTest :android:assembleRelease :sample:assembleDebug :sample:assembleDebugAndroidTest :android:lintDebug :sample:lintDebug --rerun-tasks
.\gradlew.bat --console=plain :android:testDebugUnitTest :android:lintDebug :sample:lintDebug
& "$env:ANDROID_HOME\build-tools\35.0.0\apksigner.bat" verify --verbose sample\build\outputs\apk\debug\sample-debug.apk
```

完整重跑 BUILD SUCCESSFUL，153 个任务执行。随后将仅限 JVM 的 JSON 依赖从 20250107 更新至 20261213，重跑适配层测试和两模块 Lint 成功。当前两份 Lint 报告均为 `No issues found.`。APK 通过 v2 签名校验，1 个调试签名者。生成 `core/build/libs/core-0.1.0-dev.jar`、`android/build/outputs/aar/android-release.aar`、示例 Debug APK 及仪器测试 APK。未签发上架版本。

本次排查过程包括以下问题。

- 首次下载 Gradle ZIP 中断，校验失败。重试取得完整包并核对官方 SHA-256，通过 Wrapper 执行。没有禁用完整性检查。
- Windows 中的中文路径在本机 JDK 原生 GBK 与 UTF-8 参数文件组合下出现测试类加载失败。改从同一源码的英文路径联接构建后测试通过。保留原工程路径兼容选项，构建仍会显示该选项的实验性提示。
- 初版示例布局参数引用错误及 Lint 发现的 API 30 调用 API 31 边界接口已修正。另补充入队前限流、超长标签、过期载荷、音频尾部和凭据切换保护。上述均属于本次实现。

## JVM 结果

| 测试类 | 通过 | 主要检查 |
| --- | ---: | --- |
| InteractionSessionTest | 16 | 正常终态、替换模型、实际迟到的 Mock、跨线程和连续打断、同轮旧段、播放进度、三种期限、超限、同步异常、重复释放 |
| StreamingTextTest | 4 | 每个拆分位置、逐字符标签、未知及残缺协议、超长控制块、普通括号、中文分段、代理对和残句 |
| ChatCompletionsModelTest | 7 | 伪 HTTPS 连接、首片提前到达、协议结束、错误映射、请求与凭据、慢断开和换轮 |
| WaveTest | 4 | 游标 RMS、损坏数据、非 PCM、立体声、奇数字节块、可取消模拟音频与幂等关闭 |
| 合计 | **31** | 0 失败、0 错误、0 跳过 |

原始结果在 `core/build/test-results/test/`、`android/build/test-results/testDebugUnitTest/`，Lint 报告在对应模块的 `build/reports/lint-results-debug.html`。这些目录由构建生成。

## 模拟器复现

设备为 MuMu Android 12，系统 API 32、x86_64，设备报告型号 ALN_AL1。屏幕原始 900 × 1600，默认 240 dpi，另以 400 dpi 模拟 360 dp 窄屏。测试中临时调整的方向、显示密度与示例悬浮权限已恢复。连接单台目标设备时可以省略序列号参数。

```powershell
$adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
$device = '127.0.0.1:16384' # 换成本机 adb devices 的目标
& $adb -s $device install -r -t sample\build\outputs\apk\debug\sample-debug.apk
& $adb -s $device install -r -t sample\build\outputs\apk\androidTest\debug\sample-debug-androidTest.apk
& $adb -s $device shell am instrument -w -r cn.whitedragon.kit.sample.test/cn.whitedragon.kit.sample.SmokeInstrumentation
```

设备测试会在测试包内启动新页面、清空示例任务并在结束时关闭页面。竖屏 400 dpi 与横屏 240 dpi 复测均得到下列三个 PASS 和最终返回码。判断结果看输出中的 PASS 与 `INSTRUMENTATION_CODE`，仅靠 adb 进程退出码不足以确认。

```text
PASS MediaPlayer progress, interruption and final text
PASS timeout, broken stream, sequence gap and late callback recovery
PASS recreate and finish during playback, old workers exited
PASS WhiteDragonKit sample
INSTRUMENTATION_CODE: -1
```

另外在模拟器上检查了横竖布局、中文离线服务缺失提示、前台悬浮启动、拖动、轻点播放与打断、长按移除、撤销权限后服务退出。悬浮权限通过模拟器 AppOps 临时设置并恢复为 default，系统授权页面人工路径待验。仪器测试验证播放器进度和线程退出，未测量扬声器输出。

## 位置记忆与会话替换复测

- MuMu Android 12、API 32、x86_64 上，从设置启动示例悬浮窗。拖动并长按关闭，重新开启后窗口仍在相同坐标。通知栏「回到原位」恢复默认位置。测试用悬浮权限已恢复为系统默认值。
- 在同一模拟器上锁定屏幕方向，以横屏拖动后切换到竖屏再转回。悬浮窗随可移动区域换位，转回后与旋转前的窗口坐标一致。测试完成后恢复了实例原有方向设置。
- 横屏和竖屏各运行一次本页所列的 `SmokeInstrumentation`，两次均得到三条子测试 PASS、`PASS WhiteDragonKit sample` 和 `INSTRUMENTATION_CODE: -1`。
- 新增 `replacementRejectsAllLateAdaptersFromTheSameTurnAndFinishes`。旧轮仍有待执行文本和播放回调，新轮已开始播放后，工作线程继续向旧轮投递文本、语音和播放回调。验证旧轮不再写入状态、迟到音频被释放、新轮正常结束。当前 :core 21 项、:android 11 项 JVM 测试通过。
- `./gradlew :jvm-example:run` 只用核心库、模拟时钟、模拟模型和模拟播放演示换轮。输出第一轮取消、第二轮正常完成。示例 Debug 可构建且 `lintDebug` 通过。

## 单次模拟观测

[播放界面](images/demo.png)与[完成时的调试面板](images/diagnostics.png)来自同一轮「讲个故事」，竖屏 900 × 1600、400 dpi，Debug、MockModel.NORMAL、ToneSpeech、AndroidPlayer。样本数 1，使用 Android elapsedRealtime 单调时钟，从创建本轮起算。首段非控制正文为 715 ms，首次观察到播放头前进为 1249 ms，三段播完并复位为 7972 ms。包含预设延时、主线程调度、模拟音节生成和播放器准备。该样本仅供核对事件链与读数定义，不能推断真实推理速度、中文合成耗时或实际声学延迟。

## 仍待验证

真实 HTTPS 供应商与临时凭据、离线中文音色、Android 8 / Android 16 物理设备、耳机与音频焦点、熄屏与任务移除在各厂商系统上的表现、外部 Live2D 宿主、商店审核和长期运行均待独立验证。
