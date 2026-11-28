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

    /**
     * Universal native node click/long-click at (x, y) via AccessibilityNodeInfo.ACTION_CLICK.
     * Works reliably even on bottom sheets, attachment buttons, and keyboard-occluded toolbars.
     */
    fun clickNodeAt(displayId: Int, x: Int, y: Int, longPress: Boolean = false): Boolean {
        val windows = windowsOnAllDisplays.get(displayId)
            ?.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            ?.sortedByDescending { it.layer }
            .orEmpty()
        val action = if (longPress) {
            android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK
        } else {
            android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK
        }
        for (w in windows) {
            val root = w.root ?: continue
            val target = findSmallestClickableAt(root, x, y, longPress)
            if (target != null && target.performAction(action)) {
                return true
            }
        }
        return false
    }

    private fun findSmallestClickableAt(
        node: android.view.accessibility.AccessibilityNodeInfo?,
        x: Int,
        y: Int,
        longPress: Boolean,
    ): android.view.accessibility.AccessibilityNodeInfo? {
        if (node == null || !node.isVisibleToUser) return null
        val r = android.graphics.Rect()
        node.getBoundsInScreen(r)
        if (!r.contains(x, y)) return null
        var best: android.view.accessibility.AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        for (i in 0 until node.childCount) {
            val childMatch = findSmallestClickableAt(node.getChild(i), x, y, longPress)
            if (childMatch != null) {
                val cr = android.graphics.Rect()
                childMatch.getBoundsInScreen(cr)
                val area = cr.width().toLong() * cr.height().toLong()
                if (area < bestArea) {
                    bestArea = area
                    best = childMatch
                }
            }
        }
        if (best != null) return best
        val ok = if (longPress) node.isLongClickable else (node.isClickable || node.isEditable)
        return if (ok) node else null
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

    /**
     * Scroll the active app on [displayId] using a smooth native AccessibilityService swipe gesture
     * first (clean & fluid on Twitter/X, YouTube, Chrome, and Compose feeds), falling back to
     * AccessibilityNodeInfo.ACTION_SCROLL_FORWARD/BACKWARD if gesture dispatch is unavailable.
     */
    fun scrollDisplay(displayId: Int, direction: String): Boolean {
        val isCover = displayId != 0
        val width = if (isCover) 1080f else 1224f
        val height = if (isCover) 1272f else 2992f
        val (x1, y1, x2, y2) = when (direction) {
            "up" -> listOf(width * 0.5f, height * 0.28f, width * 0.5f, height * 0.78f)
            "left" -> listOf(width * 0.82f, height * 0.5f, width * 0.18f, height * 0.5f)
            "right" -> listOf(width * 0.18f, height * 0.5f, width * 0.82f, height * 0.5f)
            else -> listOf(width * 0.5f, height * 0.78f, width * 0.5f, height * 0.26f)
        }
        if (dispatchSwipeGesture(displayId, x1, y1, x2, y2, 420L)) {
            return true
        }
        val windows = windowsOnAllDisplays.get(displayId)
            ?.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            ?.sortedByDescending { it.layer }
            .orEmpty()
        val action = when (direction) {
            "up", "left" -> android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else -> android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        }
        for (w in windows) {
            val root = w.root ?: continue
            val scrollable = findLargestScrollable(root)
            if (scrollable != null && scrollable.performAction(action)) {
                return true
            }
        }
        return false
    }

    fun dispatchSwipeGesture(
        displayId: Int,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = 300L,
    ): Boolean {
        return try {
            val path = android.graphics.Path().apply {
                moveTo(x1, y1)
                lineTo(x2, y2)
            }
            val builder = android.accessibilityservice.GestureDescription.Builder()
                .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0L, durationMs))
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                builder.setDisplayId(displayId)
            }
            dispatchGesture(builder.build(), null, null)
        } catch (t: Throwable) {
            Log.w(TAG, "dispatchSwipeGesture failed", t)
            false
        }
    }

    fun dispatchTapGesture(displayId: Int, x: Float, y: Float): Boolean {
        return try {
            val path = android.graphics.Path().apply {
                moveTo(x, y)
            }
            val builder = android.accessibilityservice.GestureDescription.Builder()
                .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0L, 45L))
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                builder.setDisplayId(displayId)
            }
            dispatchGesture(builder.build(), null, null)
        } catch (t: Throwable) {
            Log.w(TAG, "dispatchTapGesture failed", t)
            false
        }
    }

    private fun findLargestScrollable(root: android.view.accessibility.AccessibilityNodeInfo): android.view.accessibility.AccessibilityNodeInfo? {
        var best: android.view.accessibility.AccessibilityNodeInfo? = null
        var bestArea = -1L
        val rect = android.graphics.Rect()
        fun walk(node: android.view.accessibility.AccessibilityNodeInfo?) {
            if (node == null || !node.isVisibleToUser) return
            if (node.isScrollable) {
                node.getBoundsInScreen(rect)
                val area = rect.width().toLong() * rect.height().toLong()
                if (area > bestArea) {
                    bestArea = area
                    best = node
                }
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i))
            }
        }
        walk(root)
        return best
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

    /**
     * GPU-accelerated display screenshot via SurfaceFlinger HardwareBuffer (API 30+, ~50ms, zero su/disk).
     */
    fun captureDisplayScreenshotJpeg(displayId: Int, targetWidth: Int = 540): ByteArray? {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return null
        val latch = java.util.concurrent.CountDownLatch(1)
        var jpeg: ByteArray? = null
        try {
            takeScreenshot(
                displayId,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hwBuf = screenshot.hardwareBuffer
                            val cs = screenshot.colorSpace
                            val hwBmp = android.graphics.Bitmap.wrapHardwareBuffer(hwBuf, cs)
                            if (hwBmp != null) {
                                val swBmp = hwBmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                                hwBmp.recycle()
                                hwBuf.close()
                                if (swBmp != null) {
                                    val scale = targetWidth.toFloat() / swBmp.width.coerceAtLeast(1)
                                    val targetH = (swBmp.height * scale).toInt().coerceAtLeast(1)
                                    val scaled = android.graphics.Bitmap.createScaledBitmap(swBmp, targetWidth, targetH, true)
                                    val out = java.io.ByteArrayOutputStream()
                                    scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 72, out)
                                    if (scaled !== swBmp) scaled.recycle()
                                    swBmp.recycle()
                                    jpeg = out.toByteArray()
                                }
                            } else {
                                hwBuf.close()
                            }
                        } catch (t: Throwable) {
                            Log.w(TAG, "takeScreenshot decode error: ${t.message}")
                        } finally {
                            latch.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        Log.w(TAG, "takeScreenshot failed errorCode=$errorCode display=$displayId")
                        latch.countDown()
                    }
                },
            )
            latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
        } catch (t: Throwable) {
            Log.w(TAG, "takeScreenshot exception: ${t.message}")
        }
        return jpeg
    }

    /**
     * Zero-su global navigation key (< 2ms).
     */
    fun performKeyAction(key: String): Boolean {
        val action = when (key) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recent" -> GLOBAL_ACTION_RECENTS
            else -> return false
        }
        return try {
            performGlobalAction(action)
        } catch (_: Throwable) {
            false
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
