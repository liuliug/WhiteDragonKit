package cn.whitedragon.kit.sample

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.view.Display
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import cn.whitedragon.kit.ExpressionDriver
import cn.whitedragon.kit.InteractionSession
import cn.whitedragon.kit.MockModel
import cn.whitedragon.kit.Mood
import cn.whitedragon.kit.MouthDriver
import cn.whitedragon.kit.Signal
import cn.whitedragon.kit.TurnId
import cn.whitedragon.kit.android.AndroidPlayer
import cn.whitedragon.kit.android.MainLoop
import cn.whitedragon.kit.android.ToneSpeech
import kotlin.math.roundToInt

/** A user-started, independent mock session. No Activity, chat content or credentials are retained. */
class PetOverlayService : Service() {
    companion object {
        private const val CHANNEL = "dragon_overlay"
        private const val STOP = "cn.whitedragon.kit.sample.CLOSE_OVERLAY"
        private const val RESET_POSITION = "cn.whitedragon.kit.sample.RESET_OVERLAY_POSITION"
        private const val NOTIFICATION = 101

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) throw SecurityException("需要悬浮窗权限")
            context.startForegroundService(Intent(context, PetOverlayService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PetOverlayService::class.java))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val safe = Rect()
    private lateinit var windows: WindowManager
    private lateinit var layout: WindowManager.LayoutParams
    private var panel: View? = null
    private var session: InteractionSession? = null
    private var speaking = false
    private var listening = false
    private var closing = false
    private var preferredWidth = 0
    private var preferredHeight = 0
    private val overlaySettings by lazy { getSharedPreferences("sample_overlay", MODE_PRIVATE) }
    private var position = OverlayPosition.Default

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) shutdown()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP || closing) {
            shutdown()
            return START_NOT_STICKY
        }
        if (intent?.action == RESET_POSITION) {
            if (panel != null) {
                position = OverlayPosition.Default
                overlaySettings.edit().remove("x").remove("y").apply()
                placeSavedPosition()
            } else {
                stopSelf()
            }
            return START_NOT_STICKY
        }
        if (panel != null) return START_NOT_STICKY
        try {
            val notification = notification()
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION, notification)
            }
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen, filter, RECEIVER_NOT_EXPORTED)
            else registerReceiver(screen, filter)
            listening = true
            if (!Settings.canDrawOverlays(this) || getSystemService(PowerManager::class.java)?.isInteractive != true) {
                shutdown()
                return START_NOT_STICKY
            }
            attach()
            main.postDelayed(checkWindow, 1_500)
        } catch (_: RuntimeException) {
            shutdown()
            Toast.makeText(this, "桌宠启动失败，请检查悬浮窗权限", Toast.LENGTH_SHORT).show()
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        checkNotNull(getSystemService(NotificationManager::class.java)).createNotificationChannel(
            NotificationChannel(CHANNEL, "桌宠运行状态", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, PetOverlayService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val reset = PendingIntent.getService(this, 2,
            Intent(this, PetOverlayService::class.java).setAction(RESET_POSITION), PendingIntent.FLAG_IMMUTABLE)
        val icon = Icon.createWithResource(this, R.drawable.ic_dragon)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(icon)
            .setContentTitle("白龙桌宠 · 模拟对话与模拟音")
            .setContentText("轻点说话或打断，拖动移位，长按关闭")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(icon, "回到原位", reset).build())
            .addAction(Notification.Action.Builder(icon, "关闭桌宠", stop).build())
            .build()
    }

    private fun attach() {
        val display = getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        val displayContext = createDisplayContext(checkNotNull(display))
        val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val host = if (Build.VERSION.SDK_INT >= 30) displayContext.createWindowContext(type, null)
            else displayContext
        windows = checkNotNull(host.getSystemService(WindowManager::class.java))
        val density = host.resources.displayMetrics.density
        val width = (148 * density).roundToInt()
        val bubbleHeight = (46 * density).roundToInt()
        preferredWidth = width
        preferredHeight = width + bubbleHeight
        position = OverlayPosition(
            overlaySettings.getFloat("x", OverlayPosition.Default.x),
            overlaySettings.getFloat("y", OverlayPosition.Default.y)
        )
        val dragon = DragonView(host).apply { transparentStage = true }
        val bubble = TextView(host).apply {
            text = "轻点说话 · 长按关闭"
            gravity = Gravity.CENTER
            textSize = 12f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(0xFF443961.toInt())
            val pad = (6 * density).roundToInt()
            setPadding(pad, 0, pad, 0)
            background = GradientDrawable().apply {
                cornerRadius = 16 * density
                setColor(0xF9F9F6FF.toInt())
                setStroke(maxOf(1, density.roundToInt()), 0xFFDBD1F8.toInt())
            }
        }
        val root = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            addView(bubble, LinearLayout.LayoutParams(-1, bubbleHeight))
            addView(dragon, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        layout = WindowManager.LayoutParams(width, width + bubbleHeight, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            setTitle("WhiteDragonKit/Pet")
            if (Build.VERSION.SDK_INT >= 30) {
                flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                setFitInsetsTypes(0)
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        measureScreen()
        placeSavedPosition()
        installGestures(root)
        windows.addView(root, layout)
        panel = root
        val loop = MainLoop()
        val expression = object : ExpressionDriver {
            override fun show(turn: TurnId, mood: Mood) = dragon.pose(mood)
            override fun reset(turn: TurnId) = dragon.reset()
        }
        var reply = ""
        session = InteractionSession(loop, MockModel(loop), ToneSpeech(), AndroidPlayer(),
            expression, MouthDriver { _, opening -> dragon.mouth(opening) }) { event ->
            when (val signal = event.signal) {
                Signal.Started -> {
                    speaking = true
                    reply = ""
                    bubble.text = "…"
                }
                is Signal.Text -> {
                    reply = (reply + signal.value).takeLast(20)
                    bubble.text = reply
                }
                Signal.Cancelled, Signal.Finished, is Signal.Failed -> {
                    speaking = false
                    bubble.text = when (signal) {
                        is Signal.Failed -> "播放失败，轻点重试"
                        Signal.Cancelled -> "已打断 · 轻点再聊"
                        else -> "轻点再聊 · 长按关闭"
                    }
                }
                else -> Unit
            }
        }
    }

    // GestureDetector forwards both accessibility actions to performClick / performLongClick below.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun installGestures(root: View) {
        root.setOnClickListener {
            if (speaking) session?.interrupt() else session?.send("你好")
        }
        root.setOnLongClickListener {
            shutdown()
            true
        }
        var dragged = false
        val gestures = GestureDetector(root.context, object : GestureDetector.SimpleOnGestureListener() {
            private var x = 0f
            private var y = 0f
            override fun onDown(e: MotionEvent): Boolean {
                dragged = false
                x = layout.x - e.rawX
                y = layout.y - e.rawY
                return true
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                dragged = true
                place((x + e2.rawX).roundToInt(), (y + e2.rawY).roundToInt())
                return true
            }
            override fun onSingleTapUp(e: MotionEvent): Boolean = root.performClick()
            override fun onLongPress(e: MotionEvent) { root.performLongClick() }
        })
        root.setOnTouchListener { _, event ->
            val handled = gestures.onTouchEvent(event)
            if (!dragged || closing) {
                handled
            } else when (event.actionMasked) {
                MotionEvent.ACTION_UP -> {
                    dragged = false
                    position = OverlayPosition(
                        OverlayPosition.fraction(layout.x, safe.left, safe.width() - layout.width, position.x),
                        OverlayPosition.fraction(layout.y, safe.top, safe.height() - layout.height, position.y)
                    )
                    overlaySettings.edit().putFloat("x", position.x).putFloat("y", position.y).apply()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    dragged = false
                    placeSavedPosition()
                    true
                }
                else -> handled
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun measureScreen() {
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = windows.maximumWindowMetrics
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val bounds = metrics.bounds
            safe.set(bounds.left + bars.left, bounds.top + bars.top,
                bounds.right - bars.right, bounds.bottom - bars.bottom)
        } else {
            val size = Point()
            windows.defaultDisplay.getSize(size)
            safe.set(0, 0, size.x, size.y)
        }
        check(!safe.isEmpty)
        layout.width = minOf(preferredWidth, safe.width())
        layout.height = minOf(preferredHeight, safe.height())
    }

    private fun placeSavedPosition() {
        place(
            OverlayPosition.coordinate(position.x, safe.left, safe.width() - layout.width, OverlayPosition.Default.x),
            OverlayPosition.coordinate(position.y, safe.top, safe.height() - layout.height, OverlayPosition.Default.y)
        )
    }

    private fun place(x: Int, y: Int) {
        layout.x = x.coerceIn(safe.left, safe.right - layout.width)
        layout.y = y.coerceIn(safe.top, safe.bottom - layout.height)
        val root = panel ?: return
        try {
            windows.updateViewLayout(root, layout)
        } catch (_: RuntimeException) {
            shutdown()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (panel == null) return
        try {
            measureScreen()
            placeSavedPosition()
        } catch (_: RuntimeException) {
            shutdown()
        }
    }

    private val checkWindow = object : Runnable {
        override fun run() {
            if (closing) return
            val allowed = runCatching { Settings.canDrawOverlays(this@PetOverlayService) }.getOrDefault(false)
            if (panel?.isAttachedToWindow != true || !allowed) {
                shutdown()
            } else {
                main.postDelayed(this, 1_500)
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) = shutdown()

    private fun shutdown() {
        release()
        stopSelf()
    }

    private fun release() {
        if (closing) return
        closing = true
        main.removeCallbacks(checkWindow)
        if (listening) unregisterReceiver(screen)
        session?.close()
        session = null
        panel?.let { runCatching { windows.removeViewImmediate(it) } }
        panel = null
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        release()
        super.onDestroy()
    }
}
