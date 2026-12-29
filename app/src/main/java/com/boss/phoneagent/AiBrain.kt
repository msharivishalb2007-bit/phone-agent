package com.boss.phoneagent

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.boss.phoneagent.Prefs.tamil

/**
 * On-device AI brain. NO cloud, NO API key, nothing leaves the phone.
 *
 * It is not a list of pre-fitted commands. For every request it:
 *  1. OBSERVES the current screen (full accessibility element list),
 *  2. REASONS about the goal: what is being asked, what is the target,
 *     is the target visible / in another app / below the fold,
 *  3. PLANS the next step, acts, then re-observes the new screen and
 *     re-plans, until the goal is done (max [MAX_STEPS] steps).
 * Compound commands ("open WhatsApp then go into Personal Notes and
 * send hi") are split into sub-goals executed in order, each time
 * looking at the real screen again.
 *
 * Hardware-light by design: element analysis + scoring only, no model
 * download, no network. If Android AICore / Gemini Nano is present on
 * the device (ML Kit GenAI classes), it is detected for future use;
 * the local planner below is the always-available brain.
 */
object AiBrain {
    private const val MAX_STEPS = 8
    private val handler = Handler(Looper.getMainLooper())

    fun available(): Boolean = AgentAccessibilityService.instance != null

    /** True if on-device Gemini Nano (ML Kit GenAI) classes exist. */
    fun nanoAvailable(): Boolean = try {
        Class.forName("com.google.mlkit.genai.prompt.Generation"); true
    } catch (_: Throwable) { false }

    private val splitWords = listOf(
        " and then ", " then ", " after that ", " aprom ", " அப்புறம் ",
        " apram ", " and ")
    private val questionWords = listOf(
        "what", "who", "where", "how many", "which", "enna", "yaar",
        "என்ன", "யார்", "எங்கே", "எத்தனை")
    private val filler = listOf(
        "please", "pannu", "panu", "seyyu", "the", "a", "an", "to", "in",
        "on", "into", "go", "open", "tap", "click", "select", "enter",
        "press", "option", "button", "chat", "contact", "app",
        "திற", "அழுத்து", "தேர்ந்தெடு", "உள்ளே", "போ", "பண்ணு", "செய்")

    /**
     * Self-test: analyze the current screen and log reasoning
     * decisions for common targets, so failures are diagnosable from
     * Tasks -> Command history. Returns a short summary to show/speak.
     */
    fun selfTest(c: Context): String {
        val hand = AgentAccessibilityService.instance
        if (hand == null) {
            Prefs.log(c, "Brain self-test: accessibility OFF")
            return if (c.tamil) "அணுகல் அமைப்பு இயங்கவில்லை"
                   else "Accessibility is off"
        }
        val elements = hand.analyze()
        val pkg = hand.foregroundPackage()
        val m = hand.resources.displayMetrics
        Prefs.log(c, "Brain self-test start: app=$pkg elements=${elements.size} " +
            "nano=${nanoAvailable()} screen=${m.widthPixels}x${m.heightPixels}")
        Prefs.log(c, "Brain self-test visible=" + elements.map { it.label }
            .filter { it.isNotBlank() }.distinct().take(15))
        val probes = listOf("reels", "home", "search", "profile", "like",
            "comment", "share", "send", "video", "photo", "chats", "calls",
            "shorts", "subscriptions", "personal notes")
        var found = 0
        for (q in probes) {
            val el = hand.findBest(q)
            if (el != null) found++
            Prefs.log(c, "Brain self-test '$q' -> " +
                (el?.let { "'${it.label}' bounds=${it.bounds}" } ?: "not found"))
        }
        val summary = if (c.tamil)
            "சுய சோதனை முடிந்தது: ${elements.size} உறுப்புகள், $found/${probes.size} இலக்குகள் கிடைத்தன. விவரம் வரலாற்றில் உள்ளது"
        else
            "Self-test done: ${elements.size} elements, $found/${probes.size} targets found. Details in history"
        Prefs.log(c, "Brain self-test end: $summary")
        return summary
    }

    private fun norm(x: String) =
        x.lowercase().replace(Regex("[^\\p{L}\\p{N} ]+"), " ")
            .replace(Regex(" +"), " ").trim()

    private fun targetOf(goal: String): String {
        var g = " ${norm(goal)} "
        filler.forEach { g = g.replace(" $it ", " ") }
        return g.trim()
    }

    fun execute(c: Context, command: String, speak: (String) -> Unit,
                fallback: () -> Unit) {
        val hand = AgentAccessibilityService.instance
        if (hand == null) { fallback(); return }
        // LLM is SLOW on phone: only for complex/unknown goals.
        // Known/simple commands use the fast local planner below.
        val known = Regex("(?i)torch|alarm|battery|wifi|bluetooth|volume|brightness|camera|photo|video|record|call|emergency|play|game|notification|copy|paste|translate|open|launch|send|message|type|write|go to|go into|select|tap|click|search|scroll|next|like|comment|repost|save|share|back|home|what is on|டார்ச்|அலாரம்|கேமரா|திற|அனுப்பு")
        val complex = Regex("(?i)figure out|do it yourself|manage|somehow|book|order|find me|plan|எப்படியாவது").containsMatchIn(command) ||
            (!known.containsMatchIn(command) && command.trim().split(Regex("\\s+")).size >= 5)
        if (complex && LocalLlm.modelFile(c).exists()) {
            Prefs.log(c, "Brain decision: complex goal -> local LLM")
            LocalLlm.run(c, command, speak, fallback); return
        }
        // Split compound command into sub-goals.
        var goals = listOf(command)
        for (w in splitWords) {
            goals = goals.flatMap { g ->
                if (g.lowercase().contains(w)) g.split(Regex("(?i)" + Regex.escape(w)))
                else listOf(g)
            }
        }
        goals = goals.map { it.trim() }.filter { it.length > 1 }
        if (goals.isEmpty()) goals = listOf(command)
        Prefs.log(c, "Brain goals=$goals nano=${nanoAvailable()}")
        var stepsDone = 0
        var goalIndex = 0

        fun done(msgTa: String, msgEn: String) =
            speak(if (c.tamil) msgTa else msgEn)

        lateinit var plan: (Int) -> Unit
        fun nextGoal() {
            goalIndex++
            if (goalIndex >= goals.size) {
                done("முடிந்தது", "Done")
            } else handler.postDelayed({ plan(0) }, 150)
        }

        plan = plan@{ step ->
            if (step >= MAX_STEPS) { nextGoal(); return@plan }
            val goal = goals[goalIndex]
            val g = norm(goal)
            val elements = hand.analyze()
            val pkg = hand.foregroundPackage()
            val appLabel = CommandEngine.installedApps(c)
                .firstOrNull { it.second == pkg }?.first ?: pkg
            val visible = elements.map { it.label }.filter { it.isNotBlank() }
                .distinct().take(8)
            Prefs.log(c, "Brain observe goal='$goal' app=$appLabel " +
                "elements=${elements.size} visible=$visible")

            // Goals the local engine does best (hardware, camera modes,
            // copy/paste, alarms...): hand over immediately, logged.
            val localOnly = listOf("torch", "alarm", "battery", "copy", "paste",
                "translate", "record", "photo", "camera", "video", "call",
                "emergency", "notification", "play", "game", "wifi", "bluetooth", "volume", "brightness", "select", "tap", "டார்ச்", "அலாரம்",
                "கேமரா", "வீடியோ", "புகைப்படம்")
            if (stepsDone == 0 && goalIndex == 0 &&
                localOnly.any { it in g }) {
                Prefs.log(c, "Brain decision: local engine for '$goal'")
                fallback(); return@plan
            }
            if (g == "back" || g == "go back") { hand.goBack(); nextGoal(); return@plan }
            if (g == "home" || g == "go home") { hand.goHome(); nextGoal(); return@plan }

            // --- Question: answer from the screen itself ---
            if (listOf("what is on screen","whats on screen","screen la enna",
                    "திரையில் என்ன","read screen").any { it in g }) {
                val summary = hand.screenSummary(appLabel)
                Prefs.log(c, "Brain decision: answer from screen")
                speak(if (c.tamil) "திரையில்: $summary" else "On screen: $summary")
                return@plan
            }

            // --- Send/message goal: contact + text ---
            val sendMatch = Regex("""send (.+?) (?:message )?to (.+)""").find(g)
            if (sendMatch != null) {
                val msg = sendMatch.groupValues[1].trim()
                val contact = sendMatch.groupValues[2].trim()
                Prefs.log(c, "Brain decision: message '$msg' to '$contact'")
                CommandEngine.whatsappSendPublic(c, contact, msg) { ta, en ->
                    speak(if (c.tamil) ta else en)
                }
                return@plan
            }

            // --- Type goal ---
            if (g.startsWith("type ") || g.startsWith("write ") ||
                g.startsWith("எழுது")) {
                val text = goal.substringAfter(" ", "").trim()
                val field = hand.findEditable(listOf("message", "search", "type", "text"))
                if (field != null && text.isNotBlank()) {
                    Prefs.log(c, "Brain decision: type into '${field.label}'")
                    hand.setTextOn(field, text); stepsDone++
                    handler.postDelayed({ nextGoal() }, 300)
                    return@plan
                }
            }

            val target = targetOf(goal)
            Prefs.log(c, "Brain target='$target' from goal='$goal'")

            // --- Chat/contact goal outside WhatsApp: open WhatsApp first ---
            val chatLike = listOf("personal", "notes", "chat", "contact",
                "message", "whatsapp").any { it in g }
            if (chatLike && pkg != "com.whatsapp" &&
                listOf("whatsapp", "personal", "notes").any { it in g } &&
                !g.startsWith("open whatsapp") || (chatLike && pkg != "com.whatsapp" &&
                "personal" in g)) {
                Prefs.log(c, "Brain decision: chat goal, opening WhatsApp first")
                stepsDone++
                AppLauncher.launchApp(c, "WhatsApp", "com.whatsapp") { ta, en ->
                    if (en.startsWith("Opened") || ta.contains("திறந்தேன்"))
                        handler.postDelayed({ plan(step + 1) }, 200)
                    else speak(if (c.tamil) ta else en)
                }
                return@plan
            }

            // --- Explicit "open <app>": launch app, don't tap a row
            //     that merely mentions the app name. ---
            if (listOf("open", "launch", "திற", "ஓபன்").any { g.startsWith(it) }) {
                val app = CommandEngine.installedApps(c).firstOrNull {
                    norm(it.first).isNotBlank() && norm(it.first) in g }
                if (app != null && app.second != pkg) {
                    if (!Prefs.canAccess(c, app.second)) {
                        done("${app.first} தடுக்கப்பட்டுள்ளது", "${app.first} is blocked")
                        return@plan
                    }
                    Prefs.log(c, "Brain decision: launch app ${app.first}")
                    stepsDone++
                    AppLauncher.launchApp(c, app.first, app.second) { ta, en ->
                        if (en.startsWith("Opened") || ta.contains("திறந்தேன்")) {
                            val rest = norm(goal).replace(norm(app.first), "")
                                .replace("open", "").replace("launch", "").trim()
                            handler.postDelayed({
                                if (rest.length > 2) {
                                    goals = goals.toMutableList().also {
                                        it[goalIndex] = rest }
                                    plan(step + 1)
                                } else nextGoal()
                            }, 350)
                        } else speak(if (c.tamil) ta else en)
                    }
                    return@plan
                }
            }

            // --- Target visible on screen? Tap it. ---
            if (target.isNotBlank()) {
                val el = hand.findBest(target)
                if (el != null) {
                    Prefs.log(c, "Brain decision: tap visible '${el.label}' " +
                        "score=${hand.matchScore(el.label, target)}")
                    hand.tapElement(el); stepsDone++
                    handler.postDelayed({ nextGoal() }, 250)
                    return@plan
                }
            }

            // --- Target is an app that is not open? Open it, re-plan. ---
            val app = CommandEngine.installedApps(c)
                .map { it to hand.matchScore(it.first, target) }
                .filter { it.second >= 55 }
                .maxByOrNull { it.second }?.first
            if (app != null && app.second != pkg) {
                if (!Prefs.canAccess(c, app.second)) {
                    done("${app.first} தடுக்கப்பட்டுள்ளது", "${app.first} is blocked")
                    return@plan
                }
                Prefs.log(c, "Brain decision: open app ${app.first}, then re-plan")
                stepsDone++
                AppLauncher.launchApp(c, app.first, app.second) { ta, en ->
                    if (en.startsWith("Opened") || ta.contains("திறந்தேன்")) {
                        // Same goal again on the new screen if there was
                        // more than just the app name, else next goal.
                        handler.postDelayed({
                            if (norm(target) == norm(app.first)) nextGoal()
                            else plan(step + 1)
                        }, 350)
                    } else speak(if (c.tamil) ta else en)
                }
                return@plan
            }

            // --- Target may be below the fold: scroll-search. ---
            if (target.isNotBlank() && step < 3) {
                Prefs.log(c, "Brain decision: scroll-search for '$target'")
                hand.tapByCandidates(listOf(target), maxScrolls = 4) { ok, label ->
                    if (ok) {
                        Prefs.log(c, "Brain found '$label' after scrolling")
                        stepsDone++
                        handler.postDelayed({ nextGoal() }, 250)
                    } else if (stepsDone == 0 && goalIndex == 0) {
                        Prefs.log(c, "Brain could not plan, local fallback")
                        fallback()
                    } else {
                        done("$target கிடைக்கவில்லை", "Could not find $target")
                    }
                }
                return@plan
            }

            // --- Nothing decided: local engine (only if untouched) ---
            if (stepsDone == 0 && goalIndex == 0) fallback()
            else nextGoal()
        }
        plan(0)
    }
}
