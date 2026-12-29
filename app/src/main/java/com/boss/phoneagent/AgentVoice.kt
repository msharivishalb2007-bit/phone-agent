package com.boss.phoneagent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import com.boss.phoneagent.Prefs.chosenVoice
import com.boss.phoneagent.Prefs.tamil
import java.util.Locale

/**
 * Soft, natural speaking voice, shared by MainActivity, BackgroundService
 * and VoiceActivity.
 *
 * Root cause of the robotic voices: TextToSpeech(context) uses the phone's
 * DEFAULT engine, which on Samsung phones is Samsung TTS. Its ta-IN/en-IN
 * voices are the flat ones the user rejected. Google's engine
 * (com.google.android.tts) ships much more natural Indian-language voices,
 * so we bind to it explicitly when installed and only fall back to the
 * default engine if Google TTS is missing or fails to start.
 *
 * Everything stays offline: network-required voices are never offered or
 * selected, and not-installed voices are hidden from the picker (the user
 * gets a "download voice data" button instead of a broken choice).
 */
object AgentVoice {
    const val GOOGLE_TTS = "com.google.android.tts"

    private var lastLoggedVoice = ""

    fun locale(c: Context): Locale =
        if (c.tamil) Locale("ta", "IN") else Locale("en", "IN")

    fun googleTtsInstalled(c: Context): Boolean = try {
        c.packageManager.getPackageInfo(GOOGLE_TTS, 0); true
    } catch (_: PackageManager.NameNotFoundException) { false }

    /**
     * Create TTS bound to Google's engine when available. [onReady] always
     * receives the instance that is actually usable (it may be a fallback
     * instance), so callers must store that one.
     */
    fun create(c: Context, onReady: (TextToSpeech, Boolean) -> Unit): TextToSpeech {
        if (!googleTtsInstalled(c)) {
            Prefs.log(c, "Voice: Google TTS not installed, using default engine")
            lateinit var fallback: TextToSpeech
            fallback = TextToSpeech(c) { s ->
                if (s == TextToSpeech.SUCCESS) apply(c, fallback)
                onReady(fallback, s == TextToSpeech.SUCCESS)
            }
            return fallback
        }
        lateinit var google: TextToSpeech
        google = TextToSpeech(c, { status ->
            if (status == TextToSpeech.SUCCESS) {
                apply(c, google)
                onReady(google, true)
            } else {
                Prefs.log(c, "Voice: Google TTS failed to start ($status), default engine")
                try { google.shutdown() } catch (_: Exception) {}
                lateinit var fallback: TextToSpeech
                fallback = TextToSpeech(c) { s ->
                    if (s == TextToSpeech.SUCCESS) apply(c, fallback)
                    onReady(fallback, s == TextToSpeech.SUCCESS)
                }
            }
        }, GOOGLE_TTS)
        return google
    }

    private fun isInstalledOffline(v: Voice): Boolean =
        !v.isNetworkConnectionRequired &&
            v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true

    /**
     * Picker list: only installed, offline voices for the current language.
     * Robotic low-quality voices are removed whenever at least one
     * high-quality voice exists; if the phone has none, the best few are
     * still shown so the picker is never empty (guidance explains the fix).
     */
    fun availableVoices(c: Context, tts: TextToSpeech): List<Voice> {
        val lang = locale(c).language
        val all = tts.voices?.filter { it.locale.language == lang && isInstalledOffline(it) }
            ?.sortedByDescending { score(it) } ?: return emptyList()
        val good = all.filter { it.quality >= Voice.QUALITY_HIGH }
        return if (good.isNotEmpty()) good.take(6) else all.take(3)
    }

    /** True when a high-quality offline voice exists for the current language. */
    fun hasNaturalVoice(c: Context, tts: TextToSpeech?): Boolean {
        if (tts == null) return false
        val lang = locale(c).language
        return tts.voices?.any {
            it.locale.language == lang && isInstalledOffline(it) &&
                it.quality >= Voice.QUALITY_HIGH
        } == true
    }

    private fun score(v: Voice): Int {
        var s = 0
        // Quality is the main signal, but must not drown out everything else
        // (the old quality*10 did exactly that).
        s += when {
            v.quality >= Voice.QUALITY_VERY_HIGH -> 500
            v.quality >= Voice.QUALITY_HIGH -> 400
            v.quality >= Voice.QUALITY_NORMAL -> 150
            else -> 0
        }
        s += when {
            v.latency <= Voice.LATENCY_VERY_LOW -> 60
            v.latency <= Voice.LATENCY_LOW -> 40
            v.latency <= Voice.LATENCY_NORMAL -> 10
            else -> 0
        }
        val n = v.name.lowercase()
        if ("neural" in n || "natural" in n || "wavenet" in n || "chirp" in n) s += 350
        if ("female" in n || "-f-" in n || n.endsWith("-f") || "woman" in n) s += 250
        if ("male" in n && "female" !in n) s -= 150
        if (v.locale.country.equals("IN", true)) s += 120
        if (n.endsWith("-local")) s += 80 // downloaded on-device voice pack
        return s
    }

    fun apply(c: Context, tts: TextToSpeech?) {
        if (tts == null) return
        val loc = locale(c)
        tts.language = loc
        val voices = availableVoices(c, tts)
        // A previously picked voice is honoured only if it is still in the
        // natural list; an old robotic/network pick auto-upgrades to best.
        val chosen = voices.firstOrNull { it.name == c.chosenVoice }
        val best = chosen ?: voices.firstOrNull()
        if (best != null) {
            tts.voice = best
            val tag = "${best.name}/q${best.quality}"
            if (tag != lastLoggedVoice) {
                lastLoggedVoice = tag
                Prefs.log(c, "Voice: googleTts=${googleTtsInstalled(c)} voice=${best.name} " +
                    "quality=${best.quality} locale=${best.locale.toLanguageTag()}")
            }
        }
        // Warm and soft: a touch slower than default, pitch lifted slightly
        // for female/unknown voices (never for an explicitly male voice).
        val male = best?.name?.lowercase()?.let { "male" in it && "female" !in it } == true
        tts.setSpeechRate(if (c.tamil) 0.95f else 0.97f)
        tts.setPitch(if (male) 0.98f else 1.05f)
    }

    /** English voice for the busy-call message, whatever the UI language. */
    fun applyEnglish(c: Context, tts: TextToSpeech?) {
        if (tts == null) return
        tts.language = Locale("en", "IN")
        val best = tts.voices
            ?.filter { it.locale.language == "en" && isInstalledOffline(it) }
            ?.maxByOrNull { score(it) }
        if (best != null) tts.voice = best
        val male = best?.name?.lowercase()?.let { "male" in it && "female" !in it } == true
        tts.setSpeechRate(0.92f)
        tts.setPitch(if (male) 0.98f else 1.05f)
        Prefs.log(c, "Voice: call message voice=${best?.name}")
    }

    fun friendlyName(v: Voice, index: Int = 0): String {
        val n = v.name.lowercase()
        val kind = when {
            "female" in n || "-f-" in n || n.endsWith("-f") -> "Female"
            "male" in n -> "Male"
            else -> "Natural"
        }
        val quality = when {
            v.quality >= Voice.QUALITY_VERY_HIGH -> "Best quality"
            v.quality >= Voice.QUALITY_HIGH -> "High quality"
            else -> "Standard"
        }
        val num = if (index > 0) " $index" else ""
        return "$kind$num • $quality • ${v.locale.toLanguageTag()} • Offline"
    }

    /** Open Google TTS voice-data download (Tamil/English packs). */
    fun openVoiceDataDownload(c: Context) {
        val intents = listOf(
            Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (i in intents) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                c.startActivity(i); return
            } catch (_: Exception) {}
        }
    }

    /** Open system text-to-speech settings. */
    fun openTtsSettings(c: Context) {
        val intents = listOf(
            Intent("com.android.settings.TTS_SETTINGS"),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (i in intents) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                c.startActivity(i); return
            } catch (_: Exception) {}
        }
    }

    /** Play Store page for Google TTS, when it is not installed at all. */
    fun openGoogleTtsStore(c: Context) {
        val intents = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$GOOGLE_TTS")),
            Intent(Intent.ACTION_VIEW,
                Uri.parse("https://play.google.com/store/apps/details?id=$GOOGLE_TTS"))
        )
        for (i in intents) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                c.startActivity(i); return
            } catch (_: Exception) {}
        }
    }
}
