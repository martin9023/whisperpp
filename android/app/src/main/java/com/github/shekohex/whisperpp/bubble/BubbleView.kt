package com.github.shekohex.whisperpp.bubble

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import com.github.shekohex.whisperpp.R
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Kreslí bublinu a její stavy:
 * - IDLE: tmavě šedá s mikrofonem, bez animace
 * - RECORDING: červená, kolem pulzují kroužky a svatozář podle síly hlasu
 * - PROCESSING: oranžová, místo mikrofonu se točí kolečko
 * - DONE: krátce zelená s fajfkou
 * - ERROR: krátce červená s vykřičníkem
 *
 * Kruh bubliny má průměr [circlePx], kolem je okraj [marginPx] pro pulzování.
 */
class BubbleView(
    context: Context,
    private val circlePx: Int,
    private val marginPx: Int,
) : View(context) {

    enum class Look { IDLE, RECORDING, PROCESSING, DONE, ERROR }

    var look: Look = Look.IDLE
        set(value) {
            if (field == value) return
            field = value
            if (value == Look.RECORDING || value == Look.PROCESSING) {
                if (!animator.isStarted) animator.start()
            } else {
                animator.cancel()
            }
            if (value != Look.RECORDING) shownLevel = 0f
            invalidate()
        }

    /** Hlasitost 0..1 během nahrávání. */
    var level: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
        }

    private var phase = 0f
    private var shownLevel = 0f

    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = WHITE
    }
    private val arcRect = RectF()
    private val path = Path()
    private val mic = ContextCompat.getDrawable(context, R.drawable.ic_mic)!!.mutate().apply {
        setTint(WHITE)
    }

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1_200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = circlePx / 2f
        val maxR = r + marginPx

        when (look) {
            Look.IDLE -> {
                drawShadow(canvas, cx, cy, r)
                circle(canvas, cx, cy, r, COLOR_IDLE, 235)
                drawMic(canvas, cx, cy, r)
            }

            Look.RECORDING -> {
                // Dva kroužky, které se pořád rozbíhají ven - je vidět, že to "jede".
                for (i in 0..1) {
                    val p = (phase + i * 0.5f) % 1f
                    circle(canvas, cx, cy, r + p * (maxR - r), COLOR_RECORDING, ((1f - p) * 90).toInt())
                }
                // Svatozář podle hlasu - je vidět, že mikrofon slyší.
                shownLevel += (level - shownLevel) * 0.35f
                if (shownLevel > 0.02f) {
                    circle(canvas, cx, cy, r + shownLevel * (maxR - r), COLOR_RECORDING, 110)
                }
                circle(canvas, cx, cy, r, COLOR_RECORDING, 255)
                drawMic(canvas, cx, cy, r)
            }

            Look.PROCESSING -> {
                drawShadow(canvas, cx, cy, r)
                circle(canvas, cx, cy, r, COLOR_PROCESSING, 255)
                val sr = r * 0.48f
                arcRect.set(cx - sr, cy - sr, cx + sr, cy + sr)
                stroke.strokeWidth = 3.5f * density
                val sweep = 70f + 200f * abs(sin(phase * PI)).toFloat()
                canvas.drawArc(arcRect, phase * 720f - 90f, sweep, false, stroke)
            }

            Look.DONE -> {
                drawShadow(canvas, cx, cy, r)
                circle(canvas, cx, cy, r, COLOR_DONE, 255)
                val s = r * 0.42f
                path.reset()
                path.moveTo(cx - s, cy + s * 0.05f)
                path.lineTo(cx - s * 0.3f, cy + s * 0.7f)
                path.lineTo(cx + s, cy - s * 0.6f)
                stroke.strokeWidth = 4f * density
                canvas.drawPath(path, stroke)
            }

            Look.ERROR -> {
                drawShadow(canvas, cx, cy, r)
                circle(canvas, cx, cy, r, COLOR_ERROR, 255)
                stroke.strokeWidth = 4.5f * density
                canvas.drawLine(cx, cy - r * 0.45f, cx, cy + r * 0.12f, stroke)
                fill.color = WHITE
                fill.alpha = 255
                canvas.drawCircle(cx, cy + r * 0.42f, 2.6f * density, fill)
            }
        }
    }

    private fun circle(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int, alpha: Int) {
        fill.color = color
        fill.alpha = alpha.coerceIn(0, 255)
        canvas.drawCircle(cx, cy, radius, fill)
    }

    private fun drawShadow(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        circle(canvas, cx, cy + 1.5f * density, r + 1f * density, 0xFF000000.toInt(), 45)
    }

    private fun drawMic(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val half = (r * 0.5f).toInt()
        mic.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx + half).toInt(), (cy + half).toInt())
        mic.draw(canvas)
    }

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val COLOR_IDLE = 0xFF455A64.toInt()
        const val COLOR_RECORDING = 0xFFE53935.toInt()
        const val COLOR_PROCESSING = 0xFFFB8C00.toInt()
        const val COLOR_DONE = 0xFF43A047.toInt()
        const val COLOR_ERROR = 0xFFC62828.toInt()
    }
}
