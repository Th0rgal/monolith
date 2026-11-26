package de.mm20.launcher2.ui.starship

import android.accessibilityservice.AccessibilityService
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent

/**
 * Intercepts Motorola's hardcoded SecondaryDisplayLauncher on Display #1
 * (services.jar hardcodes pkg=com.motorola.launcher.secondarydisplay in
 * getSecondaryHomeIntent, bypassing config_secondaryHomePackage) and
 * instantaneously redirects Display #1 to MonolithCoverActivity.
 *
 * Strictly filtered to packageNames="com.motorola.launcher.secondarydisplay"
 * and TYPE_WINDOW_STATE_CHANGED so it uses 0% CPU when not on the cover home.
 */
class MonolithCoverRedirectService : AccessibilityService() {

    private var lastRedirectMs = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg != "com.motorola.launcher.secondarydisplay") return

        val cls = event.className?.toString().orEmpty()
        if (!cls.endsWith("SecondaryDisplayLauncher")) return

        val km = getSystemService(KeyguardManager::class.java)
        if (km?.isKeyguardLocked == true) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastRedirectMs < 250L) return
        lastRedirectMs = now

        try {
            val intent = Intent(this, MonolithCoverActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                )
            }
            val opts = ActivityOptions.makeBasic().apply {
                launchDisplayId = 1
            }
            startActivity(intent, opts.toBundle())
        } catch (_: Throwable) {
        }
    }

    override fun onInterrupt() {}
}
