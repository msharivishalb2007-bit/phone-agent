package com.boss.phoneagent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import com.boss.phoneagent.Prefs.background
import com.boss.phoneagent.Prefs.tamil
import com.boss.phoneagent.Prefs.voiceLock
import com.boss.phoneagent.Prefs.wakeName

class BackgroundService : Service() {
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private val handler = Handler(Looper.getMainLooper())
    private var awaitingCommand = false
    private var awaitingSince = 0L
    private var commandRetries = 0
    private var running = false
    private var listening = false
    private var errorStreak = 0
    private var savedVolumes = mutableMapOf<Int, Int>()
    private var muted = false
    // Separate handler: scheduleRestart() clears the main handler, and the
    // volume-restore must never be cancelled by it.
    private val muteHandler = Handler(Looper.getMainLooper())
    private val restoreVolumes = Runnable { unmuteBeeps() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel("agent", "Phone Agent", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        // Reliable push-to-talk fallback: tap notification action, speak one command.
        val speakIntent = PendingIntent.getActivity(
            this, 1, Intent(this, VoiceActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = Notification.Builder(this, "agent")
            .setContentTitle("Phone Agent")
            .setContentText(
                if (tamil) "\"$wakeName\" என்று சொல்லுங்கள்"
                else "Say \"$wakeName\""
            )
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .addAction(
                android.R.drawable.ic_btn_speak_now,
                if (tamil) "கட்டளை சொல்லுங்கள்" else "Speak command",
                speakIntent
            )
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
            if (s == TextToSpeech.SUCCESS) AgentVoice.apply(this, tts)
        }
        running = true
        Prefs.log(this, "BG started, wake=$wakeName lock=$voiceLock")
        handler.postDelayed({ listen() }, 800)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        muteHandler.removeCallbacks(restoreVolumes)
        unmuteBeeps()
        try { recognizer?.cancel() } catch (_: Exception) {}
        recognizer?.destroy()
        recognizer = null
        tts?.shutdown()
        Prefs.log(this, "BG stopped")
        super.onDestroy()
    }

    private fun speak(text: String) {
        AgentVoice.apply(this, tts)
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "agent")
    }

    private fun vibrate() {
        try {
            val v = getSystemService(Vibrator::class.java)
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION") v.vibrate(120)
            }
        } catch (_: Exception) {}
    }

    /**
     * Beep suppression ONLY around recognizer start (~350ms).
     * Volumes are saved, set to 0, then restored exactly - on a timer,
     * onReadyForSpeech/onBeginningOfSpeech, on results/error/end, and
     * on destroy. Notification/system sounds must never stay muted
     * while background listening is on.
     */
    private fun muteBeepsBriefly() {
        if (muted) { scheduleVolumeRestore(); return }
        try {
            val am = getSystemService(AudioManager::class.java)
            for (stream in intArrayOf(AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)) {
                savedVolumes[stream] = am.getStreamVolume(stream)
                am.setStreamVolume(stream, 0, 0)
            }
            muted = true
        } catch (e: Exception) {
            Prefs.log(this, "BG mute failed: ${e.message}")
            unmuteBeeps()
            return
        }
        scheduleVolumeRestore()
    }

    private fun scheduleVolumeRestore() {
        muteHandler.removeCallbacks(restoreVolumes)
        muteHandler.postDelayed(restoreVolumes, 350)
    }

    private fun unmuteBeeps() {
        muteHandler.removeCallbacks(restoreVolumes)
        if (!muted) return
        try {
            val am = getSystemService(AudioManager::class.java)
            for ((stream, vol) in savedVolumes) am.setStreamVolume(stream, vol, 0)
        } catch (_: Exception) {
        } finally {
            savedVolumes.clear()
            muted = false
        }
    }

    private fun mediaPlaying(): Boolean = try {
        getSystemService(AudioManager::class.java).isMusicActive
    } catch (_: Exception) { false }

    private fun norm(x: String) =
        x.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    // Exact word-boundary phrase match. Returns text after the phrase, or null.
    private fun afterPhrase(spokenNorm: String, phrase: String): String? {
        val p = norm(phrase)
        if (p.isBlank()) return null
        val pattern = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(p) + "(?![\\p{L}\\p{N}])")
        val m = pattern.find(spokenNorm) ?: return null
        return spokenNorm.substring(m.range.last + 1).trim()
    }

    /**
     * FINAL results only. Reel/media audio must never trigger:
     * - exact wake name required (word boundary)
     * - while media is playing, wake ALONE is ignored (reel speech would
     *   otherwise fill the command window); wake+phrase or wake+command
     *   in the same utterance is required
     * - voice lock ON: enrolled voiceprint must match
     */
    private fun handleFinal(spokenRaw: String, confidence: Float?): Boolean {
        val spoken = norm(spokenRaw)
        if (spoken.isBlank()) return false
        Prefs.log(this, "BG heard: $spoken" +
            (if (confidence != null) " (${"%.2f".format(confidence)})" else ""))

        if (awaitingCommand) {
            if (System.currentTimeMillis() - awaitingSince > 10000) {
                awaitingCommand = false
                Prefs.log(this, "BG command window expired, ignored: $spoken")
                return false
            }
            awaitingCommand = false
            if (spoken.isBlank()) { awaitingCommand = true; awaitingSince = System.currentTimeMillis(); return true }
            execute(spoken)
            return true
        }

        // Wake stage: confidence gate when the recognizer reports scores.
        if (confidence != null && confidence in 0f..1f && confidence < 0.5f) {
            Prefs.log(this, "BG ignored low-confidence: $spoken")
            return false
        }
        val rest = afterPhrase(spoken, wakeName) ?: run {
            Prefs.log(this, "BG ignored (no wake): $spoken")
            return false
        }
        Prefs.log(this, "BG wake matched: $spoken")

        if (rest.isBlank()) {
            if (mediaPlaying()) {
                Prefs.log(this, "BG wake alone ignored while media playing")
                return true
            }
            if (voiceLock && Prefs.voicePrints(this).isEmpty()) {
                speak(if (tamil) "முதலில் குரலைப் பதிவு செய்யுங்கள்" else "Please enroll your voice first")
                return true
            }
            // Voiceprint check: record a short sample; only an enrolled
            // voice proceeds. No phrase key.
            verifyVoiceThenAwait()
            return true
        }

        // Wake + command in one utterance: verify the speaker's voiceprint
        // with a short fresh sample, then execute the command part.
        verifyVoiceThenExecute(rest)
        return true
    }

    private fun verifyVoiceThenAwait() {
        if (!voiceLock) {
            awaitingCommand = true; awaitingSince = System.currentTimeMillis()
            commandRetries = 0; vibrate()
            Prefs.log(this, "BG awaiting command (lock off)")
            scheduleRestart(500)
            return
        }
        if (Prefs.voicePrints(this).isEmpty()) {
            speak(if (tamil) "முதலில் குரலைப் பதிவு செய்யுங்கள்" else "Please enroll your voice first")
            return
        }
        vibrate()
        Prefs.log(this, "BG verifying voice, speak now")
        stopRecognizer()
        VoicePrint.verify(this, 2.0) { name, score ->
            if (name != null) {
                Prefs.log(this, "BG voice matched: $name ${"%.2f".format(score)}")
                vibrate()
                awaitingCommand = true; awaitingSince = System.currentTimeMillis()
                commandRetries = 0
            } else {
                Prefs.log(this, "BG voice rejected score=${"%.2f".format(score)}")
            }
            scheduleRestart(500)
        }
    }

    private fun verifyVoiceThenExecute(cmd: String) {
        if (!voiceLock) { execute(cmd); return }
        if (Prefs.voicePrints(this).isEmpty()) {
            speak(if (tamil) "முதலில் குரலைப் பதிவு செய்யுங்கள்" else "Please enroll your voice first")
            return
        }
        vibrate()
        Prefs.log(this, "BG verifying voice before command: $cmd")
        stopRecognizer()
        VoicePrint.verify(this, 2.0) { name, score ->
            if (name != null) {
                Prefs.log(this, "BG voice matched: $name ${"%.2f".format(score)}")
                execute(cmd)
            } else {
                Prefs.log(this, "BG voice rejected score=${"%.2f".format(score)}")
            }
            scheduleRestart(600)
        }
    }

    private fun stopRecognizer() {
        listening = false
        try { recognizer?.cancel() } catch (_: Exception) {}
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        unmuteBeeps()
    }

    private fun execute(cmd: String) {
        Prefs.log(this, "BG command: $cmd")
        vibrate()
        CommandEngine.execute(this, cmd) { result ->
            Prefs.log(this, "BG result: $result")
            speak(result)
        }
    }

    private fun listen() {
        if (!running || listening) return
        if (!background) { Prefs.log(this, "BG toggle off, stopping"); stopSelf(); return }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            unmuteBeeps()
            Prefs.log(this, "BG recognizer unavailable")
            scheduleRestart(6000)
            return
        }
        muteBeepsBriefly()
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        val commandMode = awaitingCommand
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (tamil) "ta-IN" else "en-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, if (tamil) "ta-IN" else "en-IN")
            // No partial results: partials of reel audio were triggering the mic.
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            // Longer windows in command mode so the command is not cut off.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (commandMode) 2500L else 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (commandMode) 1800L else 900L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS,
                if (commandMode) 1200L else 700L)
            putExtra("android.speech.extra.SUPPRESS_BEEP", true)
        }
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                unmuteBeeps()
                listening = false
                errorStreak = 0
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?: arrayListOf()
                val scores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                var handled = false
                for ((i, m) in matches.withIndex()) {
                    if (handleFinal(m, scores?.getOrNull(i))) { handled = true; break }
                }
                // Pause between cycles so the mic icon is not constantly on.
                // Shorter pause only when a command is expected next.
                scheduleRestart(if (awaitingCommand) 500 else 1200)
            }
            override fun onError(error: Int) {
                unmuteBeeps()
                listening = false
                errorStreak++
                // Retry once while awaiting a command (recognizer busy / no match).
                if (awaitingCommand && commandRetries < 1 &&
                    (error == SpeechRecognizer.ERROR_NO_MATCH ||
                     error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                     error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY)) {
                    commandRetries++
                    Prefs.log(this@BackgroundService, "BG command retry after error $error")
                    scheduleRestart(700)
                    return
                }
                if (awaitingCommand &&
                    System.currentTimeMillis() - awaitingSince > 10000) {
                    awaitingCommand = false
                    Prefs.log(this@BackgroundService, "BG command window expired")
                }
                val delay = when (error) {
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 3500L
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 1600L
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        Prefs.log(this@BackgroundService, "BG mic permission missing")
                        10000L
                    }
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                    SpeechRecognizer.ERROR_SERVER -> 6000L
                    else -> 3000L
                }
                val backoff = minOf(delay + errorStreak * 500L, 12000L)
                Prefs.log(this@BackgroundService, "BG error $error, restart in ${backoff}ms")
                scheduleRestart(backoff)
            }
            override fun onReadyForSpeech(p: Bundle?) { unmuteBeeps() }
            override fun onBeginningOfSpeech() { unmuteBeeps() }
            override fun onRmsChanged(r: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() { unmuteBeeps() }
            override fun onPartialResults(p: Bundle?) {
                // Deliberately ignored: never trigger on partials.
            }
            override fun onEvent(e: Int, p: Bundle?) {}
        })
        try {
            listening = true
            recognizer?.startListening(intent)
            scheduleVolumeRestore()
        } catch (e: Exception) {
            unmuteBeeps()
            listening = false
            Prefs.log(this, "BG startListening failed: ${e.message}")
            scheduleRestart(3500)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!running) return
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ listen() }, delayMs)
    }
}
