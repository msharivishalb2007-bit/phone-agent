package com.boss.phoneagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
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
    /** Firmer tap for canvas boards (60ms taps were ignored by Chess). */
    fun tapHold(x: Float, y: Float, durationMs: Long = 130): Boolean {
        lastGestureAt = 0L
        val path = Path().apply { moveTo(x, y) }
        return dispatchGesture(GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build(), null, null)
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

    /**
     * Capture the current screen to a shareable PNG in cache (API 30+,
     * needs canTakeScreenshot in the service config). Callback on main
     * thread with a FileProvider Uri, or null on failure. This is what
     * makes "screenshot send to X on WhatsApp" actually sendable: the
     * global-action screenshot only lands in the gallery, which the app
     * cannot read back without media permission.
     */
    fun captureScreenshotPng(onDone: (Uri?) -> Unit) {
        if (Build.VERSION.SDK_INT < 30) {
            Prefs.log(this, "Screenshot capture needs Android 11+")
            onDone(null); return
        }
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY,
                Executors.newSingleThreadExecutor(),
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        val uri = try {
                            val bmp = Bitmap.wrapHardwareBuffer(
                                result.hardwareBuffer, result.colorSpace)
                            result.hardwareBuffer.close()
                            if (bmp == null) null else {
                                val soft = bmp.copy(Bitmap.Config.ARGB_8888, false)
                                val file = File(cacheDir, "nilara-screenshot.png")
                                FileOutputStream(file).use {
                                    soft.compress(Bitmap.CompressFormat.PNG, 100, it)
                                }
                                FileProvider.getUriForFile(
                                    this@AgentAccessibilityService,
                                    "$packageName.fileprovider", file)
                            }
                        } catch (e: Exception) {
                            Prefs.log(this@AgentAccessibilityService,
                                "Screenshot save failed: ${e.message}"); null
                        }
                        handler.post { onDone(uri) }
                    }
                    override fun onFailure(errorCode: Int) {
                        Prefs.log(this@AgentAccessibilityService,
                            "Screenshot capture failed code=$errorCode")
                        handler.post { onDone(null) }
                    }
                })
        } catch (e: Exception) {
            Prefs.log(this, "Screenshot capture exception: ${e.message}")
            onDone(null)
        }
    }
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
        if (pkg == packageName) return false // own app/sample game: NEVER a game target
        try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            if (info.category == android.content.pm.ApplicationInfo.CATEGORY_GAME) return true
            val label = packageManager.getApplicationLabel(info).toString().lowercase()
            val words = listOf("chess","checkmate","lichess","car","racing","race","runner","run","game",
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
    // on a non-game screen (reported bug). Never our own package.
    private var playMode = "game"
    private var chessMoveIndex = 0
    // Chess turn state: a move is committed to the model ONLY after
    // the screen verifies it; then we WAIT for the opponent reply
    // instead of firing imaginary moves every few seconds (bug:
    // wrong-side h8f7, piece never moved on the real board).
    private var chessPending: ChessBrain.Move? = null
    private var chessUserWhite = true
    private var chessAttempt = 0
    private var chessSigBefore = ""
    private var chessSigSelected = ""
    private var chessSigAfterOurs = ""
    private var chessStableSig = ""
    private var chessAwaitingOpponent = false
    private var chessOpponentPolls = 0

    fun startPlaying(mode: String = "game"): Boolean {
        stopPlaying() // clean restart, never stuck "already playing"
        if (foregroundPackage() == packageName) {
            Prefs.log(this, "Play refused: own package in foreground")
            return false
        }
        playing = true; playMode = mode; chessMoveIndex = 0
        carCycle = 0; carSteerDir = 0; carControls = null
        if (mode == "chess") ChessBrain.reset()
        beginCoach(mode)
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
    fun stopPlaying() {
        playing = false; playRunnable?.let { handler.removeCallbacks(it) }
        chessPending = null; chessAwaitingOpponent = false
    }

    // ---- Game coach watch mode: user plays, Nilara observes ----
    private var watchRunnable: Runnable? = null
    fun startWatching(mode: String): Boolean {
        stopPlaying()
        if (foregroundPackage() == packageName) return false
        beginCoach(mode)
        return true
    }
    /** Coach also records when Nilara itself plays, so "result
     *  sollu" works after either kind of game. */
    fun beginCoach(mode: String) {
        stopWatching()
        val els = analyze()
        val userWhite = if (mode == "chess") deriveBoard(els).userWhite else true
        GameCoach.start(mode, foregroundPackage(), userWhite)
        Prefs.log(this, "Coach watching mode=$mode pkg=${foregroundPackage()}")
        val r = object : Runnable {
            override fun run() {
                if (!GameCoach.watching) return
                val fg = foregroundPackage()
                if (fg.isNotBlank() && fg != packageName) {
                    val now = analyze()
                    val board = if (mode == "chess") {
                        val map = deriveBoard(now)
                        // Snapshot model, sync actual, restore model:
                        // watching must not disturb play state.
                        val saved = ChessBrain.board.copyOf()
                        val ok = syncChessBoard(now, map)
                        val synced = if (ok) ChessBrain.board.copyOf() else null
                        ChessBrain.board = saved
                        synced
                    } else null
                    GameCoach.observe(
                        now.map { it.label }.filter { it.isNotBlank() }, board)
                }
                handler.postDelayed(this, if (mode == "chess") 1500 else 1000)
            }
        }
        watchRunnable = r
        handler.post(r)
    }
    fun stopWatching() {
        GameCoach.stop()
        watchRunnable?.let { handler.removeCallbacks(it) }
        watchRunnable = null
    }
    private fun schedulePlay() {
        if (!playing) return
        if (playMode == "chess" && chessPending != null) return // verify drives
        val delay = when (playMode) {
            "chess" -> if (chessAwaitingOpponent) 700L
                       else Random.nextLong(800, 2000) // faster human think
            "car" -> Random.nextLong(750, 850) // accel-hold cycle
            "runner" -> Random.nextLong(400, 700)
            else -> Random.nextLong(450, 800)
        }
        val r = Runnable {
            if (!playing) return@Runnable
            val fg = foregroundPackage()
            if (playPackage.isNotBlank() && fg.isNotBlank() && fg != playPackage) {
                Prefs.log(this, "Play stopped: screen changed $playPackage -> $fg")
                stopPlaying(); return@Runnable
            }
            if (playMode == "chess") {
                if (chessAwaitingOpponent) chessOpponentPoll() else chessMove()
                // chess schedules itself (verify / opponent wait)
            } else {
                when (playMode) {
                    "car" -> carMove()
                    "runner" -> runnerMove()
                    else -> genericGameMove()
                }
                schedulePlay()
            }
        }
        playRunnable = r
        handler.postDelayed(r, delay)
    }

    /** Board signature excluding clocks and our own overlay window. */
    private fun chessSignature(): String = analyze()
        .filter { it.label.isNotBlank() &&
            it.node.packageName?.toString() != packageName &&
            !Regex("^\\d{1,2}:\\d{2}(:\\d{2})?$").matches(it.label.trim()) }
        .joinToString("|") { it.label + it.bounds.toShortString() }
        .hashCode().toString()

    private data class BoardMap(
        val centres: Map<String, Pair<Float, Float>>,
        val rect: Rect, val source: String, val userWhite: Boolean)

    private fun median(v: List<Float>): Float =
        if (v.isEmpty()) 0f else v.sorted()[v.size / 2]

    /**
     * Locate the REAL board from the accessibility tree (139 elements
     * in the reported Chess screen, rank labels 8,7,6,5 visible):
     *  1. square-labelled elements (a1..h8)
     *  2. rank (1-8) + file (a-h) coordinate labels -> row/column centres
     *  3. grid of square-sized elements clustered into 8x8 centres
     *  4. largest near-square element
     *  5. assumed full-width square (last resort, logged)
     * The old code always used (5) with a guessed top, so taps landed
     * on empty middle squares and no piece ever moved.
     */
    private fun deriveBoard(els: List<Element>, alternative: Boolean = false): BoardMap {
        val m = resources.displayMetrics
        val w = m.widthPixels.toFloat(); val h = m.heightPixels.toFloat()
        // Rank/file label positions (also gives orientation).
        val rankY = mutableMapOf<Int, Float>(); val rankX = mutableMapOf<Int, Float>()
        for (rank in 1..8) {
            val cand = els.filter { it.label.trim() == rank.toString() &&
                it.bounds.width() < w * 0.15 && it.bounds.height() < h * 0.10 }
            if (cand.isNotEmpty()) {
                rankY[rank] = median(cand.map { it.bounds.centerY().toFloat() })
                rankX[rank] = median(cand.map { it.bounds.centerX().toFloat() })
            }
        }
        val fileX = mutableMapOf<Int, Float>()
        for (f in 0..7) {
            val cand = els.filter { it.label.trim().lowercase() == ('a' + f).toString() &&
                it.bounds.width() < w * 0.15 && it.bounds.height() < h * 0.10 }
            if (cand.isNotEmpty())
                fileX[f] = median(cand.map { it.bounds.centerX().toFloat() })
        }
        val userWhite = when {
            rankY.containsKey(1) && rankY.containsKey(8) -> rankY[1]!! > rankY[8]!!
            rankY.size >= 2 -> {
                val ks = rankY.keys.sorted()
                rankY[ks.first()]!! > rankY[ks.last()]!! // rank grows upward
            }
            else -> true
        }
        fun rectOf(centres: Map<String, Pair<Float, Float>>, cell: Float): Rect {
            val xs = centres.values.map { it.first }; val ys = centres.values.map { it.second }
            return Rect((xs.min() - cell / 2).toInt(), (ys.min() - cell / 2).toInt(),
                (xs.max() + cell / 2).toInt(), (ys.max() + cell / 2).toInt())
        }
        fun centresFrom(xs: (Int) -> Float, ys: (Int) -> Float): Map<String, Pair<Float, Float>> {
            val out = mutableMapOf<String, Pair<Float, Float>>()
            for (f in 0..7) for (r in 1..8)
                out["${'a' + f}$r"] = xs(f) to ys(r)
            return out
        }
        // 1) Square-labelled elements.
        val squares = els.filter {
            Regex("^[a-h][1-8]$").matches(it.label.trim().lowercase()) }
            .distinctBy { it.label.trim().lowercase() }
        if (!alternative && squares.size >= 24) {
            val centres = squares.associate { it.label.trim().lowercase() to
                (it.bounds.centerX().toFloat() to it.bounds.centerY().toFloat()) }
            if (centres.size >= 24) {
                val cell = median(squares.map { it.bounds.width().toFloat() })
                // Fill any missing squares from the labelled grid span.
                val full = if (centres.size == 64) centres else {
                    val xs = (0..7).map { f -> centres.entries
                        .filter { it.key[0] == 'a' + f }.map { it.value.first } }
                    val ys = (1..8).map { r -> centres.entries
                        .filter { it.key[1] == '0' + r }.map { it.value.second } }
                    if (xs.all { it.isNotEmpty() } && ys.all { it.isNotEmpty() })
                        centresFrom({ f -> median(xs[f]) }, { r -> median(ys[r - 1]) })
                    else centres
                }
                return BoardMap(full, rectOf(full, cell), "square-labels(${squares.size})", userWhite)
            }
        }
        // 2) Rank/file coordinate labels.
        if (!alternative && rankY.size >= 5) {
            val ks = rankY.keys.sorted()
            val cellH = kotlin.math.abs(rankY[ks.last()]!! - rankY[ks.first()]!!) /
                maxOf(1, ks.last() - ks.first())
            fun yOf(rank: Int): Float = rankY[rank] ?:
                (rankY[ks.first()]!! + (rank - ks.first()) *
                    (if (userWhite) -cellH else cellH))
            val centres = if (fileX.size >= 5) {
                val fs = fileX.keys.sorted()
                val cellW = kotlin.math.abs(fileX[fs.last()]!! - fileX[fs.first()]!!) /
                    maxOf(1, fs.last() - fs.first())
                fun xOf(f: Int): Float = fileX[f] ?:
                    (fileX[fs.first()]!! + (f - fs.first()) *
                        (if (userWhite) cellW else -cellW))
                centresFrom(::xOf, ::yOf)
            } else {
                // No file labels: chess boards are full-width; columns
                // from screen width, rows from the real rank labels.
                val cellW = w / 8f
                centresFrom({ f -> cellW * ((if (userWhite) f else 7 - f) + 0.5f) }, ::yOf)
            }
            Prefs.log(this, "Chess board labels ranks=$rankY files=$fileX")
            return BoardMap(centres, rectOf(centres, cellH),
                "rank/file-labels(r=${rankY.size},f=${fileX.size})", userWhite)
        }
        // 3) Grid cluster of square-sized elements (squares/pieces).
        val gridEls = els.filter {
            val bw = it.bounds.width().toFloat(); val bh = it.bounds.height().toFloat()
            bw in w * 0.07f..w * 0.18f && bh in w * 0.07f..w * 0.18f &&
                it.bounds.centerY() in (h * 0.08f).toInt()..(h * 0.92f).toInt() }
        fun clusters(values: List<Float>, tol: Float): List<Float> {
            val out = mutableListOf<MutableList<Float>>()
            for (v in values.sorted()) {
                val last = out.lastOrNull()
                if (last != null && v - last.average() < tol) last += v
                else out += mutableListOf(v)
            }
            return out.filter { it.size >= 3 }
                .sortedByDescending { it.size }.take(8)
                .map { median(it) }.sorted()
        }
        val colX = clusters(gridEls.map { it.bounds.centerX().toFloat() }, w * 0.035f)
        val rowY = clusters(gridEls.map { it.bounds.centerY().toFloat() }, w * 0.035f)
        if (colX.size >= 7 && rowY.size >= 7 && colX.size == 8 && rowY.size == 8) {
            val centres = centresFrom(
                { f -> colX[if (userWhite) f else 7 - f] },
                { r -> rowY[if (userWhite) 8 - r else r - 1] })
            return BoardMap(centres, rectOf(centres, w / 8f),
                "grid-cluster(${gridEls.size})", userWhite)
        }
        // 4) Largest near-square element.
        val board = els.filter {
            val bw = it.bounds.width(); val bh = it.bounds.height()
            bw > w * 0.55 && bh > bw * 0.8 && bh < bw * 1.25
        }.maxByOrNull { it.bounds.width().toLong() * it.bounds.height() }
        val b = board?.bounds ?: Rect(0,
            ((h - w) / 2 - h * 0.06f).toInt().coerceAtLeast(0), w.toInt(),
            ((h - w) / 2 - h * 0.06f).toInt().coerceAtLeast(0) + w.toInt())
        val cellW = b.width() / 8f; val cellH = b.height() / 8f
        val centres = centresFrom(
            { f -> b.left + cellW * ((if (userWhite) f else 7 - f) + 0.5f) },
            { r -> if (userWhite) b.bottom - cellH * (r - 0.5f)
                   else b.top + cellH * (r - 0.5f) })
        return BoardMap(centres, b,
            if (board != null) "largest-square" else "assumed-fullwidth", userWhite)
    }

    /** Chess: locate real board, move ONLY the user's side (white at
     *  bottom), verify on screen, retry drag/alternative coords,
     *  commit only when verified, then wait for opponent reply. */
    /** Read the ACTUAL board: piece elements mapped to squares by
     *  on-screen position, else square+piece labels. Returns true if
     *  the model now matches the screen. */
    private fun syncChessBoard(els: List<Element>, map: BoardMap): Boolean {
        val cell = map.rect.width() / 8f
        val bySquare = mutableMapOf<String, String>()
        for (el in els) {
            val label = el.text + " " + el.desc + " " +
                el.viewId.substringAfterLast('/')
            if (ChessBrain.pieceFromLabel(label) == null) continue
            val cx = el.bounds.centerX().toFloat()
            val cy = el.bounds.centerY().toFloat()
            val nearest = map.centres.entries.minByOrNull {
                val dx = it.value.first - cx; val dy = it.value.second - cy
                dx * dx + dy * dy }
            if (nearest != null) {
                val dx = nearest.value.first - cx; val dy = nearest.value.second - cy
                if (kotlin.math.sqrt(dx * dx + dy * dy) < cell * 0.65f)
                    bySquare[nearest.key] = label
            }
        }
        if (bySquare.size >= 10 && ChessBrain.syncFromSquareLabels(bySquare)) {
            Prefs.log(this, "Chess board synced from ${bySquare.size} piece elements")
            return true
        }
        if (ChessBrain.trySyncFromLabels(els.map { it.text + " " + it.desc })) {
            Prefs.log(this, "Chess board synced from screen labels")
            return true
        }
        Prefs.log(this, "Chess board sync unavailable (piece elements=${bySquare.size}); " +
            "continuing with tracked model")
        return false
    }

    private fun chessMove(): Boolean {
        if (chessPending != null) return true // verification in flight
        val els = analyze()
        val map = deriveBoard(els)
        chessUserWhite = map.userWhite
        syncChessBoard(els, map)
        val chosen = ChessBrain.chooseMoveFor(chessUserWhite)
        if (chosen == null) {
            // Never let the loop die (stopped after 3 moves): it may
            // be the opponent's turn or a stale model. Wait, resync,
            // try again. Only user stop / screen change ends play.
            Prefs.log(this, "Chess: no legal move white=$chessUserWhite; " +
                "waiting + resync retry")
            handler.postDelayed({
                if (playing && playMode == "chess" && chessPending == null &&
                    !chessAwaitingOpponent) chessMove()
            }, 2500)
            return false
        }
        chessPending = chosen; chessAttempt = 0
        chessSigBefore = chessSignature(); chessSigSelected = chessSigBefore
        Prefs.log(this, "Chess board source=${map.source} rect=${map.rect} " +
            "userWhite=$chessUserWhite elements=${els.size} " +
            "visible=${els.map { it.label }.filter { it.isNotBlank() }.distinct().take(10)}")
        Prefs.log(this, "Chess analysis chose ${chosen.uci()} " +
            "depth=${ChessBrain.lastDepth} nodes=${ChessBrain.lastNodes} " +
            "think=${ChessBrain.lastThinkMs}ms reason: ${ChessBrain.lastReason}")
        performChessAttempt(map)
        return true
    }

    private fun performChessAttempt(map: BoardMap) {
        val move = chessPending ?: return
        val fromSq = ChessBrain.Move.sq(move.from)
        val toSq = ChessBrain.Move.sq(move.to)
        val from = map.centres[fromSq]; val to = map.centres[toSq]
        if (from == null || to == null) {
            Prefs.log(this, "Chess: no centre for $fromSq->$toSq source=${map.source}")
            chessPending = null; stopPlaying(); return
        }
        chessMoveIndex++
        Prefs.log(this, "Chess move $fromSq->$toSq attempt=$chessAttempt " +
            "source=${map.source} from=$from to=$to")
        if (chessAttempt == 0) {
            // Tap piece (firm 130ms), short pause, tap destination.
            tapHold(from.first, from.second, 130)
            handler.postDelayed({
                if (!playing || chessPending != move) return@postDelayed
                chessSigSelected = chessSignature()
                tapHold(to.first, to.second, 130)
                handler.postDelayed({ verifyChessMove(move) }, 650)
            }, 350)
        } else {
            // Retry as a drag (many chess apps accept drag, not tap-tap).
            chessSigSelected = chessSigBefore
            lastGestureAt = 0L
            swipe(from.first, from.second, to.first, to.second, 420)
            handler.postDelayed({ verifyChessMove(move) }, 800)
        }
    }

    private fun verifyChessMove(move: ChessBrain.Move) {
        if (!playing || chessPending != move) return
        val sigNow = chessSignature()
        if (sigNow != chessSigBefore && sigNow != chessSigSelected) {
            Prefs.log(this, "Chess move ${move.uci()} VERIFIED attempt=$chessAttempt")
            ChessBrain.commit(move)
            chessPending = null
            chessSigAfterOurs = sigNow; chessStableSig = ""
            chessAwaitingOpponent = true; chessOpponentPolls = 0
            schedulePlay()
            return
        }
        if (chessAttempt < 2) {
            chessAttempt++
            chessSigBefore = chessSignature(); chessSigSelected = chessSigBefore
            val map = deriveBoard(analyze(), alternative = chessAttempt == 2)
            Prefs.log(this, "Chess move ${move.uci()} not verified, " +
                "retry attempt=$chessAttempt source=${map.source} rect=${map.rect}")
            performChessAttempt(map)
        } else {
            // Canvas board: signature may never change even when the
            // piece moved. Do NOT stop (stopped after 3 moves):
            // resync from screen; if sync shows our piece still on
            // the from-square the move truly failed, so re-choose;
            // otherwise assume it landed, commit and keep playing.
            val els = analyze(); val map = deriveBoard(els)
            val synced = syncChessBoard(els, map)
            chessPending = null
            if (synced && ChessBrain.board[move.from] != 0 &&
                (ChessBrain.board[move.from] > 0) == chessUserWhite &&
                ChessBrain.board[move.to] == 0) {
                Prefs.log(this, "Chess move ${move.uci()} failed on real board; re-choosing")
                handler.postDelayed({ if (playing) chessMove() }, 600)
            } else {
                Prefs.log(this, "Chess move ${move.uci()} unverified after 3 attempts; " +
                    "continuing loop (synced=$synced)")
                if (!synced) ChessBrain.commit(move)
                else ChessBrain.history += move.uci()
                chessSigAfterOurs = chessSignature(); chessStableSig = ""
                chessAwaitingOpponent = true; chessOpponentPolls = 0
                schedulePlay()
            }
        }
    }

    private fun chessOpponentPoll() {
        val els = analyze()
        val status = els.map { it.label.lowercase() }.joinToString(" ")
        if (listOf("checkmate", "stalemate", "you won", "you lost",
                "game over", "draw").any { it in status }) {
            Prefs.log(this, "Chess game over detected; stopping")
            stopPlaying(); return
        }
        val sig = chessSignature()
        chessOpponentPolls++
        // Timeout: canvas signature may never change, so waiting for
        // it stalled the loop after ~3 moves. After ~10s assume the
        // reply happened, resync actual board, and move again.
        val timedOut = chessOpponentPolls > 14
        val ourTurnText = listOf("your move", "your turn", "waiting for you")
            .any { it in status }
        if (sig == chessSigAfterOurs && !timedOut && !ourTurnText) {
            if (chessOpponentPolls % 10 == 0)
                Prefs.log(this, "Chess waiting opponent reply polls=$chessOpponentPolls")
            schedulePlay(); return
        }
        if (!timedOut && sig != chessStableSig && chessOpponentPolls < 3) {
            // Opponent animating; let it settle one poll.
            chessStableSig = sig; schedulePlay(); return
        }
        chessAwaitingOpponent = false
        val map = deriveBoard(els)
        if (!syncChessBoard(els, map)) {
            ChessBrain.predictOpponentAndCommit(!chessUserWhite)
            Prefs.log(this, "Chess opponent reply " +
                (if (timedOut) "assumed (timeout)" else "detected") +
                ", predicted in model")
        } else {
            Prefs.log(this, "Chess opponent reply synced from actual board" +
                if (timedOut) " (after timeout)" else "")
        }
        schedulePlay() // think 0.8-2s, then next move; loop continues
    }
    // Car control map, re-derived from screen labels/icons; position
    // fallback = BB Racing layout (steer bottom-left, pedals
    // bottom-right, nitro above pedals). Canvas games expose no
    // labels, so the fallback is what actually drives BB Racing.
    private data class CarControls(
        val left: Pair<Float, Float>, val right: Pair<Float, Float>,
        val accel: Pair<Float, Float>, val brake: Pair<Float, Float>,
        val nitro: Pair<Float, Float>, val source: String)
    private var carControls: CarControls? = null
    private var carCycle = 0
    private var carSteerDir = 0 // -1 left, 0 straight, 1 right

    private fun deriveCarControls(): CarControls {
        val m = resources.displayMetrics
        val w = m.widthPixels.toFloat(); val h = m.heightPixels.toFloat()
        val els = analyze()
        fun find(vararg words: String): Pair<Float, Float>? {
            for (el in els) {
                val label = (el.text + " " + el.desc + " " +
                    el.viewId.substringAfterLast('/').replace('_', ' '))
                    .lowercase()
                if (words.any { it in label } &&
                    el.bounds.width() < w * 0.35 && el.bounds.height() < h * 0.45)
                    return el.bounds.centerX().toFloat() to
                        el.bounds.centerY().toFloat()
            }
            return null
        }
        val left = find("steer left", "turn left", "left arrow", "◀", "⬅")
        val right = find("steer right", "turn right", "right arrow", "▶", "➡")
        val accel = find("accelerate", "accelerator", "gas", "throttle", "pedal")
        val brake = find("brake", "reverse")
        val nitro = find("nitro", "boost", "turbo")
        val labelled = listOf(left, right, accel, brake, nitro).count { it != null }
        val controls = CarControls(
            left ?: (w * 0.08f to h * 0.82f),
            right ?: (w * 0.22f to h * 0.82f),
            accel ?: (w * 0.92f to h * 0.82f),
            brake ?: (w * 0.78f to h * 0.86f),
            nitro ?: (w * 0.92f to h * 0.58f),
            if (labelled >= 3) "screen-labels($labelled/5)"
            else "BB-layout-fallback(labelled=$labelled/5)")
        if (carControls?.source != controls.source)
            Prefs.log(this, "Car controls ${controls.source} L=${controls.left} " +
                "R=${controls.right} accel=${controls.accel} " +
                "brake=${controls.brake} nitro=${controls.nitro}")
        carControls = controls
        return controls
    }

    /** Multi-touch: HOLD accelerate while steering / nitro in the
     *  same gesture. Old code did random swipes and never held the
     *  pedal, so the car barely moved (worse than chess). */
    private fun carGesture(c: CarControls, steer: Int, nitro: Boolean,
                           brake: Boolean): Boolean {
        val builder = GestureDescription.Builder()
        fun stroke(p: Pair<Float, Float>, start: Long, dur: Long) {
            val path = Path().apply { moveTo(p.first, p.second) }
            builder.addStroke(GestureDescription.StrokeDescription(path, start, dur))
        }
        if (brake) stroke(c.brake, 0, 420)
        else stroke(c.accel, 0, 720) // hold pedal whole cycle
        if (steer < 0) stroke(c.left, 60, Random.nextLong(220, 420))
        if (steer > 0) stroke(c.right, 60, Random.nextLong(220, 420))
        if (nitro && !brake) stroke(c.nitro, 150, 160)
        lastGestureAt = 0L
        return dispatchGesture(builder.build(), null, null)
    }

    /** Car/racing medium human: pedal held continuously, steering
     *  corrections in short bursts (never one direction held long),
     *  nitro every few seconds, rare brake, small mistakes. */
    private fun carMove(): Boolean {
        val c = if (carCycle % 4 == 0 || carControls == null)
            deriveCarControls() else carControls!!
        carCycle++
        // Menu/start button visible? Tap it, then race next cycle.
        if (carCycle % 6 == 1) {
            val start = listOf("race", "start", "play", "continue", "next", "retry")
                .firstNotNullOfOrNull { findBest(it, minScore = 90) }
            if (start != null && start.bounds.centerY() >
                resources.displayMetrics.heightPixels * 0.35) {
                Prefs.log(this, "Car menu tap '${start.label}'")
                return tapElement(start)
            }
        }
        // Steering state machine: mostly straight, alternate
        // corrections, recover toward centre after a turn.
        val roll = Random.nextInt(100)
        carSteerDir = when {
            carSteerDir != 0 && roll < 65 -> 0          // release turn
            carSteerDir != 0 && roll < 80 -> -carSteerDir // counter-steer
            carSteerDir == 0 && roll < 38 -> -1
            carSteerDir == 0 && roll < 76 -> 1
            else -> carSteerDir
        }
        val brake = Random.nextInt(100) < 6
        val nitro = !brake && carCycle % Random.nextInt(7, 12) == 0
        if (carCycle % 10 == 0)
            Prefs.log(this, "Car cycle=$carCycle steer=$carSteerDir nitro=$nitro brake=$brake")
        return carGesture(c, carSteerDir, nitro, brake)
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
        // Labelled controls if exposed (jump/duck buttons).
        val btn = listOf("jump", "duck", "slide", "roll")
            .shuffled().firstNotNullOfOrNull { findBest(it, minScore = 85) }
        if (btn != null && Random.nextInt(100) < 50) {
            Prefs.log(this, "Runner control tap '${btn.label}'")
            return tapElement(btn)
        }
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
