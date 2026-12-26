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

        fun nextGoal() {
            goalIndex++
            if (goalIndex >= goals.size) {
                done("முடிந்தது", "Done")
            } else handler.postDelayed({ plan(0) }, 700)
        }

        fun plan(step: Int) {
            if (step >= MAX_STEPS) { nextGoal(); return }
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

            // --- Question: answer from the screen itself ---
            if (questionWords.any { g.startsWith(it) || " $it " in " $g " }) {
                val summary = hand.screenSummary(appLabel)
                Prefs.log(c, "Brain decision: answer from screen")
                speak(if (c.tamil) "திரையில்: $summary" else "On screen: $summary")
                return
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
                return
            }

            // --- Type goal ---
            if (g.startsWith("type ") || g.startsWith("write ") ||
                g.startsWith("எழுது")) {
                val text = goal.substringAfter(" ", "").trim()
                val field = hand.findEditable(listOf("message", "search", "type", "text"))
                if (field != null && text.isNotBlank()) {
                    Prefs.log(c, "Brain decision: type into '${field.label}'")
                    hand.setTextOn(field, text); stepsDone++
                    handler.postDelayed({ nextGoal() }, 600)
                    return
                }
            }

            val target = targetOf(goal)

            // --- Target visible on screen? Tap it. ---
            if (target.isNotBlank()) {
                val el = hand.findBest(target)
                if (el != null) {
                    Prefs.log(c, "Brain decision: tap visible '${el.label}' " +
                        "score=${hand.matchScore(el.label, target)}")
                    hand.tapElement(el); stepsDone++
                    handler.postDelayed({ nextGoal() }, 1000)
                    return
                }
            }

            // --- Target is an app that is not open? Open it, re-plan. ---
            val app = CommandEngine.installedApps(c)
                .map { it to hand.matchScore(it.first, target) }
                .filter { it.second >= 70 }
                .maxByOrNull { it.second }?.first
            if (app != null && app.second != pkg) {
                if (!Prefs.canAccess(c, app.second)) {
                    done("${app.first} தடுக்கப்பட்டுள்ளது", "${app.first} is blocked")
                    return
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
                        }, 700)
                    } else speak(if (c.tamil) ta else en)
                }
                return
            }

            // --- Target may be below the fold: scroll-search. ---
            if (target.isNotBlank() && step < 3) {
                Prefs.log(c, "Brain decision: scroll-search for '$target'")
                hand.tapByCandidates(listOf(target), maxScrolls = 4) { ok, label ->
                    if (ok) {
                        Prefs.log(c, "Brain found '$label' after scrolling")
                        stepsDone++
                        handler.postDelayed({ nextGoal() }, 1000)
                    } else if (stepsDone == 0 && goalIndex == 0) {
                        Prefs.log(c, "Brain could not plan, local fallback")
                        fallback()
                    } else {
                        done("$target கிடைக்கவில்லை", "Could not find $target")
                    }
                }
                return
            }

            // --- Nothing decided: local engine (only if untouched) ---
            if (stepsDone == 0 && goalIndex == 0) fallback()
            else nextGoal()
        }
        plan(0)
    }
}
