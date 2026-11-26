package de.mm20.launcher2.ui.starship

import android.accessibilityservice.AccessibilityService
import android.app.ActivityOptions
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/**
 * Intercepts Motorola's hardcoded SecondaryDisplayLauncher on Display #1
 * (services.jar hardcodes pkg=com.motorola.launcher.secondarydisplay in
 * getSecondaryHomeIntent, bypassing config_secondaryHomePackage) and
 * instantaneously redirects Display #1 to MonolithCoverActivity.
 *
 * Uses windowsOnAllDisplays[1] + TYPE_WINDOW_STATE_CHANGED / TYPE_WINDOWS_CHANGED
 * so Display #1 (cover screen) transitions are caught reliably on Android 15.
 */
class MonolithCoverRedirectService : AccessibilityService() {

    private var lastRedirectMs = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val shouldRedirect = when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString().orEmpty()
                val cls = event.className?.toString().orEmpty()
                pkg == MOTO_COVER_PKG && (cls.isEmpty() || cls.endsWith("SecondaryDisplayLauncher"))
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                val coverWindows = windowsOnAllDisplays.get(1)
                val topAppWindow = coverWindows
                    ?.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
                    ?.maxByOrNull { it.layer }
                val topPkg = topAppWindow?.root?.packageName?.toString()
                topPkg == MOTO_COVER_PKG
            }
            else -> false
        }
        if (!shouldRedirect) return

        val now = SystemClock.elapsedRealtime()
        if (now - lastRedirectMs < 350L) return
        lastRedirectMs = now

        Log.i(TAG, "Intercepted $MOTO_COVER_PKG on Display #1 -> launching MonolithCoverActivity")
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
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to redirect Display #1", t)
        }
    }

    override fun onInterrupt() {}

    companion object {
        private const val TAG = "MonolithCoverRedirect"
        private const val MOTO_COVER_PKG = "com.motorola.launcher.secondarydisplay"
    }
}
