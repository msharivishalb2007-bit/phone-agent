package com.boss.phoneagent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.boss.phoneagent.Prefs.tamil

/**
 * Push-to-talk: opened from the background notification "Speak command"
 * action. Listens for ONE command, executes it, speaks the result, closes.
 * Reliable fallback when background wake listening fails.
 */
class VoiceActivity : ComponentActivity() {
    private var tts: TextToSpeech? = null
    private var rec: SpeechRecognizer? = null
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = AgentVoice.create(this) { ready, _ -> tts = ready }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.RECORD_AUDIO), 2)
            toast(if (tamil) "மைக் அனுமதி கொடுங்கள்" else "Please allow microphone permission")
            finishSoon()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast(if (tamil) "குரல் அறிதல் இல்லை" else "Speech recognition is not available")
            Prefs.log(this, "VoiceActivity recognizer unavailable")
            finishSoon()
            return
        }
        // Voiceprint first: only an enrolled voice may command. No phrase key.
        toast(if (tamil) "உங்கள் குரலைச் சரிபார்க்கிறேன், பேசுங்கள்"
              else "Verifying your voice, please speak")
        VoicePrint.verify(this, 2.0) { name, score ->
            if (name == null) {
                val msg = if (Prefs.voicePrints(this).isEmpty())
                    if (tamil) "முதலில் குரலைப் பதிவு செய்யுங்கள்" else "Please enroll your voice first"
                else if (tamil) "குரல் பொருந்தவில்லை" else "Voice did not match"
                Prefs.log(this, "Push-to-talk voice rejected score=${"%.2f".format(score)}")
                toast(msg); speak(msg); finishSoon()
            } else {
                Prefs.log(this, "Push-to-talk voice matched: $name ${"%.2f".format(score)}")
                toast(if (tamil) "கட்டளை சொல்லுங்கள்" else "Speak your command")
                listenOnce()
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun speak(text: String) {
        // Full reply; finishSoon waits for utterance done, never 1.8s cut.
        AgentVoice.speakFull(this, tts, text) { finishNow() }
    }

    private fun listenOnce() {
        rec = SpeechRecognizer.createSpeechRecognizer(this)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (tamil) "ta-IN" else "en-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, if (tamil) "ta-IN" else "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1200L)
            putExtra("android.speech.extra.SUPPRESS_BEEP", true)
        }
        rec?.setRecognitionListener(object : RecognitionListener {
            override fun onResults(r: Bundle?) {
                BeepSilencer.mute(this@VoiceActivity, 700)
                val spoken = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                if (spoken.isNullOrBlank()) {
                    onError(SpeechRecognizer.ERROR_NO_MATCH); return
                }
                Prefs.log(this@VoiceActivity, "Push-to-talk heard: $spoken")
                // Launch results are async (verified on screen), so wait
                // for the callback; timeout fallback closes the activity.
                try { rec?.destroy() } catch (_: Exception) {}
                window.decorView.postDelayed({ finishSoon() }, 9000)
                CommandEngine.execute(this@VoiceActivity, spoken) { result ->
                    Prefs.log(this@VoiceActivity, "Push-to-talk result: $result")
                    toast(result)
                    speak(result)
                    finishSoon()
                }
            }
            override fun onError(e: Int) {
                BeepSilencer.mute(this@VoiceActivity, 700)
                if (done) return
                val msg = when (e) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        if (tamil) "மைக் அனுமதி இல்லை" else "Microphone permission missing"
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                    SpeechRecognizer.ERROR_SERVER ->
                        if (tamil) "இணையம் இல்லை" else "No internet for voice recognition"
                    else -> if (tamil) "புரியவில்லை, மீண்டும் முயற்சிக்கவும்"
                            else "I did not understand, please try again"
                }
                Prefs.log(this@VoiceActivity, "Push-to-talk error $e")
                toast(msg); speak(msg)
                finishSoon()
            }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(r: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() { BeepSilencer.mute(this@VoiceActivity, 800) }
            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(e: Int, p: Bundle?) {}
        })
        try {
            BeepSilencer.mute(this, 1100)
            rec?.startListening(intent)
        } catch (e: Exception) {
            BeepSilencer.unmute()
            Prefs.log(this, "VoiceActivity start failed: ${e.message}")
            finishSoon()
        }
    }

    private fun finishSoon() {
        // Wait for speech to finish (speakFull calls finishNow).
        // Safety: close after 30s if engine stuck.
        try { rec?.destroy() } catch (_: Exception) {}
        window.decorView.postDelayed({ finishNow() }, 30000)
    }
    private fun finishNow() {
        if (done) return
        done = true
        try { rec?.destroy() } catch (_: Exception) {}
        tts?.shutdown()
        finish()
    }

    override fun onDestroy() {
        try { rec?.destroy() } catch (_: Exception) {}
        super.onDestroy()
    }
}
