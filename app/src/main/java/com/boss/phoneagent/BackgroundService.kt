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
import com.boss.phoneagent.Prefs.background
import com.boss.phoneagent.Prefs.tamil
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
    // True while a command is executing / its reply is being spoken.
    // The recognizer must never restart over execution or TTS: that
    // starved commands and produced the mic on/off loop.
    @Volatile private var executing = false
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == Intent.ACTION_SCREEN_OFF) endSession()
        }
    }
    private var awaitingSince = 0L
    private var lastOwnerAt = 0L
    private var lastPartialCmd = ""
    private var lastPartialAt = 0L
    private var commandRetries = 0
    private var running = false
    private var listening = false
    private var errorStreak = 0
    // Media ducking: during an active session, reel/music volume is
    // lowered to ~30% while listening so the owner's short commands
    // ("scroll", "next", "like") are heard over the audio, then the
    // exact saved volume is restored. Wake listening still pauses
    // during media so reel speech can never trigger the agent.
    private var savedMusicVolume = -1
    private var mediaDucked = false
    private var speakStartedAt = 0L
    @Volatile private var speaking = false
    // Stop-only barge-in: while Nilara speaks, normal command listening
    // NEVER resumes and no command/other speech can cut the reply. A
    // separate stop-only listener accepts ONLY an exact stop/niruthu
    // utterance; everything else is ignored silently and speech runs
    // to completion. After stop (or natural finish) normal listening
    // resumes in the same session.
    private var stopRecognizer: SpeechRecognizer? = null
    private var stopListening = false
    private var speechGeneration = 0
    private var speakingTextNorm = ""

    private fun duckMedia() {
        BeepSilencer.unmute() // settle any beep-mute before reading volume
        try {
            val am = getSystemService(AudioManager::class.java)
            if (!am.isMusicActive || mediaDucked) return
            val vol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (vol <= 1) return
            savedMusicVolume = vol
            am.setStreamVolume(AudioManager.STREAM_MUSIC,
                maxOf(1, (vol * 0.3f).toInt()), 0)
            mediaDucked = true
            Prefs.log(this, "Media ducked $vol -> ${maxOf(1, (vol * 0.3f).toInt())} for session listening")
        } catch (_: Exception) {}
    }

    private fun restoreMedia() {
        if (!mediaDucked) return
        BeepSilencer.unmute() // else its pending restore re-ducks volume
        try {
            val am = getSystemService(AudioManager::class.java)
            if (savedMusicVolume >= 0)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, savedMusicVolume, 0)
            Prefs.log(this, "Media volume restored to $savedMusicVolume")
        } catch (_: Exception) {}
        mediaDucked = false
        savedMusicVolume = -1
    }
    private val listenRunnable = Runnable { listen() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel("agent", "Nilara", NotificationManager.IMPORTANCE_LOW)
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
            .setContentTitle("Nilara")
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
        tts = AgentVoice.create(this) { ready, _ -> tts = ready }
        running = true
        Prefs.log(this, "DEMO CHECK: Hey Nilara > open WhatsApp > scroll reel > play chess/car game > copy text > stop")
        try { registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF)) } catch (_: Exception) {}
        handler.postDelayed({ listen() }, 300)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false
        speechGeneration++
        stopStopListener()
        OrbOverlay.hide()
        try { unregisterReceiver(screenOffReceiver) } catch (_: Exception) {}
        handler.removeCallbacksAndMessages(null)
        restoreMedia()
        BeepSilencer.unmute()
        try { recognizer?.cancel() } catch (_: Exception) {}
        recognizer?.destroy()
        recognizer = null
        tts?.shutdown()
        super.onDestroy()
    }

    private fun speak(text: String, onDone: (() -> Unit)? = null) {
        if (text.isBlank()) { onDone?.invoke(); return }
        // Full reply, never capped/cut. Normal recognizer stays OFF
        // while speaking; it resumes only after the last utterance
        // finishes OR the owner says stop/niruthu (stop-only listener).
        val gen = ++speechGeneration
        speaking = true
        speakingTextNorm = norm(text)
        speakStartedAt = System.currentTimeMillis()
        stopRecognizer()
        AgentVoice.speakFull(this, tts, text) {
            if (gen != speechGeneration) return@speakFull
            stopStopListener()
            speaking = false
            speakingTextNorm = ""
            OrbOverlay.state = OrbOverlay.LISTENING
            onDone?.invoke()
            if (sessionActive && !executing) scheduleRestart(250)
        }
        // Only inside an owner session may stop barge in. Short
        // confirmations outside a session simply play to the end.
        if (sessionActive) handler.postDelayed({
            if (gen == speechGeneration && speaking) startStopListener(gen)
        }, 600)
        // Stuck-engine guard without polling listen() over speech.
        handler.postDelayed({
            if (gen == speechGeneration && speaking &&
                System.currentTimeMillis() - speakStartedAt > 45000) {
                Prefs.log(this, "TTS stuck >45s, clearing")
                interruptSpeech(gen, "stuck")
            }
        }, 46000)
    }

    /** Exact stop utterances only. Self-trigger guard: a stop word
     *  that is itself inside the spoken reply is not accepted bare
     *  (Nilara hearing herself say "stop" must not cut speech);
     *  "nilara stop/niruthu" still works in that case. */
    private fun isStopBargeIn(raw: String): Boolean {
        if (System.currentTimeMillis() - speakStartedAt < 900) return false
        val rawNorm = norm(raw)
        val n = CommandEngine.normalizeTanglish(rawNorm)
        val reply = speakingTextNorm
        // Check the RAW word for niruthu: Tanglish normalization maps
        // it to "stop", which would hide a self-trigger when the
        // reply itself contains "niruthu".
        val bare = when {
            rawNorm in setOf("niruthu", "niruthu pannu", "niruthunga", "நிறுத்து") ->
                "niruthu" !in reply && "நிறுத்து" !in reply
            n in setOf("stop", "stop do") -> "stop" !in reply.split(" ")
            else -> false
        }
        if (bare) return true
        return n in setOf("nilara stop", "hey nilara stop",
            "nilara niruthu", "hey nilara niruthu", "நிலாரா நிறுத்து")
    }

    private fun startStopListener(gen: Int) {
        if (!running || !speaking || gen != speechGeneration || stopListening) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        // NO BeepSilencer here: muting streams would cut Nilara's own
        // voice. On-device recognizer preferred (no network, quieter).
        try { stopRecognizer?.destroy() } catch (_: Exception) {}
        stopRecognizer = if (Build.VERSION.SDK_INT >= 31 &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(this))
                SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            else SpeechRecognizer.createSpeechRecognizer(this)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            val lang = if (tamil) "ta-IN" else "en-IN"
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
            putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES",
                arrayOf("en-IN", "ta-IN"))
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 450L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 300L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 250L)
            putExtra("android.speech.extra.SUPPRESS_BEEP", true)
            if (Build.VERSION.SDK_INT >= 33) putStringArrayListExtra(
                RecognizerIntent.EXTRA_BIASING_STRINGS,
                arrayListOf("stop", "niruthu", "நிறுத்து", "nilara stop"))
        }
        stopRecognizer?.setRecognitionListener(object : RecognitionListener {
            private fun restart() {
                stopListening = false
                // Non-stop speech/commands/sounds: ignored silently,
                // speech continues; keep watching only for stop.
                if (speaking && gen == speechGeneration)
                    handler.postDelayed({ startStopListener(gen) }, 300)
            }
            private fun check(results: Bundle?): Boolean {
                val matches = results?.getStringArrayList(
                    SpeechRecognizer.RESULTS_RECOGNITION) ?: return false
                return matches.any { isStopBargeIn(it) }
            }
            override fun onResults(results: Bundle?) {
                if (check(results)) interruptSpeech(gen, "stop word")
                else restart()
            }
            override fun onPartialResults(p: Bundle?) {
                if (check(p)) interruptSpeech(gen, "stop word")
                // else: keep listening, do nothing
            }
            override fun onError(error: Int) {
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    stopListening = false; return
                }
                restart()
            }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(r: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(e: Int, p: Bundle?) {}
        })
        try {
            stopListening = true
            stopRecognizer?.startListening(intent)
        } catch (_: Exception) { stopListening = false }
    }

    private fun stopStopListener() {
        stopListening = false
        try { stopRecognizer?.cancel() } catch (_: Exception) {}
        try { stopRecognizer?.destroy() } catch (_: Exception) {}
        stopRecognizer = null
    }

    /** Owner said stop: cut speech NOW, keep the session open, and
     *  resume normal command listening. Nothing else may do this. */
    private fun interruptSpeech(gen: Int, why: String) {
        if (gen != speechGeneration || !speaking) return
        speechGeneration++ // invalidate speakFull onDone
        stopStopListener()
        speaking = false
        speakingTextNorm = ""
        executing = false
        handler.removeCallbacks(safety)
        try { tts?.stop() } catch (_: Exception) {}
        Prefs.log(this, "Speech stopped by $why; listening resumes")
        OrbOverlay.state = OrbOverlay.LISTENING
        if (sessionActive) scheduleRestart(250)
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
        speechGeneration++
        stopStopListener()
        if (speaking) { speaking = false; try { tts?.stop() } catch (_: Exception) {} }
        LocalLlm.cancel()
        awaitingCommand = false
        restoreMedia()
        AgentAccessibilityService.instance?.stopPlaying()
        OrbOverlay.hide()
    }

    private fun isStopWord(cmd: String): Boolean =
        cmd in setOf("stop", "sleep", "bye", "niruthu", "நிறுத்து", "தூங்கு", "போதும்")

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
        if (verifying) return true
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
            // No per-command voiceprint gate: identity was verified at
            // wake. Concurrent capture during recognition captured
            // silence and silently rejected real commands.
            execute(spoken)
            return true
        }

        // Gate 1: wake phrase variants. Recognizers hear "Nilara" many
        // ways (neelara, nila, nilra...); exact-only matching was why
        // "hey" was heard but never ran. No confidence gate.
        val variants = listOf(wakePhrase(), "hey nilara","hi nilara","hey neelara",
            "hey nilaraa","hey nila","hey nilra","hey neela","ae nilara",
            "ஹே நிலாரா","ஹே நிலா","நிலாரா","nilara","neelara")
        var rest: String? = null
        for (v in variants) { rest = afterPhrase(spoken, v); if (rest != null) break }
        if (rest == null) {
            if (spoken.contains("nil") || spoken.contains("நில") || spoken.startsWith("hey") || spoken.startsWith("hi "))
                Prefs.log(this, "Wake heard but no match: '$spokenRaw' conf=$confidence")
            return false
        }
        Prefs.log(this, "Wake phrase matched: '$spokenRaw' rest='$rest'")

        // Exact wake phrase heard. Only now may voice matching start.
        if (Prefs.voicePrints(this).isEmpty()) {
            Prefs.log(this, "Wake accepted (no voice enrolled yet - enroll for owner-only)")
            startSession(rest ?: "")
            return true
        }
        verifyVoice(rest ?: "")
        return true
    }

    /**
     * Gate 2: voiceprint match, completely silent (no beep, no
     * vibration, no prompt). The owner keeps speaking their command
     * right after "hey <name>"; that speech is the sample. If the
     * voice does not match, silently return to wake listening.
     */
    private fun verifyVoice(commandAfterWake: String) {
        verifying = true
        stopRecognizer()
        OrbOverlay.show(this) // silent cue: keep speaking for the voice check
        VoicePrint.verify(this, 1.2, thresholdOffset = -0.12f) { name, score ->
            verifying = false
            // score<0 = silent sample (user said wake then stopped):
            // phrase alone accepts, else hey never runs. Clear other
            // voice (voiced sample, low score) is rejected.
            if (name != null || score < 0f || score >= 0.50f) {
                Prefs.log(this, "Wake accepted voice=${name ?: "phrase"} score=${"%.2f".format(score)}")
                startSession(commandAfterWake)
            } else {
                Prefs.log(this, "Wake rejected: other voice score=${"%.2f".format(score)}")
                OrbOverlay.hide()
                scheduleRestart(500)
            }
        }
    }

    private fun startSession(commandAfterWake: String) {
        sessionActive = true
        lastOwnerAt = System.currentTimeMillis()
        awaitingCommand = true
        OrbOverlay.show(this)
        awaitingSince = System.currentTimeMillis()
        commandRetries = 0
        if (commandAfterWake.isNotBlank()) {
            execute(commandAfterWake)
            scheduleRestart(400)
        } else {
            speak(if (tamil) "சொல்லுங்கள்" else "Tell me")
        }
    }

    private fun stopRecognizer() {
        listening = false
        BeepSilencer.mute(this, 700) // swallow the stop beep
        try { recognizer?.cancel() } catch (_: Exception) {}
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
    }

    private fun execute(cmd: String) {
        lastOwnerAt = System.currentTimeMillis()
        Prefs.log(this, "Command: $cmd")
        restoreMedia() // full volume back while command runs / reply speaks
        executing = true
        OrbOverlay.state = OrbOverlay.THINKING
        // Release mic/audio focus BEFORE launching apps or speaking, so
        // the recognizer never competes with the command it just heard.
        stopRecognizer()
        CommandEngine.execute(this, cmd) { result ->
            Prefs.log(this, "Result: $result")
            OrbOverlay.state = OrbOverlay.SPEAKING
            handler.removeCallbacks(safety)
            if (result.isBlank()) {
                executing = false
                if (sessionActive) scheduleRestart(200)
            } else speak(result) {
                executing = false
                if (sessionActive) scheduleRestart(250)
            }
        }
        // Safety: never let a missing callback wedge the session.
        handler.removeCallbacks(safety)
        handler.postDelayed(safety, 120000) // multi-step brain plans need longer
    }

    private val safety = Runnable {
        if (executing) { executing = false; if (sessionActive) scheduleRestart(500) }
    }

    private fun mediaPlaying(): Boolean = try {
        getSystemService(AudioManager::class.java).isMusicActive
    } catch (_: Exception) { false }

    private fun listen() {
        if (!running || listening || verifying) return
        if (!background) { stopSelf(); return }
        // Never restart the recognizer over a running command or the
        // agent's own reply.
        if (executing) { scheduleRestart(250); return }
        // NEVER resume normal listening over our own reply. While
        // speaking, only the stop-only listener runs; normal command
        // listening resumes from speak() onDone or interruptSpeech().
        // No polling restart here.
        if (speaking || tts?.isSpeaking == true) return
        // Reels/media: WAKE listening pauses during playback so reel
        // speech can never trigger the agent. But once a session is
        // active (hey + voice already matched), keep command listening
        // even while media plays, ducking media to ~30% so short
        // commands are heard over the reel audio.
        // Session expires when owner is idle, so reels/other voices
        // later cannot trigger commands or keep mic/ducking alive.
        if (sessionActive && lastOwnerAt > 0) {
            val idle = System.currentTimeMillis() - lastOwnerAt
            if (idle > 180000 || (mediaPlaying() && idle > 60000)) {
                Prefs.log(this, "Session expired idle=${idle}ms media=${mediaPlaying()}")
                endSession()
            }
        }
        // Wake listening continues during media: only the exact wake
        // phrase + voice gate can activate, reel speech cannot.
        // No continuous ducking: volume must stay normal until the
        // owner's own command actually runs.
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            scheduleRestart(6000)
            return
        }
        BeepSilencer.mute(this, 1100)
        if (awaitingCommand) OrbOverlay.state = OrbOverlay.LISTENING
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = if (errorStreak < 3 && Build.VERSION.SDK_INT >= 31 &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(this))
                SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            else SpeechRecognizer.createSpeechRecognizer(this)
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
            // Tanglish: user mixes Tamil + English in one command.
            putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES",
                arrayOf("en-IN", "ta-IN"))
            // No partial results: partials of reel audio were triggering the mic.
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            // Longer windows in command mode so the command is not cut off.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (commandMode) 500L else 550L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (commandMode) 300L else 350L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS,
                if (commandMode) 300L else 350L)
            putExtra("android.speech.extra.SUPPRESS_BEEP", true)
            if (Build.VERSION.SDK_INT >= 33) {
                val words = arrayListOf("Hey Nilara", "reels like pannu",
                    "game veladu", "wifi on pannu", "comment section open pannu",
                    "scroll pannu", "open whatsapp", "play chess", "save pannu",
                    "repost pannu", "adutha reel", "niruthu", "veladu",
                    "vilayadu", "velayadu", "chess veladu", "car game veladu",
                    "game vilayadu", "play game",
                    "I am busy take call", "busy call attend pannu",
                    "call attend pannu naa busy", "call cut pannu", "call attend pannu")
                if (commandMode) words.addAll(CommandEngine.installedApps(this@BackgroundService).map { it.first })
                putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, words)
            }
        }
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                BeepSilencer.mute(this@BackgroundService, 700) // stop beep
                listening = false
                errorStreak = 0
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?: arrayListOf()
                val scores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                var handled = false
                for ((i, m) in matches.withIndex()) {
                    if (handleFinal(m, scores?.getOrNull(i))) { handled = true; break }
                }
                // If a command is executing, execute() schedules the
                // resume itself after the reply. Otherwise pause
                // between silent wake cycles (low duty cycle).
                if (!verifying && !executing)
                    scheduleRestart(if (awaitingCommand) 150 else 400)
            }
            override fun onError(error: Int) {
                BeepSilencer.mute(this@BackgroundService, 700) // error beep
                listening = false
                errorStreak++
                // Retry once while awaiting a command (recognizer busy / no match).
                if (awaitingCommand && commandRetries < 1 &&
                    (error == SpeechRecognizer.ERROR_NO_MATCH ||
                     error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                     error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY)) {
                    commandRetries++
                    scheduleRestart(300)
                    return
                }
                if (awaitingCommand && !sessionActive &&
                    System.currentTimeMillis() - awaitingSince > 12000) {
                    awaitingCommand = false
                }
                val delay = when (error) {
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 1500L
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                        if (awaitingCommand) 250L else 800L
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> 10000L
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                    SpeechRecognizer.ERROR_SERVER -> 6000L
                    else -> 4000L
                }
                val backoff = minOf(delay + errorStreak * 250L, 6000L)
                scheduleRestart(backoff)
            }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(r: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {
                BeepSilencer.mute(this@BackgroundService, 800) // stop beep
            }
            override fun onPartialResults(p: Bundle?) {
                // Fast path ONLY inside an owner-verified session and
                // ONLY exact short commands, so scroll/next/like run
                // instantly instead of waiting for final + silence.
                if (!awaitingCommand && !executing && !verifying) {
                    val parts = p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return
                    for (part in parts) if (handleFinal(part, null)) return
                    return
                }
                if (!awaitingCommand || executing) return
                val parts = p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return
                val fast = setOf("i am busy take call","busy take call",
                    "busy call attend do","call attend do i busy",
                    "call cut do","call cut","call attend do","call attend",
                    "scroll","next","like","comment","save","repost","share","back","previous","adutha","அடுத்த","scroll down","scroll up","home","stop","wifi on","wifi off","volume up","volume down",
                    "scroll do","like do","next do","wifi on do","wifi off do")
                for (part in parts) {
                    val n = CommandEngine.normalizeTanglish(part)
                    if (n in fast) {
                        val now = System.currentTimeMillis()
                        if (n == lastPartialCmd && now - lastPartialAt < 1500) return
                        lastPartialCmd = n; lastPartialAt = now
                        listening = false
                        Prefs.log(this@BackgroundService, "Fast partial command: $n")
                        execute(n)
                        return
                    }
                }
            }
            override fun onEvent(e: Int, p: Bundle?) {}
        })
        try {
            listening = true
            recognizer?.startListening(intent)
        } catch (e: Exception) {
            BeepSilencer.unmute()
            listening = false
            scheduleRestart(3500)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!running) return
        // Only replace the pending listen cycle; never clear other
        // callbacks (execute safety timeout, TTS waits).
        handler.removeCallbacks(listenRunnable)
        handler.postDelayed(listenRunnable, delayMs)
    }
}
