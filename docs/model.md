# 接入流式模型

`ChatCompletionsModel` 位于 `:android`，实现 `:core` 的 `Model`。每轮只发送一条角色提示和本轮用户输入。跨轮上下文由接入方另行管理。模型可能忽略情绪提示，纯文本仍可分段播放。

## 最小配置

在宿主清单声明 `android.permission.INTERNET`。将下列函数返回的对象作为会话的模型参数。每个会话使用自己的实例，由会话在关闭时释放。

```kotlin
import cn.whitedragon.kit.Model
import cn.whitedragon.kit.android.ChatCompletionsModel

fun directForDevelopment(readCredential: () -> String): Model =
    ChatCompletionsModel(
        endpoint = "https://api.deepseek.com/chat/completions",
        model = "deepseek-flash",
        credential = readCredential
    )

fun viaRelay(fetchSessionToken: () -> String): Model =
    ChatCompletionsModel(
        endpoint = "https://relay.example/character/reply",
        model = "character",
        credential = fetchSessionToken
    )
```

直连限个人开发调试。凭据函数在工作线程上按请求调用，返回当前令牌本身，适配器添加 `Bearer `。如果凭据来自界面，先在主线程取值，避免工作线程访问 View。公开分发时，将示例中的保留域名和模型名换成受信任中转地址与实际路由名，服务端保管供应商密钥，应用只拿有时效的会话令牌。切换端点时重新获取与新端点匹配的凭据。禁止把长期密钥放进 APK、源码、截图、异常文案或导出日志。

端点要求完整 HTTPS 路径，拒绝用户信息、查询串、片段、路径回退、路径中的百分号和 HTTP 重定向。请求使用平台 TLS 校验。传入的提示会发送至指定端点，只有选择实际网络适配器才需要联网。客户端不会自动重试可能已计费的请求。

## 协议与失败处理

- 发出 `POST` JSON，设置 `model`、`messages`、`stream: true`。直连 `api.deepseek.com` 时追加 `thinking.type = disabled`，中转请求保持通用字段。[DeepSeek 首次调用](https://api-docs.deepseek.com/) · [思考模式](https://api-docs.deepseek.com/zh-cn/guides/thinking_mode/)
- 只接受 HTTP 200 的 `text/event-stream`。仅将单一选项的 `delta.content` 字符串交给本轮回调，序号从 0 递增。解析器跳过保活注释、推理字段和统计块。正常完成需要正文、`finish_reason = stop` 和以空行结束的 `data: [DONE]`。中转服务应及时刷新每个事件，并透传这两个结束信号。[Chat Completions 流式响应](https://api-docs.deepseek.com/zh-cn/api/create-chat-completion/)
- 连接超时 8 秒，单次阻塞读取超时 20 秒，会话层另有超时控制。每轮用户输入上限 8192 个 UTF-16 单元，适配器正文上限 16384，单事件缓冲上限 65536，解码流总上限 2097152。会话层可以采用更低的上限。
- `401/403` 映射到 `AUTH`，`429` 映射到 `RATE_LIMIT`，`408/504` 和套接字超时映射到 `TIMEOUT`。断流缺失结束标记、无效 UTF-8、超限或协议结构错误返回 `PROTOCOL`。截断、服务端错误帧及其他非成功状态返回 `MODEL`。界面只接收分类，不显示远端错误体或网络异常原文。[服务端错误码](https://api-docs.deepseek.com/quick_start/error_codes/)
- 每个调用独立持有连接和取消句柄。取消立即标记失效、中断工作任务并异步断开连接，会话仍需核对轮次以抵御并发中的最后一个回调。最多同时运行四个网络任务，旧任务阻塞占满时新请求返回 `MODEL`，可稍后重新发送。关闭模型会取消所有在途任务，重复关闭安全。

## 本地验证

```powershell
.\gradlew.bat :android:testDebugUnitTest --tests "*ChatCompletionsModelTest"
```

测试通过注入假的 `HttpsURLConnection` 验证请求体、凭据轮换、事件分帧、错误和慢取消。运行不需要供应商账号。真实供应商可用性、流式延迟与中转部署需单独验收。该实现沿用 WhiteDragonPet 候选版 `LlmChatClient.kt` 的 HTTPS 校验和逐请求取消思路，将整包读取改为逐事件解码。
