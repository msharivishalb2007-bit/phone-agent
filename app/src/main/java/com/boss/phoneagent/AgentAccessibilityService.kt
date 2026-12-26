package com.boss.phoneagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.random.Random

class AgentAccessibilityService : AccessibilityService() {
    companion object {
        var instance: AgentAccessibilityService? = null
        var currentPackage: String = ""
        var lastNotification: String = ""
    }
    private val handler = Handler(android.os.Looper.getMainLooper())
    private var playing = false

    override fun onServiceConnected() { instance = this }
    override fun onInterrupt() {}
    override fun onDestroy() { instance = null; stopPlaying(); super.onDestroy() }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        // Only window events say what is on screen. Notification events
        // carry the posting app's package and must not fake "app opened".
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            event.packageName?.let { currentPackage = it.toString() }
        }
        if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            val t = event.text.joinToString(" ").trim()
            if (t.isNotBlank()) lastNotification = t
        }
    }

    /** Package actually in the foreground window right now. */
    fun foregroundPackage(): String {
        val rootPkg = try { rootInActiveWindow?.packageName?.toString() } catch (_: Exception) { null }
        if (!rootPkg.isNullOrBlank()) {
            currentPackage = rootPkg
            return rootPkg
        }
        return currentPackage
    }

    fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        dispatchGesture(GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80)).build(), null, null)
    }
    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300) {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        dispatchGesture(GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build(), null, null)
    }
    fun scrollDown() {
        val m = resources.displayMetrics
        swipe(m.widthPixels / 2f, m.heightPixels * 0.75f, m.widthPixels / 2f, m.heightPixels * 0.25f, 350)
    }
    fun scrollUp() {
        val m = resources.displayMetrics
        swipe(m.widthPixels / 2f, m.heightPixels * 0.25f, m.widthPixels / 2f, m.heightPixels * 0.75f, 350)
    }
    fun swipeLeft() { val m=resources.displayMetrics
        swipe(m.widthPixels*0.8f, m.heightPixels/2f, m.widthPixels*0.2f, m.heightPixels/2f, 300) }
    fun swipeRight() { val m=resources.displayMetrics
        swipe(m.widthPixels*0.2f, m.heightPixels/2f, m.widthPixels*0.8f, m.heightPixels/2f, 300) }
    fun hasEditableField(): Boolean =
        rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) != null ||
        allNodes().any { it.isEditable }
    fun doubleTapCenter() {
        val m = resources.displayMetrics
        tap(m.widthPixels / 2f, m.heightPixels / 2f)
        handler.postDelayed(Runnable { tap(m.widthPixels / 2f, m.heightPixels / 2f) }, 150)
    }
    fun goBack() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun goHome() = performGlobalAction(GLOBAL_ACTION_HOME)

    private fun collect(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, depth: Int) {
        if (node == null || depth > 40 || out.size > 600) return
        out.add(node)
        for (i in 0 until node.childCount) collect(node.getChild(i), out, depth + 1)
    }
    fun allNodes(): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        collect(rootInActiveWindow, out, 0)
        return out
    }
    fun readAllText(): String {
        val texts = allNodes().mapNotNull { n ->
            (n.text?.toString() ?: n.contentDescription?.toString())?.trim()
        }.filter { it.isNotBlank() }.distinct()
        return texts.joinToString("\n")
    }
    fun longestText(): String =
        allNodes().mapNotNull { it.text?.toString()?.trim() }
            .filter { it.isNotBlank() }.maxByOrNull { it.length } ?: readAllText()
    fun findTextContaining(query: String): String? {
        val q = query.lowercase().trim()
        if (q.isBlank()) return null
        return allNodes().mapNotNull { it.text?.toString()?.trim() }
            .firstOrNull { it.lowercase().contains(q) }
    }
    fun findAndTap(query: String): Boolean {
        val q = query.lowercase().trim()
        if (q.isBlank()) return false
        val node = allNodes().firstOrNull { n ->
            val t = (n.text?.toString() ?: n.contentDescription?.toString() ?: "").lowercase()
            t.contains(q)
        } ?: return false
        var cur: AccessibilityNodeInfo? = node
        while (cur != null) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent
        }
        val r = Rect(); node.getBoundsInScreen(r)
        if (r.width() > 0 && r.height() > 0) { tap(r.centerX().toFloat(), r.centerY().toFloat()); return true }
        return false
    }
    fun pasteIntoFocused(text: String): Boolean {
        val focus = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focus != null) {
            val args = Bundle()
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            if (focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
            if (focus.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return true
        }
        // fallback: tap first editable field, then paste
        val field = allNodes().firstOrNull { it.isEditable } ?: return false
        val r = Rect(); field.getBoundsInScreen(r)
        tap(r.centerX().toFloat(), r.centerY().toFloat())
        handler.postDelayed(Runnable {
            val args = Bundle()
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }, 400)
        return true
    }

    // Human-like game play: natural delays, occasional small mistakes.
    fun startPlaying() {
        if (playing) return
        playing = true
        schedulePlay()
    }
    fun stopPlaying() { playing = false; handler.removeCallbacksAndMessages("play") }
    private fun schedulePlay() {
        if (!playing) return
        val delay = Random.nextLong(900, 2400)
        handler.postDelayed({
            if (!playing) return@postDelayed
            val m = resources.displayMetrics
            val w = m.widthPixels.toFloat(); val h = m.heightPixels.toFloat()
            val mistake = Random.nextInt(100) < 15
            when (Random.nextInt(4)) {
                0 -> swipe(w * 0.3f, h * 0.7f, w * (if (mistake) 0.45f else 0.7f), h * 0.7f, Random.nextLong(180, 420))
                1 -> swipe(w * 0.7f, h * 0.7f, w * (if (mistake) 0.55f else 0.3f), h * 0.7f, Random.nextLong(180, 420))
                2 -> tap(w * Random.nextDouble(0.35, 0.65).toFloat(), h * Random.nextDouble(0.45, 0.75).toFloat())
                else -> if (!mistake) swipe(w / 2, h * 0.8f, w / 2, h * 0.45f, Random.nextLong(150, 350))
            }
            schedulePlay()
        }, "play", delay)
    }
}
