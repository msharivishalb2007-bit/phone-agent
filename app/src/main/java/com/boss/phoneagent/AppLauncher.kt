package com.boss.phoneagent

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * Reliable app launching from background (Android 10+ BAL restriction).
 *
 * startActivity() from a background service is silently blocked unless the
 * app has an exemption (e.g. SYSTEM_ALERT_WINDOW overlay permission).
 * So we try, in order, verifying the foreground package after each attempt
 * and only speaking "Opened" once the target is really on screen:
 *   1. direct launch (works from foreground, with overlay permission,
 *      or via the accessibility service context)
 *   2. full-screen-intent notification -> LaunchActivity trampoline,
 *      which then launches the target from the foreground
 *   3. fallback VIEW intents (e.g. whatsapp:// , https://wa.me)
 */
object AppLauncher {
    private val handler = Handler(Looper.getMainLooper())

    /** Intent handed to LaunchActivity when launched via full-screen intent. */
    var pendingIntent: Intent? = null
    var pendingPackage: String? = null

    fun canOverlay(c: Context): Boolean = Settings.canDrawOverlays(c)

    fun launchApp(c: Context, label: String, pkg: String, r: (String, String) -> Unit) {
        if (pkg == c.packageName) { // never launch Nilara/sample game
            Prefs.log(c, "Launch refused: own package $pkg")
            r("புரியவில்லை, திரும்பச் சொல்லுங்கள்",
              "I didn't understand, please say again"); return
        }
        val pm = c.packageManager
        var main = pm.getLaunchIntentForPackage(pkg)
        if (main == null) {
            val act = pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setPackage(pkg), 0).firstOrNull()
            if (act != null) {
                main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(ComponentName(pkg, act.activityInfo.name))
            }
        }
        val fallbacks = mutableListOf<Intent>()
        if (pkg == "com.whatsapp") {
            fallbacks += Intent(Intent.ACTION_VIEW, Uri.parse("whatsapp://"))
                .setPackage(pkg)
            fallbacks += Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me"))
                .setPackage(pkg)
        }
        if (main == null && fallbacks.isEmpty()) {
            Prefs.log(c, "Launch $pkg: no launch intent")
            r("$label திறக்க முடியவில்லை", "Could not open $label")
            return
        }
        launch(c, label, pkg, main ?: fallbacks.removeAt(0), fallbacks,
            "$label திறந்தேன்", "Opened $label", r)
    }

    fun launchIntent(c: Context, intent: Intent, label: String, pkg: String?,
                     successTa: String, successEn: String, r: (String, String) -> Unit) {
        if (pkg == c.packageName ||
            intent.component?.packageName == c.packageName) {
            Prefs.log(c, "LaunchIntent refused: own package")
            r("புரியவில்லை, திரும்பச் சொல்லுங்கள்",
              "I didn't understand, please say again"); return
        }
        val fallbacks = if (pkg == "com.whatsapp") listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("whatsapp://")).setPackage(pkg),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me")).setPackage(pkg)
        ) else emptyList()
        launch(c, label, pkg, intent, fallbacks, successTa, successEn, r)
    }

    private fun withFlags(i: Intent): Intent = Intent(i).addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

    private fun foregroundPackage(): String =
        AgentAccessibilityService.instance?.foregroundPackage()
            ?: AgentAccessibilityService.currentPackage

    private fun launch(c: Context, label: String, pkg: String?, main: Intent,
                       fallbacks: List<Intent>, successTa: String, successEn: String,
                       r: (String, String) -> Unit) {
        val appCtx = c.applicationContext
        val beforePkg = foregroundPackage()
        val hasA11y = AgentAccessibilityService.instance != null
        Prefs.log(appCtx, "Launch $label pkg=$pkg from=${c.javaClass.simpleName} " +
            "overlay=${canOverlay(appCtx)} a11y=$hasA11y fg=$beforePkg")

        fun isOpen(): Boolean {
            val fg = foregroundPackage()
            return if (pkg != null) fg == pkg
                   else fg.isNotBlank() && fg != appCtx.packageName && fg != beforePkg
        }
        fun verify(timeoutMs: Long, done: (Boolean) -> Unit) {
            if (!hasA11y) {
                // Cannot verify without accessibility; wait briefly then report unknown.
                handler.postDelayed({ done(false) }, timeoutMs)
                return
            }
            val start = System.currentTimeMillis()
            fun poll() {
                when {
                    isOpen() -> done(true)
                    System.currentTimeMillis() - start >= timeoutMs -> done(false)
                    else -> handler.postDelayed({ poll() }, 300)
                }
            }
            handler.postDelayed({ poll() }, 400)
        }
        fun succeed(method: String) {
            Prefs.log(appCtx, "Launch $label OK via $method fg=${foregroundPackage()}")
            r(successTa, successEn)
        }
        fun fail() {
            val overlay = canOverlay(appCtx)
            Prefs.log(appCtx, "Launch $label FAILED fg=${foregroundPackage()} overlay=$overlay a11y=$hasA11y")
            when {
                !hasA11y -> r(
                    "$label திறக்க முயற்சித்தேன். உறுதி செய்ய அணுகல் அமைப்பை இயக்குங்கள்",
                    "Tried to open $label. Turn on accessibility so I can confirm it opened")
                !overlay -> r(
                    "$label திறக்க முடியவில்லை. அமைப்புகளில் 'மற்ற செயலிகளின் மேல் காட்டு' அனுமதி கொடுங்கள்",
                    "Could not open $label. In Settings, allow 'Display over other apps' for Nilara")
                else -> r("$label திறக்க முடியவில்லை", "Could not open $label")
            }
        }
        fun tryFallbacks(index: Int) {
            if (index >= fallbacks.size) { fail(); return }
            val fb = fallbacks[index]
            Prefs.log(appCtx, "Launch $label fallback ${index + 1}: ${fb.data}")
            try {
                (AgentAccessibilityService.instance ?: appCtx).startActivity(withFlags(fb))
            } catch (e: Exception) {
                Prefs.log(appCtx, "Launch fallback failed: ${e.message}")
            }
            verify(1600) { ok -> if (ok) succeed("fallback") else tryFallbacks(index + 1) }
        }
        fun tryFullScreenIntent() {
            Prefs.log(appCtx, "Launch $label via full-screen intent")
            val sent = postFullScreenIntent(appCtx, label, pkg, main)
            if (!sent) { tryFallbacks(0); return }
            verify(2500) { ok -> if (ok) succeed("fullScreenIntent") else tryFallbacks(0) }
        }
        fun tryOverlayLaunch() {
            // Some OEMs only honour the BAL exemption while an overlay
            // window is actually visible. Flash a 1x1 transparent
            // overlay, launch from under it, then remove it.
            if (!canOverlay(appCtx)) { tryFullScreenIntent(); return }
            Prefs.log(appCtx, "Launch $label via overlay window")
            var view: View? = null
            try {
                val wm = appCtx.getSystemService(WindowManager::class.java)
                view = View(appCtx)
                val type = if (Build.VERSION.SDK_INT >= 26)
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
                val lp = WindowManager.LayoutParams(
                    1, 1, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }
                wm.addView(view, lp)
                handler.postDelayed({
                    try { appCtx.startActivity(withFlags(main)) }
                    catch (e: Exception) { Prefs.log(appCtx, "Overlay launch failed: ${e.message}") }
                    handler.postDelayed({
                        try { wm.removeView(view) } catch (_: Exception) {}
                    }, 600)
                }, 120)
            } catch (e: Exception) {
                Prefs.log(appCtx, "Overlay window failed: ${e.message}")
                tryFullScreenIntent(); return
            }
            verify(2200) { ok -> if (ok) succeed("overlay") else tryFullScreenIntent() }
        }

        // Attempt 1: direct. Foreground activity always works; background
        // works with overlay permission; accessibility context helps on
        // some devices. Verification decides, not the startActivity call.
        var directThrew = false
        try {
            val ctx: Context = when {
                c is Activity -> c
                AgentAccessibilityService.instance != null -> AgentAccessibilityService.instance!!
                else -> appCtx
            }
            ctx.startActivity(withFlags(main))
            Prefs.log(appCtx, "Launch $label direct startActivity sent")
        } catch (e: Exception) {
            directThrew = true
            Prefs.log(appCtx, "Launch $label direct failed: ${e.message}")
        }
        // Foreground activity launch is not BAL-blocked: if it did not
        // throw, the app is opening even if accessibility cannot verify.
        if (c is Activity && !directThrew) { succeed("direct-foreground"); return }
        verify(1600) { ok ->
            when {
                ok -> succeed("direct")
                // Already on screen before we started counts as open.
                pkg != null && beforePkg == pkg && hasA11y -> succeed("already-foreground")
                else -> tryOverlayLaunch()
            }
        }
    }

    private fun postFullScreenIntent(c: Context, label: String, pkg: String?,
                                     target: Intent): Boolean {
        return try {
            val nm = c.getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                "launch", "App launch", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(false)
            }
            nm.createNotificationChannel(channel)
            if (Build.VERSION.SDK_INT >= 34) {
                Prefs.log(c, "Launch canUseFullScreenIntent=${nm.canUseFullScreenIntent()}")
            }
            pendingIntent = withFlags(target)
            pendingPackage = pkg
            val trampoline = Intent(c, LaunchActivity::class.java)
                .putExtra("pkg", pkg ?: "")
                .putExtra("label", label)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val pi = PendingIntent.getActivity(
                c, (pkg ?: label).hashCode(), trampoline,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notif = Notification.Builder(c, "launch")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Nilara")
                .setContentText(label)
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_HIGH)
                .setFullScreenIntent(pi, true)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setTimeoutAfter(6000)
                .build()
            nm.notify(2001, notif)
            true
        } catch (e: Exception) {
            Prefs.log(c, "Launch full-screen intent failed: ${e.message}")
            false
        }
    }
}
