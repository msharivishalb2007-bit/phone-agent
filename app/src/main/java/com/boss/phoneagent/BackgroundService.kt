package com.boss.phoneagent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import com.boss.phoneagent.Prefs.tamil
import com.boss.phoneagent.Prefs.wakeName
import java.util.Locale

class BackgroundService : Service() {
    private var recognizer: SpeechRecognizer? = null
    private lateinit var tts: TextToSpeech
    private val handler = Handler(android.os.Looper.getMainLooper())
    private var awaitingCommand = false
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel("agent", "Phone Agent", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val notif = Notification.Builder(this, "agent")
            .setContentTitle("Phone Agent")
            .setContentText(if (tamil) "பின்னணியில் கேட்கிறேன்" else "Listening in background")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()
        startForeground(1, notif)
        tts = TextToSpeech(this) { s ->
            if (s == TextToSpeech.SUCCESS)
                tts.language = if (tamil) Locale("ta", "IN") else Locale("en", "IN")
        }
        running = true
        listen()
    }

    override fun onDestroy() {
        running = false
        recognizer?.destroy()
        if (::tts.isInitialized) tts.shutdown()
        super.onDestroy()
    }

    private fun speak(text: String) {
        if (::tts.isInitialized) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "agent")
    }

    private fun listen() {
        if (!running) return
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (tamil) "ta-IN" else "en-IN")
        }
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.lowercase() ?: ""
                val wake = wakeName.lowercase()
                when {
                    awaitingCommand && spoken.isNotBlank() -> {
                        awaitingCommand = false
                        CommandEngine.execute(this@BackgroundService, spoken) { speak(it) }
                    }
                    wake.isNotBlank() && spoken.contains(wake) -> {
                        val rest = spoken.substringAfter(wake).trim()
                        if (rest.isBlank()) {
                            awaitingCommand = true
                            speak(if (tamil) "சொல்லுங்கள்" else "Yes, tell me")
                        } else CommandEngine.execute(this@BackgroundService, rest) { speak(it) }
                    }
                }
                restart()
            }
            override fun onError(error: Int) { restart() }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(r: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(e: Int, p: Bundle?) {}
        })
        try { recognizer?.startListening(intent) } catch (e: Exception) { restart() }
    }
    private fun restart() {
        if (running) handler.postDelayed({ listen() }, 700)
    }
}
