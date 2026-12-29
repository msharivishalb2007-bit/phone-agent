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
    private var playRunnable: Runnable? = null
    private var playPackage = ""
    private var lastGestureAt = 0L
    /** Cooldown so queued/duplicate commands cannot machine-gun gestures. */
    private fun gestureAllowed(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastGestureAt < 60) return false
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
        tap(m.widthPixels / 2f, m.heightPixels * 0.45f)
        handler.postDelayed(Runnable { lastGestureAt = 0L; tap(m.widthPixels / 2f, m.heightPixels * 0.45f) }, 160)
    }
    fun goBack() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun goHome() = performGlobalAction(GLOBAL_ACTION_HOME)
    fun openNotifications() = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun openQuickSettings() = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
    fun openRecents() = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun splitScreen() = performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
    fun lockScreen() = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
    fun screenshot() = performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
    fun dismissShade() = performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)

    fun longPress(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        return dispatchGesture(GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 650)).build(), null, null)
    }
    fun drag(x1: Float, y1: Float, x2: Float, y2: Float) =
        swipe(x1, y1, x2, y2, 650)
    fun pinch(zoomIn: Boolean) {
        val m = resources.displayMetrics
        val cx = m.widthPixels / 2f; val cy = m.heightPixels / 2f
        val near = m.widthPixels * 0.08f; val far = m.widthPixels * 0.32f
        val a = if (zoomIn) near else far; val b = if (zoomIn) far else near
        val p1 = Path().apply { moveTo(cx - a, cy); lineTo(cx - b, cy) }
        val p2 = Path().apply { moveTo(cx + a, cy); lineTo(cx + b, cy) }
        dispatchGesture(GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0, 350))
            .addStroke(GestureDescription.StrokeDescription(p2, 0, 350)).build(), null, null)
    }
    fun expandSynonyms(query: String): List<String> {
        val q = normText(query)
        val map = mapOf(
            "wifi" to listOf("wi fi", "internet", "wlan"),
            "wi fi" to listOf("wifi", "internet"),
            "bluetooth" to listOf("bt"),
            "torch" to listOf("flashlight", "flash light"),
            "flashlight" to listOf("torch"),
            "mobile data" to listOf("mobile", "data", "internet", "4g", "5g"),
            "airplane" to listOf("aeroplane", "flight mode"),
            "hotspot" to listOf("tethering", "mobile hotspot"),
            "do not disturb" to listOf("dnd", "silent"),
            "rotation" to listOf("auto rotate", "rotate"),
            "reels" to listOf("reel", "clips"),
            "settings" to listOf("setting"),
            "வைஃபை" to listOf("wifi", "wi fi", "internet"),
            "புளூடூத்" to listOf("bluetooth"),
            "டார்ச்" to listOf("torch", "flashlight"),
            "அமைப்புகள்" to listOf("settings"),
            "அறிவிப்பு" to listOf("notification", "notifications"))
        val out = mutableListOf(query)
        for ((k, v) in map) if (q == k || q.contains(k)) out += v
        return out.distinct()
    }
    /** Is the foreground app a game? Category + known game words. */
    fun foregroundIsGame(): Boolean {
        val pkg = foregroundPackage()
        if (pkg == packageName) return true // own demo game
        try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            if (info.category == android.content.pm.ApplicationInfo.CATEGORY_GAME) return true
            val label = packageManager.getApplicationLabel(info).toString().lowercase()
            val words = listOf("chess","car","racing","race","runner","run","game",
                "buggy","subway","minecraft","free fire","bgmi","pubg","candy",
                "puzzle","ludo","temple","hill climb","asphalt","drift","snake")
            if (words.any { it in label || it in pkg.lowercase() }) return true
        } catch (_: Exception) {}
        val labels = analyze().map { it.label.lowercase() }
        return labels.any { it in listOf("play","start game","new game","level","score") } &&
            labels.none { it.contains("chat") || it.contains("reels") }
    }

    // ---------- Screen analysis engine ----------
    // The agent must SEE the screen before acting: dump the full
    // accessibility tree into elements, fuzzy-match the target against
    // what is actually visible, and only scroll/search as a last resort.
    data class Element(
        val text: String, val desc: String, val className: String,
        val bounds: Rect, val clickable: Boolean, val editable: Boolean,
        val scrollable: Boolean, val node: AccessibilityNodeInfo,
        val checked: Boolean = false, val checkable: Boolean = false,
        val selected: Boolean = false, val viewId: String = ""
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
            scrollable = n.isScrollable, node = n,
            checked = n.isChecked, checkable = n.isCheckable,
            selected = n.isSelected, viewId = n.viewIdResourceName ?: ""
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
        val queries = expandSynonyms(query)
        return els.map { el ->
            var sc = queries.maxOf { q ->
                maxOf(matchScore(el.text, q), matchScore(el.desc, q),
                      if (el.viewId.isNotBlank()) matchScore(el.viewId.substringAfterLast('/').replace('_',' '), q) else 0) }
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
        // All interactive windows (app + notification shade + quick
        // settings + dialogs), not only the active app window: shade
        // tiles/notifications live in the SystemUI window.
        try {
            val wins = windows
            if (!wins.isNullOrEmpty()) {
                // Active window first, then the rest (shade on top).
                val sorted = wins.sortedByDescending { it.isActive }
                for (w in sorted) collect(w.root, out, 0)
            }
        } catch (_: Exception) {}
        if (out.isEmpty()) collect(rootInActiveWindow, out, 0)
        return out
    }
    fun screenSignature(): String =
        analyze().joinToString("|") { it.label + it.bounds.toShortString() }.hashCode().toString()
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


    /**
     * Reels/social right-rail action. Icon by contentDescription /
     * viewId first (right side preferred), else the standard rail
     * position. Like = heart icon, else fast double-tap centre.
     * Repost = share icon, then tap a visible Repost option if shown.
     */
    fun reelAction(action: String): Boolean {
        val m = resources.displayMetrics
        val w = m.widthPixels.toFloat(); val h = m.heightPixels.toFloat()
        val synonyms = when (action) {
            "like" -> listOf("like", "unlike", "heart", "favorite", "favourite")
            "comment" -> listOf("comment", "comments")
            "save" -> listOf("save", "saved", "bookmark")
            "repost" -> listOf("repost", "share", "share reel", "send")
            else -> listOf("share", "share reel", "send")
        }
        val els = analyze().filter { it.bounds.centerX() > w * 0.55 }
        val icon = els.map { el ->
            val sc = synonyms.maxOf { syn -> maxOf(
                matchScore(el.desc, syn), matchScore(el.text, syn),
                if (el.viewId.isNotBlank()) matchScore(
                    el.viewId.substringAfterLast('/').replace('_', ' '), syn) else 0) }
            el to sc
        }.filter { it.second >= 55 }
            .sortedWith(compareByDescending<Pair<Element, Int>> { it.second }
                .thenByDescending { it.first.bounds.centerX() })
            .firstOrNull()?.first
        if (icon != null) {
            Prefs.log(this, "Reel $action icon '${icon.label}' id=${icon.viewId} bounds=${icon.bounds}")
            val ok = tapElement(icon)
            if (action == "repost") handler.postDelayed({
                val opt = findBest("repost", minScore = 60)
                if (opt != null) { Prefs.log(this, "Repost option tap '${opt.label}'"); tapElement(opt) }
            }, 700)
            return ok
        }
        // No labelled icon in the tree (common in Instagram): use the
        // right-rail positions. Like also works by double-tap centre.
        if (action == "like") {
            Prefs.log(this, "Reel like: no heart icon, double-tap centre")
            lastGestureAt = 0L; doubleTapCenter(); return true
        }
        val yFrac = when (action) {
            "comment" -> 0.72f; "share", "repost" -> 0.80f; "save" -> 0.88f; else -> 0.64f
        }
        Prefs.log(this, "Reel $action: rail position fallback x=${w * 0.92f} y=${h * yFrac}")
        lastGestureAt = 0L
        val ok = tap(w * 0.92f, h * yFrac)
        if (action == "repost") handler.postDelayed({
            val opt = findBest("repost", minScore = 60)
            if (opt != null) tapElement(opt)
        }, 700)
        return ok
    }

    // Human-like game play. ONLY started by CommandEngine after a
    // game is verified in the foreground - never random scrolling
    // on a non-game screen (reported bug).
    private var playMode = "game"
    private var chessMoveIndex = 0
    fun startPlaying(mode: String = "game"): Boolean {
        stopPlaying() // clean restart, never stuck "already playing"
        playing = true; playMode = mode; chessMoveIndex = 0
        if (mode == "chess") ChessBrain.reset()
        playPackage = foregroundPackage()
        Prefs.log(this, "Play start mode=$mode pkg=$playPackage")
        // FIRST move NOW (was: speak, wait seconds, maybe nothing).
        lastGestureAt = 0L
        val moved = when (mode) {
            "chess" -> chessMove()
            "car" -> carMove()
            "runner" -> runnerMove()
            else -> genericGameMove()
        }
        Prefs.log(this, "Play first move mode=$mode moved=$moved")
        schedulePlay()
        return moved
    }
    fun stopPlaying() { playing = false; playRunnable?.let { handler.removeCallbacks(it) } }
    private fun schedulePlay() {
        if (!playing) return
        val delay = when (playMode) {
            "chess" -> Random.nextLong(1400, 3200)   // think like a human
            "car" -> Random.nextLong(550, 1200)
            else -> Random.nextLong(550, 1100)
        }
        val r = Runnable {
            if (!playing) return@Runnable
            val fg = foregroundPackage()
            if (playPackage.isNotBlank() && fg.isNotBlank() && fg != playPackage) {
                Prefs.log(this, "Play stopped: screen changed $playPackage -> $fg")
                stopPlaying(); return@Runnable
            }
            when (playMode) {
                "chess" -> chessMove()
                "car" -> carMove()
                "runner" -> runnerMove()
                else -> genericGameMove()
            }
            schedulePlay()
        }
        playRunnable = r
        handler.postDelayed(r, delay)
    }
    /** Chess: find the board (largest near-square element or labelled
     *  squares), play a sensible opening sequence piece->square with
     *  human pauses. Coordinates from the real board bounds. */
    private fun chessMove(): Boolean {
        val els = analyze()
        // Labelled squares (e2, d4...) exposed by some chess apps.
        val squares = els.filter { Regex("^[a-h][1-8]$").matches(it.label.trim().lowercase()) }
        // Analytic engine: sync from screen labels if exposed, then
        // legal-move search (captures/threats/centre/king safety).
        if (ChessBrain.trySyncFromLabels(els.map { it.label }))
            Prefs.log(this, "Chess board synced from screen labels")
        val chosen = ChessBrain.chooseAndCommit()
        if (chosen == null) {
            Prefs.log(this, "Chess: no legal move (mate/stalemate?)")
            return false
        }
        chessMoveIndex++
        val move = ChessBrain.Move.sq(chosen.from) to ChessBrain.Move.sq(chosen.to)
        Prefs.log(this, "Chess analysis chose ${chosen.uci()} eval=${ChessBrain.evaluate(ChessBrain.board)}")
        fun centreOf(sq: String): Pair<Float, Float>? {
            squares.firstOrNull { it.label.trim().lowercase() == sq }?.let {
                return it.bounds.centerX().toFloat() to it.bounds.centerY().toFloat() }
            // Board = largest near-square visible element.
            val m = resources.displayMetrics
            val board = els.filter {
                val w = it.bounds.width(); val h = it.bounds.height()
                w > m.widthPixels * 0.55 && h > w * 0.8 && h < w * 1.25
            }.maxByOrNull { it.bounds.width().toLong() * it.bounds.height() }
            // Canvas boards expose NO element: assume the standard
            // full-width square board, centred a little above middle.
            val b = board?.bounds ?: Rect(0,
                ((m.heightPixels - m.widthPixels) / 2 - m.heightPixels * 0.06f).toInt()
                    .coerceAtLeast(0),
                m.widthPixels,
                ((m.heightPixels - m.widthPixels) / 2 - m.heightPixels * 0.06f).toInt()
                    .coerceAtLeast(0) + m.widthPixels)
            if (board == null) Prefs.log(this, "Chess: canvas board assumed $b")
            val file = sq[0] - 'a'; val rank = sq[1] - '1'
            val cellW = b.width() / 8f; val cellH = b.height() / 8f
            // White at bottom (rank 1 at bottom). Human jitter inside cell.
            val jx = Random.nextDouble(-0.18, 0.18).toFloat() * cellW
            val jy = Random.nextDouble(-0.18, 0.18).toFloat() * cellH
            return (b.left + cellW * (file + 0.5f) + jx) to
                   (b.bottom - cellH * (rank + 0.5f) + jy)
        }
        val from = centreOf(move.first); val to = centreOf(move.second)
        if (from == null || to == null) {
            Prefs.log(this, "Chess: board not found, waiting (no random taps)")
            return false
        }
        Prefs.log(this, "Chess move ${move.first}->${move.second} from=$from to=$to")
        lastGestureAt = 0L
        val ok = tap(from.first, from.second)
        handler.postDelayed({
            if (playing) { lastGestureAt = 0L; tap(to.first, to.second) }
        }, Random.nextLong(400, 800))
        return ok
    }
    /** Car/racing: steer with timed lane swipes, occasional brake/
     *  boost tap on visible controls, human mistakes. */
    private fun carMove(): Boolean {
        val m = resources.displayMetrics
        val w = m.widthPixels.toFloat(); val h = m.heightPixels.toFloat()
        val mistake = Random.nextInt(100) < 12
        // Prefer labelled controls if the game exposes them.
        val ctrl = listOf("left", "right", "brake", "boost", "nitro", "accelerate")
            .shuffled().firstNotNullOfOrNull { findBest(it, minScore = 80) }
        if (ctrl != null && Random.nextInt(100) < 55) {
            Prefs.log(this, "Car control tap '${ctrl.label}'")
            return tapElement(ctrl)
        }
        when (Random.nextInt(4)) {
            0 -> swipe(w * 0.55f, h * 0.72f, w * (if (mistake) 0.42f else 0.22f), h * 0.72f, Random.nextLong(160, 320))
            1 -> swipe(w * 0.45f, h * 0.72f, w * (if (mistake) 0.58f else 0.78f), h * 0.72f, Random.nextLong(160, 320))
            2 -> tap(w * 0.82f, h * 0.8f) // boost/right pedal area
            else -> tap(w * 0.18f, h * 0.8f) // brake/left pedal area
        }
        return true
    }
    /** Any other game: tap visible play/start/controls, else human
     *  taps/swipes in the play area - actually performs, never speaks only. */
    private fun genericGameMove(): Boolean {
        val ctrl = listOf("play", "start", "tap", "jump", "shoot", "attack")
            .firstNotNullOfOrNull { findBest(it, minScore = 85) }
        if (ctrl != null) { Prefs.log(this, "Game control tap '${ctrl.label}'"); return tapElement(ctrl) }
        val m = resources.displayMetrics
        val w = m.widthPixels.toFloat(); val h = m.heightPixels.toFloat()
        return when (Random.nextInt(3)) {
            0 -> tap(w * Random.nextDouble(0.3, 0.7).toFloat(), h * Random.nextDouble(0.4, 0.7).toFloat())
            1 -> { swipe(w * 0.6f, h * 0.65f, w * 0.3f, h * 0.65f, 200); true }
            else -> { swipe(w * 0.4f, h * 0.65f, w * 0.7f, h * 0.65f, 200); true }
        }
    }
    /** Runner: jump (swipe up), duck (swipe down), lane change. */
    private fun runnerMove(): Boolean {
        val m = resources.displayMetrics
        val w = m.widthPixels.toFloat(); val h = m.heightPixels.toFloat()
        val mistake = Random.nextInt(100) < 12
        when (Random.nextInt(5)) {
            0, 1 -> swipe(w / 2, h * 0.75f, w / 2, h * (if (mistake) 0.62f else 0.42f), Random.nextLong(140, 260)) // jump
            2 -> swipe(w * 0.6f, h * 0.65f, w * 0.25f, h * 0.65f, Random.nextLong(140, 260))
            3 -> swipe(w * 0.4f, h * 0.65f, w * 0.75f, h * 0.65f, Random.nextLong(140, 260))
            else -> swipe(w / 2, h * 0.5f, w / 2, h * 0.78f, Random.nextLong(140, 260)) // duck
        }
        return true
    }
}
