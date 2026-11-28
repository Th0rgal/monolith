package de.mm20.launcher2.ui.starship

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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

    data class CropConfig(
        val offsetX: Float, // -1f (left) .. 0f (center) .. +1f (right)
        val offsetY: Float, // -1f (top) .. 0f (center) .. +1f (bottom)
        val zoom: Float,    // 1.0f .. 2.5f
    )

    fun load(context: Context, isDark: Boolean): CropConfig {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prefix = if (isDark) "dark" else "light"
        val defaultY = if (isDark) 1f else -1f
        return CropConfig(
            offsetX = p.getFloat("${prefix}_x", 0f).coerceIn(-1f, 1f),
            offsetY = p.getFloat("${prefix}_y", defaultY).coerceIn(-1f, 1f),
            zoom = p.getFloat("${prefix}_z", 1f).coerceIn(1f, 2.5f),
        )
    }

    fun save(context: Context, isDark: Boolean, cfg: CropConfig) {
        val prefix = if (isDark) "dark" else "light"
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat("${prefix}_x", cfg.offsetX.coerceIn(-1f, 1f))
            .putFloat("${prefix}_y", cfg.offsetY.coerceIn(-1f, 1f))
            .putFloat("${prefix}_z", cfg.zoom.coerceIn(1f, 2.5f))
            .putLong("${prefix}_ts", System.currentTimeMillis())
            .apply()
    }

    fun sourceFile(isDark: Boolean): File {
        val name = if (isDark) "omarchnix-dark.jpg" else "omarchnix-light.jpg"
        return File("/sdcard/Pictures/OmarchnixWallpapers/$name")
    }

    /**
     * Computes the exact source-bitmap crop rectangle (in pixels) for the 1080x1272 cover screen
     * given (offsetX, offsetY, zoom). Shared between the live preview and the final JPEG renderer
     * so WYSIWYG positioning is 100% pixel-accurate.
     */
    fun computeCropRect(bmpW: Int, bmpH: Int, cfg: CropConfig): android.graphics.Rect {
        val targetAspect = TARGET_W.toFloat() / TARGET_H.toFloat()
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

    fun renderAndApply(context: Context, isDark: Boolean, forceRegenerate: Boolean = true): Boolean {
        val src = sourceFile(isDark)
        if (!src.exists()) return false
        val cfg = load(context, isDark)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val savedTs = prefs.getLong(if (isDark) "dark_ts" else "light_ts", 0L)
        val cliTmp = File(context.cacheDir, if (isDark) "wallpaper_cli_dark_v4.jpg" else "wallpaper_cli_light_v4.jpg")
        val needsBuild = forceRegenerate || !cliTmp.exists() || cliTmp.lastModified() < maxOf(src.lastModified(), savedTs)

        val cliBmp: Bitmap = if (needsBuild) {
            val bmp = BitmapFactory.decodeFile(src.absolutePath) ?: return false
            val rect = computeCropRect(bmp.width, bmp.height, cfg)
            val cropped = Bitmap.createBitmap(bmp, rect.left, rect.top, rect.width().coerceAtLeast(1), rect.height().coerceAtLeast(1))
            val scaled = Bitmap.createScaledBitmap(cropped, TARGET_W, TARGET_H, true)
            if (cropped !== bmp) cropped.recycle()
            bmp.recycle()
            cliTmp.outputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 94, out)
            }
            scaled
        } else {
            BitmapFactory.decodeFile(cliTmp.absolutePath) ?: return false
        }

        try {
            val wm = WallpaperManager.getInstance(context)
            try {
                wm.setBitmap(cliBmp, null, true, 4)
                wm.setBitmap(cliBmp, null, true, 8)
            } catch (_: Throwable) {
            }
            cliBmp.recycle()
            Runtime.getRuntime().exec(
                arrayOf(
                    "su", "-c",
                    "for f in wallpaper_cli wallpaper_cli_orig wallpaper_cli_lock wallpaper_cli_lock_orig; do " +
                        "if [ -f /data/system/users/0/\$f ]; then " +
                        "cp '${cliTmp.absolutePath}' /data/system/users/0/\$f && " +
                        "chown system:system /data/system/users/0/\$f && " +
                        "restorecon /data/system/users/0/\$f 2>/dev/null || true; " +
                        "fi; done"
                )
            ).waitFor()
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
    var editingDark by remember { mutableStateOf(true) }
    var offsetX by remember(editingDark) { mutableFloatStateOf(CoverWallpaperPrefs.load(context, editingDark).offsetX) }
    var offsetY by remember(editingDark) { mutableFloatStateOf(CoverWallpaperPrefs.load(context, editingDark).offsetY) }
    var zoom by remember(editingDark) { mutableFloatStateOf(CoverWallpaperPrefs.load(context, editingDark).zoom) }
    var applying by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val bmp = remember(editingDark) {
        val f = CoverWallpaperPrefs.sourceFile(editingDark)
        if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
    }
    val imgBmp = remember(bmp) { bmp?.asImageBitmap() }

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
            Text(
                text = "Cover Wallpaper",
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
            )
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

        // Live WYSIWYG 1080x1272 cover screen preview with drag & pinch-to-zoom
        Box(
            modifier = Modifier
                .weight(1f, fill = false)
                .aspectRatio(CoverWallpaperPrefs.TARGET_W.toFloat() / CoverWallpaperPrefs.TARGET_H.toFloat())
                .clip(RoundedCornerShape(28.dp))
                .background(Color.Black)
                .border(1.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(28.dp))
                .pointerInput(editingDark) {
                    detectTransformGestures { _, pan, gestureZoom, _ ->
                        zoom = (zoom * gestureZoom).coerceIn(1f, 2.5f)
                        offsetX = (offsetX - pan.x / (size.width * 0.45f)).coerceIn(-1f, 1f)
                        offsetY = (offsetY - pan.y / (size.height * 0.45f)).coerceIn(-1f, 1f)
                    }
                },
        ) {
            if (bmp != null && imgBmp != null) {
                val cfg = CoverWallpaperPrefs.CropConfig(offsetX, offsetY, zoom)
                val rect = CoverWallpaperPrefs.computeCropRect(bmp.width, bmp.height, cfg)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawImage(
                        image = imgBmp,
                        srcOffset = IntOffset(rect.left, rect.top),
                        srcSize = IntSize(rect.width().coerceAtLeast(1), rect.height().coerceAtLeast(1)),
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    )
                    // Subtle Razr 60 Ultra dual-camera cutout guide at bottom-right
                    val r = size.width * 0.055f
                    val cy = size.height * 0.88f
                    drawCircle(Color.Black.copy(alpha = 0.65f), radius = r, center = Offset(size.width * 0.68f, cy))
                    drawCircle(Color.Black.copy(alpha = 0.65f), radius = r, center = Offset(size.width * 0.84f, cy))
                    // Subtle center crosshair
                    drawLine(
                        Color.White.copy(alpha = 0.28f),
                        Offset(size.width * 0.5f, size.height * 0.45f),
                        Offset(size.width * 0.5f, size.height * 0.55f),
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

        Spacer(Modifier.height(14.dp))

        Text("Horizontal (${(offsetX * 100).roundToInt()}%)", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
        Slider(value = offsetX, onValueChange = { offsetX = it }, valueRange = -1f..1f)

        Text("Vertical (${(offsetY * 100).roundToInt()}%)", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
        Slider(value = offsetY, onValueChange = { offsetY = it }, valueRange = -1f..1f)

        Text("Zoom (${String.format("%.2f", zoom)}×)", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
        Slider(value = zoom, onValueChange = { zoom = it }, valueRange = 1f..2.5f)

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = {
                    offsetX = 0f
                    offsetY = 0f
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Center")
            }
            Button(
                enabled = !applying,
                onClick = {
                    applying = true
                    val cfg = CoverWallpaperPrefs.CropConfig(offsetX, offsetY, zoom)
                    CoverWallpaperPrefs.save(context, editingDark, cfg)
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            CoverWallpaperPrefs.renderAndApply(context, editingDark, forceRegenerate = true)
                        }
                        applying = false
                        Toast.makeText(
                            context,
                            if (ok) "Applied ${if (editingDark) "Dark" else "Light"} cover wallpaper" else "Failed to apply",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier.weight(1.6f),
            ) {
                Text(if (applying) "Applying…" else "Apply")
            }
        }
    }
}
