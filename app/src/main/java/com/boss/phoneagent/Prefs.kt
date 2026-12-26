package com.boss.phoneagent

import android.content.Context
import android.content.SharedPreferences

data class Session(val title: String, val wake: String, val apps: Set<String>)

object Prefs {
    private fun sp(c: Context): SharedPreferences =
        c.getSharedPreferences("phone_agent", Context.MODE_PRIVATE)

    var Context.tamil: Boolean
        get() = sp(this).getBoolean("tamil", true)
        set(v) { sp(this).edit().putBoolean("tamil", v).apply() }
    var Context.allApps: Boolean
        get() = sp(this).getBoolean("allApps", true)
        set(v) { sp(this).edit().putBoolean("allApps", v).apply() }
    var Context.enabledApps: Set<String>
        get() = sp(this).getStringSet("enabledApps", emptySet()) ?: emptySet()
        set(v) { sp(this).edit().putStringSet("enabledApps", v).apply() }
    var Context.background: Boolean
        get() = sp(this).getBoolean("background", false)
        set(v) { sp(this).edit().putBoolean("background", v).apply() }
    var Context.wakeName: String
        get() = sp(this).getString("wakeName", "hey agent") ?: "hey agent"
        set(v) { sp(this).edit().putString("wakeName", v).apply() }
    var Context.voiceLock: Boolean
        get() = sp(this).getBoolean("voiceLock", false)
        set(v) { sp(this).edit().putBoolean("voiceLock", v).apply() }
    var Context.activeSession: String
        get() = sp(this).getString("activeSession", "") ?: ""
        set(v) { sp(this).edit().putString("activeSession", v).apply() }
    var Context.chosenVoice: String
        get() = sp(this).getString("chosenVoice", "") ?: ""
        set(v) { sp(this).edit().putString("chosenVoice", v).apply() }
    // User's own free Gemini API key for the AI brain. Stored only in
    // this app's private preferences; never logged or shared.
    var Context.geminiKey: String
        get() = sp(this).getString("geminiKey", "") ?: ""
        set(v) { sp(this).edit().putString("geminiKey", v.trim()).apply() }
    var Context.pendingAction: String
        get() = sp(this).getString("pending", "") ?: ""
        set(v) { sp(this).edit().putString("pending", v).apply() }

    fun sessions(c: Context): List<Session> {
        val raw = sp(c).getString("sessions", "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw.lines().filter { it.isNotBlank() }.mapNotNull { line ->
            val p = line.split("|")
            if (p.size < 3) null else Session(p[0], p[1],
                if (p[2].isBlank()) emptySet() else p[2].split(",").toSet())
        }
    }
    fun saveSessions(c: Context, list: List<Session>) {
        val raw = list.joinToString("\n") { s ->
            "${s.title.replace("|"," ").replace("\n"," ")}|${s.wake.replace("|"," ")}|${s.apps.joinToString(",")}"
        }
        sp(c).edit().putString("sessions", raw).apply()
    }
    fun voices(c: Context): List<String> =
        (sp(c).getString("voices", "") ?: "").lines().filter { it.isNotBlank() }
    fun saveVoices(c: Context, v: List<String>) =
        sp(c).edit().putString("voices", v.joinToString("\n")).apply()
    fun history(c: Context): List<String> =
        (sp(c).getString("history", "") ?: "").lines().filter { it.isNotBlank() }
    fun clearHistory(c: Context) { sp(c).edit().remove("history").apply() }
    fun log(c: Context, entry: String) {
        val h = (listOf(entry) + history(c)).take(50)
        sp(c).edit().putString("history", h.joinToString("\n")).apply()
    }

    var Context.voiceThreshold: Float
        get() = sp(this).getFloat("voiceThreshold", 0.75f)
        set(v) { sp(this).edit().putFloat("voiceThreshold", v).apply() }

    // Enrolled voiceprints: "name|f1,f2,..." MFCC embedding. The voice
    // itself is the key - no phrase.
    fun voicePrints(c: Context): List<Pair<String, FloatArray>> =
        (sp(c).getString("voicePrints", "") ?: "").lines()
            .filter { it.isNotBlank() }.mapNotNull { line ->
                val name = line.substringBefore("|")
                val nums = line.substringAfter("|", "").split(",")
                    .mapNotNull { it.toFloatOrNull() }
                if (name.isBlank() || nums.size < 8) null
                else name to nums.toFloatArray()
            }
    fun saveVoicePrints(c: Context, list: List<Pair<String, FloatArray>>) {
        val raw = list.joinToString("\n") { (name, emb) ->
            name.replace("|", " ") + "|" + emb.joinToString(",") { "%.5f".format(it) }
        }
        sp(c).edit().putString("voicePrints", raw).apply()
    }

    fun canAccess(c: Context, pkg: String): Boolean {
        if (pkg == c.packageName) return true
        val active = c.activeSession
        if (active.isNotBlank()) {
            val s = sessions(c).firstOrNull { it.title.equals(active, true) }
            if (s != null) return pkg in s.apps
        }
        return c.allApps || pkg in c.enabledApps
    }
}
