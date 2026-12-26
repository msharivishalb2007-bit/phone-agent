package com.boss.phoneagent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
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

// Idhu dhaan agent oda MOOLAI + VA AI.
// Pesuradha kekum, command puriyum, kai (Accessibility) vechu velai seyyum, reply pesum.
class MainActivity : ComponentActivity() {

    private lateinit var tts: TextToSpeech
    private var torchOn = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Mic permission kekuradhu
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.RECORD_AUDIO), 1
            )
        }

        // Agent pesuradhukku (Text to Speech)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts.language = Locale("ta", "IN")
            }
        }

        setContent {
            var statusText by remember { mutableStateOf("Mic press panni pesunga boss") }
            var listening by remember { mutableStateOf(false) }
            var tamil by remember { mutableStateOf(true) } // ON = Tamil, OFF = English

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
                            tts.language = if (it) Locale("ta", "IN") else Locale("en", "IN")
                            statusText = if (it) "தமிழில் பேசுங்கள்" else "Speak in English"
                        })
                        Text("தமிழ்")
                    }
                    Spacer(Modifier.height(16.dp))

                    Button(
                        onClick = {
                            listening = true
                            statusText = "Kekuren..."
                            startListening(
                                onResult = { spoken ->
                                    listening = false
                                    statusText = "Neenga sonnadhu: $spoken"
                                    handleCommand(spoken.lowercase())
                                },
                                onError = {
                                    listening = false
                                    statusText = "Puriyala boss, marupadiyum sollunga"
                                }
                            )
                        },
                        enabled = !listening
                    ) {
                        Text(if (listening) "Kekuren..." else "🎤 Pesunga")
                    }

                    Spacer(Modifier.height(16.dp))

                    OutlinedButton(onClick = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }) {
                        Text("Accessibility settings open pannu")
                    }

                    Spacer(Modifier.height(24.dp))
                    Text(
                        "Try pannunga: \"YouTube open pannu\", \"next\", \"like\", \"back\", \"home\", \"torch on\"",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }

    // Voice kekura velai
    private fun startListening(onResult: (String) -> Unit, onError: () -> Unit) {
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ta-IN")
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

    // Command purinjitu velai seyyura idam. Pudhu command add panna inga dhaan.
    private fun handleCommand(cmd: String) {
        val hand = AgentAccessibilityService.instance
        when {
            listOf("next","scroll","aduthadhu","adutha","அடுத்த","மேலே").any { it in cmd } -> {
                hand?.scrollDown() ?: speak("First accessibility on pannunga boss")
            }
            listOf("like","லைக்","pidichiruku").any { it in cmd } -> {
                hand?.doubleTapCenter() ?: speak("First accessibility on pannunga boss")
            }
            listOf("back","pinnaadi","பின்னாடி").any { it in cmd } -> hand?.goBack()
            listOf("home","veedu","வீடு").any { it in cmd } -> hand?.goHome()
            listOf("torch","velicham","விளக்கு","light").any { it in cmd } -> toggleTorch()
            listOf("open","thora","thira","திற","open pannu").any { it in cmd } || listOf("youtube","whatsapp","instagram","chrome").any { it in cmd } -> openAppByName(cmd)
            listOf("game","velayadu","விளையாடு").any { it in cmd } -> {
                startActivity(Intent(this, GameActivity::class.java))
            }
            else -> speak("Indha command innum kathukala boss")
        }
    }

    private fun openAppByName(cmd: String) {
        // App name -> package name. Pudhu app add panna inga oru line.
        val apps = mapOf(
            "youtube" to "com.google.android.youtube",
            "whatsapp" to "com.whatsapp",
            "instagram" to "com.instagram.android",
            "chrome" to "com.android.chrome"
        )
        val pkg = apps.entries.firstOrNull { it.key in cmd }?.value
        if (pkg == null) {
            speak("Andha app kandupudikala boss")
            return
        }
        val launch = packageManager.getLaunchIntentForPackage(pkg)
        if (launch != null) startActivity(launch)
        else speak("Andha app phone-la illa boss")
    }

    private fun toggleTorch() {
        val cameraManager = getSystemService(CameraManager::class.java)
        val cameraId = cameraManager.cameraIdList.firstOrNull() ?: return
        torchOn = !torchOn
        cameraManager.setTorchMode(cameraId, torchOn)
        speak(if (torchOn) "Torch on panniten" else "Torch off panniten")
    }

    private fun speak(text: String) {
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "agent")
    }
}
