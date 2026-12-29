package com.boss.phoneagent

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/** Small crystal orb only, top-centre. No rays, waves or screen fade. Touches pass through. */
object OrbOverlay {
    const val LISTENING = 0
    const val THINKING = 1
    const val SPEAKING = 2
    @Volatile var state = LISTENING
    private var view: View? = null
    private var animator: ValueAnimator? = null

    private class Orb(c: Context) : View(c) {
        var t = 0f
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val colors = intArrayOf(0xFFFFFFFF.toInt(), 0xFF9A9A9A.toInt(), 0xFF2E2E2E.toInt())

        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            val speed = when (state) { THINKING -> 3; SPEAKING -> 2; else -> 1 }
            val a = t * 2f * PI.toFloat() * speed
            val cx = width / 2f; val cy = height / 2f
            val r = (13 + 1.5f * sin(a * 2)) * d
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(cx, cy, r * 1.8f,
                intArrayOf(0x55FF2A3C, 0), null, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, r * 1.8f, p)
            canvas.save()
            canvas.rotate(t * 360f * speed, cx, cy)
            p.shader = SweepGradient(cx, cy, colors + colors[0], null)
            canvas.drawCircle(cx, cy, r, p)
            canvas.restore()
            // orbital rings like reference (no rays)
            p.style = Paint.Style.STROKE; p.shader = null
            canvas.save(); canvas.rotate(t * 360f * speed, cx, cy)
            p.color = 0xAAFFFFFF.toInt(); p.strokeWidth = 1f * d
            for (deg in floatArrayOf(-30f, 35f, -65f, 15f)) {
                canvas.save(); canvas.rotate(deg, cx, cy)
                canvas.drawOval(cx - r * 1.25f, cy - r * 0.45f, cx + r * 1.25f, cy + r * 0.45f, p)
                canvas.restore()
            }
            p.color = 0x99FFFFFF.toInt()
            for (i in 0 until 24) {
                val a = Math.toRadians((i * 15).toDouble()); val rr = r * 1.55f
                p.style = Paint.Style.FILL
                canvas.drawCircle(cx + (rr * kotlin.math.cos(a)).toFloat(), cy + (rr * kotlin.math.sin(a)).toFloat(), 1.2f * d, p)
            }
            canvas.restore()
            // RED edge shadow + rim (user requirement)
            p.style = Paint.Style.STROKE
            p.shader = null
            p.color = 0x66FF2A3C; p.strokeWidth = 7f * d
            canvas.drawCircle(cx, cy, r + 2f * d, p)
            p.color = 0xFFFF2A3C.toInt(); p.strokeWidth = 2f * d
            canvas.drawCircle(cx, cy, r, p)
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(cx - r / 3, cy - r / 3, r,
                0xCCFFFFFF.toInt(), 0, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, r, p)
        }
    }

    fun show(c: Context) {
        state = LISTENING
        if (view != null || !Settings.canDrawOverlays(c)) return
        try {
            val app = c.applicationContext
            val d = app.resources.displayMetrics.density
            val v = Orb(app)
            val size = (64 * d).toInt()
            val lp = WindowManager.LayoutParams(
                size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT)
            lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            lp.y = (28 * d).toInt()
            lp.alpha = 0.8f
            app.getSystemService(WindowManager::class.java).addView(v, lp)
            view = v
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 3000
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener { v.t = it.animatedValue as Float; v.invalidate() }
                start()
            }
        } catch (_: Exception) { view = null }
    }

    fun hide() {
        animator?.cancel()
        animator = null
        view?.let {
            try { it.context.getSystemService(WindowManager::class.java).removeView(it) } catch (_: Exception) {}
        }
        view = null
    }
}
