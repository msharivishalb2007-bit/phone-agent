package com.boss.phoneagent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import java.util.Locale

class MainActivity : ComponentActivity() {

    private lateinit var tts: TextToSpeech
    private var torchOn = false
    private var tamilMode = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.RECORD_AUDIO), 1
            )
        }
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) applyVoice()
        }
        setContent {
            var statusText by remember { mutableStateOf("மைக் அழுத்திப் பேசுங்கள்") }
            var listening by remember { mutableStateOf(false) }
            var tamil by remember { mutableStateOf(true) }

            MaterialTheme {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("Phone Agent", style = MaterialTheme.typography.headlineLarge)
                    Spacer(Modifier.height(16.dp))
                    Text(statusText)
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("English")
                        Switch(checked = tamil, onCheckedChange = {
                            tamil = it
                            tamilMode = it
                            applyVoice()
                            statusText = if (it) "தமிழில் பேசுங்கள்" else "Speak in English"
                            speak(if (it) "தமிழ் தேர்ந்தெடுக்கப்பட்டது" else "English selected")
                        })
                        Text("தமிழ்")
                    }
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = {
                            listening = true
                            statusText = if (tamil) "கேட்கிறேன்..." else "Listening..."
                            startListening(
                                onResult = { spoken ->
                                    listening = false
                                    statusText = (if (tamil) "நீங்கள் சொன்னது: " else "You said: ") + spoken
                                    handleCommand(spoken.lowercase())
                                },
                                onError = {
                                    listening = false
                                    statusText = if (tamil) "புரியவில்லை, மீண்டும் சொல்லுங்கள்"
                                                 else "I did not understand, please try again"
                                }
                            )
                        },
                        enabled = !listening
                    ) {
                        Text(if (listening) (if (tamil) "கேட்கிறேன்..." else "Listening...")
                             else (if (tamil) "🎤 பேசுங்கள்" else "🎤 Speak"))
                    }
                    Spacer(Modifier.height(16.dp))
                    OutlinedButton(onClick = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }) {
                        Text(if (tamil) "அணுகல் அமைப்புகளைத் திற" else "Open accessibility settings")
                    }
                    Spacer(Modifier.height(24.dp))
                    Text(
                        if (tamil) "முயற்சிக்கவும்: \"YouTube திற\", \"அடுத்தது\", \"லைக்\", \"பின்னாடி\", \"வீடு\", \"டார்ச்\""
                        else "Try: \"Open YouTube\", \"next\", \"like\", \"back\", \"home\", \"torch\"",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }

    private fun applyVoice() {
        if (!::tts.isInitialized) return
        val locale = if (tamilMode) Locale("ta", "IN") else Locale("en", "IN")
        tts.language = locale
        // Pick the most natural (network / highest quality) female voice available.
        val best: Voice? = tts.voices
            ?.filter { it.locale.language == locale.language }
            ?.maxByOrNull { v ->
                var score = v.quality
                if (!v.isNetworkConnectionRequired) score += 0
                if (v.name.contains("female", true) || v.name.contains("-f-", true)) score += 50
                if (v.name.contains("network", true) || v.name.contains("neural", true)) score += 30
                score
            }
        if (best != null) tts.voice = best
        tts.setSpeechRate(0.95f)
        tts.setPitch(1.05f)
    }

    private fun startListening(onResult: (String) -> Unit, onError: () -> Unit) {
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (tamilMode) "ta-IN" else "en-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, if (tamilMode) "ta-IN" else "en-IN")
        }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val matches = results?.getStringArrayList(
                    SpeechRecognizer.RESULTS_RECOGNITION
                )
                val spoken = matches?.firstOrNull()
                if (spoken != null) onResult(spoken) else onError()
                recognizer.destroy()
            }
            override fun onError(error: Int) { onError(); recognizer.destroy() }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        recognizer.startListening(intent)
    }

    private fun reply(tamil: String, english: String) =
        speak(if (tamilMode) tamil else english)

    private fun handleCommand(cmd: String) {
        val hand = AgentAccessibilityService.instance
        when {
            listOf("next","scroll","aduthadhu","adutha","அடுத்த","மேலே").any { it in cmd } -> {
                if (hand != null) { hand.scrollDown(); reply("அடுத்ததற்குச் சென்றேன்", "Moved to the next one") }
                else reply("முதலில் அணுகல் அமைப்பை இயக்குங்கள்", "Please turn on accessibility first")
            }
            listOf("like","லைக்","pidichiruku").any { it in cmd } -> {
                if (hand != null) { hand.doubleTapCenter(); reply("லைக் செய்தேன்", "Liked") }
                else reply("முதலில் அணுகல் அமைப்பை இயக்குங்கள்", "Please turn on accessibility first")
            }
            listOf("back","pinnaadi","பின்னாடி").any { it in cmd } -> hand?.goBack()
            listOf("home","veedu","வீடு").any { it in cmd } -> hand?.goHome()
            listOf("torch","velicham","விளக்கு","டார்ச்","light").any { it in cmd } -> toggleTorch()
            listOf("game","velayadu","விளையாடு").any { it in cmd } -> {
                startActivity(Intent(this, GameActivity::class.java))
            }
            listOf("youtube","whatsapp","instagram","chrome",
                   "யூடியூப்","வாட்ஸ்அப்","இன்ஸ்டாகிராம்").any { it in cmd } -> openAppByName(cmd)
            else -> reply("இந்தக் கட்டளையை இன்னும் கற்றுக்கொள்ளவில்லை",
                          "I have not learned this command yet")
        }
    }

    private fun openAppByName(cmd: String) {
        val apps = listOf(
            Triple(listOf("youtube","யூடியூப்"), "com.google.android.youtube", "https://www.youtube.com"),
            Triple(listOf("whatsapp","வாட்ஸ்அப்"), "com.whatsapp", "https://wa.me"),
            Triple(listOf("instagram","இன்ஸ்டாகிராம்"), "com.instagram.android", "https://www.instagram.com"),
            Triple(listOf("chrome"), "com.android.chrome", "https://www.google.com")
        )
        val app = apps.firstOrNull { (names, _, _) -> names.any { it in cmd } }
        if (app == null) {
            reply("அந்தச் செயலியைக் கண்டுபிடிக்க முடியவில்லை", "I could not find that app")
            return
        }
        val launch = packageManager.getLaunchIntentForPackage(app.second)
        if (launch != null) {
            startActivity(launch)
            reply("திறந்தேன்", "Opening it")
        } else {
            // Fallback: open in browser so the command still works.
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(app.third)))
                reply("உலாவியில் திறந்தேன்", "Opened it in the browser")
            } catch (e: Exception) {
                reply("அந்தச் செயலி இந்தத் தொலைபேசியில் இல்லை", "That app is not on this phone")
            }
        }
    }

    private fun toggleTorch() {
        val cameraManager = getSystemService(CameraManager::class.java)
        val cameraId = cameraManager.cameraIdList.firstOrNull() ?: return
        torchOn = !torchOn
        cameraManager.setTorchMode(cameraId, torchOn)
        if (torchOn) reply("டார்ச் இயக்கினேன்", "Torch turned on")
        else reply("டார்ச் அணைத்தேன்", "Torch turned off")
    }

    private fun speak(text: String) {
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "agent")
    }
}
