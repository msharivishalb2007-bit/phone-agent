package com.boss.phoneagent

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator

/**
 * Small floating glowing orb shown ONLY while a command session is
 * active (after wake + voice match), like a listening indicator.
 * Non-touchable, never blocks the app underneath. Hidden otherwise.
 * If overlay permission is missing, silently skipped.
 */
object OrbOverlay {
    private var view: OrbView? = null
    private var wm: WindowManager? = null
    private var animator: ValueAnimator? = null

    private class OrbView(c: Context) : View(c) {
        var pulse = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f; val cy = height / 2f
            val base = minOf(width, height) / 2f
            // outer glow rings (pulse)
            for (i in 2 downTo 1) {
                val r = base * (0.55f + 0.16f * i + 0.10f * pulse)
                paint.shader = null
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 3f
                paint.color = if (i == 1) Color.argb(140, 0, 229, 255)
                              else Color.argb(70, 124, 77, 255)
                canvas.drawCircle(cx, cy, r.coerceAtMost(base - 2f), paint)
            }
            // glowing core: violet -> cyan radial gradient
            val coreR = base * (0.52f + 0.06f * pulse)
            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(
                cx - coreR * 0.3f, cy - coreR * 0.3f, coreR * 1.6f,
                intArrayOf(Color.rgb(0, 229, 255), Color.rgb(124, 77, 255),
                    Color.rgb(40, 20, 110)),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            canvas.drawCircle(cx, cy, coreR, paint)
            paint.shader = null
            // highlight
            paint.color = Color.argb(200, 255, 255, 255)
            canvas.drawCircle(cx - coreR * 0.35f, cy - coreR * 0.35f, coreR * 0.16f, paint)
        }
    }

    fun show(c: Context) {
        if (view != null) return
        if (!Settings.canDrawOverlays(c)) return // skip silently
        try {
            val app = c.applicationContext
            val manager = app.getSystemService(WindowManager::class.java)
            val v = OrbView(app)
            val size = (76 * app.resources.displayMetrics.density).toInt()
            val type = if (Build.VERSION.SDK_INT >= 26)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
            val lp = WindowManager.LayoutParams(
                size, size, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                x = (18 * app.resources.displayMetrics.density).toInt()
                y = (110 * app.resources.displayMetrics.density).toInt()
            }
            manager.addView(v, lp)
            view = v; wm = manager
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1100
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener {
                    v.pulse = it.animatedValue as Float
                    v.invalidate()
                }
                start()
            }
        } catch (_: Exception) {
            view = null; wm = null
        }
    }

    fun hide() {
        try { animator?.cancel() } catch (_: Exception) {}
        animator = null
        try { view?.let { wm?.removeView(it) } } catch (_: Exception) {}
        view = null; wm = null
    }
}
