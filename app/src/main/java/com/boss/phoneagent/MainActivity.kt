package com.boss.phoneagent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.boss.phoneagent.Prefs.activeSession
import com.boss.phoneagent.Prefs.allApps
import com.boss.phoneagent.Prefs.background
import com.boss.phoneagent.Prefs.chosenVoice
import com.boss.phoneagent.Prefs.enabledApps
import com.boss.phoneagent.Prefs.tamil
import com.boss.phoneagent.Prefs.voiceLock
import com.boss.phoneagent.Prefs.voiceThreshold
import com.boss.phoneagent.Prefs.wakeName
import java.util.Locale

private val BgTop = Color(0xFF0B1026)
private val BgBottom = Color(0xFF05070F)
private val Violet = Color(0xFF7C4DFF)
private val Cyan = Color(0xFF00E5FF)
private val Glass = Color(0x1FFFFFFF)
private val GlassBorder = Color(0x33FFFFFF)
private val TextMain = Color(0xFFF4F6FF)
private val TextDim = Color(0xFF9AA3C7)
private val AccentGradient = Brush.linearGradient(listOf(Violet, Cyan))

class MainActivity : ComponentActivity() {
    private lateinit var tts: TextToSpeech
    private var resumeTick by mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        resumeTick++ // re-check overlay permission after returning from Settings
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNeededPermissions()
        tts = TextToSpeech(this) { s -> if (s == TextToSpeech.SUCCESS) applyVoice() }
        setContent { AppUi() }
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) perms.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        if (perms.isNotEmpty()) ActivityCompat.requestPermissions(this, perms.toTypedArray(), 1)
    }

    private fun applyVoice() = AgentVoice.apply(this, if (::tts.isInitialized) tts else null)
    private fun speak(text: String) {
        if (::tts.isInitialized) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "agent")
    }
    private fun listen(onResult: (String) -> Unit, onError: () -> Unit) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            requestNeededPermissions()
            speak(if (tamil) "மைக் அனுமதி கொடுங்கள்" else "Please allow microphone permission")
            Prefs.log(this, "In-app mic permission missing")
            onError(); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            speak(if (tamil) "குரல் அறிதல் இல்லை" else "Speech recognition is not available")
            Prefs.log(this, "In-app recognizer unavailable")
            onError(); return
        }
        val rec = SpeechRecognizer.createSpeechRecognizer(this)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (tamil) "ta-IN" else "en-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, if (tamil) "ta-IN" else "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1200L)
        }
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onResults(r: Bundle?) {
                val s = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                Prefs.log(this@MainActivity, "In-app heard: $s")
                if (!s.isNullOrBlank()) onResult(s) else onError(); rec.destroy()
            }
            override fun onError(e: Int) {
                Prefs.log(this@MainActivity, "In-app mic error $e")
                val msg = when (e) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        if (tamil) "மைக் அனுமதி இல்லை" else "Microphone permission missing"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                    SpeechRecognizer.ERROR_SERVER ->
                        if (tamil) "இணையம் இல்லை" else "No internet for voice recognition"
                    else -> if (tamil) "புரியவில்லை" else "I did not understand"
                }
                speak(msg)
                onError(); rec.destroy()
            }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(r: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(e: Int, p: Bundle?) {}
        })
        try { rec.startListening(intent) } catch (e: Exception) {
            Prefs.log(this, "In-app startListening failed: ${e.message}")
            onError()
        }
    }

    // ---------- premium glass components ----------
    @Composable
    private fun GlassCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
        Column(
            modifier.clip(RoundedCornerShape(20.dp))
                .background(Glass)
                .border(1.dp, GlassBorder, RoundedCornerShape(20.dp))
                .padding(16.dp),
            content = content
        )
    }

    @Composable
    private fun GradientButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(if (enabled) AccentGradient else Brush.linearGradient(listOf(Color.Gray, Color.DarkGray)))
                .clickable(enabled = enabled) { onClick() }
                .padding(vertical = 14.dp),
            contentAlignment = Alignment.Center
        ) { Text(text, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp) }
    }

    @Composable
    private fun AgentSwitch(checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White, checkedTrackColor = Violet,
                uncheckedThumbColor = TextDim, uncheckedTrackColor = Color(0xFF232946),
                uncheckedBorderColor = GlassBorder))
    }

    @Composable
    private fun AgentField(value: String, onChange: (String) -> Unit, label: String) {
        OutlinedTextField(value, onChange, label = { Text(label, color = TextDim) },
            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = TextMain, unfocusedTextColor = TextMain,
                focusedBorderColor = Cyan, unfocusedBorderColor = GlassBorder,
                cursorColor = Cyan, focusedContainerColor = Glass, unfocusedContainerColor = Glass))
    }

    @Composable
    private fun SectionTitle(text: String) {
        Text(text, color = TextMain, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        Spacer(Modifier.height(8.dp))
    }

    @Composable
    private fun AppUi() {
        var tab by remember { mutableIntStateOf(0) }
        var isTamil by remember { mutableStateOf(tamil) }
        fun t(ta: String, en: String) = if (isTamil) ta else en
        val darkScheme = darkColorScheme(
            primary = Violet, secondary = Cyan, background = BgBottom,
            surface = Color(0xFF11162E), onBackground = TextMain, onSurface = TextMain)
        MaterialTheme(colorScheme = darkScheme) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(BgTop, BgBottom)))) {
                Scaffold(containerColor = Color.Transparent, bottomBar = {
                    NavigationBar(containerColor = Color(0xE611162E)) {
                        val labels = listOf(t("முகப்பு","Home"), t("அமர்வுகள்","Sessions"),
                            t("அமைப்புகள்","Settings"), t("பணிகள்","Tasks"))
                        val icons = listOf("⌂", "◉", "⚙", "✓")
                        labels.forEachIndexed { i, label ->
                            NavigationBarItem(selected = tab == i, onClick = { tab = i },
                                icon = { Text(icons[i], fontSize = 20.sp,
                                    color = if (tab == i) Cyan else TextDim) },
                                label = { Text(label, color = if (tab == i) TextMain else TextDim) },
                                colors = NavigationBarItemDefaults.colors(
                                    indicatorColor = Color(0x337C4DFF)))
                        }
                    }
                }) { pad ->
                    Column(Modifier.fillMaxSize().padding(pad).padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Phone Agent", color = TextMain,
                                    fontWeight = FontWeight.ExtraBold, fontSize = 26.sp)
                                Text(t("உங்கள் குரல் உதவியாளர்", "Your voice assistant"),
                                    color = TextDim, fontSize = 13.sp)
                            }
                            Text("English", color = TextDim, fontSize = 13.sp)
                            AgentSwitch(isTamil) {
                                isTamil = it; tamil = it; applyVoice()
                                speak(if (it) "தமிழ் தேர்ந்தெடுக்கப்பட்டது" else "English selected")
                            }
                            Text("தமிழ்", color = TextMain, fontSize = 13.sp)
                        }
                        Spacer(Modifier.height(14.dp))
                        when (tab) {
                            0 -> HomeTab(::t)
                            1 -> SessionsTab(::t)
                            2 -> SettingsTab(::t, resumeTick)
                            else -> TasksTab(::t)
                        }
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
        LazyColumn(horizontalAlignment = Alignment.CenterHorizontally) {
            item {
                Spacer(Modifier.height(10.dp))
                // glowing gradient mic orb
                Box(Modifier.size(150.dp).clip(CircleShape)
                    .background(AccentGradient)
                    .border(2.dp, GlassBorder, CircleShape)
                    .clickable(enabled = !listening) {
                        listening = true
                        status = t("குரலைச் சரிபார்க்கிறேன், பேசுங்கள்...",
                                   "Verifying your voice, please speak...")
                        VoicePrint.verify(this@MainActivity, 2.0) { name, score ->
                          if (name == null) {
                            listening = false
                            status = t("குரல் பொருந்தவில்லை", "Voice did not match")
                            speak(status)
                          } else {
                            status = t("கேட்கிறேன்...", "Listening...")
                        listen({ spoken ->
                            listening = false
                            status = t("நீங்கள் சொன்னது: ", "You said: ") + spoken
                            CommandEngine.execute(this@MainActivity, spoken) { speak(it) }
                        }, { listening = false; status = t("புரியவில்லை", "I did not understand") })
                          }
                        }
                    }, contentAlignment = Alignment.Center) {
                    Text(if (listening) "●" else "🎤", fontSize = 52.sp, color = Color.White)
                }
                Spacer(Modifier.height(16.dp))
                Text(status, color = TextMain, fontSize = 16.sp)
                Spacer(Modifier.height(20.dp))
                GlassCard(Modifier.fillMaxWidth()) {
                    AgentField(typed, { typed = it }, t("கட்டளை எழுதுங்கள்", "Type a command"))
                    Spacer(Modifier.height(10.dp))
                    GradientButton(t("செய்", "Do it")) {
                        if (typed.isNotBlank()) CommandEngine.execute(this@MainActivity, typed) { speak(it) }
                    }
                }
                Spacer(Modifier.height(14.dp))
                GlassCard(Modifier.fillMaxWidth()) {
                    Text(t("அணுகல் அமைப்பு", "Accessibility"), color = TextMain,
                        fontWeight = FontWeight.Bold)
                    Text(t("எல்லாச் செயலிகளிலும் பணி செய்ய இதை இயக்குங்கள்",
                           "Turn this on so tasks work in every app"), color = TextDim, fontSize = 13.sp)
                    Spacer(Modifier.height(10.dp))
                    GradientButton(t("அணுகல் அமைப்புகளைத் திற", "Open accessibility settings")) {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(t("எந்தச் செயலியிலும்: \"caption முழுவதும் நகலெடு\", \"திரையைப் படி\", \"Beach Buggy திற\", \"விளையாடு\"",
                       "In any app: \"copy full caption\", \"read screen\", \"open Beach Buggy\", \"play\""),
                    color = TextDim, fontSize = 13.sp)
            }
        }
    }

    @Composable
    private fun SettingsTab(t: (String, String) -> String, resumeTick: Int = 0) {
        var all by remember { mutableStateOf(allApps) }
        var enabled by remember { mutableStateOf(enabledApps) }
        var bg by remember { mutableStateOf(background) }
        var wake by remember { mutableStateOf(wakeName) }
        var lock by remember { mutableStateOf(voiceLock) }
        var prints by remember { mutableStateOf(Prefs.voicePrints(this)) }
        var voiceName by remember { mutableStateOf("") }
        var enrolling by remember { mutableStateOf(false) }
        var enrollStatus by remember { mutableStateOf("") }
        var threshold by remember { mutableStateOf(voiceThreshold) }
        val apps = remember { CommandEngine.installedApps(this) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    SectionTitle(t("பின்னணி முறை", "Background mode"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(t("பின்னணியில் இயங்கு", "Run in background"), color = TextMain)
                            Text(t("அமைதியாகக் கேட்கும். \"Hey\" + பெயரை ஒருமுறை உங்கள் குரலில் சொல்லுங்கள்; பின் திரை அணையும் வரை அல்லது நிறுத்து என்று சொல்லும் வரை கட்டளைகள் தொடரலாம். மற்ற ஒலிகள் புறக்கணிக்கப்படும்.",
                                   "Listens silently. Say \"Hey\" + wake name once in your voice; then keep giving commands until the screen turns off or you say stop. All other sounds are ignored."),
                                color = TextDim, fontSize = 12.sp)
                        }
                        AgentSwitch(bg) { on ->
                            if (on) requestNeededPermissions()
                            bg = on; background = on
                            val i = Intent(this@MainActivity, BackgroundService::class.java)
                            if (on) ContextCompat.startForegroundService(this@MainActivity, i)
                            else stopService(i)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    AgentField(wake, { wake = it; wakeName = it }, t("எழுப்பும் பெயர்", "Wake name"))
                }
            }
            item {
                val overlayOk = remember(resumeTick) { AppLauncher.canOverlay(this@MainActivity) }
                GlassCard(Modifier.fillMaxWidth()) {
                    SectionTitle(t("செயலிகளைத் திறக்கும் அனுமதி", "Permission to open apps"))
                    Text(
                        if (overlayOk)
                            t("அனுமதி உள்ளது. பின்னணியிலிருந்து செயலிகள் திறக்கும்.",
                              "Allowed. Apps will open from the background.")
                        else
                            t("பின்னணியிலிருந்து WhatsApp போன்ற செயலிகளைத் திறக்க, 'மற்ற செயலிகளின் மேல் காட்டு' அனுமதி கொடுங்கள்.",
                              "To open apps like WhatsApp from the background, allow 'Display over other apps'."),
                        color = TextDim, fontSize = 13.sp)
                    Spacer(Modifier.height(10.dp))
                    GradientButton(t("அனுமதி கொடு", "Grant permission")) {
                        try {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:$packageName")))
                        } catch (e: Exception) {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                        }
                    }
                    if (Build.VERSION.SDK_INT >= 34) {
                        Spacer(Modifier.height(10.dp))
                        GradientButton(t("முழுத்திரை அறிவிப்பு அனுமதி", "Full-screen notification permission")) {
                            try {
                                startActivity(Intent(
                                    Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                    Uri.parse("package:$packageName")))
                            } catch (e: Exception) {
                                Prefs.log(this@MainActivity, "FSI settings failed: ${e.message}")
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(t("குறிப்பு: பின்னணி குரல் இயங்கும்போது அறிவிப்பு ஒலி அணைக்கப்படாது.",
                           "Note: notification and system sounds are not muted while background voice is on."),
                        color = TextDim, fontSize = 12.sp)
                }
            }
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    SectionTitle(t("குரல் பாதுகாப்பு", "Voice security"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t("பதிவு செய்த குரல் மட்டும்", "Enrolled voices only"),
                            color = TextMain, modifier = Modifier.weight(1f))
                        AgentSwitch(lock) { lock = it; voiceLock = it }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(t("உங்கள் குரலே சாவி. \"Hey\" + பெயர் சொன்ன பிறகு அதிர்வு வரும்; அப்போது மீண்டும் பேசுங்கள். குரல் பொருந்தினால் மட்டுமே \"என்ன செய்ய வேண்டும்?\" என்று கேட்டு கட்டளையைக் கேட்கும். அமைதியான இடத்தில் 3 முறை பேசிப் பதிவு செய்யுங்கள்.",
                           "Your voice is the key. After \"Hey\" + name, a vibration cues a short voice sample. Only if your voice matches will it ask \"What do you want to do?\" and listen for a command. Enroll by speaking 3 times in a quiet place."),
                        color = TextDim, fontSize = 12.sp)
                    Spacer(Modifier.height(10.dp))
                    AgentField(voiceName, { voiceName = it }, t("குரல் பெயர்", "Voice name"))
                    Spacer(Modifier.height(10.dp))
                    if (enrollStatus.isNotBlank()) {
                        Text(enrollStatus, color = Cyan, fontSize = 13.sp)
                        Spacer(Modifier.height(8.dp))
                    }
                    GradientButton(t("🎤 குரலைப் பதிவு செய்", "🎤 Enroll voice"), enabled = !enrolling) {
                        enrolling = true
                        val name = voiceName.ifBlank { "Voice ${prints.size + 1}" }
                        Thread {
                            val samples = mutableListOf<FloatArray>()
                            for (i in 1..3) {
                                runOnUiThread { enrollStatus = t("இப்போது பேசுங்கள் ($i/3)",
                                    "Speak now ($i/3)") }
                                val pcm = VoicePrint.record(3.0)
                                val emb = pcm?.let { VoicePrint.embedding(it) }
                                if (emb != null) samples.add(emb)
                                Thread.sleep(400)
                            }
                            val avg = VoicePrint.average(samples)
                            runOnUiThread {
                                enrolling = false
                                if (avg != null && samples.size >= 2) {
                                    prints = prints.filter { it.first != name } + (name to avg)
                                    Prefs.saveVoicePrints(this@MainActivity, prints)
                                    enrollStatus = t("குரல் பதிவு செய்யப்பட்டது",
                                        "Voice enrolled")
                                    speak(enrollStatus)
                                } else {
                                    enrollStatus = t("பதிவு தோல்வி, அமைதியான இடத்தில் மீண்டும் முயற்சிக்கவும்",
                                        "Enrollment failed, try again in a quiet place")
                                }
                            }
                        }.start()
                    }
                    prints.forEach { (name, _) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(name, color = TextMain, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                prints = prints.filter { it.first != name }
                                Prefs.saveVoicePrints(this@MainActivity, prints)
                            }) { Text(t("நீக்கு", "Remove"), color = Cyan) }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(t("பொருத்த உணர்திறன்: ", "Match sensitivity: ") +
                        "${(threshold * 100).toInt()}%",
                        color = TextMain, fontSize = 13.sp)
                    Slider(value = threshold, onValueChange = {
                        threshold = it; voiceThreshold = it
                    }, valueRange = 0.5f..0.95f)
                    Text(t("உங்கள் குரல் நிராகரிக்கப்பட்டால் குறைக்கவும்; மற்றவர் குரல் ஏற்கப்பட்டால் அதிகரிக்கவும்.",
                           "Lower it if your voice is rejected; raise it if another voice is accepted."),
                        color = TextDim, fontSize = 12.sp)
                }
            }
            item {
                var pickedVoice by remember { mutableStateOf(chosenVoice) }
                val voiceList = remember(tamil) {
                    if (::tts.isInitialized) AgentVoice.availableVoices(this@MainActivity, tts)
                    else emptyList()
                }
                GlassCard(Modifier.fillMaxWidth()) {
                    SectionTitle(t("பேசும் குரல்", "Speaking voice"))
                    Text(t("இயற்கையான குரலைத் தேர்ந்தெடுங்கள்",
                           "Choose a natural voice"),
                        color = TextDim, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    if (voiceList.isEmpty()) {
                        Text(t("குரல்கள் ஏற்றப்படுகின்றன", "Loading voices"),
                            color = TextDim, fontSize = 12.sp)
                    }
                    voiceList.take(8).forEach { v ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(AgentVoice.friendlyName(v), color = TextMain,
                                modifier = Modifier.weight(1f), fontSize = 13.sp)
                            TextButton(onClick = {
                                pickedVoice = v.name; chosenVoice = v.name; applyVoice()
                                speak(t("வணக்கம், நான் உங்கள் உதவியாளர்",
                                        "Hello, I am your assistant"))
                            }) {
                                Text(if (pickedVoice == v.name)
                                        t("தேர்ந்தெடுக்கப்பட்டது", "Selected")
                                     else t("தேர்ந்தெடு", "Choose"), color = Cyan)
                            }
                        }
                    }
                }
            }
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    SectionTitle(t("செயலி அணுகல்", "App Access"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t("எல்லாச் செயலிகளும்", "All apps"), color = TextMain,
                            modifier = Modifier.weight(1f))
                        AgentSwitch(all) { all = it; allApps = it }
                    }
                }
            }
            items(apps) { (label, pkg) ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(38.dp).clip(CircleShape).background(AccentGradient),
                            contentAlignment = Alignment.Center) {
                            Text(label.take(1).uppercase(), color = Color.White,
                                fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(label, color = TextMain, modifier = Modifier.weight(1f))
                        AgentSwitch(checked = all || pkg in enabled, enabled = !all) { on ->
                            enabled = if (on) enabled + pkg else enabled - pkg
                            enabledApps = enabled
                        }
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
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    SectionTitle(t("புதிய அமர்வு", "New session"))
                    AgentField(title, { title = it },
                        t("தலைப்பு (எ.கா. Study Mode)", "Title (e.g. Study Mode)"))
                    Spacer(Modifier.height(10.dp))
                    AgentField(wake, { wake = it }, t("எழுப்பும் சொற்றொடர்", "Wake phrase"))
                    Spacer(Modifier.height(8.dp))
                    Text(t("அனுமதிக்கப்பட்ட செயலிகளைத் தேர்ந்தெடுங்கள்", "Pick allowed apps"),
                        color = TextDim, fontSize = 13.sp)
                }
            }
            items(apps) { (label, pkg) ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, color = TextMain, modifier = Modifier.weight(1f))
                        Checkbox(pkg in picked, { on -> picked = if (on) picked + pkg else picked - pkg },
                            colors = CheckboxDefaults.colors(checkedColor = Violet,
                                uncheckedColor = TextDim, checkmarkColor = Color.White))
                    }
                }
            }
            item {
                GradientButton(t("அமர்வை உருவாக்கு", "Create session")) {
                    if (title.isNotBlank()) {
                        sessions = sessions + Session(title.trim(),
                            wake.ifBlank { "enable ${title.trim()}" }, picked)
                        Prefs.saveSessions(this@MainActivity, sessions)
                        title = ""; wake = ""; picked = emptySet()
                    }
                }
                Spacer(Modifier.height(16.dp))
                SectionTitle(t("உங்கள் அமர்வுகள்", "Your sessions"))
            }
            items(sessions) { s ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(s.title, color = TextMain, fontWeight = FontWeight.Bold)
                            Text(s.wake, color = TextDim, fontSize = 12.sp)
                        }
                        AgentSwitch(active.equals(s.title, true)) { on ->
                            active = if (on) s.title else ""; activeSession = active
                        }
                        TextButton(onClick = {
                            sessions = sessions - s; Prefs.saveSessions(this@MainActivity, sessions)
                        }) { Text(t("நீக்கு", "Delete"), color = Cyan) }
                    }
                }
            }
        }
    }

    @Composable
    private fun TasksTab(t: (String, String) -> String) {
        val tasks = listOf(
            "📖" to (t("திரையைப் படித்து விளக்கு", "Read screen and explain") to "read screen"),
            "📋" to (t("முழு உரையையும் நகலெடு", "Copy full text") to "copy full"),
            "📌" to (t("நகலை ஒட்டு", "Paste copied text") to "paste"),
            "🔔" to (t("அறிவிப்புகளைப் படி", "Read notifications") to "notification"),
            "🔋" to (t("பேட்டரி நிலை", "Battery level") to "battery"),
            "🌐" to (t("மொழிபெயர்", "Translate screen") to "translate"),
            "🎮" to (t("விளையாடு (மனிதனைப் போல)", "Play game (human-like)") to "play"),
            "⏹" to (t("விளையாடுவதை நிறுத்து", "Stop playing") to "stop playing"),
            "🆘" to (t("அவசர அழைப்பு", "Emergency call") to "emergency")
        )
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(tasks) { (icon, pair) ->
                val (label, cmd) = pair
                GlassCard(Modifier.fillMaxWidth().clickable {
                    CommandEngine.execute(this@MainActivity, cmd) { speak(it) }
                }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(icon, fontSize = 22.sp)
                        Spacer(Modifier.width(14.dp))
                        Text(label, color = TextMain, fontSize = 16.sp)
                    }
                }
            }
            item {
                Spacer(Modifier.height(8.dp))
                SectionTitle(t("கட்டளை வரலாறு", "Command history"))
            }
            items(Prefs.history(this@MainActivity)) { h ->
                Text(h, color = TextDim, fontSize = 12.sp)
            }
        }
    }
}
