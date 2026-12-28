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

/** Siri-style top glow with a crystal core. Touches pass through. */
object OrbOverlay {
    const val LISTENING = 0
    const val THINKING = 1
    const val SPEAKING = 2
    @Volatile var state = LISTENING
    private var view: View? = null
    private var animator: ValueAnimator? = null

    private class Glow(c: Context) : View(c) {
        var t = 0f
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val colors = intArrayOf(0xFF00E5FF.toInt(), 0xFF7C4DFF.toInt(), 0xFFFF4FD8.toInt())

        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            val w = width.toFloat()
            val speed = when (state) { THINKING -> 3; SPEAKING -> 2; else -> 1 }
            val a = t * 2f * PI.toFloat() * speed
            // dark glass fade
            p.style = Paint.Style.FILL
            p.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), 0xCC050814.toInt(), 0, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, w, height.toFloat(), p)
            // flowing waves
            p.style = Paint.Style.STROKE
            p.strokeWidth = 3 * d
            p.shader = LinearGradient(0f, 0f, w, 0f, colors, null, Shader.TileMode.CLAMP)
            val amp = (if (state == SPEAKING) 16 else 9) * d
            for (i in 0..2) {
                path.reset()
                for (s in 0..60) {
                    val x = w * s / 60
                    val y = 100 * d + sin(s / 60f * PI.toFloat()) * amp * sin(s * 0.22f + a + i * 2f)
                    if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                p.alpha = 230 - i * 65
                canvas.drawPath(path, p)
            }
            // pulsing, rotating crystal core
            val cx = w / 2; val cy = 56 * d
            val r = (22 + 3 * sin(a * 2)) * d
            p.alpha = 255
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(cx, cy, r * 1.9f, intArrayOf(0xAA7C4DFF.toInt(), 0), null, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, r * 1.9f, p)
            canvas.save()
            canvas.rotate(t * 360f * speed, cx, cy)
            p.shader = SweepGradient(cx, cy, colors + colors[0], null)
            canvas.drawCircle(cx, cy, r, p)
            canvas.restore()
            p.shader = RadialGradient(cx - r / 3, cy - r / 3, r, 0xDDFFFFFF.toInt(), 0, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, r, p)
        }
    }

    fun show(c: Context) {
        state = LISTENING
        if (view != null || !Settings.canDrawOverlays(c)) return
        try {
            val app = c.applicationContext
            val d = app.resources.displayMetrics.density
            val v = Glow(app)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, (130 * d).toInt(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT)
            lp.gravity = Gravity.TOP
            lp.alpha = 0.8f // Android 12+ blocks touches under more opaque overlays
            app.getSystemService(WindowManager::class.java).addView(v, lp)
            view = v
            v.translationY = -130 * d
            v.animate().translationY(0f).setDuration(320).start()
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
