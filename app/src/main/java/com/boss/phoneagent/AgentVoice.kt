package com.boss.phoneagent

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import com.boss.phoneagent.Prefs.chosenVoice
import com.boss.phoneagent.Prefs.tamil
import java.util.Locale

/** Natural speaking voice, shared by MainActivity and BackgroundService. */
object AgentVoice {
    fun locale(c: Context): Locale =
        if (c.tamil) Locale("ta", "IN") else Locale("en", "IN")

    fun availableVoices(c: Context, tts: TextToSpeech): List<Voice> {
        val lang = locale(c).language
        return tts.voices?.filter { it.locale.language == lang }
            ?.sortedByDescending { score(it) } ?: emptyList()
    }

    private fun score(v: Voice): Int {
        var s = v.quality * 10
        val n = v.name.lowercase()
        if ("female" in n || "-f-" in n || n.endsWith("-f")) s += 900
        if ("neural" in n || "natural" in n || "wavenet" in n || "chirp" in n) s += 700
        if (v.isNetworkConnectionRequired) s -= 5000 // offline only
        if (v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true) s -= 9000
        if (v.locale.country.equals("IN", true)) s += 100
        if ("male" in n && "female" !in n) s -= 400
        return s
    }

    fun apply(c: Context, tts: TextToSpeech?) {
        if (tts == null) return
        val loc = locale(c)
        tts.language = loc
        val voices = availableVoices(c, tts)
        val chosen = voices.firstOrNull { it.name == c.chosenVoice }
        val best = chosen ?: voices.firstOrNull()
        if (best != null) tts.voice = best
        tts.setSpeechRate(1.0f)
        tts.setPitch(1.0f) // unshifted pitch sounds most human
    }

    fun friendlyName(v: Voice): String {
        val n = v.name
        val kind = when {
            "female" in n.lowercase() -> "Female"
            "male" in n.lowercase() -> "Male"
            else -> "Voice"
        }
        val quality = if (v.isNetworkConnectionRequired) "Natural" else "Offline"
        return "$kind • $quality • ${v.locale.toLanguageTag()}"
    }
}
