package com.boss.phoneagent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.boss.phoneagent.Prefs.activeSession
import com.boss.phoneagent.Prefs.allApps
import com.boss.phoneagent.Prefs.background
import com.boss.phoneagent.Prefs.enabledApps
import com.boss.phoneagent.Prefs.tamil
import com.boss.phoneagent.Prefs.voiceLock
import com.boss.phoneagent.Prefs.wakeName
import java.util.Locale

class MainActivity : ComponentActivity() {
    private lateinit var tts: TextToSpeech

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 1)
        tts = TextToSpeech(this) { s -> if (s == TextToSpeech.SUCCESS) applyVoice() }
        setContent { AppUi() }
    }

    private fun applyVoice() {
        if (!::tts.isInitialized) return
        val locale = if (tamil) Locale("ta", "IN") else Locale("en", "IN")
        tts.language = locale
        val best = tts.voices?.filter { it.locale.language == locale.language }
            ?.maxByOrNull { v ->
                var score = v.quality
                if (v.name.contains("female", true)) score += 50
                if (v.name.contains("network", true) || v.name.contains("neural", true)) score += 30
                score
            }
        if (best != null) tts.voice = best
        tts.setSpeechRate(0.95f); tts.setPitch(1.05f)
    }
    private fun speak(text: String) {
        if (::tts.isInitialized) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "agent")
    }
    private fun listen(onResult: (String) -> Unit, onError: () -> Unit) {
        val rec = SpeechRecognizer.createSpeechRecognizer(this)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (tamil) "ta-IN" else "en-IN")
        }
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onResults(r: Bundle?) {
                val s = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (s != null) onResult(s) else onError(); rec.destroy()
            }
            override fun onError(e: Int) { onError(); rec.destroy() }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(r: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(e: Int, p: Bundle?) {}
        })
        rec.startListening(intent)
    }

    @Composable
    private fun AppUi() {
        var tab by remember { mutableIntStateOf(0) }
        var isTamil by remember { mutableStateOf(tamil) }
        fun t(ta: String, en: String) = if (isTamil) ta else en
        MaterialTheme {
            Scaffold(bottomBar = {
                NavigationBar {
                    listOf(t("முகப்பு","Home"), t("அமைப்புகள்","Settings"),
                           t("அமர்வுகள்","Sessions"), t("பணிகள்","Tasks"))
                        .forEachIndexed { i, label ->
                            NavigationBarItem(selected = tab == i, onClick = { tab = i },
                                icon = { Text(listOf("🏠","⚙","◉","✓")[i]) },
                                label = { Text(label) })
                        }
                }
            }) { pad ->
                Column(Modifier.fillMaxSize().padding(pad).padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Phone Agent", style = MaterialTheme.typography.headlineMedium,
                            modifier = Modifier.weight(1f))
                        Text("English")
                        Switch(checked = isTamil, onCheckedChange = {
                            isTamil = it; tamil = it; applyVoice()
                            speak(if (it) "தமிழ் தேர்ந்தெடுக்கப்பட்டது" else "English selected")
                        })
                        Text("தமிழ்")
                    }
                    Spacer(Modifier.height(12.dp))
                    when (tab) {
                        0 -> HomeTab(::t)
                        1 -> SettingsTab(::t)
                        2 -> SessionsTab(::t)
                        else -> TasksTab(::t)
                    }
                }
            }
        }
    }

    @Composable
    private fun HomeTab(t: (String, String) -> String) {
        var status by remember { mutableStateOf(t("மைக் அழுத்திப் பேசுங்கள்", "Tap the mic and speak")) }
        var listening by remember { mutableStateOf(false) }
        var typed by remember { mutableStateOf("") }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(status); Spacer(Modifier.height(16.dp))
            Button(onClick = {
                listening = true; status = t("கேட்கிறேன்...", "Listening...")
                listen({ spoken ->
                    listening = false
                    status = t("நீங்கள் சொன்னது: ", "You said: ") + spoken
                    CommandEngine.execute(this@MainActivity, spoken) { speak(it) }
                }, { listening = false; status = t("புரியவில்லை", "I did not understand") })
            }, enabled = !listening) { Text(t("🎤 பேசுங்கள்", "🎤 Speak")) }
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(typed, { typed = it },
                label = { Text(t("கட்டளை எழுதுங்கள்", "Type a command")) },
                modifier = Modifier.fillMaxWidth())
            Button(onClick = {
                if (typed.isNotBlank()) CommandEngine.execute(this@MainActivity, typed) { speak(it) }
            }) { Text(t("செய்", "Do it")) }
            Spacer(Modifier.height(16.dp))
            OutlinedButton(onClick = {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }) { Text(t("அணுகல் அமைப்புகளைத் திற", "Open accessibility settings")) }
            Spacer(Modifier.height(12.dp))
            Text(t("எந்தச் செயலியிலும்: \"caption முழுவதும் நகலெடு\", \"திரையைப் படி\", \"Beach Buggy திற\", \"விளையாடு\"",
                   "In any app: \"copy full caption\", \"read screen\", \"open Beach Buggy\", \"play\""),
                style = MaterialTheme.typography.bodySmall)
        }
    }

    @Composable
    private fun SettingsTab(t: (String, String) -> String) {
        var all by remember { mutableStateOf(allApps) }
        var enabled by remember { mutableStateOf(enabledApps) }
        var bg by remember { mutableStateOf(background) }
        var wake by remember { mutableStateOf(wakeName) }
        var lock by remember { mutableStateOf(voiceLock) }
        var voices by remember { mutableStateOf(Prefs.voices(this)) }
        var voiceName by remember { mutableStateOf("") }
        val apps = remember { CommandEngine.installedApps(this) }
        LazyColumn {
            item {
                Text(t("செயலி அணுகல்", "App Access"), style = MaterialTheme.typography.titleLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(t("எல்லாச் செயலிகளும்", "All apps"), Modifier.weight(1f))
                    Switch(all, { all = it; allApps = it })
                }
            }
            items(apps) { (label, pkg) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f))
                    Switch(checked = all || pkg in enabled, enabled = !all, onCheckedChange = { on ->
                        enabled = if (on) enabled + pkg else enabled - pkg
                        enabledApps = enabled
                    })
                }
            }
            item {
                Spacer(Modifier.height(20.dp))
                Text(t("பின்னணி முறை", "Background mode"), style = MaterialTheme.typography.titleLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(t("பின்னணியில் இயங்கு", "Run in background"), Modifier.weight(1f))
                    Switch(bg, { on ->
                        bg = on; background = on
                        val i = Intent(this@MainActivity, BackgroundService::class.java)
                        if (on) ContextCompat.startForegroundService(this@MainActivity, i)
                        else stopService(i)
                    })
                }
                OutlinedTextField(wake, { wake = it; wakeName = it },
                    label = { Text(t("எழுப்பும் பெயர்", "Wake name")) },
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(20.dp))
                Text(t("குரல் பாதுகாப்பு", "Voice security"), style = MaterialTheme.typography.titleLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(t("பதிவு செய்த குரல் மட்டும்", "Enrolled voices only"), Modifier.weight(1f))
                    Switch(lock, { lock = it; voiceLock = it })
                }
                OutlinedTextField(voiceName, { voiceName = it },
                    label = { Text(t("குரல் பெயர்", "Voice name")) },
                    modifier = Modifier.fillMaxWidth())
                Button(onClick = {
                    listen({ phrase ->
                        val name = voiceName.ifBlank { "Voice ${voices.size + 1}" }
                        voices = voices + "$name|$phrase"
                        Prefs.saveVoices(this@MainActivity, voices)
                        speak(t("குரல் பதிவு செய்யப்பட்டது", "Voice enrolled"))
                    }, {})
                }) { Text(t("🎤 குரலைப் பதிவு செய்", "🎤 Enroll voice")) }
                voices.forEach { v ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(v.substringBefore("|"), Modifier.weight(1f))
                        TextButton(onClick = {
                            voices = voices - v; Prefs.saveVoices(this@MainActivity, voices)
                        }) { Text(t("நீக்கு", "Remove")) }
                    }
                }
            }
        }
    }

    @Composable
    private fun SessionsTab(t: (String, String) -> String) {
        var sessions by remember { mutableStateOf(Prefs.sessions(this)) }
        var title by remember { mutableStateOf("") }
        var wake by remember { mutableStateOf("") }
        var picked by remember { mutableStateOf<Set<String>>(emptySet()) }
        var active by remember { mutableStateOf(activeSession) }
        val apps = remember { CommandEngine.installedApps(this) }
        LazyColumn {
            item {
                Text(t("புதிய அமர்வு", "New session"), style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(title, { title = it },
                    label = { Text(t("தலைப்பு (எ.கா. Study Mode)", "Title (e.g. Study Mode)")) },
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(wake, { wake = it },
                    label = { Text(t("எழுப்பும் சொற்றொடர்", "Wake phrase")) },
                    modifier = Modifier.fillMaxWidth())
                Text(t("அனுமதிக்கப்பட்ட செயலிகளைத் தேர்ந்தெடுங்கள்", "Pick allowed apps"))
            }
            items(apps) { (label, pkg) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f))
                    Checkbox(pkg in picked, { on -> picked = if (on) picked + pkg else picked - pkg })
                }
            }
            item {
                Button(onClick = {
                    if (title.isNotBlank()) {
                        sessions = sessions + Session(title.trim(),
                            wake.ifBlank { "enable ${title.trim()}" }, picked)
                        Prefs.saveSessions(this@MainActivity, sessions)
                        title = ""; wake = ""; picked = emptySet()
                    }
                }) { Text(t("அமர்வை உருவாக்கு", "Create session")) }
                Spacer(Modifier.height(20.dp))
                Text(t("உங்கள் அமர்வுகள்", "Your sessions"), style = MaterialTheme.typography.titleLarge)
            }
            items(sessions) { s ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.title); Text(s.wake, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(active.equals(s.title, true), { on ->
                        active = if (on) s.title else ""; activeSession = active
                    })
                    TextButton(onClick = {
                        sessions = sessions - s; Prefs.saveSessions(this@MainActivity, sessions)
                    }) { Text(t("நீக்கு", "Delete")) }
                }
            }
        }
    }

    @Composable
    private fun TasksTab(t: (String, String) -> String) {
        val tasks = listOf(
            t("திரையைப் படித்து விளக்கு", "Read screen and explain") to "read screen",
            t("முழு உரையையும் நகலெடு", "Copy full text") to "copy full",
            t("நகலை ஒட்டு", "Paste copied text") to "paste",
            t("அறிவிப்புகளைப் படி", "Read notifications") to "notification",
            t("பேட்டரி நிலை", "Battery level") to "battery",
            t("மொழிபெயர்", "Translate screen") to "translate",
            t("விளையாடு (மனிதனைப் போல)", "Play game (human-like)") to "play",
            t("விளையாடுவதை நிறுத்து", "Stop playing") to "stop playing",
            t("அவசர அழைப்பு", "Emergency call") to "emergency"
        )
        LazyColumn {
            items(tasks) { (label, cmd) ->
                Button(onClick = { CommandEngine.execute(this@MainActivity, cmd) { speak(it) } },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) { Text(label) }
            }
            item {
                Spacer(Modifier.height(16.dp))
                Text(t("கட்டளை வரலாறு", "Command history"), style = MaterialTheme.typography.titleLarge)
            }
            items(Prefs.history(this@MainActivity)) { h -> Text(h, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
