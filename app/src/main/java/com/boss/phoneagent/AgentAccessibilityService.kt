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
    private var playPackage = ""
    private var lastGestureAt = 0L
    /** Cooldown so queued/duplicate commands cannot machine-gun gestures. */
    private fun gestureAllowed(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastGestureAt < 120) return false
        lastGestureAt = now; return true
    }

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

    fun tap(x: Float, y: Float): Boolean {
        if (!gestureAllowed()) { Prefs.log(this, "Tap blocked by cooldown at $x,$y"); return false }
        val path = Path().apply { moveTo(x, y) }
        return dispatchGesture(GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build(), null, null)
    }
    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300) {
        if (!gestureAllowed()) return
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
        handler.postDelayed(Runnable { lastGestureAt = 0L; tap(m.widthPixels / 2f, m.heightPixels / 2f) }, 350)
    }
    fun goBack() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun goHome() = performGlobalAction(GLOBAL_ACTION_HOME)

    // ---------- Screen analysis engine ----------
    // The agent must SEE the screen before acting: dump the full
    // accessibility tree into elements, fuzzy-match the target against
    // what is actually visible, and only scroll/search as a last resort.
    data class Element(
        val text: String, val desc: String, val className: String,
        val bounds: Rect, val clickable: Boolean, val editable: Boolean,
        val scrollable: Boolean, val node: AccessibilityNodeInfo
    ) {
        val label: String get() = text.ifBlank { desc }
    }

    fun analyze(): List<Element> = allNodes().filter { it.isVisibleToUser }.mapNotNull { n ->
        val r = Rect(); n.getBoundsInScreen(r)
        if (r.width() <= 0 || r.height() <= 0) return@mapNotNull null
        Element(
            text = n.text?.toString()?.trim() ?: "",
            desc = n.contentDescription?.toString()?.trim() ?: "",
            className = n.className?.toString() ?: "",
            bounds = r, clickable = n.isClickable, editable = n.isEditable,
            scrollable = n.isScrollable, node = n
        )
    }

    fun normText(x: String): String =
        x.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** exact > startsWith > contains > token overlap. 0 = no match. */
    fun matchScore(label: String, query: String): Int {
        val l = normText(label); val q = normText(query)
        if (l.isBlank() || q.isBlank()) return 0
        var score = 0
        if (l == q) score += 100
        if (l.startsWith(q)) score += 60
        if (l.contains(q)) score += 55
        if (q.contains(l) && l.length > 2) score += 45
        val lt = l.split(" ").filter { it.isNotBlank() }
        val qt = q.split(" ").filter { it.length > 1 }
        if (qt.isNotEmpty()) {
            val hit = qt.count { t -> lt.any { it == t || it.startsWith(t) || t.startsWith(it) } }
            score += (hit * 40) / qt.size
            if (hit == qt.size) score += 15
        }
        if (l.replace(" ", "") == q.replace(" ", "")) score += 80
        return score
    }

    private fun hasClickableAncestor(n: AccessibilityNodeInfo?): Boolean {
        var cur = n
        while (cur != null) { if (cur.isClickable) return true; cur = cur.parent }
        return false
    }

    /**
     * Best visible element for [query]. Prefers elements that can
     * actually be tapped (clickable or clickable parent, e.g. a chat
     * row whose name is a child TextView). Editable/search fields are
     * excluded unless [allowEditable] - typing into search when the
     * target chat is visible was the reported bug.
     */
    fun findBest(query: String, allowEditable: Boolean = false,
                 minScore: Int = 45): Element? {
        // Icon knowledge first for known icon names (Reels tab, heart,
        // search...): matches contentDescription synonyms and, when
        // text is absent, bottom-nav / rail / corner position.
        val all = analyze()
        if (!allowEditable && IconKnowledge.isIconQuery(query, foregroundPackage())) {
            val m = resources.displayMetrics
            val icon = IconKnowledge.resolve(query, foregroundPackage(), all,
                m.widthPixels, m.heightPixels)
            if (icon != null) {
                Prefs.log(this, "Icon match '$query' -> '${icon.label}' bounds=${icon.bounds}")
                return icon
            }
        }
        val els = all.filter { it.label.isNotBlank() && (allowEditable || !it.editable) }
        return els.map { el ->
            var sc = maxOf(matchScore(el.text, query), matchScore(el.desc, query))
            if (sc > 0) {
                if (el.clickable) sc += 15
                else if (hasClickableAncestor(el.node)) sc += 5
                val m = resources.displayMetrics
                val areaFrac = el.bounds.width().toFloat() * el.bounds.height() /
                    maxOf(1f, m.widthPixels.toFloat() * m.heightPixels)
                if (areaFrac > 0.25) sc -= 40 // huge container, not the said item
                if (el.label.length > query.length * 3 + 12) sc -= 15
                // Penalise search boxes / hints so they never win over a real item.
                val l = normText(el.label)
                if (l.startsWith("search") || l.contains("search")) sc -= 60
            }
            el to sc
        }.filter { it.second >= minScore }
            .sortedWith(compareByDescending<Pair<Element,Int>> { it.second }
                .thenBy { it.first.bounds.width().toLong() * it.first.bounds.height() })
            .firstOrNull()?.first
    }

    fun tapElement(el: Element): Boolean {
        // Re-read fresh bounds: stale bounds tapped the same wrong spot.
        val fresh = Rect(); el.node.getBoundsInScreen(fresh)
        val b = if (fresh.width() > 0 && fresh.height() > 0) fresh else el.bounds
        val cx = b.centerX().toFloat(); val cy = b.centerY().toFloat()
        Prefs.log(this, "Tap target='${el.label}' bounds=$b centre=$cx,$cy pkg=${foregroundPackage()}")
        // Gesture at the exact centre of the SAID element. Walking up to a
        // clickable ancestor and ACTION_CLICK-ing it activated the whole
        // container / a different row - the reported wrong-spot taps.
        val ok = tap(cx, cy)
        if (!ok && el.node.isClickable) {
            val clicked = el.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            Prefs.log(this, "Gesture blocked, node click fallback ok=$clicked")
            return clicked
        }
        return ok
    }

    /**
     * Tap [query] if visible; else scroll the list (up to [maxScrolls])
     * re-analysing each screen; report via [onDone]. Never touches a
     * search bar - the caller may use search only after this fails.
     */
    fun tapByCandidates(candidates: List<String>, maxScrolls: Int = 4,
                        onDone: (Boolean, String) -> Unit) {
        fun attempt(scroll: Int) {
            for (q in candidates) {
                val el = findBest(q)
                if (el != null) {
                    Prefs.log(this, "Match '$q' -> '${el.label}' scroll=$scroll bounds=${el.bounds}")
                    onDone(tapElement(el), el.label); return
                }
            }
            if (scroll >= maxScrolls) {
                Prefs.log(this, "No match for $candidates after $scroll scrolls; visible=" +
                    analyze().map { it.label }.filter { it.isNotBlank() }.distinct().take(12))
                onDone(false, ""); return
            }
            Prefs.log(this, "Not visible $candidates, scrolling ${scroll + 1}/$maxScrolls")
            scrollDown()
            handler.postDelayed({ attempt(scroll + 1) }, 450)
        }
        attempt(0)
    }

    /** Editable field matching hint/desc (e.g. WhatsApp "Message"). */
    fun findEditable(hints: List<String>): Element? {
        val els = analyze().filter { it.editable }
        if (els.isEmpty()) return null
        // Hint match only. Falling back to any editable field typed
        // into the WhatsApp search bar instead of the message box.
        return els.maxByOrNull { el ->
            hints.maxOfOrNull { h -> matchScore(el.label, h) } ?: 0
        }?.takeIf { el -> hints.any { matchScore(el.label, it) >= 45 } }
    }

    fun setTextOn(el: Element, text: String): Boolean {
        tap(el.bounds.centerX().toFloat(), el.bounds.centerY().toFloat())
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        val ok = el.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        Prefs.log(this, "Set text on '${el.label}' ok=$ok")
        return ok
    }

    /** Spoken summary: foreground app + main visible items. */
    fun screenSummary(appLabel: String): String {
        val els = analyze()
        val items = els.filter { it.label.isNotBlank() }
            .sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
            .map { it.label.trim() }
            .filter { it.length in 2..60 }
            .distinct()
        // Prefer tappable items (chats, buttons, modes) over body text.
        val tappable = els.filter { it.label.isNotBlank() && (it.clickable || hasClickableAncestor(it.node)) }
            .map { it.label.trim() }.filter { it.length in 2..40 }.distinct()
        val main = (tappable + items).distinct().take(10)
        Prefs.log(this, "Analyze $appLabel: $main")
        return if (main.isEmpty()) appLabel
               else "$appLabel: " + main.joinToString(", ")
    }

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
        val el = findBest(query) ?: return false
        Prefs.log(this, "findAndTap '$query' -> '${el.label}'")
        return tapElement(el)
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
        playPackage = foregroundPackage()
        schedulePlay()
    }
    fun stopPlaying() { playing = false; handler.removeCallbacksAndMessages("play") }
    private fun schedulePlay() {
        if (!playing) return
        val delay = Random.nextLong(900, 2400)
        handler.postDelayed({
            if (!playing) return@postDelayed
            // Screen changed unexpectedly (app switch / popup): stop.
            // Random swipes on the wrong screen looked like a glitch.
            val fg = foregroundPackage()
            if (playPackage.isNotBlank() && fg.isNotBlank() && fg != playPackage) {
                Prefs.log(this, "Play stopped: screen changed $playPackage -> $fg")
                stopPlaying(); return@postDelayed
            }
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
