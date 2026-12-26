package com.boss.phoneagent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.os.Handler
import android.os.Looper
import com.boss.phoneagent.Prefs.activeSession
import com.boss.phoneagent.Prefs.pendingAction
import com.boss.phoneagent.Prefs.tamil

object CommandEngine {
    private var torchOn = false
    private val handler = Handler(Looper.getMainLooper())
    // Anti-glitch: duplicate suppression + action cooldown.
    private var lastCmdNorm = ""
    private var lastCmdAt = 0L
    private var lastActionAt = 0L

    fun installedApps(c: Context): List<Pair<String, String>> {
        val pm = c.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val fromQuery = pm.queryIntentActivities(intent, 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        val fromAll = try {
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
                .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
                .map { pm.getApplicationLabel(it).toString() to it.packageName }
        } catch (e: Exception) { emptyList() }
        return (fromQuery + fromAll).distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
    }

    /**
     * Entry point. The on-device AI brain analyzes the real screen
     * and decides actions itself (no cloud, no API key); instant
     * controls (scroll / next / like / back / home / torch / battery
     * / stop) stay local so they work immediately over reel audio.
     * If the brain cannot plan, the local engine runs.
     */
    fun execute(c: Context, raw: String, speakIn: (String) -> Unit) {
        val cmd = raw.lowercase().trim()
        val instant = listOf("scroll", "next", "like", "back", "home", "torch",
            "battery", "stop", "previous", "go home", "go back", "adutha",
            "அடுத்த", "பின்னாடி", "டார்ச்", "நிறுத்து")
            .any { cmd == it || cmd.startsWith("$it ") }
        val nowMs = System.currentTimeMillis()
        if (cmd.isNotBlank() && cmd == lastCmdNorm && nowMs - lastCmdAt < 3000) {
            Prefs.log(c, "Duplicate command ignored: $raw"); speakIn(""); return
        }
        if (!instant && c.pendingAction.isBlank() && AiBrain.available() &&
            AgentAccessibilityService.instance != null) {
            lastCmdNorm = cmd; lastCmdAt = nowMs
            AgentAccessibilityService.instance?.stopPlaying()
            Prefs.log(c, "AI brain handling: $raw")
            AiBrain.execute(c, raw, { result ->
                Prefs.log(c, "Result: $result"); speakIn(result)
            }) { executeLocal(c, raw, speakIn, fromBrainFallback = true) }
            return
        }
        executeLocal(c, raw, speakIn)
    }

    private fun executeLocal(c: Context, raw: String, speakIn: (String) -> Unit,
                             fromBrainFallback: Boolean = false) {
        val speak: (String) -> Unit = { Prefs.log(c, "Result: $it"); speakIn(it) }
        val cmd = raw.lowercase().trim()
        fun r(ta: String, en: String) = speak(if (c.tamil) ta else en)
        Prefs.log(c, "Command: $raw")
        val hand = AgentAccessibilityService.instance
        // Anti-glitch: same command repeated within 3s (recognizer
        // echo / double final) is ignored silently - no gesture, no
        // speech. Callback still fires so the session resumes.
        val nowMs = System.currentTimeMillis()
        // Brain fallback must not be eaten by duplicate suppression:
        // the wrapper already recorded this command.
        if (!fromBrainFallback && cmd.isNotBlank() && cmd == lastCmdNorm &&
            nowMs - lastCmdAt < 3000) {
            Prefs.log(c, "Duplicate command ignored: $raw")
            speakIn("")
            return
        }
        lastCmdNorm = cmd; lastCmdAt = nowMs
        // Any new command stops game-play / auto gestures immediately.
        if (!listOf("play", "விளையாடு").any { it in cmd }) hand?.stopPlaying()

        // pending confirmation (send / call / emergency)
        if (c.pendingAction.isNotBlank()) {
            val pending = c.pendingAction
            c.pendingAction = ""
            if (listOf("yes", "confirm", "ok", "send", "ஆமாம்", "சரி", "அனுப்பு").any { it in cmd }) {
                runPending(c, pending, speak); return
            } else { r("ரத்து செய்தேன்", "Cancelled"); return }
        }

        when {
            // sessions
            Prefs.sessions(c).any { s ->
                (s.title.lowercase() in cmd || s.wake.lowercase() in cmd) &&
                listOf("enable", "start", "on", "இயக்கு", "தொடங்கு").any { it in cmd }
            } -> {
                val s = Prefs.sessions(c).first { it.title.lowercase() in cmd || it.wake.lowercase() in cmd }
                c.activeSession = s.title
                r("${s.title} இயக்கப்பட்டது", "${s.title} enabled")
            }
            listOf("disable", "stop session", "நிறுத்து").any { it in cmd } && c.activeSession.isNotBlank() &&
                listOf("mode", "session", "முறை").any { it in cmd } -> {
                c.activeSession = ""; r("அமர்வு நிறுத்தப்பட்டது", "Session disabled")
            }
            // copy tasks anywhere
            listOf("copy", "நகலெடு", "காப்பி").any { it in cmd } -> {
                if (hand == null) { needAccess(::r); return }
                val text = when {
                    listOf("caption", "full", "all", "முழு").any { it in cmd } -> hand.longestText()
                    else -> {
                        val q = cmd.replace("copy", "").replace("நகலெடு", "")
                            .replace("only", "").replace("this", "").replace("text", "").trim()
                        if (q.isBlank()) hand.longestText() else (hand.findTextContaining(q) ?: "")
                    }
                }
                if (text.isBlank()) r("உரை கிடைக்கவில்லை", "No text found")
                else {
                    val cm = c.getSystemService(ClipboardManager::class.java)
                    cm.setPrimaryClip(ClipData.newPlainText("Phone Agent", text))
                    r("நகலெடுத்து சேமித்தேன்", "Copied and saved to clipboard")
                }
            }
            listOf("paste", "ஒட்டு").any { it in cmd } -> {
                val cm = c.getSystemService(ClipboardManager::class.java)
                val text = cm.primaryClip?.getItemAt(0)?.coerceToText(c)?.toString() ?: ""
                if (text.isBlank()) r("நகல் பலகை காலியாக உள்ளது", "Clipboard is empty")
                else if (hand?.pasteIntoFocused(text) == true) r("ஒட்டினேன்", "Pasted")
                else needAccess(::r)
            }
            listOf("what is on screen", "what's on screen", "analyze", "analyse",
                   "screen la enna", "திரையில் என்ன", "திரையைப் பார்",
                   "read screen", "read this", "explain", "படி", "விளக்கு").any { it in cmd } -> {
                if (hand == null) needAccess(::r)
                else {
                    val pkg = hand.foregroundPackage()
                    val label = installedApps(c).firstOrNull { it.second == pkg }?.first
                        ?: pkg.substringAfterLast('.')
                    val summary = hand.screenSummary(label)
                    speak(if (c.tamil) "திரையில்: $summary" else "On screen: $summary")
                }
            }
            listOf("notification", "அறிவிப்பு").any { it in cmd } -> {
                val n = AgentAccessibilityService.lastNotification
                if (n.isBlank()) r("புதிய அறிவிப்பு இல்லை", "No new notifications") else speak(n)
            }
            listOf("battery", "பேட்டரி").any { it in cmd } -> {
                val bm = c.getSystemService(BatteryManager::class.java)
                val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                r("பேட்டரி $level சதவீதம்", "Battery is $level percent")
            }
            listOf("translate", "மொழிபெயர்").any { it in cmd } -> {
                val text = hand?.readAllText()?.take(300) ?: ""
                val url = "https://translate.google.com/?sl=auto&tl=" +
                    (if (c.tamil) "ta" else "en") + "&text=" + Uri.encode(text) + "&op=translate"
                AppLauncher.launchIntent(c, Intent(Intent.ACTION_VIEW, Uri.parse(url)),
                    "Translate", null, "மொழிபெயர்ப்பைத் திறந்தேன்", "Opened translation", ::r)
            }
            // "send hi message to personal notes" / "message X hi":
            // open the visible chat row, type, tap Send. No search-bar
            // typing when the chat is on screen.
            parseSendMessage(cmd) != null -> {
                val (contact, msg) = parseSendMessage(cmd)!!
                if (hand == null) needAccess(::r)
                else whatsappSend(c, contact, msg, ::r)
            }
            listOf("whatsapp", "வாட்ஸ்அப்").any { it in cmd } &&
                listOf("message", "send", "text", "அனுப்பு", "செய்தி").any { it in cmd } -> {
                val msg = raw.substringAfter(":", "").ifBlank { raw }
                c.pendingAction = "whatsapp|$msg"
                r("WhatsApp செய்தி அனுப்பவா? ஆமாம் என்று சொல்லுங்கள்",
                  "Send this WhatsApp message? Say yes to confirm")
            }
            // Camera: "record video" = VIDEO mode + shutter, NEVER
            // screen recording (that needs explicit "screen record").
            listOf("screen record", "திரை பதிவு").any { it in cmd } -> {
                r("திரை பதிவு இன்னும் இல்லை", "Screen recording is not available yet")
            }
            listOf("record", "video", "வீடியோ", "பதிவு").any { it in cmd } &&
                listOf("camera", "record", "video", "வீடியோ", "பதிவு", "எடு").any { it in cmd } &&
                listOf("youtube", "reel", "watch", "play", "call", "பார்").none { it in cmd } -> {
                if (hand == null) needAccess(::r) else cameraFlow(c, video = true, ::r)
            }
            listOf("take photo", "take a photo", "photo edu", "புகைப்படம் எடு",
                   "போட்டோ எடு", "capture").any { it in cmd } -> {
                if (hand == null) needAccess(::r) else cameraFlow(c, video = false, ::r)
            }
            listOf("emergency", "அவசரம்").any { it in cmd } -> {
                c.pendingAction = "call|112"
                r("அவசர அழைப்பு செய்யவா? ஆமாம் என்று சொல்லுங்கள்",
                  "Make emergency call? Say yes to confirm")
            }
            listOf("call", "அழை").any { it in cmd } -> {
                val number = cmd.filter { it.isDigit() || it == '+' }
                c.pendingAction = "call|$number"
                r("அழைக்கவா? ஆமாம் என்று சொல்லுங்கள்", "Call now? Say yes to confirm")
            }
            listOf("alarm", "அலாரம்").any { it in cmd } -> {
                val hour = Regex("(\\d{1,2})").find(cmd)?.value?.toIntOrNull() ?: 7
                val i = Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, hour)
                    .putExtra(AlarmClock.EXTRA_MINUTES, 0)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                AppLauncher.launchIntent(c, i, "Alarm", null,
                    "அலாரம் அமைத்தேன்", "Alarm set", ::r)
            }
            listOf("search", "தேடு").any { it in cmd } -> {
                val q = cmd.replace("search", "").replace("தேடு", "").trim()
                    .ifBlank {
                        c.getSystemService(ClipboardManager::class.java)
                            .primaryClip?.getItemAt(0)?.coerceToText(c)?.toString() ?: ""
                    }
                AppLauncher.launchIntent(c, Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))),
                    "Search", null, "தேடுகிறேன்", "Searching", ::r)
            }
            listOf("stop playing", "stop game", "விளையாடுவதை நிறுத்து").any { it in cmd } -> {
                hand?.stopPlaying(); r("விளையாடுவதை நிறுத்தினேன்", "Stopped playing")
            }
            listOf("play", "விளையாடு").any { it in cmd } -> {
                if (hand == null) needAccess(::r)
                else { hand.startPlaying(); r("மனிதனைப் போல விளையாடுகிறேன்", "Playing like a human") }
            }
            listOf("select", "tap", "click", "go into", "go to", "enter",
                   "தேர்ந்தெடு", "அழுத்து", "உள்ளே போ", "ulla po").any { it in cmd } -> {
                val q = extractTarget(cmd)
                if (hand == null) needAccess(::r)
                else if (q.isBlank()) r("எதைத் திறக்க வேண்டும்?", "What should I open?")
                else tapTarget(c, q, ::r)
            }
            listOf("next", "scroll", "adutha", "அடுத்த", "கீழே").any { it in cmd } -> {
                if (hand == null) needAccess(::r)
                else if (nowMs - lastActionAt < 700) speakIn("") // cooldown
                else { lastActionAt = nowMs; hand.scrollDown(); r("அடுத்தது", "Next") }
            }
            listOf("previous", "முந்தைய").any { it in cmd } -> {
                if (hand == null) needAccess(::r)
                else { hand.scrollUp(); r("முந்தையது", "Previous") }
            }
            listOf("like", "லைக்").any { it in cmd } -> {
                if (hand == null) needAccess(::r)
                else { hand.doubleTapCenter(); r("லைக் செய்தேன்", "Liked") }
            }
            listOf("back", "பின்னாடி").any { it in cmd } -> {
                if (hand == null) needAccess(::r) else { hand.goBack(); r("பின்னாடி", "Back") }
            }
            listOf("home", "வீடு").any { it in cmd } -> {
                if (hand == null) needAccess(::r) else { hand.goHome(); r("வீடு", "Home") }
            }
            listOf("torch", "டார்ச்", "light", "விளக்கு").any { it in cmd } -> {
                val cm = c.getSystemService(CameraManager::class.java)
                val id = cm.cameraIdList.firstOrNull()
                if (id != null) {
                    torchOn = !torchOn; cm.setTorchMode(id, torchOn)
                    if (torchOn) r("டார்ச் இயக்கினேன்", "Torch on") else r("டார்ச் அணைத்தேன்", "Torch off")
                }
            }
            listOf("game", "விளையாட்டு").any { it in cmd } &&
                listOf("open", "திற").none { it in cmd } -> {
                AppLauncher.launchIntent(c, Intent(c, GameActivity::class.java),
                    "Game", c.packageName, "விளையாட்டைத் திறந்தேன்", "Opened the game", ::r)
            }
            listOf("swipe left", "இடது").any { it in cmd } -> hand?.swipeLeft()
            listOf("swipe right", "வலது").any { it in cmd } -> hand?.swipeRight()
            listOf("type ", "write ", "எழுது").any { cmd.startsWith(it) } -> {
                val text = raw.substringAfter(" ", "").trim()
                if (text.isNotBlank() && hand?.pasteIntoFocused(text) == true)
                    r("எழுதினேன்", "Typed") else needAccess(::r)
            }
            listOf("open", "launch", "திற", "ஓபன்", "ஓபன").any { it in cmd } -> {
                val q = extractTarget(cmd)
                // "open personal notes" inside WhatsApp = tap the chat,
                // not launch an app. App only on alias/strong match.
                val appQ = cmd.replace("open", "").replace("launch", "")
                    .replace("திற", "").replace("ஓபன்", "").trim()
                val strongApp = aliases.keys.any { norm(appQ).contains(norm(it)) } ||
                    (installedApps(c).maxOfOrNull { scoreApp(it.first, appQ) } ?: 0) >= 70
                val inWhatsApp = hand?.foregroundPackage() == "com.whatsapp"
                when {
                    hand != null && inWhatsApp && !strongApp && q.isNotBlank() ->
                        tapTarget(c, q, ::r)
                    strongApp -> openNamedApp(c, cmd, ::r)
                    hand != null && q.isNotBlank() && hand.findBest(q) != null ->
                        tapTarget(c, q, ::r)
                    else -> openNamedApp(c, cmd, ::r)
                }
            }
            else -> generalFallback(c, raw, cmd, ::r)
        }
    }

    private fun needAccess(r: (String, String) -> Unit) =
        r("முதலில் அணுகல் அமைப்பை இயக்குங்கள்", "Please turn on accessibility first")

    private val aliases = mapOf(
        "youtube" to "com.google.android.youtube", "யூடியூப்" to "com.google.android.youtube",
        "whatsapp" to "com.whatsapp", "வாட்ஸ்அப்" to "com.whatsapp",
        "instagram" to "com.instagram.android", "இன்ஸ்டாகிராம்" to "com.instagram.android",
        "chrome" to "com.android.chrome", "gmail" to "com.google.android.gm",
        "maps" to "com.google.android.apps.maps", "வரைபடம்" to "com.google.android.apps.maps",
        "photos" to "com.google.android.apps.photos", "புகைப்படம்" to "com.google.android.apps.photos",
        "camera" to "com.android.camera", "கேமரா" to "com.android.camera",
        "settings" to "com.android.settings", "அமைப்புகள்" to "com.android.settings",
        "play store" to "com.android.vending", "telegram" to "org.telegram.messenger",
        "facebook" to "com.facebook.katana", "spotify" to "com.spotify.music",
        "வாட்சப்" to "com.whatsapp", "இன்ஸ்டா" to "com.instagram.android",
        "குரோம்" to "com.android.chrome", "பிளே ஸ்டோர்" to "com.android.vending",
        "டெலிகிராம்" to "org.telegram.messenger", "கேமரா ஆப்" to "com.android.camera"
    )

    private fun norm(x: String) = x.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun scoreApp(label: String, q: String): Int {
        val l = norm(label); val nq = norm(q)
        if (l.isBlank() || nq.isBlank()) return 0
        var score = 0
        if (l == nq) score += 100
        if (l.startsWith(nq)) score += 60
        if (l.contains(nq)) score += 50
        if (nq.contains(l) && l.length > 2) score += 40
        val lt = l.split(" ").toSet(); val qt = nq.split(" ").filter { it.length > 1 }
        score += qt.count { t -> lt.any { it.startsWith(t) || t.startsWith(it) } } * 20
        if (l.replace(" ", "") == nq.replace(" ", "")) score += 80
        return score
    }

    /** Returns true if an app was opened or a definite answer was spoken. */
    private fun openNamedApp(c: Context, cmd: String, r: (String, String) -> Unit): Boolean {
        val q = cmd.replace("open", "").replace("launch", "").replace("start", "")
            .replace("திறங்க", "").replace("திற", "").replace("ஓபன்", "")
            .replace("please", "").replace("பண்ணு", "").trim()
        if (q.isBlank()) return false
        val all = installedApps(c)
        val aliasPkg = aliases.entries.firstOrNull { norm(q).contains(norm(it.key)) }?.value
        val ranked = all.map { it to scoreApp(it.first, q) }
            .filter { it.second > 0 }.sortedByDescending { it.second }
        val app = (if (aliasPkg != null) all.firstOrNull { it.second == aliasPkg } else null)
            ?: ranked.firstOrNull()?.first
        if (app == null) {
            val near = all.sortedByDescending { scoreApp(it.first, q) }.take(3)
                .joinToString(", ") { it.first }
            r("அந்தச் செயலி கிடைக்கவில்லை. அருகில் உள்ளவை: $near",
              "App not found. Closest: $near")
            return true
        }
        if (!Prefs.canAccess(c, app.second)) {
            r("${app.first} தடுக்கப்பட்டுள்ளது. அமைப்புகளில் அனுமதி கொடுங்கள்",
              "${app.first} is blocked. Allow it in settings")
            return true
        }
        // Verified launch: speaks "Opened" only once the app is really
        // on screen (background startActivity is BAL-blocked otherwise).
        AppLauncher.launchApp(c, app.first, app.second, r)
        return true
    }

    // ANY command: act immediately, never a dead end.
    private fun generalFallback(c: Context, raw: String, cmd: String, r: (String, String) -> Unit) {
        val hand = AgentAccessibilityService.instance
        // 1) open app fuzzy (covers "youtube", "beach buggy open pannu" style)
        val all = installedApps(c)
        if (aliases.keys.any { norm(cmd).contains(norm(it)) }) {
            openNamedApp(c, cmd, r); return
        }
        val best = all.maxByOrNull { scoreApp(it.first, cmd) }
        if (best != null && scoreApp(best.first, cmd) >= 40) {
            openNamedApp(c, cmd, r); return
        }
        // 2) tap on-screen element only on a strong analyzed match.
        // Weak word matches tapped random things (glitch reports).
        if (hand != null) {
            val el = hand.findBest(cmd, minScore = 70)
            if (el != null) {
                Prefs.log(c, "Fallback tap '${el.label}' for '$cmd'")
                hand.tapElement(el)
                r("அழுத்தினேன்", "Tapped ${el.label}"); return
            }
        }
        // 3) type dictated text if a field is focused/editable
        if (hand != null && hand.hasEditableField()) {
            if (hand.pasteIntoFocused(raw.trim())) { r("எழுதினேன்", "Typed"); return }
        }
        // 4) web search for the query
        AppLauncher.launchIntent(c, Intent(Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=" + Uri.encode(raw.trim()))),
            "Search", null, "தேடுகிறேன்", "Searching for that", r)
    }


    /** Strip command verbs, leaving the thing to tap/open. */
    private fun extractTarget(cmd: String): String {
        var q = " $cmd "
        listOf("go into", "go to", "open", "launch", "select", "tap", "click",
               "enter", "please", "the", "chat", "contact", "option",
               "தேர்ந்தெடு", "அழுத்து", "உள்ளே போ", "ulla po", "திற", "ஓபன்",
               "பண்ணு", "pannu", "in whatsapp", "whatsapp la", "whatsapp")
            .forEach { q = q.replace(" $it ", " ") }
        return q.trim()
    }

    /** "send hi message to X" / "send hi to X" / "message X hi" -> (X, hi) */
    private fun parseSendMessage(cmd: String): Pair<String, String>? {
        val patterns = listOf(
            Regex("""send (.+?) (?:message )?to (.+)"""),
            Regex("""message (.+?)[: ] (.+)"""),
            Regex("""(.+?) ku (.+?) (?:message )?anuppu"""),
            Regex("""(.+?)க்கு (.+?) அனுப்பு""")
        )
        for ((i, re) in patterns.withIndex()) {
            val m = re.find(cmd) ?: continue
            val (a, b) = m.groupValues[1].trim() to m.groupValues[2].trim()
            if (a.isBlank() || b.isBlank()) continue
            // pattern 0: a=message b=contact; others: a=contact b=message
            return if (i == 0) b to a else a to b
        }
        return null
    }

    private fun contactCandidates(name: String): List<String> {
        val n = norm(name)
        val out = mutableListOf(name)
        if (listOf("personal", "notes", "note", "myself", "enakku").any { it in n }) {
            out += listOf("Personal Notes", "Personal Note", "My Notes",
                          "Message yourself", "You")
        }
        return out.distinct()
    }

    /**
     * Tap a named on-screen target: visible first, scroll-search next,
     * in-app search bar ONLY as last resort.
     */
    private fun tapTarget(c: Context, q: String, r: (String, String) -> Unit) {
        val hand = AgentAccessibilityService.instance
        if (hand == null) { needAccess(r); return }
        hand.tapByCandidates(contactCandidates(q), maxScrolls = 4) { ok, label ->
            if (ok) { r("$label திறந்தேன்", "Opened $label"); return@tapByCandidates }
            // Last resort: search field.
            val field = hand.findEditable(listOf("search", "தேடு"))
            if (field == null) {
                r("$q திரையில் கிடைக்கவில்லை", "Could not find $q on screen")
                return@tapByCandidates
            }
            Prefs.log(c, "Search-bar last resort for '$q'")
            hand.setTextOn(field, q)
            handler.postDelayed({
                hand.tapByCandidates(contactCandidates(q), maxScrolls = 2) { ok2, label2 ->
                    if (ok2) r("$label2 திறந்தேன்", "Opened $label2")
                    else r("$q கிடைக்கவில்லை", "Could not find $q")
                }
            }, 1200)
        }
    }

    fun whatsappSendPublic(c: Context, contact: String, msg: String,
                           r: (String, String) -> Unit) = whatsappSend(c, contact, msg, r)

    private fun whatsappSend(c: Context, contact: String, msg: String,
                             r: (String, String) -> Unit) {
        val hand = AgentAccessibilityService.instance ?: run { needAccess(r); return }
        fun inChat() {
            // Already inside a chat? Message input visible = send there.
            val input = hand.findEditable(listOf("message", "type a message", "செய்தி"))
            if (input != null && hand.foregroundPackage() == "com.whatsapp" &&
                hand.findBest(contact, minScore = 90) == null) {
                typeAndSend(c, msg, r); return
            }
            hand.tapByCandidates(contactCandidates(contact), maxScrolls = 5) { ok, label ->
                if (!ok) {
                    // search last resort, then tap result
                    val field = hand.findEditable(listOf("search"))
                    if (field == null) {
                        r("$contact கிடைக்கவில்லை", "Could not find $contact")
                        return@tapByCandidates
                    }
                    Prefs.log(c, "WhatsApp search last resort for '$contact'")
                    hand.setTextOn(field, contact)
                    handler.postDelayed({
                        hand.tapByCandidates(contactCandidates(contact), maxScrolls = 2) { ok2, _ ->
                            if (ok2) handler.postDelayed({ typeAndSend(c, msg, r) }, 1000)
                            else r("$contact கிடைக்கவில்லை", "Could not find $contact")
                        }
                    }, 1200)
                } else {
                    Prefs.log(c, "WhatsApp chat opened: $label")
                    handler.postDelayed({ typeAndSend(c, msg, r) }, 1000)
                }
            }
        }
        if (hand.foregroundPackage() == "com.whatsapp") inChat()
        else AppLauncher.launchApp(c, "WhatsApp", "com.whatsapp") { ta, en ->
            if (en.startsWith("Opened") || ta.contains("திறந்தேன்"))
                handler.postDelayed({ inChat() }, 600)
            else r(ta, en)
        }
    }

    private fun typeAndSend(c: Context, msg: String, r: (String, String) -> Unit) {
        val hand = AgentAccessibilityService.instance ?: run { needAccess(r); return }
        val input = hand.findEditable(listOf("message", "type a message", "செய்தி"))
        if (input == null) { r("செய்தி பெட்டி கிடைக்கவில்லை", "Message box not found"); return }
        hand.setTextOn(input, msg)
        handler.postDelayed({
            val send = hand.findBest("send", minScore = 60)
                ?: hand.analyze().firstOrNull {
                    it.desc.lowercase().contains("send") && it.clickable }
            if (send != null) {
                hand.tapElement(send)
                r("செய்தி அனுப்பினேன்", "Message sent")
            } else r("அனுப்பு பொத்தான் கிடைக்கவில்லை", "Send button not found")
        }, 700)
    }

    private fun cameraFlow(c: Context, video: Boolean, r: (String, String) -> Unit) {
        val hand = AgentAccessibilityService.instance ?: run { needAccess(r); return }
        fun inCamera() {
            // 1) mode label at the bottom (VIDEO / PHOTO)
            val mode = if (video) listOf("video", "வீடியோ") else listOf("photo", "புகைப்படம்")
            val modeEl = mode.firstNotNullOfOrNull { hand.findBest(it, minScore = 80) }
            if (modeEl != null) {
                Prefs.log(c, "Camera mode tap '${modeEl.label}'")
                hand.tapElement(modeEl)
            } else Prefs.log(c, "Camera mode label not found, trying shutter directly")
            handler.postDelayed({
                // 2) shutter / record button by description, else the
                // large round button near bottom-centre.
                val shutter = listOf("record", "shutter", "capture", "take photo",
                                     "start recording", "பதிவு")
                    .firstNotNullOfOrNull { hand.findBest(it, minScore = 60) }
                    ?: hand.analyze().filter { it.clickable }
                        .maxByOrNull { el ->
                            val m = hand.resources.displayMetrics
                            val cx = kotlin.math.abs(el.bounds.centerX() - m.widthPixels / 2)
                            val bottom = el.bounds.centerY() > m.heightPixels * 0.7
                            if (bottom) (10000 - cx) + el.bounds.width() else -1
                        }?.takeIf { it.bounds.centerY() >
                            hand.resources.displayMetrics.heightPixels * 0.7 }
                if (shutter != null) {
                    Prefs.log(c, "Camera shutter tap '${shutter.label}' bounds=${shutter.bounds}")
                    hand.tapElement(shutter)
                    if (video) r("வீடியோ பதிவு தொடங்கினேன்", "Recording video")
                    else r("புகைப்படம் எடுத்தேன்", "Photo taken")
                } else r("பதிவு பொத்தான் கிடைக்கவில்லை", "Record button not found")
            }, if (modeEl != null) 900 else 200)
        }
        val fg = hand.foregroundPackage()
        if (fg.contains("camera")) inCamera()
        else {
            val cam = installedApps(c).firstOrNull {
                it.second.contains("camera") || norm(it.first) == "camera" }
            if (cam == null) { r("கேமரா கிடைக்கவில்லை", "Camera not found"); return }
            AppLauncher.launchApp(c, cam.first, cam.second) { ta, en ->
                if (en.startsWith("Opened") || ta.contains("திறந்தேன்"))
                    handler.postDelayed({ inCamera() }, 800)
                else r(ta, en)
            }
        }
    }

    private fun runPending(c: Context, pending: String, speak: (String) -> Unit) {
        fun r(ta: String, en: String) = speak(if (c.tamil) ta else en)
        val parts = pending.split("|", limit = 2)
        when (parts[0]) {
            "whatsapp" -> {
                val i = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .setPackage("com.whatsapp")
                    .putExtra(Intent.EXTRA_TEXT, parts.getOrElse(1) { "" })
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                AppLauncher.launchIntent(c, i, "WhatsApp", "com.whatsapp",
                    "WhatsApp திறந்தேன், தொடர்பைத் தேர்ந்தெடுங்கள்",
                    "Opened WhatsApp, choose the contact", ::r)
            }
            "call" -> {
                val number = parts.getOrElse(1) { "" }
                val i = (if (number.isBlank()) Intent(Intent.ACTION_DIAL)
                         else Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                AppLauncher.launchIntent(c, i, "Dialer", null,
                    "அழைப்பைத் திறந்தேன்", "Opened the dialer", ::r)
            }
        }
    }
}
