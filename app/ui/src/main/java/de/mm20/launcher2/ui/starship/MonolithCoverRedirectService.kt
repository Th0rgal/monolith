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

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun dumpDisplayTree(displayId: Int): String {
        val windows = try {
            windowsOnAllDisplays.get(displayId)
        } catch (_: Throwable) {
            null
        } ?: return ""
        val appWindows = windows
            .filter {
                it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION ||
                    it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
            }
            .sortedByDescending { it.layer }
        val lines = mutableListOf<String>()
        val rect = android.graphics.Rect()

        fun walk(node: android.view.accessibility.AccessibilityNodeInfo?, depth: Int) {
            if (node == null || lines.size >= 60 || depth > 24) return
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val clickable = node.isClickable
            val editable = node.isEditable
            if (text.isNotEmpty() || desc.isNotEmpty() || clickable || editable) {
                node.getBoundsInScreen(rect)
                if (!rect.isEmpty) {
                    val label = listOf(text, desc).filter { it.isNotEmpty() }.distinct().joinToString(" / ")
                    val tag = when {
                        editable -> "[input]"
                        clickable -> "[btn]"
                        else -> ""
                    }
                    if (label.isNotEmpty() || editable) {
                        val cx = (rect.left + rect.right) / 2
                        val cy = (rect.top + rect.bottom) / 2
                        lines.add("$tag ${label.ifEmpty { "TextField" }} @ [${rect.left},${rect.top}][${rect.right},${rect.bottom}] (tap $cx,$cy)".trim())
                    }
                }
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }

        for (w in appWindows) {
            val root = w.root ?: continue
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg.isNotEmpty() && lines.isEmpty()) {
                lines.add("DISPLAY $displayId · APP: $pkg")
            }
            walk(root, 0)
            if (lines.size >= 60) break
        }
        return lines.joinToString("\n")
    }

    fun setFocusedText(displayId: Int, text: String): Boolean {
        val windows = try {
            windowsOnAllDisplays.get(displayId)
        } catch (_: Throwable) {
            null
        } ?: return false
        for (w in windows.sortedByDescending { it.layer }) {
            val root = w.root ?: continue
            val focused = root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)
                ?: findFirstEditable(root)
            if (focused != null) {
                val args = android.os.Bundle().apply {
                    putCharSequence(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        text,
                    )
                }
                if (focused.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    return true
                }
            }
        }
        return false
    }

    private fun findFirstEditable(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val found = findFirstEditable(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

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
        @Volatile
        var instance: MonolithCoverRedirectService? = null
            private set
        private const val TAG = "MonolithCoverRedirect"
        private const val MOTO_COVER_PKG = "com.motorola.launcher.secondarydisplay"
    }
}
