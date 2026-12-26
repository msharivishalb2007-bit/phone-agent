package com.boss.phoneagent

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity

/**
 * Trampoline brought to the foreground by a full-screen-intent
 * notification, so it can launch the target app from the foreground
 * (background startActivity is blocked by Android BAL rules).
 */
class LaunchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("pkg") ?: AppLauncher.pendingPackage ?: ""
        val target = AppLauncher.pendingIntent
        AppLauncher.pendingIntent = null
        AppLauncher.pendingPackage = null
        Prefs.log(this, "LaunchActivity pkg=$pkg hasIntent=${target != null}")
        var launched = false
        if (target != null) {
            try {
                startActivity(Intent(target).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
                launched = true
            } catch (e: Exception) {
                Prefs.log(this, "LaunchActivity target failed: ${e.message}")
            }
        }
        if (!launched && pkg.isNotBlank()) {
            val launch = packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                try {
                    startActivity(launch.addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
                    launched = true
                } catch (e: Exception) {
                    Prefs.log(this, "LaunchActivity launch failed: ${e.message}")
                }
            }
        }
        if (!launched && pkg == "com.whatsapp") {
            for (uri in listOf("whatsapp://", "https://wa.me")) {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))
                        .setPackage(pkg)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    launched = true
                    break
                } catch (e: Exception) {
                    Prefs.log(this, "LaunchActivity whatsapp fallback $uri failed: ${e.message}")
                }
            }
        }
        window.decorView.postDelayed({ finish() }, 700)
    }
}
