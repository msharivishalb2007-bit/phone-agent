package com.boss.phoneagent

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * Suppresses the SpeechRecognizer "to-doong" beeps.
 *
 * The Google recognizer plays its start/stop beeps on STREAM_MUSIC
 * (some OEMs use SYSTEM / NOTIFICATION), and the EXTRA_SUPPRESS_BEEP
 * extra is ignored by most recognizers. The only reliable suppression
 * is to zero those streams for the short window around
 * startListening() and around end-of-speech/results/error, then
 * restore the EXACT saved volumes.
 *
 * Rules that keep the phone usable:
 *  - volumes are saved once and restored exactly (never left muted);
 *  - restore runs on its own handler, so recognizer restart logic can
 *    never cancel it;
 *  - [unmute] is called before any TTS reply so the agent's own voice
 *    is never muted;
 *  - wake listening is paused entirely while media plays (see
 *    BackgroundService), so this brief mute never cuts into reels.
 */
object BeepSilencer {
    private val streams = intArrayOf(
        AudioManager.STREAM_MUSIC,
        AudioManager.STREAM_NOTIFICATION,
        AudioManager.STREAM_SYSTEM
    )
    private val handler = Handler(Looper.getMainLooper())
    private val saved = mutableMapOf<Int, Int>()
    @Volatile private var muted = false
    private var appCtx: Context? = null
    private val restore = Runnable { unmute() }

    /** Mute beep streams now; auto-restore after [holdMs]. Extends if already muted. */
    @Synchronized
    fun mute(c: Context, holdMs: Long = 1100) {
        appCtx = c.applicationContext
        handler.removeCallbacks(restore)
        if (!muted) {
            try {
                val am = c.getSystemService(AudioManager::class.java)
                for (s in streams) {
                    // Never mute MUSIC while a reel/video plays: that
                    // was the repeated volume-drop the user reported.
                    if (s == AudioManager.STREAM_MUSIC && am.isMusicActive) continue
                    saved[s] = am.getStreamVolume(s)
                    am.setStreamVolume(s, 0, 0)
                }
                muted = true
            } catch (_: Exception) {
                saved.clear()
                muted = false
                return
            }
        }
        handler.postDelayed(restore, holdMs)
    }

    /** Restore exact saved volumes immediately. Safe to call anytime. */
    @Synchronized
    fun unmute() {
        handler.removeCallbacks(restore)
        if (!muted) return
        try {
            val am = appCtx?.getSystemService(AudioManager::class.java)
            if (am != null) for ((s, v) in saved) am.setStreamVolume(s, v, 0)
        } catch (_: Exception) {
        } finally {
            saved.clear()
            muted = false
        }
    }
}
