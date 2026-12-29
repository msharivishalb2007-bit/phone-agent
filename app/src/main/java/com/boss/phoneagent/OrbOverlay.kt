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
        private val colors = intArrayOf(0xFF00E5FF.toInt(), 0xFF7C4DFF.toInt(), 0xFFFF4FD8.toInt())

        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            val speed = when (state) { THINKING -> 3; SPEAKING -> 2; else -> 1 }
            val a = t * 2f * PI.toFloat() * speed
            val cx = width / 2f; val cy = height / 2f
            val r = (13 + 1.5f * sin(a * 2)) * d
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(cx, cy, r * 1.8f,
                intArrayOf(0x667C4DFF, 0), null, Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, r * 1.8f, p)
            canvas.save()
            canvas.rotate(t * 360f * speed, cx, cy)
            p.shader = SweepGradient(cx, cy, colors + colors[0], null)
            canvas.drawCircle(cx, cy, r, p)
            canvas.restore()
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
            val size = (56 * d).toInt()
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
