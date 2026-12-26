package cn.whitedragon.kit.sample

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import cn.whitedragon.kit.Mood
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** All artwork is drawn in local coordinates. The host owns the dialogue and audio clocks. */
class DragonView(context: Context) : View(context) {
    var transparentStage = false
        set(value) {
            field = value
            invalidate()
        }

    private var mood = Mood.NEUTRAL
    private var opening = 0f
    private var visible = false
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val sky = gradient(0f, 224f, 0xFF887CC8, 0xFFBAB3ED, 0xFFF9DBEA)
    private val cloud = gradient(157f, 224f, 0xFFFFF8FF, 0xFFDBD9F6)
    private val pearl = gradient(44f, 139f, 0xFFFFFFFF, 0xFFFBF9FF, 0xFFE0E0F9)
    private val scales = gradient(134f, 199f, 0xFFC7C4EA, 0xFFFCFCFF, 0xFFD4D3F1)
    private val wing = gradient(108f, 165f, 0xFFEAE9FF, 0xFFB4A6EF)
    private val horn = gradient(13f, 53f, 0xFFFFF4C8, 0xFFF8CB88, 0xFFE7A267)
    private val iris = gradient(-13f, 14f, 0xFF332859, 0xFF6556B0, 0xFF8CD8F1)
    private val blush = 0xFFFFB7C7.toInt()
    private val lilac = 0xFFA69BCF.toInt()
    private val line = 0xFF675881.toInt()
    private val dark = 0xFF3E335D.toInt()
    private val honey = 0xFFFFD37D.toInt()
    private val white = 0xFFFFFCFF.toInt()

    fun pose(mood: Mood) {
        this.mood = mood
        invalidate()
    }

    /** A normalized opening from the current playback, zero when silent. */
    fun mouth(open: Float) {
        opening = if (open.isFinite()) open.coerceIn(0f, 1f) else 0f
        invalidate()
    }

    fun reset() {
        mood = Mood.NEUTRAL
        opening = 0f
        invalidate()
    }

    private val redraw = Runnable { invalidate() }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visible = isVisible
        if (visible) invalidate() else removeCallbacks(redraw)
    }

    override fun onDetachedFromWindow() {
        visible = false
        removeCallbacks(redraw)
        reset()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (height == 0 || width == 0) return
        val animate = visible && ValueAnimator.areAnimatorsEnabled()
        val time = if (animate) SystemClock.uptimeMillis() % 240_000L / 1000f else 0f
        val breath = sin(time * 2.45f)
        val scale = min(width / 228f, height / 224f)
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        if (!transparentStage) {
            canvas.save()
            val skyScale = height / 224f
            canvas.scale(skyScale, skyScale)
            canvas.translate(0f, -112f)
            canvas.sky(width / (2f * skyScale), time)
            canvas.restore()
        }
        canvas.scale(scale, scale)
        canvas.translate(0f, -112f)
        canvas.oval(2f, 199f, 78f, 10f, 0x206952A0)
        canvas.oval(1f, 198f, 57f, 7f, 0x276952A0)
        canvas.tail(time)
        canvas.pair { wings(breath) }
        canvas.body(breath)
        canvas.translate(0f, breath * 1.8f)
        val tilt = when (mood) {
            Mood.SHY -> 7f
            Mood.PROUD -> -6f
            Mood.SLEEPY -> -8f
            Mood.HAPPY -> 3f + breath * 2f
            Mood.ANGRY -> 0f
            Mood.NEUTRAL -> breath * 1.2f
        }
        canvas.rotate(tilt, 0f, 112f)
        canvas.head(time)
        canvas.restore()
        removeCallbacks(redraw)
        if (animate) postOnAnimationDelayed(redraw, 24L)
    }

    private fun Canvas.sky(half: Float, time: Float) {
        pen.color = white
        pen.shader = sky
        pen.style = Paint.Style.FILL
        drawRect(-half, 0f, half, 224f, pen)
        pen.shader = null
        // Two banks of distant clouds frame the character even on a wide landscape stage.
        pair {
            val edge = max(half, 90f)
            shape(0x36FFFFFF) {
                moveTo(edge, 105f)
                cubicTo(edge - 12f, 105f, edge - 23f, 112f, edge - 25f, 124f)
                cubicTo(edge - 46f, 115f, edge - 54f, 127f, edge - 55f, 136f)
                quadTo(edge - 85f, 134f, 0f, 176f)
                lineTo(edge, 194f)
            }
            shape(0x6BFFEDFC) {
                moveTo(edge, 137f)
                quadTo(edge - 22f, 131f, edge - 32f, 152f)
                quadTo(edge - 54f, 137f, edge - 75f, 163f)
                lineTo(0f, 182f)
                lineTo(0f, 224f)
                lineTo(edge, 224f)
            }
        }
        val moonX = -half * .73f
        oval(moonX, 39f, 25f, 25f, 0x0DFFFBD6)
        oval(moonX, 39f, 20f, 20f, 0x18FFFBD6)
        shape(0xFFFFF2C7.toInt()) {
            moveTo(moonX + 2f, 24f)
            cubicTo(moonX - 22f, 24f, moonX - 19f, 55f, moonX + 1f, 54f)
            quadTo(moonX + 13f, 53f, moonX + 15f, 42f)
            cubicTo(moonX + 5f, 49f, moonX - 8f, 35f, moonX + 2f, 24f)
        }
        for (i in 1..40) {
            val x = ((i * 71 % 101) / 50f - 1f) * half
            val y = 7f + (i * i * 13 + 17 * i) % 128
            val r = 0.9f + sin(time * 1.9f + i) * 0.4f
            if (i % 6 == 0) star(x, y, 2.8f + r, 0xF9FFF5D8.toInt())
            else oval(x, y, r, r, 0xABFFFFFF.toInt())
        }
        star(half * .67f, 46f, 6f, 0xFFFFE9AE.toInt())
        star(half * .72f, 37f, 2.6f, white)
        shape(white, shader = cloud) {
            moveTo(-half, 172f)
            quadTo(-half * .88f, 152f, -half * .71f, 172f)
            quadTo(-half * .59f, 157f, -half * .42f, 175f)
            quadTo(-half * .23f, 159f, 0f, 172f)
            quadTo(half * .25f, 162f, half * .49f, 178f)
            quadTo(half * .73f, 153f, half * .79f, 167f)
            quadTo(half * .91f, 145f, half, 161f)
            lineTo(half, 224f)
            lineTo(-half, 224f)
        }
        shape(0x74FFFFFF) {
            moveTo(-half, 205f)
            quadTo(-half * .79f, 175f, -half * .61f, 206f)
            quadTo(-half * .48f, 193f, -half * .33f, 217f)
            quadTo(0f, 203f, half * .40f, 219f)
            quadTo(half * .57f, 188f, half * .72f, 205f)
            quadTo(half * .83f, 176f, half, 196f)
            lineTo(half, 224f)
            lineTo(-half, 224f)
        }
    }

    private fun Canvas.tail(time: Float) {
        save()
        rotate(sin(time * 1.85f) * 4f, 40f, 179f)
        shape(white, line, shader = scales) {
            moveTo(25f, 167f)
            cubicTo(67f, 190f, 91f, 183f, 91f, 149f)
            cubicTo(116f, 193f, 70f, 209f, 30f, 192f)
        }
        stroke(lilac, 1.1f) {
            moveTo(50f, 192f)
            quadTo(88f, 199f, 95f, 170f)
        }
        shape(0xFFE4DEFF.toInt(), line) {
            moveTo(91f, 159f)
            quadTo(84f, 153f, 83f, 140f)
            quadTo(87f, 141f, 90f, 144f)
            quadTo(91f, 132f, 103f, 125f)
            quadTo(107f, 137f, 101f, 143f)
            lineTo(108f, 141f)
            quadTo(106f, 155f, 91f, 159f)
        }
        stroke(white, 2.6f) {
            moveTo(93f, 151f)
            quadTo(99f, 144f, 100f, 136f)
        }
        restore()
    }

    private fun Canvas.wings(breath: Float) {
        save()
        rotate(6f * breath, 36f, 153f)
        shape(white, line, shader = wing) {
            moveTo(30f, 159f)
            quadTo(44f, 114f, 82f, 110f)
            quadTo(74f, 124f, 82f, 141f)
            quadTo(68f, 138f, 66f, 155f)
            quadTo(52f, 146f, 43f, 166f)
        }
        stroke(white, 3f) {
            moveTo(43f, 143f)
            quadTo(53f, 121f, 76f, 114f)
        }
        stroke(lilac, 1.1f) {
            moveTo(61f, 124f)
            quadTo(66f, 137f, 65f, 151f)
            moveTo(61f, 124f)
            quadTo(72f, 129f, 79f, 139f)
        }
        restore()
    }

    private fun Canvas.body(breath: Float) {
        oval(0f, 159f, 46f, 40f, white, line, scales)
        oval(0f, 173f, 28f, 23f, 0xFFFFF6E5.toInt(), 0x51DBAB95)
        pair {
            save()
            rotate(-22f, 35f, 184f)
            oval(35f, 184f, 17f, 19f, white, line, scales)
            oval(35f, 187f, 8f, 6f, 0xFFE0CDEE.toInt())
            for (i in -1..1) oval(35f + i * 5.6f, 178f + abs(i), 2f, 2.5f, blush)
            restore()
            save()
            if (mood == Mood.SHY) rotate(65f, 31f, 140f)
            else rotate(breath * 2f, 31f, 140f)
            shape(white, line, shader = scales) {
                moveTo(20f, 134f)
                cubicTo(20f, 142f, 8f, 148f, 10f, 162f)
                cubicTo(14f, 181f, 39f, 168f, 39f, 144f)
                lineTo(37f, 132f)
            }
            stroke(lilac, 1.2f) {
                moveTo(16f, 169f)
                lineTo(17f, 165f)
                moveTo(21f, 169f)
                lineTo(22f, 165f)
            }
            restore()
        }
        stroke(0xFF8372BC.toInt(), 5.4f) {
            moveTo(-30f, 130f)
            quadTo(0f, 153f + breath, 30f, 130f)
        }
        oval(0f, 146f + breath, 8f, 8f, honey, 0xFFB67A55.toInt())
        star(0f, 146f + breath, 5f, white)
    }

    private fun Canvas.head(time: Float) {
        pair {
            shape(white, line, shader = pearl) {
                moveTo(44f, 65f)
                quadTo(63f, 53f, 81f, 56f)
                quadTo(78f, 85f, 51f, 87f)
            }
            shape(0xFFFFCDDD.toInt()) {
                moveTo(52f, 70f)
                quadTo(64f, 61f, 75f, 62f)
                quadTo(70f, 78f, 55f, 82f)
            }
            shape(honey, line, shader = horn) {
                moveTo(29f, 48f)
                cubicTo(30f, 34f, 44f, 32f, 44f, 15f)
                cubicTo(51f, 18f, 60f, 45f, 48f, 62f)
            }
            stroke(0xFFCB8C67.toInt(), 1.4f) {
                moveTo(38f, 32f)
                quadTo(43f, 37f, 52f, 36f)
                moveTo(33f, 40f)
                quadTo(43f, 47f, 52f, 44f)
            }
            stroke(0xFFFFF5CE.toInt(), 2.8f) {
                moveTo(46f, 24f)
                quadTo(46f, 30f, 42f, 33f)
            }
        }
        shape(white, line, shader = pearl) {
            moveTo(0f, 39f)
            cubicTo(39f, 39f, 63f, 56f, 60f, 95f)
            cubicTo(76f, 124f, 40f, 138f, 0f, 138f)
            cubicTo(-40f, 138f, -76f, 124f, -60f, 95f)
            cubicTo(-63f, 56f, -39f, 39f, 0f, 39f)
        }
        shape(white, line) {
            moveTo(-22f, 43f)
            quadTo(-19f, 37f, -9f, 34f)
            lineTo(-15f, 30f)
            quadTo(-4f, 25f, 7f, 33f)
            quadTo(7f, 28f, 15f, 26f)
            quadTo(12f, 35f, 20f, 42f)
            close()
        }
        oval(-1f, 45f, 22f, 5.4f, 0xFFFFFFFF.toInt())
        star(0f, 61f, 8f, 0xFFB3A1E9.toInt())
        star(0f, 61f, 3.5f, white)
        pair { side ->
            oval(10f, 58f, 1.5f, 2f, honey)
            val shy = mood == Mood.SHY
            oval(43f, 111f, if (shy) 14f else 10f, if (shy) 7f else 5f,
                if (shy) 0xFFFF9EB6.toInt() else 0x99FFB7C7.toInt())
            stroke(0xFFEA8FA9.toInt(), 1.2f) {
                for (i in 0..2) {
                    moveTo(40f + 4f * i, 109.5f)
                    lineTo(38f + 4f * i, 112.5f)
                }
            }
            oval(4f, 105f, 1.25f, 1.6f, lilac)
            eye(time, side)
        }
        lips()
        when (mood) {
            Mood.HAPPY, Mood.PROUD -> {
                star(-73f, 92f, 7f, honey)
                star(73f, 45f, 5f, honey)
                star(80f, 91f, 4.8f, white)
            }
            Mood.ANGRY -> pair {
                stroke(0xFFE06E86.toInt(), 2.8f) {
                    moveTo(29f, 53f)
                    quadTo(29f, 59f, 23f, 59f)
                    moveTo(34f, 53f)
                    quadTo(34f, 59f, 40f, 59f)
                }
            }
            Mood.SLEEPY -> oval(66f, 96f + sin(time) * 3f, 6f, 6f, 0x55FFFFFF, white)
            else -> Unit
        }
    }

    private fun Canvas.eye(time: Float, side: Float) {
        save()
        translate(27f, 92f)
        val slope = when (mood) {
            Mood.ANGRY -> 6f
            Mood.SHY -> -3f
            Mood.PROUD -> side * 3.5f
            else -> 0f
        }
        stroke(line, 1.8f) {
            moveTo(-7f, -20f + slope)
            quadTo(0f, -24f, 7f, -20f - slope)
        }
        if (mood == Mood.HAPPY || mood == Mood.SLEEPY) {
            val curve = if (mood == Mood.HAPPY) -15f else 10f
            stroke(dark, 3.5f) {
                moveTo(-11f, 2f)
                quadTo(0f, curve, 12f, 1f)
            }
            restore()
            return
        }
        val blink = (abs(time % 4.3f - 3.8f) * 9f).coerceIn(.08f, 1f)
        scale(1f, blink)
        if (mood == Mood.ANGRY) rotate(-18f)
        if (mood == Mood.PROUD) scale(1f, .80f)
        oval(0f, 0f, 13f, 15.3f, white, dark)
        save()
        val glance = if (mood == Mood.SHY) 2.3f else sin(time * .91f) * .7f
        translate(-.8f + glance * side, if (mood == Mood.SHY) 1.5f else 0f)
        oval(0f, 0f, 10.7f, 13.6f, white, shader = iris)
        oval(0f, -2f, 6.6f, 9.5f, 0xFF332C62.toInt())
        oval(-3.8f * side, -6.5f, 4.1f, 4.1f, white)
        oval(4.5f * side, .8f, 1.7f, 1.7f, white)
        star(2f * side, 8.5f, 2.4f, 0xFFFFEFBC.toInt())
        restore()
        stroke(dark, 3.3f) {
            moveTo(-11f, -8f)
            cubicTo(-6f, -18f, 7f, -18f, 12f, -8f)
            quadTo(15f, -8f, 16f, -11f)
        }
        restore()
    }

    private fun Canvas.lips() {
        val open = opening * 12.5f
        if (open > .6f) {
            val w = 6f + opening * 3.5f
            shape(0xFF893D62.toInt(), dark, 1.6f) {
                moveTo(-w, 114f)
                quadTo(0f, 112f, w, 114f)
                cubicTo(w, 118f + open, -w, 118f + open, -w, 114f)
            }
            oval(0f, 115f + open * .54f, w * .57f, 1f + open * .15f, blush)
        } else {
            stroke(dark, 1.9f) {
                if (mood == Mood.ANGRY) {
                    moveTo(-6f, 117f)
                    quadTo(0f, 111f, 6f, 117f)
                } else {
                    moveTo(-9f, 113f)
                    quadTo(-5f, 120f, 0f, 113f)
                    quadTo(5f, 120f, 9f, 113f)
                }
            }
        }
    }

    private inline fun Canvas.pair(drawSide: Canvas.(Float) -> Unit) {
        drawSide(1f)
        save()
        scale(-1f, 1f)
        drawSide(-1f)
        restore()
    }

    private fun Canvas.star(x: Float, y: Float, r: Float, color: Int) {
        shape(color) {
            moveTo(x, y - r)
            quadTo(x + r * .12f, y - r * .14f, x + r * .82f, y)
            quadTo(x + r * .12f, y + r * .14f, x, y + r)
            quadTo(x - r * .12f, y + r * .14f, x - r * .82f, y)
            quadTo(x - r * .12f, y - r * .14f, x, y - r)
        }
    }

    private fun Canvas.oval(
        x: Float, y: Float, rx: Float, ry: Float, fill: Int, edge: Int = 0, shader: Shader? = null
    ) {
        path.rewind()
        path.addOval(x - rx, y - ry, x + rx, y + ry, Path.Direction.CW)
        paintPath(fill, edge, 1.7f, shader)
    }

    private inline fun Canvas.stroke(color: Int, weight: Float, trace: Path.() -> Unit) {
        path.rewind()
        path.trace()
        paintPath(0, color, weight, null)
    }

    private inline fun Canvas.shape(
        fill: Int, edge: Int = 0, weight: Float = 1.7f, shader: Shader? = null, trace: Path.() -> Unit
    ) {
        path.rewind()
        path.trace()
        path.close()
        paintPath(fill, edge, weight, shader)
    }

    private fun Canvas.paintPath(fill: Int, edge: Int, weight: Float, shader: Shader?) {
        if (fill != 0) {
            pen.color = fill
            pen.shader = shader
            pen.style = Paint.Style.FILL
            drawPath(path, pen)
            pen.shader = null
        }
        if (edge != 0) {
            pen.color = edge
            pen.strokeWidth = weight
            pen.style = Paint.Style.STROKE
            drawPath(path, pen)
        }
    }

    private fun gradient(y0: Float, y1: Float, vararg colors: Long) =
        LinearGradient(0f, y0, 0f, y1, IntArray(colors.size) { colors[it].toInt() }, null, Shader.TileMode.CLAMP)
}
