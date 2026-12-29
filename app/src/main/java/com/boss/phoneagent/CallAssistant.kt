package com.boss.phoneagent

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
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

    fun isIntent(raw: String): Boolean {
        val s = " " + raw.lowercase().trim() + " "
        val busy = listOf("busy", "velai", "work la", "பிசி", "வேலை")
            .any { it in s }
        val call = listOf("call", "அழைப்பு").any { it in s }
        val action = listOf("take", "answer", "attend", "pick", "handle",
            "edu", "eduthu", "pesu", "எடு", "பேசு").any { it in s }
        return call && action && (busy || "take" in s || "answer" in s ||
            "attend" in s || "pick" in s)
    }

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

    fun execute(c: Context, reply: (String) -> Unit) {
        fun r(ta: String, en: String) = reply(if (c.tamil) ta else en)
        if (active) { r("அழைப்பை ஏற்கனவே கையாள்கிறேன்", "Already handling the call"); return }
        Prefs.log(c, "CallAssistant: busy-call command, name='${c.ownerName}'")
        val granted = ContextCompat.checkSelfPermission(
            c, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            Prefs.log(c, "CallAssistant: ANSWER_PHONE_CALLS permission missing")
            r("அழைப்பு அனுமதி இல்லை. Nilara அமைப்புகள் > அனுமதிகள் > அழைப்புக்குப் பதில் என்பதைக் கொடுங்கள்",
              "Call permission missing. Grant Nilara Settings > Permissions > Answer calls")
            return
        }
        val state = callState(c)
        Prefs.log(c, "CallAssistant: callState=$state")
        if (state == TelephonyManager.CALL_STATE_IDLE) {
            r("வரும் அழைப்பு இல்லை", "No incoming call right now"); return
        }
        active = true
        val telecom = c.getSystemService(TelecomManager::class.java)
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
                speakMessage(c, reply)
            } else {
                val hand = AgentAccessibilityService.instance
                val btn = hand?.findBest("answer") ?: hand?.findBest("accept")
                if (btn != null) {
                    hand!!.tapElement(btn)
                    Prefs.log(c, "CallAssistant: tapped on-screen answer '${btn.label}'")
                    handler.postDelayed({
                        if (callState(c) == TelephonyManager.CALL_STATE_OFFHOOK)
                            speakMessage(c, reply)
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

    @Suppress("DEPRECATION")
    private fun speakMessage(c: Context, reply: (String) -> Unit) {
        val am = c.getSystemService(AudioManager::class.java)
        val savedSpeaker = try { am.isSpeakerphoneOn } catch (_: Exception) { false }
        val savedMute = try { am.isMicrophoneMute } catch (_: Exception) { false }
        val savedVol = try { am.getStreamVolume(AudioManager.STREAM_VOICE_CALL) }
            catch (_: Exception) { -1 }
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
                } catch (_: Exception) {}
                try { tts?.shutdown() } catch (_: Exception) {}
                active = false
                reply(if (c.tamil) "அழைப்பை எடுத்து, பிஸி என்று சொல்லி, அழைப்பை முடித்தேன்"
                      else "Answered, told them you are busy, and ended the call")
            }, 700)
        }

        try {
            am.isSpeakerphoneOn = true
            am.isMicrophoneMute = false
            val max = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
            am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, max, 0)
        } catch (e: Exception) {
            Prefs.log(c, "CallAssistant: speaker setup failed ${e.message}")
        }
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
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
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
            // Short pause so the caller hears the whole message.
            handler.postDelayed({
                val res = ready.speak(msg, TextToSpeech.QUEUE_FLUSH, params, "busy-call")
                Prefs.log(c, "CallAssistant: speak result=$res")
                if (res != TextToSpeech.SUCCESS) finish(false, "speak rejected")
            }, 600)
        }
        handler.postDelayed({ finish(false, "timeout") }, 25000)
    }
}
