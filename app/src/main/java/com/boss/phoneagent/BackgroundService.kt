package com.boss.phoneagent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import com.boss.phoneagent.Prefs.tamil
import com.boss.phoneagent.Prefs.voiceLock
import com.boss.phoneagent.Prefs.wakeName
import java.util.Locale

class BackgroundService : Service() {
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private val handler = Handler(Looper.getMainLooper())
    private var awaitingCommand = false
    private var running = false
    private var listening = false
    private var errorStreak = 0
    private var savedVolumes = mutableMapOf<Int, Int>()
    private var muted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel("agent", "Phone Agent", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = Notification.Builder(this, "agent")
            .setContentTitle("Phone Agent")
            .setContentText(
                if (tamil) "பின்னணியில் கேட்கிறேன் — \"$wakeName\" என்று சொல்லுங்கள்"
                else "Listening in background — say \"$wakeName\""
            )
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(1, notif)
            }
        } catch (e: Exception) {
            Prefs.log(this, "BG foreground failed: ${e.message}")
            try { startForeground(1, notif) } catch (_: Exception) {}
        }
        tts = TextToSpeech(this) { s ->
            if (s == TextToSpeech.SUCCESS) {
                tts?.language = if (tamil) Locale("ta", "IN") else Locale("en", "IN")
                tts?.setSpeechRate(0.95f)
                tts?.setPitch(1.05f)
            }
        }
        running = true
        Prefs.log(this, "BG started, wake=$wakeName")
        handler.postDelayed({ listen() }, 600)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        unmuteBeeps()
        try { recognizer?.cancel() } catch (_: Exception) {}
        recognizer?.destroy()
        recognizer = null
        tts?.shutdown()
        Prefs.log(this, "BG stopped")
        super.onDestroy()
    }

    private fun speak(text: String) {
        // TTS uses STREAM_MUSIC, which we never mute, so replies stay audible.
        tts?.language = if (tamil) Locale("ta", "IN") else Locale("en", "IN")
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "agent")
    }

    // The recognizer "tudung" beep plays on notification/system streams.
    // Mute only those two streams while listening; restore on destroy.
    private fun muteBeeps() {
        if (muted) return
        try {
            val am = getSystemService(AudioManager::class.java)
            for (stream in intArrayOf(AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)) {
                savedVolumes[stream] = am.getStreamVolume(stream)
                am.setStreamVolume(stream, 0, 0)
            }
            muted = true
        } catch (e: Exception) {
            Prefs.log(this, "BG mute failed: ${e.message}")
        }
    }

    private fun unmuteBeeps() {
        if (!muted) return
        try {
            val am = getSystemService(AudioManager::class.java)
            for ((stream, vol) in savedVolumes) am.setStreamVolume(stream, vol, 0)
        } catch (_: Exception) {}
        muted = false
    }

    // STRICT wake: ONLY the exact user-set wake name phrase triggers.
    // No fallbacks, no partial-word matches, other sounds/voices ignored.
    private fun matchWake(spoken: String): String? {
        val wake = wakeName.lowercase().trim()
        if (wake.isBlank()) return null
        val s = spoken.lowercase().trim()
        val pattern = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(wake) + "(?![\\p{L}\\p{N}])")
        val m = pattern.find(s) ?: return null
        return s.substring(m.range.last + 1).trim()
            .trimStart(',', '.', '!', '?', '-', ':').trim()
    }

    // Enrolled voice = voice key phrase. If lock ON, wake must be followed
    // by an enrolled phrase (in same utterance or as the command prefix).
    // Returns command text if authorised, "" if wake only, null if rejected.
    private fun authorisedCommand(rest: String): String? {
        if (!voiceLock) return rest
        val entries = Prefs.voiceEntries(this)
        if (entries.isEmpty()) {
            speak(if (tamil) "முதலில் குரலைப் பதிவு செய்யுங்கள்" else "Please enroll your voice first")
            return null
        }
        val r = rest.lowercase().trim()
        for ((_, phrase) in entries) {
            if (phrase.isNotBlank() && r.startsWith(phrase)) {
                return r.removePrefix(phrase).trim().trimStart(',', '.', ':').trim()
            }
        }
        return null // silently ignore: not an enrolled voice key
    }

    private fun handleSpoken(spokenRaw: String, partial: Boolean): Boolean {
        val spoken = spokenRaw.lowercase().trim()
        if (spoken.isBlank()) return false
        if (awaitingCommand) {
            if (partial) return false
            awaitingCommand = false
            val cmd = authorisedCommand(spoken) ?: run {
                Prefs.log(this, "BG rejected (voice key)"); return true
            }
            if (cmd.isBlank()) { awaitingCommand = true; return true }
            Prefs.log(this, "BG command: $cmd")
            CommandEngine.execute(this, cmd) { speak(it) }
            return true
        }
        val rest = matchWake(spoken) ?: return false // ignore all other sound/voice
        if (partial && rest.isBlank()) return false // wait for final
        if (rest.isBlank()) {
            awaitingCommand = true
            Prefs.log(this, "BG wake heard, awaiting command")
            speak(if (tamil) "சொல்லுங்கள்" else "Yes")
            return true
        }
        val cmd = authorisedCommand(rest) ?: run {
            // Wake heard but no voice key yet: wait for key+command next.
            awaitingCommand = true
            Prefs.log(this, "BG wake, awaiting voice key")
            return true
        }
        if (cmd.isBlank()) { awaitingCommand = true; return true }
        Prefs.log(this, "BG wake+command: $cmd")
        CommandEngine.execute(this, cmd) { speak(it) }
        return true
    }

    private fun listen() {
        if (!running || listening) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Prefs.log(this, "BG recognizer unavailable")
            scheduleRestart(5000)
            return
        }
        muteBeeps()
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            // Listen in both: primary language follows toggle, recognizer
            // still returns English wake names spoken in Tamil mode.
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (tamil) "ta-IN" else "en-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, if (tamil) "ta-IN" else "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 800L)
            // Ask recognizer not to beep where supported.
            putExtra("android.speech.extra.SUPPRESS_BEEP", true)
        }
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                listening = false
                errorStreak = 0
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?: arrayListOf()
                var handled = false
                for (m in matches) {
                    if (handleSpoken(m, partial = false)) { handled = true; break }
                }
                if (!handled && matches.isNotEmpty()) {
                    Prefs.log(this@BackgroundService, "BG heard (no wake): ${matches.first()}")
                }
                scheduleRestart(400)
            }
            override fun onError(error: Int) {
                listening = false
                errorStreak++
                val delay = when (error) {
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 3000L
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 600L
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        Prefs.log(this@BackgroundService, "BG mic permission missing")
                        8000L
                    }
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                    SpeechRecognizer.ERROR_SERVER -> 5000L
                    else -> 2500L
                }
                val backoff = minOf(delay + errorStreak * 500L, 10000L)
                Prefs.log(this@BackgroundService, "BG error $error, restart in ${backoff}ms")
                scheduleRestart(backoff)
            }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(r: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(p: Bundle?) {
                val matches = p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?: return
                for (m in matches) {
                    if (handleSpoken(m, partial = true)) {
                        // Command already run from partial; cancel this session
                        // so final results don't run it twice.
                        try { recognizer?.cancel() } catch (_: Exception) {}
                        listening = false
                        scheduleRestart(1500)
                        break
                    }
                }
            }
            override fun onEvent(e: Int, p: Bundle?) {}
        })
        try {
            listening = true
            recognizer?.startListening(intent)
        } catch (e: Exception) {
            listening = false
            Prefs.log(this, "BG startListening failed: ${e.message}")
            scheduleRestart(3000)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!running) return
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ listen() }, delayMs)
    }
}
