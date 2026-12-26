package com.boss.phoneagent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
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
import com.boss.phoneagent.Prefs.voiceThreshold
import com.boss.phoneagent.Prefs.wakeName

class BackgroundService : Service() {
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private val handler = Handler(Looper.getMainLooper())
    private var awaitingCommand = false
    private var verifying = false
    // Continuous session: after ONE wake+voice match, keep listening for
    // commands until screen off or "stop"/"sleep". No repeated hey.
    private var sessionActive = false
    @Volatile private var capturing = false
    private val captureBuf = mutableListOf<Short>()
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == Intent.ACTION_SCREEN_OFF) endSession()
        }
    }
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
                if (tamil) "\"${wakePhrase()}\" என்று சொல்லுங்கள்"
                else "Say \"${wakePhrase()}\""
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
            try { startForeground(1, notif) } catch (_: Exception) {}
        }
        tts = TextToSpeech(this) { s ->
            if (s == TextToSpeech.SUCCESS) AgentVoice.apply(this, tts)
        }
        running = true
        try { registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF)) } catch (_: Exception) {}
        handler.postDelayed({ listen() }, 800)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false
        try { unregisterReceiver(screenOffReceiver) } catch (_: Exception) {}
        handler.removeCallbacksAndMessages(null)
        muteHandler.removeCallbacks(restoreVolumes)
        unmuteBeeps()
        try { recognizer?.cancel() } catch (_: Exception) {}
        recognizer?.destroy()
        recognizer = null
        tts?.shutdown()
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

    private fun norm(x: String) =
        x.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    // The exact wake phrase is always "hey <wake name>" (unless the user
    // already included "hey"). Nothing else can activate the agent.
    private fun wakePhrase(): String {
        val w = norm(wakeName).ifBlank { "agent" }
        return if (w.startsWith("hey ") || w.startsWith("ஹே ")) w else "hey $w"
    }

    // Exact word-boundary phrase match. Returns text after the phrase, or null.
    private fun afterPhrase(spokenNorm: String, phrase: String): String? {
        val p = norm(phrase)
        if (p.isBlank()) return null
        val pattern = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(p) + "(?![\\p{L}\\p{N}])")
        val m = pattern.find(spokenNorm) ?: return null
        return spokenNorm.substring(m.range.last + 1).trim()
    }

    private fun endSession() {
        sessionActive = false
        awaitingCommand = false
        capturing = false
    }

    private fun isStopWord(cmd: String): Boolean =
        cmd in setOf("stop", "sleep", "bye", "niruthu", "நிறுத்து", "தூங்கு", "போதும்")

    /**
     * Lightweight per-command voice check: while the recognizer listens
     * for a session command, also capture raw audio (best effort; some
     * phones block concurrent capture, then the already-verified session
     * is trusted). Non-owner voice is silently ignored.
     */
    private fun startCapture() {
        if (capturing) return
        capturing = true
        synchronized(captureBuf) { captureBuf.clear() }
        Thread {
            var rec: AudioRecord? = null
            try {
                val minBuf = AudioRecord.getMinBufferSize(16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (minBuf > 0) {
                    rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        16000, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 16000))
                    if (rec.state == AudioRecord.STATE_INITIALIZED) {
                        rec.startRecording()
                        val chunk = ShortArray(1600)
                        while (capturing) {
                            val n = rec.read(chunk, 0, chunk.size)
                            if (n > 0) synchronized(captureBuf) {
                                for (i in 0 until n) captureBuf.add(chunk[i])
                                // Keep last ~4 seconds only.
                                while (captureBuf.size > 64000) captureBuf.removeAt(0)
                            } else break
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { rec?.stop() } catch (_: Exception) {}
                try { rec?.release() } catch (_: Exception) {}
            }
        }.start()
    }

    private fun capturedVoiceMatches(): Boolean {
        val prints = Prefs.voicePrints(this)
        if (prints.isEmpty()) return true
        val pcm = synchronized(captureBuf) { captureBuf.toShortArray() }
        if (pcm.size < 8000) return true // capture unavailable: trust session
        val emb = VoicePrint.embedding(pcm) ?: return true
        val best = prints.maxOf { VoicePrint.cosine(emb, it.second) }
        val threshold = voiceThreshold - 0.08f
        return best >= threshold
    }

    /**
     * Silent wake listening. Gate order, strictly:
     *  1) exact "hey <wake name>" in a FINAL result (partials never count)
     *  2) voiceprint match on an immediate short capture
     *  3) only if BOTH pass: speak "What do you want to do?" and listen
     *     for one command.
     * Random sound, reels and nearby speech never start voice matching,
     * never beep/prompt, and are never logged. They are silently ignored
     * and wake listening resumes after a pause (low duty cycle).
     */
    private fun handleFinal(spokenRaw: String, confidence: Float?): Boolean {
        val spoken = norm(spokenRaw)
        if (spoken.isBlank()) return false

        if (awaitingCommand) {
            // Continuous session: no timeout, no repeated hey, no prompt.
            // Ends only on screen off or stop/sleep.
            if (isStopWord(spoken)) {
                endSession()
                speak(if (tamil) "சரி" else "Okay")
                return true
            }
            if (!capturedVoiceMatches()) return true // not owner: silent
            execute(spoken)
            return true
        }

        // Gate 1: exact wake phrase, confident final result only.
        if (confidence != null && confidence in 0f..1f && confidence < 0.65f) return false
        val rest = afterPhrase(spoken, wakePhrase())
            ?: afterPhrase(spoken, "ஹே " + norm(wakeName).removePrefix("hey "))
            ?: return false

        // Exact wake phrase heard. Only now may voice matching start.
        if (Prefs.voicePrints(this).isEmpty()) {
            speak(if (tamil) "முதலில் உங்கள் குரலைப் பதிவு செய்யுங்கள்"
                  else "Please enroll your voice first")
            return true
        }
        verifyVoice(rest)
        return true
    }

    /**
     * Gate 2: voiceprint match. A short vibration (only after the exact
     * wake phrase) cues the owner to speak the short sample. If the voice
     * does not match, silently return to wake listening: no prompt, no
     * command mic, no log entry.
     */
    private fun verifyVoice(commandAfterWake: String) {
        verifying = true
        vibrate()
        stopRecognizer()
        VoicePrint.verify(this, 1.6, force = true) { name, score ->
            verifying = false
            if (name != null) {
                Prefs.log(this, "Wake + voice matched: $name ${"%.2f".format(score)}")
                sessionActive = true
                awaitingCommand = true
                awaitingSince = System.currentTimeMillis()
                commandRetries = 0
                if (commandAfterWake.isNotBlank()) {
                    execute(commandAfterWake)
                    scheduleRestart(1500)
                } else {
                    speak(if (tamil) "என்ன செய்ய வேண்டும்?"
                          else "What do you want to do?")
                    // Wait for the prompt to finish so the recognizer does
                    // not hear the agent's own voice.
                    scheduleRestart(1800)
                }
            } else {
                // Not the enrolled voice: silent ignore, longer pause.
                scheduleRestart(3000)
            }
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
        Prefs.log(this, "Command: $cmd")
        vibrate()
        CommandEngine.execute(this, cmd) { result ->
            Prefs.log(this, "Result: $result")
            speak(result)
        }
    }

    private fun listen() {
        if (!running || listening || verifying) return
        if (!background) { stopSelf(); return }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            unmuteBeeps()
            scheduleRestart(6000)
            return
        }
        if (awaitingCommand && sessionActive) startCapture() else capturing = false
        muteBeepsBriefly()
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        val commandMode = awaitingCommand
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            // Wake phrase is "hey <name>": listen for it in English unless
            // the name itself is Tamil script. Command mode uses the
            // user's selected language.
            val wakeLang = if (wakePhrase().any { it.code in 0x0B80..0x0BFF }) "ta-IN" else "en-IN"
            val lang = if (commandMode) (if (tamil) "ta-IN" else "en-IN") else wakeLang
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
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
                capturing = false
                if (!verifying) scheduleRestart(if (awaitingCommand) 900 else 2500)
            }
            override fun onError(error: Int) {
                capturing = false
                unmuteBeeps()
                listening = false
                errorStreak++
                // Retry once while awaiting a command (recognizer busy / no match).
                if (awaitingCommand && commandRetries < 1 &&
                    (error == SpeechRecognizer.ERROR_NO_MATCH ||
                     error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                     error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY)) {
                    commandRetries++
                    scheduleRestart(700)
                    return
                }
                if (awaitingCommand && !sessionActive &&
                    System.currentTimeMillis() - awaitingSince > 12000) {
                    awaitingCommand = false
                }
                val delay = when (error) {
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 4000L
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 3000L
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> 10000L
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                    SpeechRecognizer.ERROR_SERVER -> 6000L
                    else -> 4000L
                }
                val backoff = minOf(delay + errorStreak * 500L, 12000L)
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
            scheduleRestart(3500)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!running) return
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ listen() }, delayMs)
    }
}
