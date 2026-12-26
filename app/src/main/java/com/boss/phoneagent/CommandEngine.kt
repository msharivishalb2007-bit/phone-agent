package com.boss.phoneagent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.ComponentName
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import com.boss.phoneagent.Prefs.activeSession
import com.boss.phoneagent.Prefs.pendingAction
import com.boss.phoneagent.Prefs.tamil

object CommandEngine {
    private var torchOn = false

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

    fun execute(c: Context, raw: String, speakIn: (String) -> Unit) {
        val speak: (String) -> Unit = { Prefs.log(c, "Result: $it"); speakIn(it) }
        val cmd = raw.lowercase().trim()
        fun r(ta: String, en: String) = speak(if (c.tamil) ta else en)
        Prefs.log(c, "Command: $raw")
        val hand = AgentAccessibilityService.instance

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
            listOf("read screen", "read this", "explain", "படி", "விளக்கு").any { it in cmd } -> {
                val text = hand?.readAllText()?.take(600) ?: ""
                if (text.isBlank()) needAccess(::r)
                else speak(if (c.tamil) "திரையில் உள்ளது: $text" else "On screen: $text")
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
                c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                r("மொழிபெயர்ப்பைத் திறந்தேன்", "Opened translation")
            }
            listOf("whatsapp", "வாட்ஸ்அப்").any { it in cmd } &&
                listOf("message", "send", "text", "அனுப்பு", "செய்தி").any { it in cmd } -> {
                val msg = raw.substringAfter(":", "").ifBlank { raw }
                c.pendingAction = "whatsapp|$msg"
                r("WhatsApp செய்தி அனுப்பவா? ஆமாம் என்று சொல்லுங்கள்",
                  "Send this WhatsApp message? Say yes to confirm")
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
                try { c.startActivity(i); r("அலாரம் அமைத்தேன்", "Alarm set") }
                catch (e: Exception) { r("அலாரம் அமைக்க முடியவில்லை", "Could not set alarm") }
            }
            listOf("search", "தேடு").any { it in cmd } -> {
                val q = cmd.replace("search", "").replace("தேடு", "").trim()
                    .ifBlank {
                        c.getSystemService(ClipboardManager::class.java)
                            .primaryClip?.getItemAt(0)?.coerceToText(c)?.toString() ?: ""
                    }
                c.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/search?q=" + Uri.encode(q)))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                r("தேடுகிறேன்", "Searching")
            }
            listOf("stop playing", "stop game", "விளையாடுவதை நிறுத்து").any { it in cmd } -> {
                hand?.stopPlaying(); r("விளையாடுவதை நிறுத்தினேன்", "Stopped playing")
            }
            listOf("play", "விளையாடு").any { it in cmd } -> {
                if (hand == null) needAccess(::r)
                else { hand.startPlaying(); r("மனிதனைப் போல விளையாடுகிறேன்", "Playing like a human") }
            }
            listOf("select", "tap", "click", "தேர்ந்தெடு", "அழுத்து").any { it in cmd } -> {
                val q = cmd.replace("select", "").replace("tap", "").replace("click", "")
                    .replace("தேர்ந்தெடு", "").trim()
                if (hand?.findAndTap(q) == true) r("தேர்ந்தெடுத்தேன்", "Selected")
                else r("அது திரையில் இல்லை", "That is not on screen")
            }
            listOf("next", "scroll", "adutha", "அடுத்த").any { it in cmd } -> {
                if (hand == null) needAccess(::r)
                else { hand.scrollDown(); r("அடுத்தது", "Next") }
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
                c.startActivity(Intent(c, GameActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            listOf("swipe left", "இடது").any { it in cmd } -> hand?.swipeLeft()
            listOf("swipe right", "வலது").any { it in cmd } -> hand?.swipeRight()
            listOf("type ", "write ", "எழுது").any { cmd.startsWith(it) } -> {
                val text = raw.substringAfter(" ", "").trim()
                if (text.isNotBlank() && hand?.pasteIntoFocused(text) == true)
                    r("எழுதினேன்", "Typed") else needAccess(::r)
            }
            listOf("open", "launch", "திற").any { it in cmd } -> openNamedApp(c, cmd, ::r)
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
        "facebook" to "com.facebook.katana", "spotify" to "com.spotify.music"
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
            .replace("திற", "").replace("please", "").trim()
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
        val pm = c.packageManager
        val launch = pm.getLaunchIntentForPackage(app.second)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        val ok = try {
            if (launch != null) { c.startActivity(launch); true }
            else {
                val main = pm.queryIntentActivities(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        .setPackage(app.second), 0).firstOrNull()
                if (main != null) {
                    c.startActivity(Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LAUNCHER)
                        .setComponent(ComponentName(app.second, main.activityInfo.name))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
                    true
                } else false
            }
        } catch (e: Exception) { Prefs.log(c, "open failed ${app.second}: ${e.message}"); false }
        if (ok) r("${app.first} திறந்தேன்", "Opened ${app.first}")
        else r("${app.first} திறக்க முடியவில்லை", "Could not open ${app.first}")
        return true
    }

    // ANY command: act immediately, never a dead end.
    private fun generalFallback(c: Context, raw: String, cmd: String, r: (String, String) -> Unit) {
        val hand = AgentAccessibilityService.instance
        // 1) open app fuzzy (covers "youtube", "beach buggy open pannu" style)
        val all = installedApps(c)
        val best = all.maxByOrNull { scoreApp(it.first, cmd) }
        if (best != null && scoreApp(best.first, cmd) >= 40) {
            openNamedApp(c, cmd, r); return
        }
        // 2) tap on-screen text matching words
        if (hand != null) {
            val words = norm(cmd).split(" ").filter { it.length > 2 }
            for (w in words) if (hand.findAndTap(w)) {
                r("அழுத்தினேன்", "Tapped $w"); return
            }
        }
        // 3) type dictated text if a field is focused/editable
        if (hand != null && hand.hasEditableField()) {
            if (hand.pasteIntoFocused(raw.trim())) { r("எழுதினேன்", "Typed"); return }
        }
        // 4) web search for the query
        c.startActivity(Intent(Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=" + Uri.encode(raw.trim())))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        r("தேடுகிறேன்", "Searching for that")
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
                try { c.startActivity(i); r("WhatsApp திறந்தேன், தொடர்பைத் தேர்ந்தெடுங்கள்", "Opened WhatsApp, choose the contact") }
                catch (e: Exception) { r("WhatsApp இல்லை", "WhatsApp is not installed") }
            }
            "call" -> {
                val number = parts.getOrElse(1) { "" }
                val i = (if (number.isBlank()) Intent(Intent.ACTION_DIAL)
                         else Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                c.startActivity(i); r("அழைப்பைத் திறந்தேன்", "Opened the dialer")
            }
        }
    }
}
