package de.mm20.launcher2.ui.starship

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.mm20.launcher2.ui.theme.LauncherTheme
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object CoverWallpaperPrefs {
    private const val PREFS = "monolith_cover_wp"
    const val TARGET_W = 1080
    const val TARGET_H = 1272
    const val MAIN_W = 1224
    const val MAIN_H = 2992

    data class CropConfig(
        val offsetX: Float, // -1f (left) .. 0f (center) .. +1f (right)
        val offsetY: Float, // -1f (top) .. 0f (center) .. +1f (bottom)
        val zoom: Float,    // 1.0f .. 2.5f
        val rotationDeg: Float = 0f, // -45f .. +45f
    )

    fun load(context: Context, isDark: Boolean): CropConfig {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prefix = if (isDark) "dark" else "light"
        val defaultY = if (isDark) 1f else -1f
        return CropConfig(
            offsetX = p.getFloat("${prefix}_x", 0f).coerceIn(-1f, 1f),
            offsetY = p.getFloat("${prefix}_y", defaultY).coerceIn(-1f, 1f),
            zoom = p.getFloat("${prefix}_z", 1f).coerceIn(1f, 2.5f),
            rotationDeg = p.getFloat("${prefix}_rot", 0f).coerceIn(-45f, 45f),
        )
    }

    fun save(context: Context, isDark: Boolean, cfg: CropConfig) {
        val prefix = if (isDark) "dark" else "light"
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat("${prefix}_x", cfg.offsetX.coerceIn(-1f, 1f))
            .putFloat("${prefix}_y", cfg.offsetY.coerceIn(-1f, 1f))
            .putFloat("${prefix}_z", cfg.zoom.coerceIn(1f, 2.5f))
            .putFloat("${prefix}_rot", cfg.rotationDeg.coerceIn(-45f, 45f))
            .putLong("${prefix}_ts", System.currentTimeMillis())
            .apply()
    }

    fun loadMain(context: Context, isDark: Boolean): CropConfig {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prefix = if (isDark) "main_dark" else "main_light"
        return CropConfig(
            offsetX = p.getFloat("${prefix}_x", 0f).coerceIn(-1f, 1f),
            offsetY = p.getFloat("${prefix}_y", 0f).coerceIn(-1f, 1f),
            zoom = p.getFloat("${prefix}_z", 1f).coerceIn(1f, 2.5f),
            rotationDeg = p.getFloat("${prefix}_rot", 0f).coerceIn(-45f, 45f),
        )
    }

    fun saveMain(context: Context, isDark: Boolean, cfg: CropConfig) {
        val prefix = if (isDark) "main_dark" else "main_light"
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat("${prefix}_x", cfg.offsetX.coerceIn(-1f, 1f))
            .putFloat("${prefix}_y", cfg.offsetY.coerceIn(-1f, 1f))
            .putFloat("${prefix}_z", cfg.zoom.coerceIn(1f, 2.5f))
            .putFloat("${prefix}_rot", cfg.rotationDeg.coerceIn(-45f, 45f))
            .putLong("${prefix}_ts", System.currentTimeMillis())
            .apply()
    }

    /**
     * Single source of truth for wallpaper framing: cover-scale × zoom, pan by offset, rotate
     * about the centre. Used by the live engine, the launcher's in-app copy (haze/blur source)
     * and the pre-framed static system bitmap, so all three show the exact same crop.
     */
    fun framingMatrix(
        bmpW: Int,
        bmpH: Int,
        w: Float,
        h: Float,
        cfg: CropConfig,
        out: android.graphics.Matrix = android.graphics.Matrix(),
    ): android.graphics.Matrix {
        val scale = maxOf(w / bmpW.toFloat(), h / bmpH.toFloat()) * cfg.zoom
        val maxPanX = (bmpW * scale - w).coerceAtLeast(0f)
        val maxPanY = (bmpH * scale - h).coerceAtLeast(0f)
        out.reset()
        out.postScale(scale, scale)
        out.postTranslate(-((cfg.offsetX + 1f) * 0.5f) * maxPanX, -((cfg.offsetY + 1f) * 0.5f) * maxPanY)
        if (cfg.rotationDeg != 0f) out.postRotate(cfg.rotationDeg, w * 0.5f, h * 0.5f)
        return out
    }

    private const val SYSTEM_WALLPAPER_ID = "main_system_wallpaper_id"

    /** Portrait pixel size of the main (inner) display, falling back to the Razr 60 Ultra panel. */
    @Suppress("DEPRECATION")
    fun mainDisplaySize(context: Context): Pair<Int, Int> {
        return try {
            val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java)
            val p = android.graphics.Point()
            dm.getDisplay(android.view.Display.DEFAULT_DISPLAY).getRealSize(p)
            val w = minOf(p.x, p.y)
            val h = maxOf(p.x, p.y)
            if (w > 0 && h >= 1600) w to h else MAIN_W to MAIN_H
        } catch (_: Throwable) {
            MAIN_W to MAIN_H
        }
    }

    /**
     * Static (non-live) mode: hand the system a bitmap that is already framed at exactly the
     * main display size. With zero horizontal slack, the WindowManager wallpaper offset (which
     * Recents / Quickstep drives independently of Monolith) can no longer pan it, so Recents
     * shows the same crop as Home, and Home can let the system wallpaper show through instead
     * of painting its own full-screen copy on top.
     */
    fun applyMainStatic(context: Context, isDark: Boolean): Boolean {
        val src = sourceFile(isDark)
        if (!src.exists()) return false
        val bmp = BitmapFactory.decodeFile(src.absolutePath) ?: return false
        val (w, h) = mainDisplaySize(context)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = android.graphics.Canvas(out)
            canvas.drawColor(android.graphics.Color.BLACK)
            val m = framingMatrix(bmp.width, bmp.height, w.toFloat(), h.toFloat(), loadMain(context, isDark))
            canvas.drawBitmap(
                bmp, m,
                android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG),
            )
            val wm = WallpaperManager.getInstance(context)
            val id = wm.setBitmap(out, null, true, WallpaperManager.FLAG_SYSTEM)
            wm.setBitmap(out, null, true, WallpaperManager.FLAG_LOCK)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(SYSTEM_WALLPAPER_ID, id).apply()
            true
        } catch (t: Throwable) {
            android.util.Log.w("MonolithWallpaper", "applyMainStatic failed: ${t.message}")
            false
        } finally {
            bmp.recycle()
            out.recycle()
        }
    }

    fun isMonolithLiveActive(context: Context): Boolean = try {
        WallpaperManager.getInstance(context).wallpaperInfo?.serviceName
            ?.contains("MonolithLiveWallpaperService") == true
    } catch (_: Throwable) {
        false
    }

    /** True when the system wallpaper already shows the Monolith wallpaper (live, or our framed static). */
    fun systemShowsMonolithWallpaper(context: Context): Boolean {
        if (isMonolithLiveActive(context)) return true
        return try {
            val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(SYSTEM_WALLPAPER_ID, -1)
            saved > 0 && WallpaperManager.getInstance(context).getWallpaperId(WallpaperManager.FLAG_SYSTEM) == saved
        } catch (_: Throwable) {
            false
        }
    }

    fun sourceFile(isDark: Boolean): File {
        val name = if (isDark) "omarchnix-dark.jpg" else "omarchnix-light.jpg"
        return File("/sdcard/Pictures/OmarchnixWallpapers/$name")
    }

    fun importImageFromUri(context: Context, uri: Uri, isDark: Boolean): Boolean {
        return try {
            val dst = sourceFile(isDark)
            dst.parentFile?.mkdirs()
            val bmp = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                ?: return false
            dst.outputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            bmp.recycle()
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun rotateSource90(isDark: Boolean): Boolean {
        return try {
            val file = sourceFile(isDark)
            if (!file.exists()) return false
            val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return false
            val m = android.graphics.Matrix().apply { postRotate(90f) }
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (rotated !== bmp) bmp.recycle()
            file.outputStream().use { out ->
                rotated.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            rotated.recycle()
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun computeCropRect(
        bmpW: Int,
        bmpH: Int,
        cfg: CropConfig,
        targetW: Int = TARGET_W,
        targetH: Int = TARGET_H,
    ): android.graphics.Rect {
        val targetAspect = targetW.toFloat() / targetH.toFloat()
        val bmpAspect = bmpW.toFloat() / bmpH.toFloat()
        val baseCropW: Float
        val baseCropH: Float
        if (bmpAspect > targetAspect) {
            baseCropH = bmpH.toFloat()
            baseCropW = baseCropH * targetAspect
        } else {
            baseCropW = bmpW.toFloat()
            baseCropH = baseCropW / targetAspect
        }
        val cropW = (baseCropW / cfg.zoom).coerceIn(64f, bmpW.toFloat())
        val cropH = (baseCropH / cfg.zoom).coerceIn(64f, bmpH.toFloat())
        val maxPanX = (bmpW - cropW).coerceAtLeast(0f)
        val maxPanY = (bmpH - cropH).coerceAtLeast(0f)
        val left = (((cfg.offsetX + 1f) * 0.5f) * maxPanX).roundToInt().coerceIn(0, (bmpW - cropW.roundToInt()).coerceAtLeast(0))
        val top = (((cfg.offsetY + 1f) * 0.5f) * maxPanY).roundToInt().coerceIn(0, (bmpH - cropH.roundToInt()).coerceAtLeast(0))
        val right = (left + cropW.roundToInt()).coerceAtMost(bmpW)
        val bottom = (top + cropH.roundToInt()).coerceAtMost(bmpH)
        return android.graphics.Rect(left, top, right, bottom)
    }

    fun renderAndApply(
        context: Context,
        isDark: Boolean,
        forceRegenerate: Boolean = true,
        reloadSystemUi: Boolean = false,
    ): Boolean {
        val src = sourceFile(isDark)
        if (!src.exists()) return false
        val cfg = load(context, isDark)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val savedTs = prefs.getLong(if (isDark) "dark_ts" else "light_ts", 0L)
        val cliTmp = File(context.cacheDir, if (isDark) "wallpaper_cli_dark_v4.jpg" else "wallpaper_cli_light_v4.jpg")
        val needsBuild = forceRegenerate || !cliTmp.exists() || cliTmp.lastModified() < maxOf(src.lastModified(), savedTs)

        val cliBmp: Bitmap = if (needsBuild) {
            val bmp = BitmapFactory.decodeFile(src.absolutePath) ?: return false
            val outBmp = Bitmap.createBitmap(TARGET_W, TARGET_H, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(outBmp)
            canvas.drawColor(android.graphics.Color.BLACK)
            val baseScale = maxOf(TARGET_W.toFloat() / bmp.width, TARGET_H.toFloat() / bmp.height)
            val scale = baseScale * cfg.zoom
            val maxPanX = (bmp.width * scale - TARGET_W).coerceAtLeast(0f)
            val maxPanY = (bmp.height * scale - TARGET_H).coerceAtLeast(0f)
            val dx = -((cfg.offsetX + 1f) * 0.5f) * maxPanX
            val dy = -((cfg.offsetY + 1f) * 0.5f) * maxPanY
            val m = android.graphics.Matrix().apply {
                postScale(scale, scale)
                postTranslate(dx, dy)
                if (cfg.rotationDeg != 0f) {
                    postRotate(cfg.rotationDeg, TARGET_W * 0.5f, TARGET_H * 0.5f)
                }
            }
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(bmp, m, paint)
            bmp.recycle()
            cliTmp.outputStream().use { out ->
                outBmp.compress(Bitmap.CompressFormat.JPEG, 94, out)
            }
            outBmp
        } else {
            BitmapFactory.decodeFile(cliTmp.absolutePath) ?: return false
        }

        try {
            val wm = WallpaperManager.getInstance(context)
            // Try Motorola CLI Home (4) and CLI Lock flags
            for (flag in intArrayOf(4, 6, 8, 12, 16, 32)) {
                try {
                    wm.setBitmap(cliBmp, null, true, flag)
                } catch (_: Throwable) {
                }
            }
            cliBmp.recycle()
            val reloadCmd = if (reloadSystemUi) " && killall com.android.systemui 2>/dev/null || true" else ""
            ProcessBuilder(
                "su", "-c",
                "for f in wallpaper_cli wallpaper_cli_orig wallpaper_cli_lock wallpaper_cli_lock_orig; do " +
                    "if [ -f /data/system/users/0/\$f ]; then " +
                    "cp '${cliTmp.absolutePath}' /data/system/users/0/\$f && " +
                    "chmod 600 /data/system/users/0/\$f && " +
                    "chown system:system /data/system/users/0/\$f && " +
                    "restorecon /data/system/users/0/\$f 2>/dev/null || true; " +
                    "fi; done$reloadCmd"
            ).redirectErrorStream(true).start().waitFor()
            return true
        } catch (_: Throwable) {
            return false
        }
    }
}

class CoverWallpaperConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LauncherTheme {
                CoverWallpaperConfigScreen(
                    context = this,
                    onClose = { finish() },
                )
            }
        }
    }
}

@Composable
private fun CoverWallpaperConfigScreen(
    context: Context,
    onClose: () -> Unit,
) {
    var editingBack by remember { mutableStateOf(true) }
    var editingDark by remember { mutableStateOf(true) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    val initialCfg = remember(editingBack, editingDark) {
        if (editingBack) CoverWallpaperPrefs.load(context, editingDark)
        else CoverWallpaperPrefs.loadMain(context, editingDark)
    }
    var offsetX by remember(editingBack, editingDark) { mutableFloatStateOf(initialCfg.offsetX) }
    var offsetY by remember(editingBack, editingDark) { mutableFloatStateOf(initialCfg.offsetY) }
    var zoom by remember(editingBack, editingDark) { mutableFloatStateOf(initialCfg.zoom) }
    var rotationDeg by remember(editingBack, editingDark) { mutableFloatStateOf(initialCfg.rotationDeg) }
    var applying by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val pickImageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    CoverWallpaperPrefs.importImageFromUri(context, uri, editingDark)
                }
                if (ok) {
                    reloadNonce++
                    MonolithLiveWallpaperService.requestReload()
                    Toast.makeText(context, "Image loaded for ${if (editingDark) "Dark" else "Light"} theme", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "Could not load image", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val bmp = remember(editingDark, reloadNonce) {
        val f = CoverWallpaperPrefs.sourceFile(editingDark)
        if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
    }
    val drawPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
    }

    val targetW = if (editingBack) CoverWallpaperPrefs.TARGET_W else CoverWallpaperPrefs.MAIN_W
    val targetH = if (editingBack) CoverWallpaperPrefs.TARGET_H else CoverWallpaperPrefs.MAIN_H

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Back / Main screen toggle
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                    .padding(3.dp),
            ) {
                listOf(true to "Back", false to "Main").forEach { (isBackTab, label) ->
                    val selected = editingBack == isBackTab
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                            .clickable { editingBack = isBackTab }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = label,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // Dark / Light theme toggle
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                    .padding(3.dp),
            ) {
                listOf(true to "Dark", false to "Light").forEach { (isDarkTab, label) ->
                    val selected = editingDark == isDarkTab
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                            .clickable { editingDark = isDarkTab }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = label,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // Live WYSIWYG preview with drag & pinch-to-zoom
        Box(
            modifier = Modifier
                .weight(1f, fill = false)
                .aspectRatio(targetW.toFloat() / targetH.toFloat())
                .clip(RoundedCornerShape(28.dp))
                .background(Color.Black)
                .border(1.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(28.dp))
                .pointerInput(editingBack, editingDark) {
                    detectTransformGestures { _, pan, gestureZoom, _ ->
                        zoom = (zoom * gestureZoom).coerceIn(1f, 2.5f)
                        offsetX = (offsetX - pan.x / (size.width * 0.45f)).coerceIn(-1f, 1f)
                        offsetY = (offsetY - pan.y / (size.height * 0.45f)).coerceIn(-1f, 1f)
                    }
                },
        ) {
            if (bmp != null) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawIntoCanvas { canvas ->
                        val baseScale = maxOf(size.width / bmp.width, size.height / bmp.height)
                        val scale = baseScale * zoom
                        val maxPanX = (bmp.width * scale - size.width).coerceAtLeast(0f)
                        val maxPanY = (bmp.height * scale - size.height).coerceAtLeast(0f)
                        val dx = -((offsetX + 1f) * 0.5f) * maxPanX
                        val dy = -((offsetY + 1f) * 0.5f) * maxPanY
                        val m = android.graphics.Matrix().apply {
                            postScale(scale, scale)
                            postTranslate(dx, dy)
                            if (rotationDeg != 0f) {
                                postRotate(rotationDeg, size.width * 0.5f, size.height * 0.5f)
                            }
                        }
                        canvas.nativeCanvas.drawBitmap(bmp, m, drawPaint)
                    }
                    if (editingBack) {
                        // Subtle Razr 60 Ultra dual-camera cutout guide at bottom-right
                        val r = size.width * 0.055f
                        val cy = size.height * 0.88f
                        drawCircle(Color.Black.copy(alpha = 0.65f), radius = r, center = Offset(size.width * 0.68f, cy))
                        drawCircle(Color.Black.copy(alpha = 0.65f), radius = r, center = Offset(size.width * 0.84f, cy))
                    } else {
                        // Subtle hinge center line guide for main screen
                        drawLine(
                            Color.White.copy(alpha = 0.25f),
                            Offset(0f, size.height * 0.5f),
                            Offset(size.width, size.height * 0.5f),
                            strokeWidth = 2f,
                        )
                    }
                    // Subtle center crosshair
                    drawLine(
                        Color.White.copy(alpha = 0.28f),
                        Offset(size.width * 0.5f, size.height * 0.46f),
                        Offset(size.width * 0.5f, size.height * 0.54f),
                        strokeWidth = 2f,
                    )
                    drawLine(
                        Color.White.copy(alpha = 0.28f),
                        Offset(size.width * 0.45f, size.height * 0.5f),
                        Offset(size.width * 0.55f, size.height * 0.5f),
                        strokeWidth = 2f,
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        Text("Horizontal (${(offsetX * 100).roundToInt()}%)", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
        Slider(value = offsetX, onValueChange = { offsetX = it }, valueRange = -1f..1f)

        Text("Vertical (${(offsetY * 100).roundToInt()}%)", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
        Slider(value = offsetY, onValueChange = { offsetY = it }, valueRange = -1f..1f)

        Text("Zoom (${String.format("%.2f", zoom)}×)", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
        Slider(value = zoom, onValueChange = { zoom = it }, valueRange = 1f..2.5f)

        Text("Rotate (${String.format("%.1f", rotationDeg)}°)", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
        Slider(value = rotationDeg, onValueChange = { rotationDeg = it }, valueRange = -45f..45f)

        Spacer(Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            OutlinedButton(
                onClick = { pickImageLauncher.launch("image/*") },
                modifier = Modifier.weight(1f),
            ) {
                Text("Image", maxLines = 1)
            }
            OutlinedButton(
                enabled = !applying,
                onClick = {
                    applying = true
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            CoverWallpaperPrefs.rotateSource90(editingDark)
                        }
                        applying = false
                        if (ok) {
                            reloadNonce++
                            MonolithLiveWallpaperService.requestReload()
                        }
                    }
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("90°", maxLines = 1)
            }
            OutlinedButton(
                onClick = {
                    offsetX = 0f
                    offsetY = 0f
                    rotationDeg = 0f
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Center", maxLines = 1)
            }
            Button(
                enabled = !applying,
                onClick = {
                    applying = true
                    val cfg = CoverWallpaperPrefs.CropConfig(offsetX, offsetY, zoom, rotationDeg)
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            if (editingBack) {
                                CoverWallpaperPrefs.save(context, editingDark, cfg)
                                MonolithLiveWallpaperService.requestReload()
                                CoverWallpaperPrefs.renderAndApply(context, editingDark, forceRegenerate = true, reloadSystemUi = false)
                            } else {
                                CoverWallpaperPrefs.saveMain(context, editingDark, cfg)
                                MonolithLiveWallpaperService.requestReload()
                                val currentDark = (context.resources.configuration.uiMode and
                                    android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                                    android.content.res.Configuration.UI_MODE_NIGHT_YES
                                if (!CoverWallpaperPrefs.isMonolithLiveActive(context) && editingDark == currentDark) {
                                    CoverWallpaperPrefs.applyMainStatic(context, editingDark)
                                } else {
                                    true
                                }
                            }
                        }
                        applying = false
                        val targetLabel = if (editingBack) "Back" else "Main"
                        val themeLabel = if (editingDark) "Dark" else "Light"
                        Toast.makeText(
                            context,
                            if (ok) "Applied $targetLabel ($themeLabel)" else "Failed to apply",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier.weight(1.2f),
            ) {
                Text(if (applying) "…" else "Apply", maxLines = 1)
            }
        }
    }
}
