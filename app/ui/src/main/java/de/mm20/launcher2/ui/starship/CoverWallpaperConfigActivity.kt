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
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.mm20.launcher2.ui.theme.LauncherTheme
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbBodyFontFamily
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbMonoFontFamily
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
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
    val isDark = isSystemInDarkTheme()
    val isCoverScreen = rememberIsRazrCoverScreen()
    val canvasBg = if (isDark) Color(0xFF141414) else Color(0xFFFBFAF6)
    val fgStrong = if (isDark) Color(0xFFF3F0EA) else Color(0xFF141414)
    val fgMuted = if (isDark) Color(0xFF9C978E) else Color(0xFF5D5952)
    val glassBg = if (isDark) Color(0xFF161413) else Color(0xFFFBFAF6)
    val glassTint = if (isDark) glassBg.copy(alpha = 0.54f) else glassBg.copy(alpha = 0.72f)
    val hairline = if (isDark) Color(0xFFEAE5DC).copy(alpha = 0.20f) else Color(0xFF171614).copy(alpha = 0.12f)
    val selectedBg = if (isDark) Color(0xFFEAE5DC).copy(alpha = 0.16f) else Color(0xFF171614).copy(alpha = 0.09f)
    val pillShape = RoundedCornerShape(999.dp)
    val hazeState = rememberHazeState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(canvasBg),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(hazeState)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp)
                .padding(bottom = 72.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Back / Main screen frosted capsule toggle
                Row(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(if (isDark) Color(0xFF1D1C1B) else Color(0xFFF1EDE4))
                        .border(0.75.dp, hairline, pillShape)
                        .padding(3.dp),
                ) {
                    listOf(true to "Back", false to "Main").forEach { (isBackTab, label) ->
                        val selected = editingBack == isBackTab
                        Box(
                            modifier = Modifier
                                .clip(pillShape)
                                .background(if (selected) selectedBg else Color.Transparent)
                                .orbPressClickable { editingBack = isBackTab }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = label,
                                fontFamily = OrbBodyFontFamily,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) fgStrong else fgMuted,
                            )
                        }
                    }
                }

                // Dark / Light theme frosted capsule toggle
                Row(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(if (isDark) Color(0xFF1D1C1B) else Color(0xFFF1EDE4))
                        .border(0.75.dp, hairline, pillShape)
                        .padding(3.dp),
                ) {
                    listOf(true to "Dark", false to "Light").forEach { (isDarkTab, label) ->
                        val selected = editingDark == isDarkTab
                        Box(
                            modifier = Modifier
                                .clip(pillShape)
                                .background(if (selected) selectedBg else Color.Transparent)
                                .orbPressClickable { editingDark = isDarkTab }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = label,
                                fontFamily = OrbBodyFontFamily,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) fgStrong else fgMuted,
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
                    .border(1.dp, hairline, RoundedCornerShape(28.dp))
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

            val sliderColors = SliderDefaults.colors(
                thumbColor = fgStrong,
                activeTrackColor = fgStrong.copy(alpha = 0.72f),
                inactiveTrackColor = hairline,
            )

            Text(
                "Horizontal  ${(offsetX * 100).roundToInt()}%",
                fontFamily = OrbMonoFontFamily,
                fontSize = 11.sp,
                color = fgMuted,
                modifier = Modifier.fillMaxWidth(),
            )
            Slider(value = offsetX, onValueChange = { offsetX = it }, valueRange = -1f..1f, colors = sliderColors)

            Text(
                "Vertical  ${(offsetY * 100).roundToInt()}%",
                fontFamily = OrbMonoFontFamily,
                fontSize = 11.sp,
                color = fgMuted,
                modifier = Modifier.fillMaxWidth(),
            )
            Slider(value = offsetY, onValueChange = { offsetY = it }, valueRange = -1f..1f, colors = sliderColors)

            Text(
                "Zoom  ${String.format("%.2f", zoom)}×",
                fontFamily = OrbMonoFontFamily,
                fontSize = 11.sp,
                color = fgMuted,
                modifier = Modifier.fillMaxWidth(),
            )
            Slider(value = zoom, onValueChange = { zoom = it }, valueRange = 1f..2.5f, colors = sliderColors)

            Text(
                "Rotate  ${String.format("%.1f", rotationDeg)}°",
                fontFamily = OrbMonoFontFamily,
                fontSize = 11.sp,
                color = fgMuted,
                modifier = Modifier.fillMaxWidth(),
            )
            Slider(value = rotationDeg, onValueChange = { rotationDeg = it }, valueRange = -45f..45f, colors = sliderColors)
        }

        // Floating Folio-style frosted-glass bottom action island
        Box(
            modifier = Modifier
                .align(if (isCoverScreen) Alignment.BottomStart else Alignment.BottomCenter)
                .navigationBarsPadding()
                .then(
                    if (isCoverScreen) {
                        Modifier.padding(start = 10.dp, end = 148.dp, bottom = 10.dp)
                    } else {
                        Modifier.padding(bottom = 14.dp)
                    },
                )
                .clip(pillShape)
                .hazeBlur(
                    input = HazeInput.Backdrop(hazeState),
                    style = HazeBlurStyle {
                        backgroundColor(glassBg)
                        blurRadius(22.dp)
                        colorEffects(listOf(HazeColorEffect.tint(glassTint)))
                    },
                )
                .border(0.75.dp, hairline, pillShape),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(pillShape)
                        .orbPressClickable { pickImageLauncher.launch("image/*") }
                        .padding(horizontal = 13.dp, vertical = 9.dp),
                ) {
                    Text(
                        "Image",
                        fontFamily = OrbBodyFontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = fgStrong,
                        maxLines = 1,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(pillShape)
                        .orbPressClickable(enabled = !applying) {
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
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    Text(
                        "90°",
                        fontFamily = OrbMonoFontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = fgMuted,
                        maxLines = 1,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(pillShape)
                        .orbPressClickable {
                            offsetX = 0f
                            offsetY = 0f
                            rotationDeg = 0f
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    Text(
                        "Center",
                        fontFamily = OrbBodyFontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = fgMuted,
                        maxLines = 1,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(fgStrong)
                        .orbPressClickable(enabled = !applying) {
                            applying = true
                            val cfg = CoverWallpaperPrefs.CropConfig(offsetX, offsetY, zoom, rotationDeg)
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    if (editingBack) {
                                        CoverWallpaperPrefs.save(context, editingDark, cfg)
                                        MonolithLiveWallpaperService.requestReload()
                                        CoverWallpaperPrefs.renderAndApply(
                                            context,
                                            editingDark,
                                            forceRegenerate = true,
                                            reloadSystemUi = false,
                                        )
                                    } else {
                                        CoverWallpaperPrefs.saveMain(context, editingDark, cfg)
                                        MonolithLiveWallpaperService.requestReload()
                                        true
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
                        }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Text(
                        if (applying) "…" else "Apply",
                        fontFamily = OrbBodyFontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = canvasBg,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
