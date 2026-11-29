package de.mm20.launcher2.icons

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import androidx.core.graphics.withScale
import de.mm20.launcher2.ktx.drawWithColorFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import palettes.TonalPalette
import java.lang.ref.WeakReference

sealed interface LauncherIcon

data class LauncherIconRenderSettings(
    val size: Int,
    val fgThemeColor: Int,
    val bgThemeColor: Int,
    val fgTone: Int,
    val bgTone: Int,
)

data class StaticLauncherIcon(
    val foregroundLayer: LauncherIconLayer,
    val backgroundLayer: LauncherIconLayer,
) : LauncherIcon {
    private var cachedBitmap: WeakReference<Bitmap>? = null
    private var cachedRenderSettings: LauncherIconRenderSettings? = null
    private var renderSemaphore = Semaphore(1)

    fun getCachedBitmap(settings: LauncherIconRenderSettings): Bitmap? {
        return if (cachedRenderSettings == settings) cachedBitmap?.get() else null
    }

    /**
     * Render this icon to a bitmap.
     */
    suspend fun render(settings: LauncherIconRenderSettings): Bitmap {
        val cachedBmp = cachedBitmap?.get()
        if (cachedRenderSettings == settings && cachedBmp != null) return cachedBmp
        val bmp = withContext(Dispatchers.Default) {
            renderSemaphore.withPermit {
                val bmp =
                    if (cachedBmp == null || cachedBmp.width != settings.size || cachedBmp.height != settings.size) {
                        Bitmap.createBitmap(settings.size, settings.size, Bitmap.Config.ARGB_8888)!!
                    } else cachedBmp
                val canvas = Canvas(bmp)
                canvas.drawRect(
                    Rect(0, 0, canvas.width, canvas.height), Paint().apply {
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
                    })
                renderLayer(canvas, backgroundLayer, settings.bgThemeColor, settings.bgTone)
                val darkenedBg = settings.bgTone < 50 &&
                    backgroundLayer !is TransparentLayer &&
                    isBrightBackground(bmp)
                if (darkenedBg) {
                    canvas.drawColor(0xFF0E0E10.toInt())
                    // Render foreground to a scratch bitmap so near-black monochrome logos
                    // (e.g. black glyph on white) stay legible while colorful logos keep 100% original colors.
                    val fgBmp = Bitmap.createBitmap(settings.size, settings.size, Bitmap.Config.ARGB_8888)
                    val fgCanvas = Canvas(fgBmp)
                    renderLayer(fgCanvas, foregroundLayer, settings.fgThemeColor, settings.fgTone)
                    val fgPaint = if (isNearBlackMonochrome(fgBmp)) {
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            colorFilter = PorterDuffColorFilter(0xFFF4F4F5.toInt(), PorterDuff.Mode.SRC_IN)
                        }
                    } else null
                    canvas.drawBitmap(fgBmp, 0f, 0f, fgPaint)
                    fgBmp.recycle()
                } else {
                    renderLayer(canvas, foregroundLayer, settings.fgThemeColor, settings.fgTone)
                }
                cachedBitmap = WeakReference(bmp)
                cachedRenderSettings = settings
                bmp
            }
        }
        return bmp
    }

    private fun isBrightBackground(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return false
        var lumSum = 0f
        var count = 0
        for (ix in 1..3) {
            for (iy in 1..3) {
                val px = bmp.getPixel((w * ix) / 4, (h * iy) / 4)
                val a = Color.alpha(px)
                if (a < 200) continue
                val lum = (0.299f * Color.red(px) + 0.587f * Color.green(px) + 0.114f * Color.blue(px)) / 255f
                lumSum += lum
                count++
            }
        }
        return count > 0 && (lumSum / count) > 0.68f
    }

    private fun isNearBlackMonochrome(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return false
        val step = (w / 12).coerceAtLeast(1)
        var lumSum = 0f
        var satSum = 0f
        var count = 0
        var y = step
        while (y < h) {
            var x = step
            while (x < w) {
                val px = bmp.getPixel(x, y)
                if (Color.alpha(px) > 120) {
                    val r = Color.red(px)
                    val g = Color.green(px)
                    val b = Color.blue(px)
                    val maxC = maxOf(r, maxOf(g, b))
                    val minC = minOf(r, minOf(g, b))
                    lumSum += (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                    satSum += if (maxC == 0) 0f else (maxC - minC).toFloat() / maxC.toFloat()
                    count++
                }
                x += step
            }
            y += step
        }
        return count > 0 && (lumSum / count) < 0.18f && (satSum / count) < 0.18f
    }

    private fun renderLayer(canvas: Canvas, layer: LauncherIconLayer, themeColor: Int, tone: Int) {
        when(layer) {
            is ColorLayer -> {
                val paint = Paint()
                paint.color = if (layer.color == 0) themeColor else getTone(layer.color, tone)
                canvas.drawRect(Rect(0, 0, canvas.width, canvas.height), paint)
            }
            is StaticIconLayer -> {
                canvas.withScale(
                    layer.scale,
                    layer.scale,
                    canvas.width / 2f,
                    canvas.height / 2f,
                ) {
                    layer.icon.bounds = Rect(0, 0, canvas.width, canvas.height)
                    layer.icon.draw(canvas)
                }
            }
            is TintedIconLayer -> {
                val color = if (layer.color == 0) themeColor else getTone(layer.color, tone)
                canvas.withScale(
                    layer.scale,
                    layer.scale,
                    canvas.width / 2f,
                    canvas.height / 2f,
                ) {
                    layer.icon.bounds = Rect(0, 0, canvas.width, canvas.height)
                    layer.icon.drawWithColorFilter(canvas,
                        PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
                    )
                }
            }
            else -> {}
        }
    }

    private fun getTone(argb: Int, tone: Int): Int {
        return TonalPalette
            .fromInt(argb)
            .tone(tone)
    }
}

interface DynamicLauncherIcon : LauncherIcon {
    suspend fun getIcon(time: Long): StaticLauncherIcon
}