package cn.whitedragon.kit.sample

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import cn.whitedragon.kit.*
import cn.whitedragon.kit.android.*

class MainActivity : Activity() {
    private val loop = MainLoop()
    private val diagnostics = Diagnostics()
    private val dragon by lazy { DragonView(this) }
    private lateinit var messages: LinearLayout
    private lateinit var chat: ScrollView
    private lateinit var input: EditText
    private lateinit var stop: TextView
    private lateinit var badge: TextView
    private lateinit var status: TextView
    private lateinit var reply: TextView
    private var debugText: TextView? = null
    private var popup: AlertDialog? = null
    private var session: InteractionSession? = null
    private var mock: MockModel? = null
    private var useTts = false
    private var busy = false
    private class Online(val endpoint: String, val modelName: String, val token: String)
    private var onlineConfig: Online? = null
    private val remote get() = onlineConfig != null
    private var currentText = StringBuilder()
    private var sessionStart = true
    private val mode get() = (if (remote) "在线模型" else "模拟模型") +
        (if (useTts) " · 中文 TTS" else " · 模拟音节")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = stack()
        if (Build.VERSION.SDK_INT >= 30) {
            @Suppress("DEPRECATION")
            window.setDecorFitsSystemWindows(false)
            root.setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        val wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        root.setBackgroundColor(PAPER)
        val body = stack().apply { setPadding(dp(16), dp(6), dp(16), dp(12)) }
        root.put(body, MATCH, MATCH)
        val bar = stack(true)
        val title = stack()
        title.put(label("白龙小栖", 22, INK, true))
        badge = label("", 12, MUTED)
        title.put(badge, top = 2)
        bar.put(title, 0, WRAP, 1f)
        bar.put(action("设置", 0, MUTED, ::settings), WRAP)
        bar.put(action("调试", LIGHT, PURPLE, ::debug), WRAP, start = 3)
        body.put(bar)
        val stage = stage()
        val content = stack(wide)
        val talk = stack()
        body.put(content, MATCH, 0, 1f, top = 10)
        if (wide) {
            content.put(stage, 0, MATCH, 0.39f)
            content.put(talk, 0, MATCH, 0.61f, start = 14)
        } else {
            content.put(stage, MATCH, 0, 0.42f)
            content.put(talk, MATCH, 0, 0.58f, top = 10)
        }

        messages = stack().apply { setPadding(0, dp(3), 0, dp(8)) }
        chat = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(messages, FrameLayout.LayoutParams(MATCH, WRAP))
        }
        talk.put(chat, MATCH, 0, 1f)
        val shortcuts = stack(true)
        shortcuts.put(action("讲个故事") { send("讲个故事") }, WRAP)
        shortcuts.put(action("晚安") { send("晚安") }, WRAP, start = 6)
        shortcuts.put(action("生气了？") { send("生气了？") }, WRAP, start = 6)
        val chips = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(shortcuts)
        }
        talk.put(chips)
        talk.put(composer(), top = 9)
        // Let the chat retain usable height when the keyboard leaves little vertical space.
        root.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            val height = view.height - view.paddingBottom - view.paddingTop
            val compact = height < dp(450)
            stage.visibility = if (!wide && compact) View.GONE else View.VISIBLE
            chips.visibility = if (height < dp(300)) View.GONE else View.VISIBLE
        }
        setContentView(root)
        bubble("你好，我是小白。想听听我藏星星的故事吗？", false)
    }

    private fun stage(): FrameLayout {
        val frame = FrameLayout(this).apply {
            background = shape(LIGHT, 26)
            clipToOutline = true
        }
        dragon.contentDescription = "银白小龙，轻点开始对话，再点打断"
        dragon.setOnClickListener { if (busy) session?.interrupt() else send("你好呀") }
        frame.addView(dragon, FrameLayout.LayoutParams(MATCH, MATCH))
        status = label("轻点小白打招呼", 12, INK, true).apply {
            background = shape(0xDCFFFFFF.toInt(), 16)
            setPadding(dp(11), dp(5), dp(11), dp(5))
        }
        frame.addView(status, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END).apply {
            bottomMargin = dp(10)
            marginEnd = dp(10)
        })
        return frame
    }

    private fun composer(): View {
        val row = stack(true)
        row.background = shape(WHITE, 26, 0xFFE6E1F0.toInt())
        row.setPadding(dp(12), dp(5), dp(5), dp(5))
        input = EditText(this).apply {
            hint = "和小白说句话…"
            setHintTextColor(0xFF847F96.toInt())
            background = null
            textSize = 16f
            setTextColor(INK)
            minHeight = dp(42)
            isSingleLine = true
            isSaveEnabled = false
            filters = arrayOf(InputFilter.LengthFilter(8192))
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_SEND) {
                    sendInput()
                    true
                } else false
            }
        }
        row.put(input, 0, WRAP, 1f)
        stop = action("打断", 0xFFFDECF0.toInt(), 0xFF9A3051.toInt()) { session?.interrupt() }
        stop.visibility = View.GONE
        row.put(stop, WRAP, start = 4)
        row.put(action("发送", PURPLE, WHITE, ::sendInput), WRAP, start = 5)
        return row
    }

    private fun bubble(value: String, own: Boolean): TextView {
        val width = resources.displayMetrics.widthPixels
        val wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val item = label(value, 16, if (own) WHITE else INK).apply {
            maxWidth = (width * if (wide) 0.46f else 0.79f).toInt()
            background = shape(if (own) PURPLE else WHITE, 18)
            setPadding(dp(15), dp(11), dp(15), dp(11))
        }
        messages.put(item, WRAP, WRAP, top = 7, align = if (own) Gravity.END else Gravity.START)
        if (messages.childCount > 32) messages.removeViewAt(0)
        scrollDown()
        return item
    }

    private fun scrollDown() {
        chat.post { chat.scrollTo(0, messages.bottom) }
    }

    override fun onStart() {
        super.onStart()
        if (session == null) connect()
    }

    private fun connect(config: Online? = null) {
        session?.close()
        diagnostics.newSession()
        currentText.clear()
        onlineConfig = config
        val online = config?.let { ChatCompletionsModel(it.endpoint, it.modelName) { it.token } }
        mock = if (remote) null else MockModel(loop)
        badge.text = mode
        val expression = object : ExpressionDriver {
            override fun show(turn: TurnId, mood: Mood) = dragon.pose(mood)
            override fun reset(turn: TurnId) = dragon.reset()
        }
        val synth = if (useTts) AndroidSpeech(this) else ToneSpeech()
        session = InteractionSession(loop, online ?: checkNotNull(mock), synth, AndroidPlayer(),
            expression, MouthDriver { _, value -> dragon.mouth(value) },
            Limits(modelIdleMs = if (remote) 30_000 else 2_500), ::onEvent)
        if (!sessionStart) status.text = "准备好了"
        sessionStart = false
    }

    private fun sendInput() {
        val value = input.text.toString().trim()
        if (value.isEmpty()) {
            input.error = "先写一句话吧"
            return
        }
        input.text.clear()
        send(value)
    }

    private fun send(prompt: String, scenario: MockModel.Scenario = MockModel.Scenario.NORMAL) {
        val runtime = session ?: return
        runtime.interrupt()
        mock?.scenario = scenario
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
        bubble(prompt, true)
        currentText.clear()
        reply = bubble("…", false)
        runtime.send(prompt)
    }

    private fun onEvent(event: Event) {
        diagnostics.accept(event)
        when (val signal = event.signal) {
            Signal.Started -> {
                busy = true
                stop.visibility = View.VISIBLE
                status.text = "正在想…"
            }
            is Signal.Text -> {
                currentText.append(signal.value)
                reply.text = currentText.toString()
                if (event.phase == Phase.STREAMING) status.text = "正在回复"
                scrollDown()
            }
            is Signal.Synthesizing -> status.text = "准备声音"
            is Signal.Playing -> status.text = if (useTts) "正在朗读" else "模拟音节播放中"
            is Signal.Played -> status.text = "正在回复"
            is Signal.Failed -> finishTurn("本轮已停止", signal.fault.message())
            Signal.Cancelled -> finishTurn("已打断", if (currentText.isEmpty()) "已打断" else null)
            Signal.Finished -> finishTurn("等你说话", null)
            else -> Unit
        }
        refreshDebug()
    }

    private fun finishTurn(state: String, notice: String?) {
        busy = false
        stop.visibility = View.GONE
        status.text = state
        if (notice != null) {
            if (currentText.isEmpty()) reply.text = notice else bubble(notice, false)
        }
    }

    private fun refreshDebug() {
        debugText?.text = diagnostics.describe(mode, currentText.toString())
    }

    private fun debug() {
        val panel = stack().apply { setPadding(dp(18), dp(8), dp(18), 0) }
        if (!remote) {
            val controls = stack(true)
            val scripts = listOf("超时" to MockModel.Scenario.TIMEOUT, "断流" to MockModel.Scenario.BROKEN,
                "乱序" to MockModel.Scenario.OUT_OF_ORDER, "迟到" to MockModel.Scenario.LATE)
            for ((title, scenario) in scripts) {
                controls.put(action(title) { send("模拟$title", scenario) }, WRAP, start = 3)
            }
            panel.put(HorizontalScrollView(this).apply { addView(controls) })
            panel.put(label("点“迟到”，开始播放后点“立即换轮”，旧回调会在取消后 500 ms 返回。", 13, MUTED), top = 8)
            panel.put(action("立即换轮") { send("晚安") }, top = 6)
        }
        val details = label("", 13).apply { setTextIsSelectable(true) }
        debugText = details
        refreshDebug()
        panel.put(details, MATCH, WRAP, top = 10)
        val dialog = AlertDialog.Builder(this).setTitle("会话调试")
            .setView(ScrollView(this).apply {
                addView(panel)
                // Keep fault controls in reach as the trace grows.
                isFillViewport = true
            })
            .setPositiveButton("关闭", null)
            .setNegativeButton("重建页面") { _, _ -> recreate() }
            .setNeutralButton("打断") { _, _ -> session?.interrupt() }
            .create()
        dialog.setOnDismissListener { debugText = null }
        popup = dialog
        dialog.show()
    }

    private fun settings() {
        val panel = stack().apply { setPadding(dp(20), dp(8), dp(20), dp(10)) }
        val voice = CheckBox(this).apply { text = "设备离线中文朗读"; isChecked = useTts }
        panel.put(voice)
        panel.put(label("关闭时使用模拟音节，只演示节奏与口型。", 13, MUTED))
        val live = CheckBox(this).apply { text = "连接在线模型"; isChecked = remote }
        panel.put(live, top = 8)
        val config = stack()
        val endpoint = EditText(this).apply {
            hint = "完整的 HTTPS 接口地址"
            setText(onlineConfig?.endpoint ?: getString(R.string.default_endpoint))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val name = EditText(this).apply {
            hint = "模型名"
            setText(onlineConfig?.modelName ?: getString(R.string.default_model))
        }
        val secret = EditText(this).apply {
            hint = if (remote) "地址不变时留空可沿用凭据" else "临时凭据"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            isSaveEnabled = false
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        config.put(label("在线模式会将本轮输入发送至填入的地址。凭据只在内存中使用，离开页面后需重填。", 13, MUTED))
        config.put(endpoint)
        config.put(name)
        config.put(secret)
        config.visibility = if (remote) View.VISIBLE else View.GONE
        live.setOnCheckedChangeListener { _, enabled ->
            config.visibility = if (enabled) View.VISIBLE else View.GONE
        }
        panel.put(config)
        panel.put(label("悬浮小白", 16, INK, true), top = 18)
        panel.put(label("独立模拟模式。轻点说话或打断，拖动换位置，长按关闭。", 13, MUTED), top = 6)
        val overlay = stack(true)
        overlay.put(action("开启悬浮") { showOverlay() }, WRAP)
        overlay.put(action("关闭悬浮") { PetOverlayService.stop(this) }, WRAP, start = 8)
        panel.put(overlay, top = 10)
        val dialog = AlertDialog.Builder(this).setTitle("声音与模型")
            .setView(ScrollView(this).apply { addView(panel) })
            .setNegativeButton("取消", null).setPositiveButton("应用", null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { secret.text.clear() }
        popup = dialog
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val online = if (live.isChecked) {
                val address = endpoint.text.toString().trim()
                val token = secret.text.toString().trim().ifEmpty {
                    onlineConfig?.takeIf { it.endpoint == address }?.token.orEmpty()
                }
                if (token.isEmpty()) {
                    secret.error = "请填写临时凭据"
                    return@setOnClickListener
                }
                Online(address, name.text.toString().trim(), token)
            } else null
            useTts = voice.isChecked
            connect(online)
            dialog.dismiss()
        }
    }

    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            popup?.dismiss()
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                toast("授权后请返回设置，再点开启悬浮")
            } catch (_: RuntimeException) {
                toast("请在系统设置中授予悬浮权限")
            }
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        session?.interrupt()
        try {
            PetOverlayService.start(this)
            popup?.dismiss()
        } catch (_: RuntimeException) {
            toast("当前无法启动，请检查悬浮权限后重试")
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    override fun onStop() {
        popup?.dismiss()
        popup = null
        debugText = null
        session?.close()
        session = null
        onlineConfig = null
        mock = null
        super.onStop()
    }
}
