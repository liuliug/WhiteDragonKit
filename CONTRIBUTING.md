# 参与开发

请先按 [README](README.md) 运行默认模拟示例。改动聚焦一个行为，附最小复现、目标 API、设备/模拟器、使用的模型和音源类型。报告中删除凭据、私人消息、服务返回体和可识别账号的信息。

- 会话问题优先用可控时钟复现，覆盖延迟到达、同步取消回调、失败清理及恢复。新增适配器说明线程、超时、取消方式和资源归属。
- UI 改动检查窄屏、横屏、打断、后台与页面重建。音频改动说明采样格式、播放时钟及降级模式。新资源附来源和许可。
- 在项目根目录执行下列检查，并按[设备测试步骤](docs/testing.md)记录能运行的部分。无法验证的环境列入待验证。更新相关接口文档和变更记录。

```powershell
.\gradlew.bat :core:test :android:testDebugUnitTest :android:lintDebug :sample:lintDebug :android:assembleRelease :sample:assembleDebug :sample:assembleDebugAndroidTest
```

贡献应有权依照本项目 [MIT 许可](LICENSE) 分发。第三方内容保留原始许可与归属。请勿提交本地 SDK 路径、签名私钥、构建缓存或服务凭据。
