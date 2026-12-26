package com.boss.phoneagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent

// Idhu dhaan agent oda KAI. User permission kudutha, indha service
// screen-la tap, swipe, scroll panna mudiyum.
class AgentAccessibilityService : AccessibilityService() {

    companion object {
        // MainActivity indha instance vechu dhaan command anuppum
        var instance: AgentAccessibilityService? = null
    }

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen change aagum podhu inga varum. Ippo use illa,
        // later screen padikka idhu dhaan use aagum.
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    // Oru idathula tap pandradhu
    fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
            .build()
        dispatchGesture(gesture, null, null)
    }

    // Swipe pandradhu (reels next = keezha irundhu mela swipe)
    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300) {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun scrollDown() {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()
        // Screen center-la irundhu mela swipe = next reel
        swipe(w / 2, h * 0.75f, w / 2, h * 0.25f, 350)
    }

    fun doubleTapCenter() {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()
        tap(w / 2, h / 2)
        // Rendu tap naduvula chinna gap venum, adhaan postDelayed
        android.os.Handler(mainLooper).postDelayed({ tap(w / 2, h / 2) }, 150)
    }

    fun goBack() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun goHome() = performGlobalAction(GLOBAL_ACTION_HOME)
}
