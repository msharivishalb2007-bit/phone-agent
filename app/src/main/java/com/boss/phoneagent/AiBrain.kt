package com.boss.phoneagent

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.boss.phoneagent.Prefs.geminiKey
import com.boss.phoneagent.Prefs.tamil
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Real AI brain (optional, user's own free Gemini API key).
 *
 * Not pre-fitted commands: for each command we send the CURRENT screen
 * element list (text / description / bounds / clickable - no
 * screenshots) plus the user's words to Gemini, get ONE next action
 * as strict JSON, execute it, then RE-ANALYZE the new screen and ask
 * again, up to [MAX_STEPS] steps. That is analyze -> act -> analyze,
 * like a human looking at the phone each time.
 *
 * The key is stored only in this app's private preferences, sent only
 * to Google's Gemini API, and never logged. No key / any error before
 * acting -> the local CommandEngine fallback runs instead.
 */
object AiBrain {
    private const val MAX_STEPS = 6
    private const val MODEL = "gemini-2.0-flash"
    private val handler = Handler(Looper.getMainLooper())

    fun hasKey(c: Context): Boolean = c.geminiKey.isNotBlank()

    /** Test the key with a tiny request. Callback on main thread. */
    fun testKey(c: Context, key: String, done: (Boolean, String) -> Unit) {
        Thread {
            val (ok, msg) = try {
                val text = callGemini(key, "Reply with exactly: OK")
                if (text.contains("OK", true)) true to "OK"
                else false to text.take(120)
            } catch (e: Exception) {
                false to (e.message ?: "error").take(160)
            }
            handler.post { done(ok, msg) }
        }.start()
    }

    private fun callGemini(key: String, prompt: String): String {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/" +
            "$MODEL:generateContent")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 30000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", key) // header, never in URL/logs
        }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject()
                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject()
                .put("temperature", 0.2)
                .put("responseMimeType", "application/json"))
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val raw = stream?.bufferedReader()?.readText() ?: ""
        if (code !in 200..299) {
            // Do not include the key or full body (may echo request data).
            throw Exception("Gemini HTTP $code")
        }
        val json = JSONObject(raw)
        return json.getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts")
            .getJSONObject(0).getString("text")
    }

    private fun screenPrompt(c: Context, command: String, history: List<String>,
                             elements: List<AgentAccessibilityService.Element>,
                             appLabel: String, pkg: String): String {
        val sb = StringBuilder()
        sb.appendLine("You are the brain of a phone agent. Look at the current screen elements and decide the SINGLE next action to fulfil the user's command. You will see the new screen after each action.")
        sb.appendLine("Reply with ONLY strict JSON, no markdown:")
        sb.appendLine("""{"action":"tap|type|scroll_down|scroll_up|open_app|back|home|speak|done","index":0,"text":"","app":"","say":""}""")
        sb.appendLine("Rules:")
        sb.appendLine("- tap: index of element to tap. Prefer tapping a visible item over using a search box.")
        sb.appendLine("- type: index of editable element + text to type into it.")
        sb.appendLine("- open_app: app name to open (only if the needed app is not already open).")
        sb.appendLine("- speak: answer a question using only what is on screen; put the answer in say.")
        sb.appendLine("- done: command finished; put a short confirmation in say.")
        sb.appendLine("- Never invent elements. If the target is not visible, scroll_down to look for it.")
        sb.appendLine("- say must be in ${if (c.tamil) "Tamil" else "English"}, short and friendly.")
        sb.appendLine()
        sb.appendLine("User command: $command")
        sb.appendLine("Current app: $appLabel ($pkg)")
        if (history.isNotEmpty()) sb.appendLine("Actions already done: ${history.joinToString("; ")}")
        sb.appendLine("Screen elements:")
        elements.forEachIndexed { i, el ->
            sb.appendLine("[$i] text=\"${el.text.take(80)}\" desc=\"${el.desc.take(80)}\" " +
                "clickable=${el.clickable} editable=${el.editable} " +
                "bounds=[${el.bounds.left},${el.bounds.top},${el.bounds.right},${el.bounds.bottom}]")
        }
        return sb.toString()
    }

    /**
     * Run [command] through Gemini step-by-step. [speak] speaks the
     * final answer. [fallback] runs the local engine if the brain
     * cannot act at all (no key, network/API error before any step).
     */
    fun execute(c: Context, command: String, speak: (String) -> Unit,
                fallback: () -> Unit) {
        val key = c.geminiKey
        val hand = AgentAccessibilityService.instance
        if (key.isBlank() || hand == null) { fallback(); return }
        val history = mutableListOf<String>()
        var stepsDone = 0

        fun fail(reason: String) {
            Prefs.log(c, "AI brain failed ($reason) after $stepsDone steps")
            if (stepsDone == 0) fallback()
            else speak(if (c.tamil) "முழுவதும் முடிக்க முடியவில்லை"
                       else "I could not finish that")
        }

        fun step(n: Int) {
            if (n >= MAX_STEPS) {
                speak(if (c.tamil) "முயற்சித்தேன், முடிந்த அளவு செய்தேன்"
                      else "I did as much as I could")
                return
            }
            val elements = hand.analyze()
                .filter { it.label.isNotBlank() || it.clickable || it.editable }
                .take(80)
            val pkg = hand.foregroundPackage()
            val appLabel = CommandEngine.installedApps(c)
                .firstOrNull { it.second == pkg }?.first ?: pkg
            val prompt = screenPrompt(c, command, history, elements, appLabel, pkg)
            Thread {
                val reply = try { callGemini(key, prompt) }
                            catch (e: Exception) {
                                handler.post { fail(e.message ?: "network") }
                                return@Thread
                            }
                handler.post {
                    val json = try {
                        JSONObject(reply.substring(reply.indexOf('{'),
                            reply.lastIndexOf('}') + 1))
                    } catch (_: Exception) { fail("bad json"); return@post }
                    val action = json.optString("action")
                    val index = json.optInt("index", -1)
                    val text = json.optString("text")
                    val app = json.optString("app")
                    val say = json.optString("say")
                    Prefs.log(c, "AI step ${n + 1}: $action idx=$index " +
                        "label=${elements.getOrNull(index)?.label ?: ""} app=$app")
                    when (action) {
                        "tap" -> {
                            val el = elements.getOrNull(index)
                            if (el == null) { fail("bad index"); return@post }
                            hand.tapElement(el)
                            history += "tapped '${el.label}'"; stepsDone++
                            handler.postDelayed({ step(n + 1) }, 1100)
                        }
                        "type" -> {
                            val el = elements.getOrNull(index)?.takeIf { it.editable }
                                ?: hand.findEditable(listOf("message", "search", "type"))
                            if (el == null) { fail("no editable"); return@post }
                            hand.setTextOn(el, text)
                            history += "typed '$text'"; stepsDone++
                            handler.postDelayed({ step(n + 1) }, 900)
                        }
                        "scroll_down" -> {
                            hand.scrollDown(); history += "scrolled down"; stepsDone++
                            handler.postDelayed({ step(n + 1) }, 900)
                        }
                        "scroll_up" -> {
                            hand.scrollUp(); history += "scrolled up"; stepsDone++
                            handler.postDelayed({ step(n + 1) }, 900)
                        }
                        "back" -> {
                            hand.goBack(); history += "went back"; stepsDone++
                            handler.postDelayed({ step(n + 1) }, 900)
                        }
                        "home" -> {
                            hand.goHome(); history += "went home"; stepsDone++
                            handler.postDelayed({ step(n + 1) }, 900)
                        }
                        "open_app" -> {
                            val target = CommandEngine.installedApps(c)
                                .firstOrNull { it.first.equals(app, true) }
                                ?: CommandEngine.installedApps(c)
                                    .firstOrNull { it.first.contains(app, true) && app.isNotBlank() }
                            if (target == null) { fail("app not found: $app"); return@post }
                            if (!Prefs.canAccess(c, target.second)) {
                                speak(if (c.tamil) "${target.first} தடுக்கப்பட்டுள்ளது"
                                      else "${target.first} is blocked")
                                return@post
                            }
                            history += "opened ${target.first}"; stepsDone++
                            AppLauncher.launchApp(c, target.first, target.second) { ta, en ->
                                if (en.startsWith("Opened") || ta.contains("திறந்தேன்"))
                                    handler.postDelayed({ step(n + 1) }, 700)
                                else speak(if (c.tamil) ta else en)
                            }
                        }
                        "speak", "done" -> {
                            speak(say.ifBlank {
                                if (c.tamil) "முடிந்தது" else "Done" })
                        }
                        else -> fail("unknown action $action")
                    }
                }
            }.start()
        }
        step(0)
    }
}
