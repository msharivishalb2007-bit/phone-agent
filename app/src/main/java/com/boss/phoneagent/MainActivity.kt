package com.boss.phoneagent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.boss.phoneagent.Prefs.activeSession
import com.boss.phoneagent.Prefs.allApps
import com.boss.phoneagent.Prefs.background
import com.boss.phoneagent.Prefs.chosenVoice
import com.boss.phoneagent.Prefs.enabledApps
import com.boss.phoneagent.Prefs.ownerName
import com.boss.phoneagent.Prefs.tamil
import com.boss.phoneagent.Prefs.voiceThreshold
import com.boss.phoneagent.Prefs.wakeName

// Premium dark glass theme (matches the design board): deep navy
// gradient, violet-cyan accents, translucent glass cards.
private val BgTop = Color(0xFF000000)
private val BgBottom = Color(0xFF000000)
private val RedEdge = Color(0xFFFF2A3C)
private val Panel = Color(0xFF0A0A0A)
private val Violet = Color(0xFF262626)
private val Cyan = Color(0xFFF5F5F5)
private val Glass = Color(0x14FFFFFF)
private val GlassStrong = Color(0x1FFFFFFF)
private val GlassBorder = Color(0x2EFFFFFF)
private val TextMain = Color(0xFFF5F5F5)
private val TextDim = Color(0xFF9B9B9B)
private val Accent = Brush.linearGradient(listOf(Color(0xFFFFFFFF), Color(0xFFE8E8E8)))

class MainActivity : ComponentActivity() {
    private lateinit var tts: TextToSpeech
    private var resumeTick by mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        resumeTick++ // re-check permissions after returning from Settings
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNeededPermissions()
        tts = AgentVoice.create(this) { ready, _ -> tts = ready; resumeTick++ }
        setContent { AppUi() }
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) perms.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ANSWER_PHONE_CALLS)
            != PackageManager.PERMISSION_GRANTED) perms.add(Manifest.permission.ANSWER_PHONE_CALLS)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED) perms.add(Manifest.permission.READ_PHONE_STATE)
        if (perms.isNotEmpty()) ActivityCompat.requestPermissions(this, perms.toTypedArray(), 1)
    }

    private fun applyVoice() = AgentVoice.apply(this, if (::tts.isInitialized) tts else null)
    private fun speak(text: String) {
        if (::tts.isInitialized) AgentVoice.speakFull(this, tts, text) {}
    }

    private fun accessibilityOn(): Boolean = try {
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        enabled.contains(packageName)
    } catch (_: Exception) { false }

    /** In-app tap-to-talk. Silent: no recognizer beeps. */
    private fun listen(onResult: (String) -> Unit, onError: () -> Unit) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            requestNeededPermissions(); onError(); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { onError(); return }
        if (::tts.isInitialized && tts.isSpeaking) tts.stop() // user tapped orb = explicit interrupt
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
            putExtra("android.speech.extra.SUPPRESS_BEEP", true)
        }
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onResults(r: Bundle?) {
                BeepSilencer.mute(this@MainActivity, 700)
                val s = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                try { rec.destroy() } catch (_: Exception) {}
                if (!s.isNullOrBlank()) onResult(s) else onError()
            }
            override fun onError(e: Int) {
                BeepSilencer.mute(this@MainActivity, 700)
                Prefs.log(this@MainActivity, "In-app mic error $e")
                try { rec.destroy() } catch (_: Exception) {}
                onError()
            }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(r: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() { BeepSilencer.mute(this@MainActivity, 800) }
            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(e: Int, p: Bundle?) {}
        })
        try {
            BeepSilencer.mute(this, 1100)
            rec.startListening(intent)
        } catch (e: Exception) {
            BeepSilencer.unmute()
            Prefs.log(this, "In-app startListening failed: ${e.message}")
            onError()
        }
    }

    // ---------------- components ----------------
    @Composable
    private fun GlassCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
        Column(
            modifier.clip(RoundedCornerShape(22.dp)).background(Glass)
                .border(1.dp, GlassBorder, RoundedCornerShape(22.dp))
                .animateContentSize().padding(18.dp),
            content = content
        )
    }

    @Composable
    private fun SectionHeader(title: String, subtitle: String = "") {
        Text(title, color = TextMain, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(subtitle, color = TextDim, fontSize = 12.sp, lineHeight = 16.sp)
        }
        Spacer(Modifier.height(12.dp))
    }

    @Composable
    private fun GradientButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(16.dp))
                .background(if (enabled) Accent
                    else Brush.linearGradient(listOf(Color(0xFF1C1C1C), Color(0xFF1C1C1C))))
                .clickable(enabled = enabled) { onClick() }.padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(text, color = if (enabled) Color.Black else TextDim,
                fontWeight = FontWeight.Bold, fontSize = 15.sp, textAlign = TextAlign.Center)
        }
    }

    @Composable
    private fun AgentSwitch(checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black, checkedTrackColor = Color.White,
                checkedBorderColor = Color.White, uncheckedThumbColor = TextDim,
                uncheckedTrackColor = Color(0xFF1C1C1C), uncheckedBorderColor = GlassBorder))
    }

    @Composable
    private fun ToggleRow(title: String, subtitle: String, checked: Boolean,
                          enabled: Boolean = true, onChange: (Boolean) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                if (subtitle.isNotBlank())
                    Text(subtitle, color = TextDim, fontSize = 12.sp, lineHeight = 16.sp)
            }
            Spacer(Modifier.width(10.dp))
            AgentSwitch(checked, enabled, onChange)
        }
    }

    @Composable
    private fun AgentField(value: String, onChange: (String) -> Unit, label: String) {
        OutlinedTextField(value, onChange, label = { Text(label, color = TextDim) },
            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = TextMain, unfocusedTextColor = TextMain,
                focusedBorderColor = Cyan, unfocusedBorderColor = GlassBorder,
                cursorColor = Cyan, focusedContainerColor = Glass,
                unfocusedContainerColor = Glass))
    }

    @Composable
    private fun ExpandableHeader(title: String, subtitle: String, open: Boolean, onToggle: () -> Unit) {
        Row(Modifier.fillMaxWidth().clickable { onToggle() }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, color = TextMain, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                if (subtitle.isNotBlank())
                    Text(subtitle, color = TextDim, fontSize = 12.sp)
            }
            Text(if (open) "▾" else "▸", color = Cyan, fontSize = 20.sp)
        }
    }

    @Composable
    private fun AppRow(label: String, trailing: @Composable () -> Unit) {
        Row(Modifier.fillMaxWidth().padding(vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(36.dp).clip(CircleShape).background(Color(0xFF1C1C1C)).border(1.dp, Color(0xFF333333), CircleShape),
                contentAlignment = Alignment.Center) {
                Text(label.take(1).uppercase(), color = Color.White,
                    fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
            Spacer(Modifier.width(12.dp))
            Text(label, color = TextMain, fontSize = 14.sp,
                modifier = Modifier.weight(1f), maxLines = 1)
            trailing()
        }
    }


    /** Premium crystal orb: silver glass core, fine orbital detail, RED edge only accent. No mic centre. */
    @Composable
    private fun AuraOrb(listening: Boolean, onTap: () -> Unit) {
        val tr = rememberInfiniteTransition(label = "orb")
        val rot by tr.animateFloat(0f, 360f, infiniteRepeatable(tween(if (listening) 9000 else 22000, easing = LinearEasing)), label = "rot")
        val pulse by tr.animateFloat(0.985f, 1.02f, infiniteRepeatable(tween(if (listening) 900 else 2600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse")
        Box(Modifier.size(270.dp).clickable(enabled = !listening) { onTap() }, contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val c = center; val R = size.minDimension / 2f * pulse
                // soft red halo, layered for depth (no rays)
                listOf(0.98f to 0x14FF2A3C, 0.88f to 0x22FF2A3C, 0.78f to 0x33FF2A3C).forEach { (f, col) ->
                    drawCircle(Color(col), R * f, c)
                }
                // fine outer tick ring
                rotate(rot * 0.35f, c) {
                    for (i in 0 until 72) {
                        val a = Math.toRadians((i * 5).toDouble())
                        val long = i % 6 == 0
                        val r1 = R * 0.94f; val r2 = R * (if (long) 0.985f else 0.965f)
                        drawLine(Color(if (long) 0x99FFFFFF else 0x44FFFFFF),
                            Offset(c.x + (r1 * kotlin.math.cos(a)).toFloat(), c.y + (r1 * kotlin.math.sin(a)).toFloat()),
                            Offset(c.x + (r2 * kotlin.math.cos(a)).toFloat(), c.y + (r2 * kotlin.math.sin(a)).toFloat()),
                            if (long) 1.6f else 1f)
                    }
                }
                // hairline rings + arcs
                drawCircle(Color(0x33FFFFFF), R * 0.90f, c, style = Stroke(1f))
                drawCircle(Color(0x1FFFFFFF), R * 0.84f, c, style = Stroke(1f))
                rotate(-rot * 0.5f, c) {
                    drawArc(Color(0xAAFFFFFF), -40f, 95f, false, Offset(c.x - R*0.90f, c.y - R*0.90f), Size(R*1.80f, R*1.80f), style = Stroke(2f, cap = StrokeCap.Round))
                    drawArc(Color(0x99FF2A3C), 150f, 70f, false, Offset(c.x - R*0.90f, c.y - R*0.90f), Size(R*1.80f, R*1.80f), style = Stroke(2.5f, cap = StrokeCap.Round))
                    // orbiting satellite dots
                    listOf(0.90f to 20.0, 0.84f to 200.0).forEach { (rf, deg) ->
                        val a = Math.toRadians(deg); val rr = R * rf
                        val pos = Offset(c.x + (rr * kotlin.math.cos(a)).toFloat(), c.y + (rr * kotlin.math.sin(a)).toFloat())
                        drawCircle(Color(0x33FFFFFF), 7f, pos); drawCircle(Color.White, 2.6f, pos)
                    }
                }
                // crystal core: offset-lit silver glass with deep base
                val coreR = R * 0.66f
                drawCircle(Brush.radialGradient(
                    listOf(Color(0xFFFFFFFF), Color(0xFFD9D9D9), Color(0xFF8A8A8A), Color(0xFF2E2E2E), Color(0xFF0A0A0A)),
                    Offset(c.x - coreR * 0.35f, c.y - coreR * 0.40f), coreR * 1.55f), coreR, c)
                // inner latitude / longitude detail
                listOf(0.82f, 0.55f, 0.28f).forEach { f ->
                    drawOval(Color(0x2EFFFFFF), Offset(c.x - coreR, c.y - coreR * f), Size(coreR * 2, coreR * 2 * f), style = Stroke(1f))
                    drawOval(Color(0x24FFFFFF), Offset(c.x - coreR * f, c.y - coreR), Size(coreR * 2 * f, coreR * 2), style = Stroke(1f))
                }
                // glass specular highlight
                rotate(-28f, c) {
                    drawOval(Brush.radialGradient(listOf(Color(0xCCFFFFFF), Color(0x00FFFFFF)),
                        Offset(c.x - coreR * 0.38f, c.y - coreR * 0.52f), coreR * 0.55f),
                        Offset(c.x - coreR * 0.78f, c.y - coreR * 0.82f), Size(coreR * 0.85f, coreR * 0.55f))
                }
                // bottom depth shade
                drawArc(Color(0x66000000), 25f, 130f, false, Offset(c.x - coreR, c.y - coreR), Size(coreR*2, coreR*2), style = Stroke(coreR * 0.16f, cap = StrokeCap.Round))
                // RED edge rim + shadow
                drawCircle(Color(0x55FF2A3C), coreR + 3f, c, style = Stroke(8f))
                drawCircle(RedEdge, coreR, c, style = Stroke(2.5f))
                // fine orbital ellipses over core
                rotate(rot * 0.6f, c) {
                    listOf(-30f, 35f, -65f, 15f, 80f).forEachIndexed { i, deg ->
                        rotate(deg, c) {
                            drawOval(Color(if (i == 0) 0x99FFFFFF else 0x55FFFFFF),
                                Offset(c.x - R*0.62f, c.y - R*0.23f), Size(R*1.24f, R*0.46f),
                                style = Stroke(if (i == 0) 1.4f else 1f))
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Waveform(active: Boolean) {
        val bars = listOf(10,22,36,18,42,26,12,30,44,20,34,14,28,40,16,24,38,12,26,18)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            bars.forEach { h -> Box(Modifier.width(3.dp).height((if (active) h else h/2).dp).clip(RoundedCornerShape(2.dp)).background(Cyan)) }
        }
    }

    // ---------------- shell ----------------
    @Composable
    private fun AppUi() {
        var tab by remember { mutableIntStateOf(0) }
        var drawerOpen by remember { mutableStateOf(false) }
        var isTamil by remember { mutableStateOf(tamil) }
        fun t(ta: String, en: String) = if (isTamil) ta else en
        val scheme = darkColorScheme(
            primary = Color.White, secondary = Color.White, background = Color.Black,
            surface = Panel, onBackground = TextMain, onSurface = TextMain)
        MaterialTheme(colorScheme = scheme) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                // space background: pure black, subtle stars with depth, faint vignette
                Canvas(Modifier.fillMaxSize()) {
                    drawRect(Brush.radialGradient(
                        listOf(Color(0xFF0B0B0D), Color.Black),
                        Offset(size.width * 0.5f, size.height * 0.32f), size.maxDimension * 0.75f))
                    var seed = 1234567L
                    fun rnd(): Float { seed = (seed * 6364136223846793005L + 1442695040888963407L); return ((seed ushr 33) % 10000) / 10000f }
                    repeat(170) {
                        val x = rnd() * size.width; val y = rnd() * size.height
                        val depth = rnd()
                        val r = 0.6f + depth * 1.7f
                        val alpha = (0.10f + depth * 0.55f)
                        drawCircle(Color.White.copy(alpha = alpha * 0.25f), r * 2.6f, Offset(x, y))
                        drawCircle(Color.White.copy(alpha = alpha), r, Offset(x, y))
                    }
                    // a few brighter stars with cross sparkle
                    repeat(9) {
                        val x = rnd() * size.width; val y = rnd() * size.height; val len = 5f + rnd() * 7f
                        drawLine(Color(0x66FFFFFF), Offset(x - len, y), Offset(x + len, y), 1f)
                        drawLine(Color(0x66FFFFFF), Offset(x, y - len), Offset(x, y + len), 1f)
                        drawCircle(Color.White, 1.6f, Offset(x, y))
                    }
                }
                Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                    .padding(horizontal = 18.dp)) {
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // hamburger: opens slide drawer like ChatGPT
                        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF111111)).border(1.dp, Color(0xFF2A2A2A), RoundedCornerShape(12.dp))
                            .clickable { drawerOpen = true }, contentAlignment = Alignment.Center) {
                            Text("☰", color = TextMain, fontSize = 18.sp)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text("NILARA", color = TextMain, fontSize = 11.sp, letterSpacing = 3.sp, fontWeight = FontWeight.Bold)
                            Text(t("குரல் இடைமுகம்", "Voice interface"), color = TextDim, fontSize = 13.sp)
                        }
                        Text("● " + t("இணைக்கப்பட்டது", "Connected"), color = TextDim, fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.weight(1f)) {
                        when (tab) {
                            0 -> HomeTab(::t, resumeTick) { tab = 2 }
                            1 -> SessionsTab(::t)
                            2 -> SettingsTab(::t, resumeTick)
                            else -> HistoryTab(::t)
                        }
                    }
                }
                // scrim
                AnimatedVisibility(drawerOpen, enter = fadeIn(), exit = fadeOut()) {
                    Box(Modifier.fillMaxSize().background(Color(0x99000000)).clickable { drawerOpen = false })
                }
                // slide drawer (show / hide)
                AnimatedVisibility(drawerOpen,
                    enter = slideInHorizontally { -it } + fadeIn(),
                    exit = slideOutHorizontally { -it } + fadeOut()) {
                    Column(Modifier.width(264.dp).fillMaxHeight().background(Color(0xFF0A0A0A))
                        .border(1.dp, Color(0xFF222222))
                        .statusBarsPadding().navigationBarsPadding()
                        .padding(horizontal = 18.dp, vertical = 16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(38.dp).clip(CircleShape).border(1.5.dp, RedEdge, CircleShape)
                                .background(Brush.radialGradient(listOf(Color(0xFFD9D9D9), Color(0xFF1A1A1A)))),
                                contentAlignment = Alignment.Center) {
                                Text("N", color = Color.White, fontWeight = FontWeight.ExtraBold)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Nilara", color = TextMain, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                Text(t("குரல் உதவியாளர்", "Voice assistant"), color = TextDim, fontSize = 12.sp)
                            }
                            Text("✕", color = TextDim, fontSize = 17.sp,
                                modifier = Modifier.clickable { drawerOpen = false }.padding(6.dp))
                        }
                        Spacer(Modifier.height(26.dp))
                        val labels = listOf(t("முகப்பு", "Home"), t("அமர்வுகள்", "Sessions"),
                            t("அமைப்புகள்", "Settings"), t("வரலாறு", "History"))
                        val icons = listOf("◉", "▤", "⚙", "◷")
                        labels.forEachIndexed { i, label ->
                            val sel = tab == i
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(if (sel) Color(0xFF1E1E1E) else Color.Transparent)
                                .clickable { tab = i; drawerOpen = false }
                                .padding(horizontal = 14.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(icons[i], fontSize = 17.sp, color = if (sel) Color.White else TextDim)
                                Spacer(Modifier.width(14.dp))
                                Text(label, fontSize = 15.sp,
                                    color = if (sel) Color.White else TextDim,
                                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal)
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                        Spacer(Modifier.weight(1f))
                        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF222222)))
                        Spacer(Modifier.height(14.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (isTamil) "தமிழ்" else "English", color = TextMain,
                                fontSize = 14.sp, modifier = Modifier.weight(1f))
                            AgentSwitch(isTamil) { isTamil = it; tamil = it; applyVoice() }
                        }
                    }
                }
            }
        }
    }

    // ---------------- Home ----------------
    @Composable
    private fun HomeTab(t: (String, String) -> String, resumeTick: Int, goSettings: () -> Unit) {
        var status by remember { mutableStateOf(t("வட்டத்தை அழுத்திப் பேசுங்கள்", "Tap the orb and speak")) }
        var listening by remember { mutableStateOf(false) }
        var typed by remember { mutableStateOf("") }
        val bgOn = remember(resumeTick) { background }
        val a11yOn = remember(resumeTick) { accessibilityOn() }
        val overlayOn = remember(resumeTick) { AppLauncher.canOverlay(this) }
        LazyColumn(horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                // status pill
                Box(Modifier.clip(RoundedCornerShape(50.dp)).background(GlassStrong)
                    .border(1.dp, GlassBorder, RoundedCornerShape(50.dp))
                    .clickable { goSettings() }
                    .padding(horizontal = 14.dp, vertical = 7.dp)) {
                    Text(
                        if (bgOn) t("● பின்னணியில் அமைதியாகக் கேட்கிறது",
                                    "● Listening silently in background")
                        else t("○ பின்னணி முறை அணைந்துள்ளது", "○ Background mode is off"),
                        color = if (bgOn) Cyan else TextDim, fontSize = 12.sp)
                }
                Spacer(Modifier.height(26.dp))
                AuraOrb(listening) {
                    listening = true
                    status = t("கேட்கிறேன்...", "Listening...")
                    listen({ spoken ->
                        listening = false
                        status = t("நீங்கள் சொன்னது: ", "You said: ") + spoken
                        CommandEngine.execute(this@MainActivity, spoken) { status = it; speak(it) }
                    }, {
                        listening = false
                        status = t("புரியவில்லை, மீண்டும் முயற்சிக்கவும்", "I did not understand, please try again")
                    })
                }
                Text(if (listening) t("கேட்கிறேன்", "Listening") else t("தயார்", "Ready"),
                    color = Color(0xFFF5F5F5), fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
                Text(t("இயல்பாகப் பேசுங்கள் · மைக் இயங்குகிறது", "Speak naturally · Microphone is on"),
                    color = TextDim, fontSize = 13.sp)
                Spacer(Modifier.height(10.dp))
                Box(Modifier.clip(RoundedCornerShape(50.dp)).background(Color(0xFF141414))
                    .border(1.dp, Color(0xFF3A3A3A), RoundedCornerShape(50.dp))
                    .clickable { goSettings() }.padding(horizontal = 18.dp, vertical = 8.dp)) {
                    Text("Ⅱ  " + t("மைக் இடைநிறுத்து", "Pause mic"), color = Color(0xFFF5F5F5), fontSize = 13.sp)
                }
                Spacer(Modifier.height(18.dp))
                Text(status, color = TextMain, fontSize = 15.sp,
                    textAlign = TextAlign.Center, lineHeight = 20.sp)
                Spacer(Modifier.height(16.dp))
                GlassCard(Modifier.fillMaxWidth()) {
                    Text(t("நேரடி உரை", "LIVE TRANSCRIPT"), color = TextDim, fontSize = 10.sp, letterSpacing = 2.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(status, color = TextMain, fontSize = 14.sp)
                    Spacer(Modifier.height(12.dp))
                    Text(t("ஒலி உள்ளீடு", "AUDIO INPUT"), color = TextDim, fontSize = 10.sp, letterSpacing = 2.sp)
                    Spacer(Modifier.height(8.dp))
                    Waveform(listening)
                    Spacer(Modifier.height(6.dp))
                    Text(if (listening) "● " + t("உள்ளீடு செயலில்", "Input active") else "○ " + t("காத்திருக்கிறது", "Waiting"),
                        color = Color(0xFFBDBDBD), fontSize = 12.sp)
                }
                Spacer(Modifier.height(14.dp))
                // quick actions
                val quick = listOf(
                    t("திரையைப் படி", "Read screen") to "read screen",
                    t("நகலெடு", "Copy text") to "copy full",
                    t("பேட்டரி", "Battery") to "battery",
                    t("விளையாடு", "Play") to "play"
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    quick.forEach { (label, cmd) ->
                        Box(Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                            .background(Glass).border(1.dp, GlassBorder, RoundedCornerShape(14.dp))
                            .clickable {
                                CommandEngine.execute(this@MainActivity, cmd) {
                                    status = it; speak(it)
                                }
                            }.padding(vertical = 11.dp),
                            contentAlignment = Alignment.Center) {
                            Text(label, color = TextMain, fontSize = 12.sp,
                                textAlign = TextAlign.Center)
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                GlassCard(Modifier.fillMaxWidth()) {
                    AgentField(typed, { typed = it }, t("கட்டளை எழுதுங்கள்", "Type a command"))
                    Spacer(Modifier.height(10.dp))
                    GradientButton(t("செய்", "Do it")) {
                        if (typed.isNotBlank())
                            CommandEngine.execute(this@MainActivity, typed) {
                                status = it; speak(it)
                            }
                    }
                }
                Spacer(Modifier.height(14.dp))
                GlassCard(Modifier.fillMaxWidth()) {
                    SectionHeader(t("அனுமதிகள்", "Permissions"),
                        t("எல்லாச் செயலிகளிலும் வேலை செய்ய இவை தேவை",
                          "Needed so tasks work in every app"))
                    PermissionRow(t("அணுகல் அமைப்பு", "Accessibility"), a11yOn, t) {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                    PermissionRow(t("மற்ற செயலிகளின் மேல் காட்டு", "Display over other apps"),
                        overlayOn, t) {
                        try {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:$packageName")))
                        } catch (_: Exception) {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                        }
                    }
                    PermissionRow(t("பின்னணி முறை", "Background mode"), bgOn, t) { goSettings() }
                }
                Spacer(Modifier.height(14.dp))
                Text(t("எந்தச் செயலியிலும்: \"caption முழுவதும் நகலெடு\" • \"WhatsApp திற\" • \"விளையாடு\"",
                       "In any app: \"copy full caption\" • \"open WhatsApp\" • \"play\""),
                    color = TextDim, fontSize = 12.sp, textAlign = TextAlign.Center)
            }
        }
    }

    @Composable
    private fun PermissionRow(label: String, ok: Boolean,
                              t: (String, String) -> String, onGrant: () -> Unit) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(if (ok) "✓" else "!", color = if (ok) Cyan else Color(0xFFBDBDBD),
                fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.width(10.dp))
            Text(label, color = TextMain, fontSize = 14.sp, modifier = Modifier.weight(1f))
            if (!ok) TextButton(onClick = onGrant) {
                Text(t("கொடு", "Grant"), color = Cyan, fontWeight = FontWeight.Bold)
            } else Text(t("சரி", "On"), color = TextDim, fontSize = 12.sp)
        }
    }

    // ---------------- Settings ----------------
    @Composable
    private fun SettingsTab(t: (String, String) -> String, resumeTick: Int) {
        var bg by remember { mutableStateOf(background) }
        var wake by remember { mutableStateOf(wakeName) }
        var owner by remember { mutableStateOf(ownerName) }
        var prints by remember { mutableStateOf(Prefs.voicePrints(this)) }
        var voiceName by remember { mutableStateOf("") }
        var enrolling by remember { mutableStateOf(false) }
        var enrollStatus by remember { mutableStateOf("") }
        var threshold by remember { mutableStateOf(voiceThreshold) }
        var all by remember { mutableStateOf(allApps) }
        var enabled by remember { mutableStateOf(enabledApps) }
        var appSearch by remember { mutableStateOf("") }
        var showApps by remember { mutableStateOf(false) }
        var showVoices by remember { mutableStateOf(false) }
        var pickedVoice by remember { mutableStateOf(chosenVoice) }
        val apps = remember { CommandEngine.installedApps(this) }
        val voiceList = remember(tamil, resumeTick) {
            if (::tts.isInitialized) AgentVoice.availableVoices(this, tts) else emptyList()
        }
        val overlayOk = remember(resumeTick) { AppLauncher.canOverlay(this) }
        val a11yOn = remember(resumeTick) { accessibilityOn() }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    SectionHeader(t("குரல் மற்றும் எழுப்புதல்", "Voice and wake"),
                        t("முழு அமைதி: மைக் ஒலி இல்லை, அதிர்வு இல்லை. உங்கள் குரலில் \"Hey\" + பெயர் சொல்லி, தொடர்ந்து கட்டளையைப் பேசுங்கள். குரல் பொருந்தினால் மட்டுமே பதில் சொல்லும்; பின் திரை அணையும் வரை \"Hey\" இல்லாமல் கட்டளைகள் தொடரலாம். மற்ற குரல்கள்/ஒலிகள் முழுவதும் புறக்கணிக்கப்படும். வீடியோ/பாடல் ஒலிக்கும்போது எழுப்புதல் இடைநிறுத்தப்படும் (reel குரல் தூண்டாது); ஆனால் அமர்வு தொடங்கிய பின், ஒலியைச் சிறிது குறைத்து \"scroll/next/like\" கட்டளைகளைக் கேட்கும், பின் ஒலி மீண்டும் வரும்.",
                          "Completely silent: no mic beeps, no vibration. Say \"Hey\" + wake name in your voice and keep speaking your command. It answers only if your voice matches; then keep giving commands without \"Hey\" until the screen turns off or you say stop. Other voices and sounds are fully ignored. While video/music plays, wake listening pauses so reel voices never trigger it; but once a session has started, media volume ducks a little so scroll/next/like commands are heard over the audio, then volume is restored."))
                    ToggleRow(t("பின்னணியில் இயங்கு", "Run in background"), "", bg) { on ->
                        if (on) requestNeededPermissions()
                        bg = on; background = on
                        val i = Intent(this@MainActivity, BackgroundService::class.java)
                        if (on) ContextCompat.startForegroundService(this@MainActivity, i)
                        else stopService(i)
                    }
                    Spacer(Modifier.height(12.dp))
                    AgentField(wake, { wake = it; wakeName = it },
                        t("எழுப்பும் பெயர் (Hey ...)", "Wake name (Hey ...)"))
                    Spacer(Modifier.height(12.dp))
                    AgentField(owner, { owner = it; ownerName = it },
                        t("உங்கள் பெயர்", "Your name"))
                    Spacer(Modifier.height(6.dp))
                    Text(t("அழைப்பு வரும்போது \"I am busy, take call\" என்று சொன்னால், இந்தப் பெயரைச் சொல்லி நீங்கள் வேலையில் பிஸி என்று பதில் சொல்லி அழைப்பை முடிக்கும். நீங்கள் சொல்லாமல் எந்த அழைப்பையும் எடுக்காது.",
                           "When a call rings, say \"I am busy, take call\" and Nilara answers, says it is your AI assistant using this name, that you are busy at work, asks them to call later, and ends the call. It never answers a call without your command."),
                        color = TextDim, fontSize = 12.sp)
                    Spacer(Modifier.height(16.dp))
                    Text(t("உங்கள் குரல் பதிவு", "Your voice enrollment"),
                        color = TextMain, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text(t("அமைதியான இடத்தில் 3 முறை பேசிப் பதிவு செய்யுங்கள். உங்கள் குரலே சாவி, சொற்றொடர் சாவி இல்லை.",
                           "Speak 3 times in a quiet place. Your voice is the key; there is no phrase key."),
                        color = TextDim, fontSize = 12.sp)
                    Spacer(Modifier.height(10.dp))
                    AgentField(voiceName, { voiceName = it }, t("குரல் பெயர்", "Voice name"))
                    Spacer(Modifier.height(10.dp))
                    if (enrollStatus.isNotBlank()) {
                        Text(enrollStatus, color = Cyan, fontSize = 13.sp)
                        Spacer(Modifier.height(8.dp))
                    }
                    GradientButton(t("🎙 குரலைப் பதிவு செய்", "🎙 Enroll voice"),
                        enabled = !enrolling) {
                        enrolling = true
                        val name = voiceName.ifBlank { "Voice ${prints.size + 1}" }
                        Thread {
                            val samples = mutableListOf<FloatArray>()
                            for (i in 1..3) {
                                runOnUiThread {
                                    enrollStatus = t("இப்போது பேசுங்கள் ($i/3)",
                                        "Speak now ($i/3)")
                                }
                                val emb = VoicePrint.record(3.0)?.let { VoicePrint.embedding(it) }
                                if (emb != null) samples.add(emb)
                                Thread.sleep(400)
                            }
                            val avg = VoicePrint.average(samples)
                            runOnUiThread {
                                enrolling = false
                                if (avg != null && samples.size >= 2) {
                                    if (voiceName.isNotBlank() && ownerName.isBlank()) {
                                        ownerName = voiceName.trim(); owner = ownerName
                                    }
                                    prints = prints.filter { it.first != name } + (name to avg)
                                    Prefs.saveVoicePrints(this@MainActivity, prints)
                                    enrollStatus = t("குரல் பதிவு செய்யப்பட்டது", "Voice enrolled")
                                    speak(enrollStatus)
                                } else {
                                    enrollStatus = t("பதிவு தோல்வி, அமைதியான இடத்தில் மீண்டும் முயற்சிக்கவும்",
                                        "Enrollment failed, try again in a quiet place")
                                }
                            }
                        }.start()
                    }
                    prints.forEach { (name, _) ->
                        AppRow(name) {
                            TextButton(onClick = {
                                prints = prints.filter { it.first != name }
                                Prefs.saveVoicePrints(this@MainActivity, prints)
                            }) { Text(t("நீக்கு", "Remove"), color = Cyan) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(t("பொருத்த உணர்திறன்: ", "Match sensitivity: ") +
                        "${(threshold * 100).toInt()}%", color = TextMain, fontSize = 13.sp)
                    Slider(value = threshold,
                        onValueChange = { threshold = it; voiceThreshold = it },
                        valueRange = 0.5f..0.95f,
                        colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color(0xFF8A8A8A)))
                    Text(t("உங்கள் குரல் நிராகரிக்கப்பட்டால் குறைக்கவும்; மற்றவர் குரல் ஏற்கப்பட்டால் அதிகரிக்கவும்.",
                           "Lower it if your voice is rejected; raise it if another voice is accepted."),
                        color = TextDim, fontSize = 12.sp)
                }
            }
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    SectionHeader(t("AI மூளை (தொலைபேசியிலேயே)", "AI Brain (on-device)"),
                        t("உதவியாளர் திரையை உண்மையாகப் பார்த்து, என்ன செய்ய வேண்டும் என்று தானே முடிவு செய்து படிப்படியாகச் செய்யும் - முன்கூட்டிய கட்டளைகள் மட்டும் அல்ல. எல்லாம் இந்தத் தொலைபேசியிலேயே நடக்கும்: cloud இல்லை, API சாவி இல்லை, திரைத் தகவல் வெளியே போகாது. தொலைபேசியின் திறனுக்கு ஏற்ப இலகுவாக வடிவமைக்கப்பட்டுள்ளது.",
                          "The agent truly looks at the screen, decides what to do itself, and acts step by step - not just pre-fitted commands. Everything runs on this phone: no cloud, no API key, screen data never leaves the device. Built lightweight for phone hardware limits."))
                    Text(t("நிலை: இயங்குகிறது ✓", "Status: active ✓"),
                        color = Cyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    var selfTestResult by remember { mutableStateOf("") }
                    GradientButton(t("மூளை சுய சோதனை", "Brain self-test")) {
                        selfTestResult = AiBrain.selfTest(this@MainActivity)
                        speak(selfTestResult)
                    }
                    if (selfTestResult.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(selfTestResult, color = TextDim, fontSize = 12.sp,
                            lineHeight = 16.sp)
                    }
                }
            }
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    SectionHeader(t("அனுமதிகள்", "Permissions"),
                        t("பின்னணியிலிருந்து செயலிகளைத் திறக்கவும் எல்லா இடத்திலும் பணி செய்யவும்",
                          "To open apps from the background and work everywhere"))
                    PermissionRow(t("அணுகல் அமைப்பு", "Accessibility"), a11yOn, t) {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                    PermissionRow(t("அழைப்புக்குப் பதில்", "Answer calls"),
                        remember(resumeTick) {
                            ContextCompat.checkSelfPermission(this@MainActivity,
                                Manifest.permission.ANSWER_PHONE_CALLS) ==
                                PackageManager.PERMISSION_GRANTED &&
                            ContextCompat.checkSelfPermission(this@MainActivity,
                                Manifest.permission.READ_PHONE_STATE) ==
                                PackageManager.PERMISSION_GRANTED
                        }, t) {
                        ActivityCompat.requestPermissions(this@MainActivity,
                            arrayOf(Manifest.permission.ANSWER_PHONE_CALLS,
                                Manifest.permission.READ_PHONE_STATE), 3)
                    }
                    PermissionRow(t("மற்ற செயலிகளின் மேல் காட்டு", "Display over other apps"),
                        overlayOk, t) {
                        try {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:$packageName")))
                        } catch (_: Exception) {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                        }
                    }
                    if (Build.VERSION.SDK_INT >= 34) {
                        Spacer(Modifier.height(8.dp))
                        GradientButton(t("முழுத்திரை அறிவிப்பு அனுமதி",
                            "Full-screen notification permission")) {
                            try {
                                startActivity(Intent(
                                    Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                    Uri.parse("package:$packageName")))
                            } catch (e: Exception) {
                                Prefs.log(this@MainActivity, "FSI settings failed: ${e.message}")
                            }
                        }
                    }
                }
            }
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    ExpandableHeader(t("செயலி அணுகல்", "App access"),
                        t("எந்தச் செயலிகளைப் பயன்படுத்தலாம்", "Which apps the agent may use"),
                        showApps) { showApps = !showApps }
                    if (showApps) {
                        Spacer(Modifier.height(8.dp))
                        ToggleRow(t("எல்லாச் செயலிகளும்", "All apps"), "", all) {
                            all = it; allApps = it
                        }
                        if (!all) {
                            Spacer(Modifier.height(10.dp))
                            AgentField(appSearch, { appSearch = it },
                                t("செயலியைத் தேடு", "Search apps"))
                            apps.filter { appSearch.isBlank() ||
                                    it.first.contains(appSearch, true) }
                                .take(40).forEach { (label, pkg) ->
                                    AppRow(label) {
                                        AgentSwitch(pkg in enabled) { on ->
                                            enabled = if (on) enabled + pkg else enabled - pkg
                                            enabledApps = enabled
                                        }
                                    }
                                }
                        }
                    }
                }
            }
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    ExpandableHeader(t("பேசும் குரல்", "Speaking voice"),
                        t("இயற்கையான குரலைத் தேர்ந்தெடுங்கள்", "Choose a natural voice"),
                        showVoices) { showVoices = !showVoices }
                    if (showVoices) {
                        Spacer(Modifier.height(8.dp))
                        Text(t("மென்மையான, இயற்கையான குரல்கள் மட்டும் காட்டப்படுகின்றன. எல்லாம் தொலைபேசியிலேயே இயங்கும்.",
                               "Only soft, natural voices are shown. All of them run on this phone."),
                            color = TextDim, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                        if (voiceList.isEmpty())
                            Text(t("குரல்கள் ஏற்றப்படுகின்றன", "Loading voices"),
                                color = TextDim, fontSize = 12.sp)
                        voiceList.take(6).forEachIndexed { idx, v ->
                            AppRow(AgentVoice.friendlyName(v, idx + 1)) {
                                TextButton(onClick = {
                                    pickedVoice = v.name; chosenVoice = v.name; applyVoice()
                                    speak(t("வணக்கம், நான் நிலாரா. உங்களுக்கு என்ன உதவி வேண்டும்?",
                                            "Hello, I am Nilara. How can I help you today?"))
                                }) {
                                    Text(if (pickedVoice == v.name)
                                            t("தேர்ந்தெடுக்கப்பட்டது", "Selected")
                                         else t("கேளுங்கள்", "Listen"), color = Cyan)
                                }
                            }
                        }
                        val naturalOk = ::tts.isInitialized &&
                            AgentVoice.hasNaturalVoice(this@MainActivity, tts)
                        if (!AgentVoice.googleTtsInstalled(this@MainActivity)) {
                            Spacer(Modifier.height(8.dp))
                            Text(t("இயற்கையான குரலுக்கு Google Text-to-Speech தேவை. அதை நிறுவி, தமிழ் குரல் தரவைப் பதிவிறக்குங்கள்.",
                                   "A natural voice needs Google Text-to-Speech. Install it, then download the Tamil voice data."),
                                color = Color(0xFFBDBDBD), fontSize = 12.sp)
                            Spacer(Modifier.height(8.dp))
                            GradientButton(t("Google குரல் செயலியைப் பெறு",
                                             "Get Google voice app")) {
                                AgentVoice.openGoogleTtsStore(this@MainActivity)
                            }
                        } else if (!naturalOk) {
                            Spacer(Modifier.height(8.dp))
                            Text(t("உயர் தரக் குரல் தரவு இன்னும் பதிவிறக்கப்படவில்லை. கீழே அழுத்தி, தமிழ் மற்றும் English (India) குரல்களைப் பதிவிறக்குங்கள். பின் இந்தப் பக்கத்திற்குத் திரும்புங்கள்.",
                                   "High-quality voice data is not downloaded yet. Tap below and download the Tamil and English (India) voices, then return to this page."),
                                color = Color(0xFFBDBDBD), fontSize = 12.sp)
                            Spacer(Modifier.height(8.dp))
                            GradientButton(t("குரல் தரவைப் பதிவிறக்கு",
                                             "Download voice data")) {
                                AgentVoice.openVoiceDataDownload(this@MainActivity)
                            }
                            Spacer(Modifier.height(8.dp))
                            GradientButton(t("குரல் அமைப்புகள்", "Voice settings")) {
                                AgentVoice.openTtsSettings(this@MainActivity)
                            }
                        }
                    }
                }
            }
        }
    }

    // ---------------- Sessions ----------------
    @Composable
    private fun SessionsTab(t: (String, String) -> String) {
        var sessions by remember { mutableStateOf(Prefs.sessions(this)) }
        var title by remember { mutableStateOf("") }
        var wake by remember { mutableStateOf("") }
        var picked by remember { mutableStateOf<Set<String>>(emptySet()) }
        var active by remember { mutableStateOf(activeSession) }
        var search by remember { mutableStateOf("") }
        var showPicker by remember { mutableStateOf(false) }
        val apps = remember { CommandEngine.installedApps(this) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    SectionHeader(t("புதிய அமர்வு", "New session"),
                        t("எ.கா. Study Mode: அனுமதித்த செயலிகள் மட்டும்",
                          "E.g. Study Mode: only the apps you allow"))
                    AgentField(title, { title = it }, t("தலைப்பு", "Title"))
                    Spacer(Modifier.height(10.dp))
                    AgentField(wake, { wake = it },
                        t("எழுப்பும் சொற்றொடர் (எ.கா. enable study mode)",
                          "Wake phrase (e.g. enable study mode)"))
                    Spacer(Modifier.height(6.dp))
                    ExpandableHeader(
                        t("அனுமதிக்கப்பட்ட செயலிகள்", "Allowed apps") +
                            if (picked.isEmpty()) "" else " (${picked.size})",
                        "", showPicker) { showPicker = !showPicker }
                    if (showPicker) {
                        AgentField(search, { search = it }, t("செயலியைத் தேடு", "Search apps"))
                        apps.filter { search.isBlank() || it.first.contains(search, true) }
                            .take(30).forEach { (label, pkg) ->
                                AppRow(label) {
                                    Checkbox(pkg in picked,
                                        { on -> picked = if (on) picked + pkg else picked - pkg },
                                        colors = CheckboxDefaults.colors(
                                            checkedColor = Color.White, uncheckedColor = TextDim,
                                            checkmarkColor = Color.White))
                                }
                            }
                    }
                    Spacer(Modifier.height(12.dp))
                    GradientButton(t("அமர்வை உருவாக்கு", "Create session")) {
                        if (title.isNotBlank()) {
                            sessions = sessions + Session(title.trim(),
                                wake.ifBlank { "enable ${title.trim()}" }, picked)
                            Prefs.saveSessions(this@MainActivity, sessions)
                            title = ""; wake = ""; picked = emptySet(); showPicker = false
                        }
                    }
                }
            }
            item { SectionHeader(t("உங்கள் அமர்வுகள்", "Your sessions")) }
            if (sessions.isEmpty()) item {
                Text(t("இன்னும் அமர்வுகள் இல்லை", "No sessions yet"), color = TextDim)
            }
            items(sessions) { s ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(s.title, color = TextMain, fontWeight = FontWeight.Bold)
                            Text(s.wake + " • " + s.apps.size + " " +
                                t("செயலிகள்", "apps"), color = TextDim, fontSize = 12.sp)
                        }
                        AgentSwitch(active.equals(s.title, true)) { on ->
                            active = if (on) s.title else ""; activeSession = active
                        }
                        TextButton(onClick = {
                            sessions = sessions - s
                            Prefs.saveSessions(this@MainActivity, sessions)
                        }) { Text(t("நீக்கு", "Delete"), color = Cyan) }
                    }
                }
            }
        }
    }

    // ---------------- History ----------------
    @Composable
    private fun HistoryTab(t: (String, String) -> String) {
        var history by remember { mutableStateOf(Prefs.history(this)) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t("கட்டளை வரலாறு", "Command history"), color = TextMain,
                            fontWeight = FontWeight.Bold, fontSize = 17.sp,
                            modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            history = Prefs.history(this@MainActivity)
                        }) { Text(t("புதுப்பி", "Refresh"), color = Cyan) }
                        TextButton(onClick = {
                            Prefs.clearHistory(this@MainActivity); history = emptyList()
                        }) { Text(t("அழி", "Clear"), color = Cyan) }
                    }
                    if (history.isEmpty())
                        Text(t("வரலாறு இல்லை", "No history yet"), color = TextDim, fontSize = 12.sp)
                    history.take(100).forEach { h ->
                        Text(h, color = TextDim, fontSize = 12.sp,
                            modifier = Modifier.padding(vertical = 2.dp))
                    }
                }
            }
        }
    }

}
