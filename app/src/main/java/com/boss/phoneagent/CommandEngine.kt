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
import android.provider.Settings
import android.media.AudioManager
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
        // NEVER offer Nilara itself (or its sample jump game) as a
        // launch candidate: "game" opened our own package (bug).
        return (fromQuery + fromAll).distinctBy { it.second }
            .filter { it.second != c.packageName }
            .sortedBy { it.first.lowercase() }
    }

    /**
     * Entry point. The on-device AI brain analyzes the real screen
     * and decides actions itself (no cloud, no API key); instant
     * controls (scroll / next / like / back / home / torch / battery
     * / stop) stay local so they work immediately over reel audio.
     * If the brain cannot plan, the local engine runs.
     */

    /**
     * Tanglish (Tamil+English mixed, how the user actually speaks)
     * -> canonical command words. "reels like pannu", "game veladu",
     * "wifi on pannu", "comment section open pannu" all work.
     */
    fun normalizeTanglish(rawCmd: String): String {
        var c = " " + rawCmd.lowercase().trim() + " "
        // Recognizer mishearings of "veladu" (reported: "ladies game").
        for ((k, v) in linkedMapOf(
            "ladies game" to "play game", "laydies game" to "play game",
            "ledis game" to "play game", "veladi game" to "play game",
            "game aadalam" to "play game", "game aadu" to "play game"))
            c = c.replace(" $k ", " $v ")
        val map = linkedMapOf(
            "veladunga" to "play", "veladu" to "play", "vilayadu" to "play",
            "veladi" to "play", "vilayadi" to "play", "velayadi" to "play",
            "veladalam" to "play", "vilayadalam" to "play",
            "velayadalam" to "play", "velayadunga" to "play",
            "vilayadunga" to "play", "aadu" to "play",
            "velayadu" to "play", "vilayaadu" to "play", "velaadhu" to "play",
            "thiranga" to "open", "thira" to "open", "thirandhu" to "open",
            "mudunga" to "close", "mudu" to "close",
            "niruthunga" to "stop", "niruthu" to "stop",
            "aduthadhu" to "next", "adutha" to "next", "aduthu" to "next",
            "munnaadi" to "previous", "munnadi" to "previous",
            "keela" to "down", "keezha" to "down", "mela" to "up", "melay" to "up",
            "satham" to "volume", "adhigam" to "up", "kammi" to "down",
            "korai" to "down", "kootu" to "up",
            "anuppunga" to "send", "anuppu" to "send", "anupunga" to "send",
            "ezhudhuga" to "type", "ezhudhu" to "type", "ezhuthu" to "type",
            "padikka" to "read", "padi" to "read",
            "kaattu" to "show", "kattu" to "show",
            "sollunga" to "tell", "sollu" to "tell",
            "paakanum" to "watch", "paakka" to "watch", "paaru" to "watch",
            "podunga" to "play", "podu" to "play",
            "aakku" to "make", "aaku" to "make",
            "seinga" to "do", "seyyunga" to "do", "seyyu" to "do", "sei" to "do",
            "pannunga" to "do", "pannu" to "do", "panunga" to "do", "panu" to "do",
            "panna" to "do", "pandren" to "do",
            "venum" to "want", "vendam" to "no", "vendaam" to "no",
            "illa" to "no", "aama" to "yes", "aamam" to "yes", "sari" to "ok",
            "ippo" to "now", "appuram" to "then", "aprom" to "then",
            "apram" to "then", "ulla" to "into", "veliya" to "out",
            "ingay" to "here", "anga" to "there", "enna" to "what",
            "epdi" to "how", "eppadi" to "how", "yaaru" to "who",
            "paatu" to "song", "padam" to "movie",
            "azhuthu" to "tap", "amukku" to "tap", "thodu" to "tap",
            "therndhedu" to "select", "eduthukko" to "select",
            "eduthu" to "take", "edunga" to "take",
            "save pannu" to "save", "like pannu" to "like",
            "thappu" to "mistake", "thappugal" to "mistakes",
            "pannen" to "did", "panniten" to "did", "pannina" to "did",
            "naa" to "i", "naan" to "i", "enoda" to "my", "en" to "my")
        for ((k, v) in map) c = c.replace(" $k ", " $v ")
        return c.trim().replace(Regex(" +"), " ")
    }

    fun execute(c: Context, raw: String, speakIn: (String) -> Unit) {
        val cmd = normalizeTanglish(raw)
        val instant = CallAssistant.isIntent(cmd) || listOf("scroll", "next", "like", "back", "home", "torch",
            "battery", "stop", "previous", "go home", "go back", "adutha",
            "அடுத்த", "பின்னாடி", "டார்ச்", "நிறுத்து")
            .any { cmd == it || cmd.startsWith("$it ") } ||
            // System / shade / play / on-screen select: local NOW,
            // next-second perform, never brain delay or Google search.
            // Simple known commands: local NOW, never LLM/brain delay.
            // Compound ("...then...") still goes to the brain planner.
            (listOf(" then ","aprom","அப்புறம்","and then").none { it in cmd } &&
             listOf("open ","launch ","send ","message ","type ","write ","go to ","go into ",
                "search ","copy","paste","read","what is on","alarm","torch","call ",
                "திற","அனுப்பு","எழுது").any { cmd.startsWith(it) || it in cmd }) ||
            listOf("wifi","wi-fi","bluetooth","notification","quick settings",
                "airplane","hotspot","mobile data","do not disturb","rotation",
                "volume","brightness","recents","split screen","screenshot",
                "lock screen","play","select","tap","click","long press",
                "like","comment","repost","save","share","heart","bookmark",
                "game","chess","checkmate","result","mistake","analyse","analyze","watch","விளையாட்டு","சதுரங்கம்",
                "லைக்","கமெண்ட்","சேமி",
                "swipe","zoom","pinch","drag","வைஃபை","புளூடூத்","அறிவிப்பு",
                "விளையாடு","தேர்ந்தெடு","அழுத்து").any { it in cmd }
        val nowMs = System.currentTimeMillis()
        if (cmd.isNotBlank() && cmd == lastCmdNorm && nowMs - lastCmdAt < 800) {
            Prefs.log(c, "Duplicate command ignored: $raw"); speakIn(""); return
        }
        if (!instant && c.pendingAction.isBlank() && AiBrain.available() &&
            AgentAccessibilityService.instance != null) {
            lastCmdNorm = cmd; lastCmdAt = nowMs
            AgentAccessibilityService.instance?.stopPlaying()
            Prefs.log(c, "AI brain handling: $raw")
            AiBrain.execute(c, cmd, { result ->
                Prefs.log(c, "Result: $result"); speakIn(result)
            }) { executeLocal(c, raw, speakIn, fromBrainFallback = true) }
            return
        }
        executeLocal(c, raw, speakIn)
    }

    private fun executeLocal(c: Context, raw: String, speakIn: (String) -> Unit,
                             fromBrainFallback: Boolean = false) {
        val speak: (String) -> Unit = { Prefs.log(c, "Result: $it"); speakIn(it) }
        val cmd = normalizeTanglish(raw)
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
        if (!isGamePlayIntent(c, cmd)) hand?.stopPlaying()

        // Busy-call assistant first: ring time is short, and this
        // must never fall into the outgoing-call branch below.
        val callMode = CallAssistant.mode(cmd).takeIf { it != CallAssistant.Mode.NONE }
            ?: CallAssistant.mode(raw)
        if (callMode != CallAssistant.Mode.NONE) {
            Prefs.log(c, "Call command mode=$callMode cmd='$cmd'")
            CallAssistant.execute(c, speak, callMode); return
        }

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
                    cm.setPrimaryClip(ClipData.newPlainText("Nilara", text))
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
            listOf("what is on screen", "what's on screen", "analyze screen",
                   "analyse screen", "screen la enna", "திரையில் என்ன",
                   "read screen", "திரையைப் படி").any { it in cmd } -> {
                if (hand == null) needAccess(::r)
                else {
                    val pkg = hand.foregroundPackage()
                    val label = installedApps(c).firstOrNull { it.second == pkg }?.first
                        ?: pkg.substringAfterLast('.')
                    val summary = hand.screenSummary(label)
                    speak(if (c.tamil) "திரையில்: $summary" else "On screen: $summary")
                }
            }
            listOf("notification", "அறிவிப்பு", "shade", "top bar", "மேல் பட்டை").any { it in cmd } &&
                listOf("read", "what", "படி", "என்ன").none { it in cmd } -> {
                if (hand == null) needAccess(::r) else notificationFlow(c, cmd, ::r)
            }
            listOf("notification", "அறிவிப்பு").any { it in cmd } -> {
                val n = AgentAccessibilityService.lastNotification
                if (n.isBlank()) r("புதிய அறிவிப்பு இல்லை", "No new notifications") else speak(n)
            }
            // Quick settings tiles: wifi/bluetooth/etc on/off
            tileTarget(cmd) != null -> {
                if (hand == null) needAccess(::r) else quickTileFlow(c, cmd, ::r)
            }
            listOf("quick settings", "top bar", "pull down", "bar ilu", "மேலே இழு").any { it in cmd } -> {
                if (hand == null) needAccess(::r)
                else { hand.openQuickSettings(); r("விரைவு அமைப்புகள் திறந்தேன்", "Opened quick settings") }
            }
            listOf("volume up", "sound up", "சத்தம் அதிகம்").any { it in cmd } -> volumeFlow(c, 1, ::r)
            listOf("volume down", "sound down", "சத்தம் குறை").any { it in cmd } -> volumeFlow(c, -1, ::r)
            listOf("mute", "silent", "அமைதி").any { it in cmd } -> volumeFlow(c, 0, ::r)
            listOf("brightness", "பிரகாசம்").any { it in cmd } -> brightnessFlow(c, cmd, ::r)
            listOf("recents", "recent apps", "சமீபத்திய").any { it in cmd } -> {
                if (hand == null) needAccess(::r) else { hand.openRecents(); r("சமீபத்திய செயலிகள்", "Recent apps") }
            }
            listOf("split screen", "பிரித்த திரை").any { it in cmd } -> {
                if (hand == null) needAccess(::r) else { hand.splitScreen(); r("பிரித்த திரை", "Split screen") }
            }
            // "send image/screenshot to X on WhatsApp" / "X ku screenshot
            // send" / "whatsapp la X ku image anuppu": capture, share to
            // WhatsApp, tap the person, tap Send. Must run BEFORE the
            // plain screenshot and send-message branches below.
            parseSendImage(cmd) != null -> {
                if (hand == null) needAccess(::r)
                else sendImageWhatsApp(c, parseSendImage(cmd)!!, ::r)
            }
            listOf("screenshot", "திரை படம்").any { it in cmd } -> {
                if (hand == null) needAccess(::r) else { hand.screenshot(); r("திரை படம் எடுத்தேன்", "Screenshot taken") }
            }
            listOf("lock screen", "lock phone", "பூட்டு").any { it in cmd } -> {
                if (hand == null) needAccess(::r) else { hand.lockScreen(); r("பூட்டினேன்", "Locked") }
            }
            listOf("long press", "நீண்ட அழுத்து").any { it in cmd } -> {
                val q = extractTarget(cmd.replace("long press","").replace("நீண்ட அழுத்து",""))
                val el = hand?.findBest(q)
                if (el == null) r("$q கிடைக்கவில்லை", "Could not find $q")
                else { hand!!.longPress(el.bounds.centerX().toFloat(), el.bounds.centerY().toFloat())
                       r("நீண்ட அழுத்தினேன்", "Long pressed ${el.label}") }
            }
            listOf("zoom in", "pinch out", "பெரிதாக்கு").any { it in cmd } -> { hand?.pinch(true); r("பெரிதாக்கினேன்", "Zoomed in") }
            listOf("zoom out", "pinch in", "சிறிதாக்கு").any { it in cmd } -> { hand?.pinch(false); r("சிறிதாக்கினேன்", "Zoomed out") }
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
            listOf("google search", "search on google", "web search", "search the web").any { it in cmd } -> {
                val q = cmd.replace("google search","").replace("search on google","")
                    .replace("web search","").replace("search the web","").trim()
                AppLauncher.launchIntent(c, Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))),
                    "Search", null, "தேடுகிறேன்", "Searching", ::r)
            }
            listOf("search", "தேடு").any { it in cmd } -> {
                // In-app search ONLY: tap this app's search icon/field.
                // Never jump to Google for an on-screen task (bug).
                val el = hand?.findBest("search", allowEditable = true, minScore = 55)
                if (el != null) { hand!!.tapElement(el); r("தேடலைத் திறந்தேன்", "Opened search") }
                else r("இந்தச் செயலியில் தேடல் இல்லை", "No search in this app")
            }
            // Game coach result: "result sollu", "naa enna thappu
            // pannen", "mistakes sollu", "analysis sollu".
            listOf("result", "mistake", "analysis", "analyse sollu",
                   "enna thappu", "what did i do wrong", "epdi velanden",
                   "how did i play").any { it in cmd } &&
                listOf("tell", "sollu", "what", "how", "result", "mistake",
                       "analysis").any { it in cmd } -> {
                GameCoach.mindmap().forEach { Prefs.log(c, it) }
                speak(GameCoach.spokenSummary())
            }
            // Watch mode: user plays, Nilara observes. "game paaru",
            // "watch game", "game analyse pannu", "en game paaru".
            (listOf("watch", "analyse", "analyze", "paaru").any { it in cmd } &&
                listOf("game", "chess", "car", "racing", "play").any { it in cmd }) -> {
                if (hand == null) needAccess(::r)
                else {
                    val mode = when {
                        listOf("chess", "checkmate").any { it in cmd } ||
                            hand.foregroundPackage().contains("chess") ||
                            hand.foregroundPackage().contains("checkmate") -> "chess"
                        listOf("car", "racing", "buggy").any { it in cmd } -> "car"
                        listOf("runner", "subway").any { it in cmd } -> "runner"
                        else -> "game"
                    }
                    if (hand.startWatching(mode))
                        r("சரி, நீங்கள் விளையாடுங்கள், நான் பார்க்கிறேன். முடிந்ததும் 'result sollu' கேளுங்கள்",
                          "Ok, you play, I will watch. Ask 'result sollu' after")
                    else r("முதலில் game திறங்கள்", "Open the game first")
                }
            }
            listOf("stop playing", "stop game", "விளையாடுவதை நிறுத்து").any { it in cmd } -> {
                hand?.stopPlaying(); r("விளையாடுவதை நிறுத்தினேன்", "Stopped playing")
            }
            // Play Store is an APP, never game mode ("open Play Store").
            listOf("play store", "பிளே ஸ்டோர்").any { it in cmd } -> openNamedApp(c, cmd, ::r)
            // Reels/social actions BEFORE open/select: "comment section
            // open pannu" must tap the comment icon, not launch an app,
            // and must never fall through to the slow brain/LLM.
            reelAction(cmd) != null -> {
                if (hand == null) needAccess(::r) else reelFlow(c, reelAction(cmd)!!, ::r)
            }
            // "click/tap/select play button" = tap that button on screen,
            // NEVER game-play mode. Same for play video/song/reel.
            isPlayButtonIntent(cmd) -> {
                if (hand == null) needAccess(::r) else tapTarget(c, "play", ::r)
            }
            // Game play BEFORE select/open: "play chess", bare "game",
            // "ladies game" (veladu misheard) play the FOREGROUND game.
            // Never launch our own sample game (reported bug).
            isGamePlayIntent(c, cmd) -> {
                if (hand == null) needAccess(::r) else playFlow(c, cmd, ::r)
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
                else if (nowMs - lastActionAt < 350) speakIn("") // cooldown
                else { lastActionAt = nowMs; hand.scrollDown(); r("அடுத்தது", "Next") }
            }
            listOf("previous", "முந்தைய").any { it in cmd } -> {
                if (hand == null) needAccess(::r)
                else { hand.scrollUp(); r("முந்தையது", "Previous") }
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
            listOf("swipe left", "இடது").any { it in cmd } -> { hand?.swipeLeft(); r("இடது", "Swiped left") }
            listOf("swipe right", "வலது").any { it in cmd } -> { hand?.swipeRight(); r("வலது", "Swiped right") }
            listOf("swipe up").any { it in cmd } -> { hand?.scrollDown(); r("மேலே", "Swiped up") }
            listOf("swipe down").any { it in cmd } -> { hand?.scrollUp(); r("கீழே", "Swiped down") }
            listOf("double tap").any { it in cmd } -> { hand?.doubleTapCenter(); r("இரட்டை அழுத்து", "Double tapped") }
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
            r("புரியவில்லை, திரும்பச் சொல்லுங்கள்", "I didn't understand, please say again")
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
            val el = hand.findBest(extractTarget(cmd).ifBlank { cmd }, minScore = 55)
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
        // 4) NEVER Google search for an on-screen/unknown command
        // (reported bug). Say what IS on screen instead.
        if (hand != null) {
            // Short reply only: reading the whole screen aloud blocked
            // the next command (reported bug). Details go to the log.
            Prefs.log(c, "Fallback no match '$cmd' visible=" +
                hand.analyze().map { it.label }.filter { it.isNotBlank() }.distinct().take(12))
            r("புரியவில்லை, திரும்பச் சொல்லுங்கள்", "I didn't understand, please say again")
        } else needAccess(r)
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

    /**
     * "send image to X on WhatsApp", "send screenshot to X",
     * "whatsapp la X ku image send", "X ku screenshot send",
     * "screenshot take X ku send" -> contact X. Tanglish already
     * normalized (anuppu -> send, eduthu -> take).
     */
    private fun parseSendImage(cmd: String): String? {
        val img = "(?:image|photo|screenshot|picture|screen shot|படம்|போட்டோ)"
        if (!Regex(img).containsMatchIn(cmd)) return null
        if ("send" !in cmd && "அனுப்பு" !in cmd) return null
        val patterns = listOf(
            Regex("""send (?:this |the )?$img to (.+)$"""),
            Regex("""(?:whatsapp|வாட்ஸ்அப்)(?: la| laa|il|in)? (.+?) (?:ku|kku|க்கு) (?:this )?$img"""),
            Regex("""(.+?) (?:ku|kku|க்கு) (?:this )?$img (?:send|அனுப்பு)"""),
            Regex("""$img (?:take )?(?:send )?(.+?) (?:ku|kku|க்கு) (?:send|அனுப்பு)"""),
            Regex("""send (.+?) (?:this )?$img""")
        )
        for (re in patterns) {
            val m = re.find(cmd) ?: continue
            var contact = " " + m.groupValues[1].trim() + " "
            listOf("whatsapp", "வாட்ஸ்அப்", "on", "in", "la", "laa", "ku", "kku",
                   "please", "do", "send", "take", "screenshot", "image",
                   "photo", "this", "the")
                .forEach { contact = contact.replace(" $it ", " ") }
            contact = contact.trim().replace(Regex(" +"), " ")
            if (contact.isNotBlank() && contact.length > 1) return contact
        }
        return null
    }

    /**
     * Screenshot -> WhatsApp person -> Send, verified at each step.
     * Capture happens BEFORE WhatsApp opens, so the image is the screen
     * the user was looking at. Share intent opens WhatsApp's contact
     * picker; we tap the named person, then the Send button, then check
     * the picker/preview is gone.
     */
    private fun sendImageWhatsApp(c: Context, contact: String,
                                  r: (String, String) -> Unit) {
        val hand = AgentAccessibilityService.instance ?: run { needAccess(r); return }
        Prefs.log(c, "Send image to '$contact' on WhatsApp: capturing screen")
        hand.captureScreenshotPng { uri ->
            if (uri == null) {
                r("திரை படம் எடுக்க முடியவில்லை", "Could not capture the screenshot")
                return@captureScreenshotPng
            }
            try {
                c.grantUriPermission("com.whatsapp", uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                setPackage("com.whatsapp")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                c.startActivity(share)
            } catch (e: Exception) {
                Prefs.log(c, "WhatsApp share failed: ${e.message}")
                r("WhatsApp திறக்க முடியவில்லை", "Could not open WhatsApp")
                return@captureScreenshotPng
            }
            // Contact picker: tap the named person (retry while it loads).
            fun tapSend(attempt: Int) {
                val send = hand.findBest("send", minScore = 60)
                    ?: hand.analyze().firstOrNull {
                        it.desc.lowercase().contains("send") && it.clickable }
                if (send != null) {
                    Prefs.log(c, "WhatsApp image send tap '${send.label}' ${send.bounds}")
                    hand.tapElement(send)
                    handler.postDelayed({
                        val stillPreview = hand.analyze().any {
                            it.desc.lowercase().contains("send") && it.clickable }
                        if (stillPreview && attempt < 2) tapSend(attempt + 1)
                        else r("படத்தை $contact-க்கு அனுப்பினேன்",
                               "Image sent to $contact")
                    }, 900)
                } else if (attempt < 5) {
                    handler.postDelayed({ tapSend(attempt + 1) }, 700)
                } else {
                    r("அனுப்பு பொத்தான் கிடைக்கவில்லை",
                      "Send button not found, image is ready in WhatsApp")
                }
            }
            fun tapContact(attempt: Int) {
                if (hand.foregroundPackage() != "com.whatsapp" && attempt < 5) {
                    handler.postDelayed({ tapContact(attempt + 1) }, 700); return
                }
                // Already on the preview/send screen? Go straight to Send.
                val sendReady = hand.analyze().any {
                    it.desc.lowercase().contains("send") && it.clickable }
                val el = contactCandidates(contact)
                    .firstNotNullOfOrNull { hand.findBest(it, minScore = 70) }
                when {
                    el != null -> {
                        Prefs.log(c, "WhatsApp picker tap '${el.label}' for '$contact'")
                        hand.tapElement(el)
                        handler.postDelayed({ tapSend(0) }, 900)
                    }
                    sendReady -> tapSend(0)
                    attempt < 6 -> handler.postDelayed({ tapContact(attempt + 1) }, 700)
                    else -> r("$contact கிடைக்கவில்லை, படம் WhatsApp-இல் தயாராக உள்ளது",
                              "Could not find $contact, image is ready in WhatsApp")
                }
            }
            handler.postDelayed({ tapContact(0) }, 1000)
        }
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
        val before = hand.screenSignature()
        hand.tapByCandidates(contactCandidates(q), maxScrolls = 3) { ok, label ->
            if (ok) {
                // Verify screen changed; retry once fresh if not.
                handler.postDelayed({
                    if (hand.screenSignature() == before) {
                        Prefs.log(c, "Tap '$label' no screen change, retry fresh")
                        val el = hand.findBest(q)
                        if (el != null) hand.tapElement(el)
                    }
                }, 450)
                r("$label திறந்தேன்", "Opened $label"); return@tapByCandidates
            }
            // No search-bar / Google fallback for select commands.
            Prefs.log(c, "Tap target '$q' not found; visible=" +
                hand.analyze().map { it.label }.filter { it.isNotBlank() }.distinct().take(12))
            r("புரியவில்லை, திரும்பச் சொல்லுங்கள்", "I didn't understand, please say again")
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
                            if (ok2) handler.postDelayed({ typeAndSend(c, msg, r) }, 550)
                            else r("$contact கிடைக்கவில்லை", "Could not find $contact")
                        }
                    }, 1200)
                } else {
                    Prefs.log(c, "WhatsApp chat opened: $label")
                    handler.postDelayed({ typeAndSend(c, msg, r) }, 550)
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
        }, 350)
    }

    private fun cameraFlow(c: Context, video: Boolean, r: (String, String) -> Unit) {
        val hand = AgentAccessibilityService.instance ?: run { needAccess(r); return }
        // NEVER the gallery thumbnail: it sits bottom-left and its label
        // contains "video/photo", so fuzzy matching tapped the previously
        // recorded video (reported bug). Excluded by label AND by zone.
        fun isGallery(el: AgentAccessibilityService.Element): Boolean {
            val l = (el.label + " " + el.viewId).lowercase()
            return listOf("thumbnail", "gallery", "recent", "preview",
                "last photo", "last video", "view photo", "view video",
                "open gallery", "media", "சிறுபடம்").any { it in l }
        }
        fun pressShutter(retried: Boolean) {
            val m = hand.resources.displayMetrics
            val w = m.widthPixels; val h = m.heightPixels
            val els = hand.analyze().filter { !isGallery(it) }
            // Record/shutter by description, but only near bottom-centre:
            // the real shutter lives there, the thumbnail never does.
            val shutter = els.filter { el ->
                    val l = (el.label + " " + el.viewId).lowercase()
                    listOf("record", "shutter", "capture", "take photo",
                        "start recording", "பதிவு").any { it in l } &&
                    kotlin.math.abs(el.bounds.centerX() - w / 2) < w * 0.22 &&
                    el.bounds.centerY() > h * 0.6
                }.minByOrNull { kotlin.math.abs(it.bounds.centerX() - w / 2) }
                ?: els.filter { el ->
                    el.clickable &&
                    kotlin.math.abs(el.bounds.centerX() - w / 2) < w * 0.15 &&
                    el.bounds.centerY() in (h * 0.68).toInt()..(h * 0.96).toInt() &&
                    el.bounds.width() in (w * 0.06).toInt()..(w * 0.35).toInt()
                }.minByOrNull { kotlin.math.abs(it.bounds.centerX() - w / 2) }
            if (shutter != null) {
                Prefs.log(c, "Camera shutter tap '${shutter.label}' bounds=${shutter.bounds}")
                hand.tapHold(shutter.bounds.centerX().toFloat(),
                    shutter.bounds.centerY().toFloat())
            } else {
                // Shutter not in the accessibility tree (Samsung canvas):
                // tap exact bottom-centre, where the shutter is. Never
                // bottom-left (gallery thumbnail) or bottom-right (flip).
                Prefs.log(c, "Camera shutter not in tree, tapping bottom-centre")
                hand.tapHold(w / 2f, h * 0.88f)
            }
            handler.postDelayed({
                val fg = hand.foregroundPackage()
                val labels = hand.analyze().map { it.label.lowercase() }
                val inGallery = listOf("gallery", "photos", "album").any { it in fg } ||
                    labels.any { it.contains("delete") && labels.any { s -> s.contains("share") } }
                val recording = labels.any {
                    it.contains("stop") || it.contains("pause") ||
                    Regex("^\\d{1,2}:\\d{2}").containsMatchIn(it) }
                when {
                    inGallery && !retried -> {
                        Prefs.log(c, "Camera landed in gallery fg=$fg, back + retry")
                        hand.goBack()
                        handler.postDelayed({ pressShutter(true) }, 900)
                    }
                    video && recording -> r("வீடியோ பதிவு தொடங்கினேன்", "Recording video")
                    video -> r("பதிவு பொத்தானை அழுத்தினேன்", "Pressed the record button")
                    else -> r("புகைப்படம் எடுத்தேன்", "Photo taken")
                }
            }, 1100)
        }
        fun inCamera() {
            val m = hand.resources.displayMetrics
            // Mode strip: EXACT label only ("VIDEO"/"PHOTO"), lower half,
            // never a thumbnail whose label merely contains the word.
            val want = if (video) listOf("video", "வீடியோ") else listOf("photo", "புகைப்படம்")
            val modeEl = hand.analyze().filter { el ->
                    !isGallery(el) &&
                    el.text.trim().lowercase() in want &&
                    el.bounds.centerY() > m.heightPixels * 0.55
                }.firstOrNull()
            when {
                modeEl == null -> {
                    Prefs.log(c, "Camera exact mode label not found, shutter directly")
                    pressShutter(false)
                }
                modeEl.selected -> {
                    Prefs.log(c, "Camera already in ${modeEl.label} mode")
                    pressShutter(false)
                }
                else -> {
                    Prefs.log(c, "Camera mode tap '${modeEl.label}' bounds=${modeEl.bounds}")
                    hand.tapHold(modeEl.bounds.centerX().toFloat(),
                        modeEl.bounds.centerY().toFloat())
                    handler.postDelayed({ pressShutter(false) }, 800)
                }
            }
        }
        val fg = hand.foregroundPackage()
        if (fg.contains("camera")) inCamera()
        else {
            val cam = installedApps(c).firstOrNull {
                it.second.contains("camera") || norm(it.first) == "camera" }
            if (cam == null) { r("கேமரா கிடைக்கவில்லை", "Camera not found"); return }
            AppLauncher.launchApp(c, cam.first, cam.second) { ta, en ->
                if (en.startsWith("Opened") || ta.contains("திறந்தேன்"))
                    handler.postDelayed({ inCamera() }, 900)
                else r(ta, en)
            }
        }
    }

    // ---------- Quick settings / shade / system ----------
    private fun tileTarget(cmd: String): String? {
        val tiles = listOf("wifi","wi-fi","bluetooth","airplane","aeroplane",
            "hotspot","mobile data","do not disturb","dnd","rotation",
            "auto rotate","flashlight","வைஃபை","புளூடூத்","விமான")
        return tiles.firstOrNull { it in cmd }
    }
    private fun tileQuery(tile: String): String = when (tile) {
        "wifi","wi-fi","வைஃபை" -> "wifi"
        "புளூடூத்" -> "bluetooth"
        "விமான" -> "airplane"
        "dnd" -> "do not disturb"
        "auto rotate" -> "rotation"
        else -> tile
    }
    private fun wantOn(cmd: String): Boolean? = when {
        listOf("off","disable","turn off","அணை","ஆஃப்").any { it in cmd } -> false
        listOf("on","enable","turn on","இயக்கு","ஆன்","போடு").any { it in cmd } -> true
        else -> null // toggle
    }
    private fun quickTileFlow(c: Context, cmd: String, r: (String, String) -> Unit) {
        val hand = AgentAccessibilityService.instance ?: run { needAccess(r); return }
        val tile = tileQuery(tileTarget(cmd) ?: return)
        val want = wantOn(cmd)
        Prefs.log(c, "Quick tile '$tile' want=$want")
        hand.openQuickSettings()
        handler.postDelayed({
            fun attempt(n: Int) {
                val el = hand.findBest(tile, minScore = 50)
                    ?: hand.analyze().firstOrNull {
                        hand.expandSynonyms(tile).any { q ->
                            hand.matchScore(it.label, q) >= 50 } }
                if (el == null) {
                    if (n < 1) { hand.openQuickSettings()
                        handler.postDelayed({ attempt(n + 1) }, 700); return }
                    // Fallback: system settings panel for wifi etc.
                    Prefs.log(c, "Tile '$tile' not in shade, settings panel fallback")
                    val intent = when (tile) {
                        "wifi" -> Intent(Settings.Panel.ACTION_WIFI)
                        "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                        "mobile data" -> Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
                        "hotspot" -> Intent(Settings.ACTION_WIRELESS_SETTINGS)
                        else -> Intent(Settings.ACTION_SETTINGS)
                    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    AppLauncher.launchIntent(c, intent, tile, null,
                        "$tile அமைப்பைத் திறந்தேன்", "Opened $tile settings", r)
                    // Tap the switch in the panel once it shows.
                    handler.postDelayed({
                        val sw = hand.analyze().firstOrNull { it.checkable }
                            ?: hand.findBest(tile, minScore = 50)
                        if (sw != null && (want == null || sw.checked != want)) {
                            hand.tapElement(sw)
                            Prefs.log(c, "Panel switch tap '${sw.label}' checked=${sw.checked}")
                        }
                    }, 900)
                    return
                }
                Prefs.log(c, "Tile found '${el.label}' checked=${el.checked} bounds=${el.bounds}")
                if (want != null && el.checkable && el.checked == want) {
                    hand.dismissShade()
                    r("$tile ஏற்கனவே ${if (want) "இயங்குகிறது" else "அணைந்துள்ளது"}",
                      "$tile is already ${if (want) "on" else "off"}")
                    return
                }
                hand.tapElement(el)
                handler.postDelayed({
                    val after = hand.findBest(tile, minScore = 50)
                    Prefs.log(c, "Tile after tap checked=${after?.checked} label='${after?.label}'")
                    hand.dismissShade()
                    r("$tile ${if (want == false) "அணைத்தேன்" else "இயக்கினேன்"}",
                      "$tile ${if (want == false) "turned off" else "turned on"}")
                }, 650)
            }
            attempt(0)
        }, 650)
    }
    private fun notificationFlow(c: Context, cmd: String, r: (String, String) -> Unit) {
        val hand = AgentAccessibilityService.instance ?: run { needAccess(r); return }
        hand.openNotifications()
        handler.postDelayed({
            val els = hand.analyze().filter { it.label.isNotBlank() }
            Prefs.log(c, "Shade elements=" + els.map { it.label }.distinct().take(15))
            val wantTap = listOf("tap","open","view","click","பார்","திற","அழுத்து")
                .any { it in cmd }
            if (!wantTap) { r("அறிவிப்புகளைத் திறந்தேன்", "Opened notifications"); return@postDelayed }
            // Target after tap/open/view, else first real notification row.
            var q = cmd
            listOf("notification","notifications","tap","open","view","click",
                   "அறிவிப்பு","பார்","திற").forEach { q = q.replace(it, " ") }
            q = q.trim()
            val skip = listOf("clear all","manage","silent","no notifications",
                "android system","settings")
            val row = (if (q.length > 2) hand.findBest(q, minScore = 45) else null)
                ?: els.filter { el ->
                    el.clickable && el.label.length > 3 &&
                    skip.none { it in el.label.lowercase() } &&
                    el.bounds.top > hand.resources.displayMetrics.heightPixels * 0.12
                }.sortedBy { it.bounds.top }.firstOrNull()
            if (row == null) r("அறிவிப்பு இல்லை", "No notification to open")
            else { Prefs.log(c, "Notification tap '${row.label}' bounds=${row.bounds}")
                   hand.tapElement(row); r("அறிவிப்பைத் திறந்தேன்", "Opened notification") }
        }, 650)
    }
    private fun volumeFlow(c: Context, dir: Int, r: (String, String) -> Unit) {
        val am = c.getSystemService(AudioManager::class.java)
        when (dir) {
            1 -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            -1 -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            else -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
        }
        r("சத்தம் மாற்றினேன்", "Volume changed")
    }
    private fun brightnessFlow(c: Context, cmd: String, r: (String, String) -> Unit) {
        val up = listOf("up","increase","more","அதிகம்","கூட்டு").any { it in cmd }
        if (Settings.System.canWrite(c)) {
            try {
                val cur = Settings.System.getInt(c.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS, 128)
                val next = (cur + if (up) 60 else -60).coerceIn(10, 255)
                Settings.System.putInt(c.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                Settings.System.putInt(c.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS, next)
                r("பிரகாசம் மாற்றினேன்", "Brightness changed"); return
            } catch (e: Exception) { Prefs.log(c, "Brightness fail $e") }
        }
        // No write-settings permission: quick-settings slider swipe.
        val hand = AgentAccessibilityService.instance ?: run { needAccess(r); return }
        hand.openQuickSettings()
        handler.postDelayed({
            val slider = hand.analyze().firstOrNull {
                it.className.contains("SeekBar") || it.desc.lowercase().contains("brightness") }
            if (slider != null) {
                val y = slider.bounds.centerY().toFloat()
                val x1 = slider.bounds.left + slider.bounds.width() * 0.3f
                val x2 = slider.bounds.left + slider.bounds.width() * 0.85f
                if (up) hand.swipe(x1, y, x2, y, 300) else hand.swipe(x2, y, x1, y, 300)
                handler.postDelayed({ hand.dismissShade() }, 500)
                r("பிரகாசம் மாற்றினேன்", "Brightness changed")
            } else r("பிரகாசம் மாற்ற முடியவில்லை", "Could not change brightness")
        }, 650)
    }


    // ---------- Intent helpers: "play" is overloaded ----------
    /** Game-play ONLY: bare play/veladu, or play + game/chess/car/... */
    private fun isGamePlayIntent(c: Context, cmd: String): Boolean {
        if (listOf("play store","பிளே ஸ்டோர்").any { it in cmd }) return false
        if (isPlayButtonIntent(cmd)) return false
        val words = norm(cmd).split(" ").filter { it.isNotBlank() }
        if (words.isEmpty()) return false
        if (words.all { it in setOf("play","veladu","vilayadu","விளையாடு","pannu","panu","do","please") })
            return true
        // Bare "game" / "game play" / "விளையாட்டு": play what is on
        // screen, NEVER open the sample jump game (reported bug).
        if (words.all { it in setOf("game","play","open","விளையாட்டு","விளையாடு",
                "pannu","panu","do","please","chess","சதுரங்கம்") } &&
            (words.any { it in setOf("game","விளையாட்டு") } ||
             (words.any { it in setOf("chess","சதுரங்கம்") } && "open" !in words)))
            return true
        val gameWords = listOf("game","chess","car","racing","race","buggy",
            "runner","subway","temple","asphalt","drift","விளையாட்டு","சதுரங்கம்","கார்")
        return (listOf("play","விளையாடு","veladu","vilayadu").any { it in cmd } &&
            gameWords.any { it in cmd }) ||
            // named installed game: "play beach buggy" / "play minecraft"
            (cmd.startsWith("play ") && installedApps(c).any {
                it.second != "com.android.vending" &&
                scoreApp(it.first, cmd.removePrefix("play ")) >= 70 })
    }
    /** Tap the on-screen play button / play media, not game mode. */
    private fun isPlayButtonIntent(cmd: String): Boolean {
        if ("play" !in cmd && "பிளே" !in cmd) return false
        if (listOf("play store","பிளே ஸ்டோர்").any { it in cmd }) return false
        return listOf("button","tap","click","select","press","பொத்தான்","அழுத்து",
            "video","song","music","reel","movie","pause").any { it in cmd }
    }
    private fun reelAction(cmd: String): String? = when {
        listOf("comment","கமெண்ட்","கருத்து").any { it in cmd } -> "comment"
        listOf("repost","ரீபோஸ்ட்").any { it in cmd } -> "repost"
        listOf("save","bookmark","சேமி").any { it in cmd } &&
            listOf("contact","number","file").none { it in cmd } -> "save"
        listOf("share","பகிர்").any { it in cmd } -> "share"
        listOf("like","heart","லைக்").any { it in cmd } -> "like"
        else -> null
    }
    /** Instagram/Reels right-rail actions by icon, position fallback. */
    private fun reelFlow(c: Context, action: String, r: (String, String) -> Unit) {
        val hand = AgentAccessibilityService.instance ?: run { needAccess(r); return }
        val ok = hand.reelAction(action)
        Prefs.log(c, "Reel action=$action ok=$ok pkg=${hand.foregroundPackage()}")
        if (!ok) { r("புரியவில்லை, திரும்பச் சொல்லுங்கள்", "I didn't understand, please say again"); return }
        when (action) {
            "like" -> r("லைக் செய்தேன்", "Liked")
            "comment" -> r("கருத்துகளைத் திறந்தேன்", "Opened comments")
            "save" -> r("சேமித்தேன்", "Saved")
            "repost" -> r("ரீபோஸ்ட் செய்தேன்", "Reposted")
            else -> r("பகிர்வைத் திறந்தேன்", "Opened share")
        }
    }

    // ---------- Game play (gated) ----------
    private fun playFlow(c: Context, cmd: String, r: (String, String) -> Unit) {
        val hand = AgentAccessibilityService.instance ?: run { needAccess(r); return }
        // Mode from the words, else from the game actually on screen:
        // "play" alone inside chess must move chess pieces, not swipe.
        val fgInfo = (hand.foregroundPackage() + " " +
            (installedApps(c).firstOrNull { it.second == hand.foregroundPackage() }?.first ?: ""))
            .lowercase()
        val mode = when {
            listOf("chess","checkmate","lichess","சதுரங்கம்").any { it in cmd || it in fgInfo } -> "chess"
            listOf("car","racing","race","buggy","asphalt","drift","கார்").any { it in cmd || it in fgInfo } -> "car"
            listOf("runner","subway","temple","surfer").any { it in cmd || it in fgInfo } -> "runner"
            else -> "game"
        }
        // Named game app in the command? Open it first, then play.
        // Generic words only ("game", "play chess") must play the
        // FOREGROUND game, never launch some other app (bug: our own
        // sample game opened over Chess). Own package is already
        // excluded from installedApps.
        val namedQuery = norm(cmd).split(" ").filter { it !in setOf(
            "play","game","chess","checkmate","result","mistake","analyse","analyze","watch","car","racing","race","runner",
            "விளையாடு","விளையாட்டு","சதுரங்கம்","pannu","panu","do","please","open") }
            .joinToString(" ")
        val named = if (namedQuery.isBlank()) null else installedApps(c)
            .filter { it.second != "com.android.vending" && it.second != c.packageName }
            .map { it to scoreApp(it.first, namedQuery) }
            .filter { it.second >= 70 }.maxByOrNull { it.second }?.first
        fun startIfGame() {
            if (hand.foregroundIsGame()) {
                // startPlaying performs the FIRST move immediately;
                // speak only after a gesture actually went out.
                if (hand.startPlaying(mode)) r("விளையாடுகிறேன்", "Playing")
                else r("புரியவில்லை, திரும்பச் சொல்லுங்கள்", "I didn't understand, please say again")
            } else {
                // NEVER random scroll when no game is open (bug).
                Prefs.log(c, "Play refused: no game fg=${hand.foregroundPackage()}")
                r("விளையாட்டு திறக்கவில்லை. எந்த விளையாட்டு என்று சொல்லுங்கள்",
                  "No game is open. Tell me which game to play")
            }
        }
        if (named != null && named.second != hand.foregroundPackage()) {
            if (!Prefs.canAccess(c, named.second)) {
                r("${named.first} தடுக்கப்பட்டுள்ளது", "${named.first} is blocked"); return
            }
            AppLauncher.launchApp(c, named.first, named.second) { ta, en ->
                if (en.startsWith("Opened") || ta.contains("திறந்தேன்"))
                    handler.postDelayed({ startIfGame() }, 900)
                else r(ta, en)
            }
        } else startIfGame()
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
