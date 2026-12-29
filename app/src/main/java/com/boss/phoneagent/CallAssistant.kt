package com.boss.phoneagent

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioDeviceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import com.boss.phoneagent.Prefs.ownerName
import com.boss.phoneagent.Prefs.tamil

/**
 * Busy-call assistant. Runs ONLY on the owner's explicit command
 * ("I am busy, take call" / "busy, call attend pannu"): answers the
 * ringing call, speaks the busy message aloud on speakerphone so the
 * caller hears it through the microphone, then ends the call.
 * Android does not let a normal app inject TTS audio directly into
 * the call uplink, so speakerphone + mic is the honest mechanism;
 * clarity depends on the phone and surroundings.
 */
object CallAssistant {
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var active = false

    enum class Mode { BUSY_MESSAGE, ANSWER_ONLY, END_ONLY, NONE }

    /** Strict separation, never mix:
     *  busy + take/attend call -> answer + AI busy message
     *  call attend/answer only -> answer, NO message
     *  call cut/end/reject     -> end/reject only */
    fun mode(raw: String): Mode {
        val s = " " + raw.lowercase().trim() + " "
        val call = listOf("call", "அழைப்பு").any { it in s }
        if (!call) return Mode.NONE
        val busy = listOf("busy", "பிசி").any { it in s }
        val end = listOf("cut", "end", "reject", "decline", "disconnect",
            "niruthu", "stop", "close", "mudu", "வெட்டு", "நிறுத்து", "முடி")
            .any { " $it " in s || " $it" in s }
        val attend = listOf("attend", "answer", "pick", "take", "handle",
            "edu", "eduthu", "pesu", "எடு", "பேசு").any { it in s }
        return when {
            end && !busy -> Mode.END_ONLY
            busy && attend -> Mode.BUSY_MESSAGE
            attend && !busy -> Mode.ANSWER_ONLY
            else -> Mode.NONE
        }
    }
    fun isIntent(raw: String) = mode(raw) != Mode.NONE
    fun isBusyIntent(raw: String) = mode(raw) == Mode.BUSY_MESSAGE

    fun message(c: Context): String {
        val name = c.ownerName.trim()
        val who = when {
            name.isBlank() -> "I am Nilara, the AI assistant"
            name.endsWith("s", true) -> "I am $name' AI assistant"
            else -> "I am $name's AI assistant"
        }
        return "Hello, $who. He is busy at work right now. " +
            "Please call later. Thanks for calling."
    }

    @Suppress("DEPRECATION")
    private fun callState(c: Context): Int = try {
        c.getSystemService(TelephonyManager::class.java).callState
    } catch (_: Exception) { TelephonyManager.CALL_STATE_IDLE }

    fun execute(c: Context, reply: (String) -> Unit, mode: Mode = Mode.BUSY_MESSAGE) {
        fun r(ta: String, en: String) = reply(if (c.tamil) ta else en)
        if (active) { r("அழைப்பை ஏற்கனவே கையாள்கிறேன்", "Already handling the call"); return }
        Prefs.log(c, "CallAssistant: mode=$mode name='${c.ownerName}'")
        val granted = ContextCompat.checkSelfPermission(
            c, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            Prefs.log(c, "CallAssistant: ANSWER_PHONE_CALLS permission missing")
            r("அழைப்பு அனுமதி இல்லை. Nilara அமைப்புகள் > அனுமதிகள் > அழைப்புக்குப் பதில் என்பதைக் கொடுங்கள்",
              "Call permission missing. Grant Nilara Settings > Permissions > Answer calls")
            return
        }
        val telecom = c.getSystemService(TelecomManager::class.java)
        val state = callState(c)
        Prefs.log(c, "CallAssistant: callState=$state")
        if (state == TelephonyManager.CALL_STATE_IDLE) {
            r("வரும் அழைப்பு இல்லை", "No incoming call right now"); return
        }
        if (mode == Mode.END_ONLY) {
            try {
                telecomEnd(c)
                Prefs.log(c, "CallAssistant: end/reject only, state=$state")
                r("அழைப்பை முடித்தேன்", "Call ended")
            } catch (e: Exception) {
                Prefs.log(c, "CallAssistant: end failed ${e.message}")
                r("அழைப்பை முடிக்க முடியவில்லை", "Could not end the call")
            }
            return
        }
        active = true
        if (mode == Mode.BUSY_MESSAGE) setupSpeakerForCaller(c) // BEFORE answer
        if (state == TelephonyManager.CALL_STATE_RINGING) {
            try {
                telecom.acceptRingingCall()
                Prefs.log(c, "CallAssistant: acceptRingingCall sent")
            } catch (e: Exception) {
                Prefs.log(c, "CallAssistant: acceptRingingCall failed ${e.message}")
            }
        }
        // Wait for the call to connect; if Telecom did not answer,
        // fall back to tapping the on-screen Answer button once.
        handler.postDelayed({
            if (callState(c) == TelephonyManager.CALL_STATE_OFFHOOK) {
                if (mode == Mode.BUSY_MESSAGE) speakMessage(c, reply)
                else { active = false; Prefs.log(c, "CallAssistant: answered only, no message"); reply("") }
            } else {
                val hand = AgentAccessibilityService.instance
                val btn = hand?.findBest("answer") ?: hand?.findBest("accept")
                if (btn != null) {
                    hand!!.tapElement(btn)
                    Prefs.log(c, "CallAssistant: tapped on-screen answer '${btn.label}'")
                    handler.postDelayed({
                        if (callState(c) == TelephonyManager.CALL_STATE_OFFHOOK) {
                            if (mode == Mode.BUSY_MESSAGE) speakMessage(c, reply)
                            else { active = false; reply("") }
                        }
                        else {
                            active = false
                            Prefs.log(c, "CallAssistant: call did not connect")
                            r("அழைப்பை எடுக்க முடியவில்லை", "Could not answer the call")
                        }
                    }, 1400)
                } else {
                    active = false
                    Prefs.log(c, "CallAssistant: no answer button found")
                    r("அழைப்பை எடுக்க முடியவில்லை", "Could not answer the call")
                }
            }
        }, 1300)
    }

    private fun telecomEnd(c: Context) {
        c.getSystemService(TelecomManager::class.java).endCall()
    }

    /** Maximise speaker-to-mic pickup: caller cannot hear TTS routed
     *  to earpiece/voice-communication stream (echo canceller eats it).
     *  Force speaker communication device + media stream at max. */
    @Suppress("DEPRECATION")
    private fun setupSpeakerForCaller(c: Context) {
        try {
            val am = c.getSystemService(AudioManager::class.java)
            am.mode = AudioManager.MODE_IN_CALL
            am.isMicrophoneMute = false
            am.isSpeakerphoneOn = true
            if (Build.VERSION.SDK_INT >= 31) {
                val speaker = am.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (speaker != null) {
                    val ok = am.setCommunicationDevice(speaker)
                    Prefs.log(c, "CallAssistant: setCommunicationDevice speaker=$ok")
                }
            }
            for (stream in intArrayOf(AudioManager.STREAM_MUSIC,
                    AudioManager.STREAM_VOICE_CALL)) {
                am.setStreamVolume(stream, am.getStreamMaxVolume(stream), 0)
            }
            BeepSilencer.unmute()
            Prefs.log(c, "CallAssistant: speaker=${am.isSpeakerphoneOn} mute=${am.isMicrophoneMute} " +
                "mode=${am.mode} musicVol=${am.getStreamVolume(AudioManager.STREAM_MUSIC)}/" +
                "${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}")
        } catch (e: Exception) {
            Prefs.log(c, "CallAssistant: speaker setup failed ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun speakMessage(c: Context, reply: (String) -> Unit) {
        val am = c.getSystemService(AudioManager::class.java)
        val savedSpeaker = try { am.isSpeakerphoneOn } catch (_: Exception) { false }
        val savedMute = try { am.isMicrophoneMute } catch (_: Exception) { false }
        val savedVol = try { am.getStreamVolume(AudioManager.STREAM_VOICE_CALL) }
            catch (_: Exception) { -1 }
        val savedMusic = try { am.getStreamVolume(AudioManager.STREAM_MUSIC) }
            catch (_: Exception) { -1 }
        val savedMode = try { am.mode } catch (_: Exception) { AudioManager.MODE_NORMAL }
        var finished = false
        var tts: TextToSpeech? = null

        fun finish(ok: Boolean, why: String) {
            if (finished) return
            finished = true
            Prefs.log(c, "CallAssistant: message done ok=$ok ($why), ending call")
            handler.postDelayed({
                try {
                    if (callState(c) != TelephonyManager.CALL_STATE_IDLE)
                        c.getSystemService(TelecomManager::class.java).endCall()
                } catch (e: Exception) {
                    Prefs.log(c, "CallAssistant: endCall failed ${e.message}")
                }
                try {
                    am.isSpeakerphoneOn = savedSpeaker
                    am.isMicrophoneMute = savedMute
                    if (savedVol >= 0)
                        am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, savedVol, 0)
                    if (savedMusic >= 0)
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, savedMusic, 0)
                    if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
                    am.mode = savedMode
                } catch (_: Exception) {}
                try { tts?.shutdown() } catch (_: Exception) {}
                active = false
                reply(if (c.tamil) "அழைப்பை எடுத்து, பிஸி என்று சொல்லி, அழைப்பை முடித்தேன்"
                      else "Answered, told them you are busy, and ended the call")
            }, 700)
        }

        setupSpeakerForCaller(c)
        BeepSilencer.unmute()
        val msg = message(c)
        Prefs.log(c, "CallAssistant: speaking on speakerphone: $msg")
        tts = AgentVoice.create(c.applicationContext) { ready, ok ->
            tts = ready
            if (!ok) { finish(false, "tts failed"); return@create }
            AgentVoice.applyEnglish(c, ready)
            try {
                ready.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build())
            } catch (_: Exception) {}
            ready.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { handler.post { finish(true, "spoken") } }
                @Deprecated("deprecated")
                override fun onError(id: String?) { handler.post { finish(false, "tts error") } }
                override fun onError(id: String?, code: Int) {
                    handler.post { finish(false, "tts error $code") }
                }
            })
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }
            ready.setSpeechRate(0.85f)
            // Connect settle + speak twice: speaker-to-mic pickup is
            // lossy, repetition maximises caller hearing it. Utterance
            // listener fires per utterance; finish on second done.
            var doneCount = 0
            ready.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {
                    Prefs.log(c, "CallAssistant: utterance start $id speaker=${am.isSpeakerphoneOn} mute=${am.isMicrophoneMute}")
                }
                override fun onDone(id: String?) {
                    handler.post { if (++doneCount >= 2) finish(true, "spoken x2") }
                }
                @Deprecated("deprecated")
                override fun onError(id: String?) { handler.post { finish(false, "tts error") } }
                override fun onError(id: String?, code: Int) {
                    handler.post { finish(false, "tts error $code") }
                }
            })
            handler.postDelayed({
                setupSpeakerForCaller(c)
                val r1 = ready.speak(msg, TextToSpeech.QUEUE_FLUSH, params, "busy-call-1")
                val r2 = ready.speak(msg, TextToSpeech.QUEUE_ADD, params, "busy-call-2")
                Prefs.log(c, "CallAssistant: speak results=$r1,$r2")
                if (r1 != TextToSpeech.SUCCESS) finish(false, "speak rejected")
            }, 1200)
        }
        handler.postDelayed({ finish(false, "timeout") }, 25000)
    }
}
