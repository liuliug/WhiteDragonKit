package cn.whitedragon.kit.android

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import cn.whitedragon.kit.Cancel
import cn.whitedragon.kit.SessionLoop

class MainLoop : SessionLoop {
    private val handler = Handler(Looper.getMainLooper())

    override fun checkOwner() = check(Looper.myLooper() === handler.looper) {
        "Call the session from the main thread"
    }

    override fun post(block: () -> Unit) {
        handler.post(block)
    }

    override fun after(delayMs: Long, block: () -> Unit): Cancel {
        val action = Runnable(block)
        handler.postDelayed(action, delayMs)
        return Cancel { handler.removeCallbacks(action) }
    }

    override fun nowMs() = SystemClock.elapsedRealtime()
}
