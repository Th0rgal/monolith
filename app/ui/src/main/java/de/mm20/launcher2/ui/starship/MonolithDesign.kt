package de.mm20.launcher2.ui.starship

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import dev.chrisbanes.haze.HazeState
import androidx.core.graphics.withScale
import de.mm20.launcher2.weather.WeatherRepository
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.flowOf
import org.koin.core.context.GlobalContext

val LocalWallpaperHazeState = compositionLocalOf<HazeState?> { null }

/**
 * Shared Monolith / thomas.md design tokens, live weather whisper helper,
 * curated workspace list reader, and unified Dark/Light + Orb app icon renderer.
 */
object MonolithDesign {

    const val CURATED_PREFS_NAME = "monolith_curated_apps"
    const val CURATED_KEY_PACKAGES = "pinned_packages"

    val DEFAULT_CURATED_PACKAGES = listOf(
        "md.thomas.orb.preview",
        "md.th0rgal.orbvoice",
        "md.th0rgal.foliophotos",
        "md.thomas.fujibridge",
        "md.thomas.sidesystem",
        "md.thomas.omarchdroid",
        "com.th0rgal.razrairdrop",
        "com.motorola.camera5",
        "com.spotify.music",
        "org.telegram.messenger",
        "org.thoughtcrime.securesms",
        "com.whatsapp",
        "ch.protonmail.android",
        "com.android.chrome",
        "com.android.settings",
    )

    // Editorial thomas.md warm paper / warm charcoal registers
    fun editorialSurface(isDark: Boolean, alpha: Float = if (isDark) 0.62f else 0.70f): Color {
        val base = if (isDark) Color(0xFF131110) else Color(0xFFFBFAF6)
        return base.copy(alpha = alpha)
    }

    // Frosted page veil behind secondary screens (Today, Curated Apps) so dark/bright
    // wallpaper regions never swallow floating eyebrows or lower-row app labels.
    fun pageFrostVeil(isDark: Boolean): Color {
        return if (isDark) Color(0xFF09090B).copy(alpha = 0.44f) else Color(0xFFF7F7F5).copy(alpha = 0.52f)
    }

    // High-contrast primary ink directly over blurred wallpaper
    fun wallpaperInk(isDark: Boolean): Color {
        return if (isDark) Color(0xFFF7F7F5) else Color(0xFF0E1014)
    }

    // Crisp uppercase eyebrow/label directly over blurred wallpaper (no washed-out mid-gray)
    fun wallpaperEyebrow(isDark: Boolean): Color {
        return if (isDark) Color(0xFFF0ECE4).copy(alpha = 0.90f) else Color(0xFF141311).copy(alpha = 0.90f)
    }

    // Primary ink inside Warm Paper / Warm Charcoal frosted cards
    fun cardInk(isDark: Boolean): Color {
        return if (isDark) Color(0xFFF4F4F5) else Color(0xFF111318)
    }

    // Secondary metadata ink inside Warm Paper / Warm Charcoal frosted cards (>= 7:1 contrast)
    fun cardSecondary(isDark: Boolean): Color {
        return if (isDark) Color(0xFFD2CBC0) else Color(0xFF3A352E)
    }

    fun editorialStone(isDark: Boolean): Color = cardSecondary(isDark)

    fun editorialRule(isDark: Boolean): Color {
        return if (isDark) Color(0xFFEAE5DC).copy(alpha = 0.22f) else Color(0xFF1C1A17).copy(alpha = 0.20f)
    }

    private var cachedDarkWallpaper: ImageBitmap? = null
    private var cachedLightWallpaper: ImageBitmap? = null

    val homeBlurProgress = kotlinx.coroutines.flow.MutableStateFlow(0f)

    /**
     * In-memory cached Light/Dark wallpaper bitmap so Dark <-> Light theme cross-fades
     * happen immediately with zero disk-decode stutter.
     */
    fun loadWallpaperBitmap(isDark: Boolean): ImageBitmap? {
        val existing = if (isDark) cachedDarkWallpaper else cachedLightWallpaper
        if (existing != null) return existing
        val name = if (isDark) "omarchnix-dark.jpg" else "omarchnix-light.jpg"
        val file = File("/sdcard/Pictures/OmarchnixWallpapers/$name")
        if (!file.exists()) return null
        return try {
            val bmp = BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() ?: return null
            if (isDark) cachedDarkWallpaper = bmp else cachedLightWallpaper = bmp
            bmp
        } catch (_: Throwable) {
            null
        }
    }

    fun readCuratedPackages(context: Context): List<String> {
        val prefs = context.getSharedPreferences(CURATED_PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(CURATED_KEY_PACKAGES, null)
        return if (saved != null) {
            saved.split(",").filter { it.isNotBlank() }
        } else {
            DEFAULT_CURATED_PACKAGES
        }
    }

    /**
     * Unified Monolith app icon renderer matching LauncherApp + StaticLauncherIcon:
     * - Orb (`sh.sandboxed*`): circular orb scaled cleanly to ~74% inside pure #000000 black.
     * - Dark mode adaptive icons with bright white backgrounds: softened to #0E0E10 obsidian
     *   (inverting near-black monochrome glyphs to #F4F4F5 while keeping brand colors intact).
     * - Standard adaptive icons rendered at exact 1.5x viewport scale (no cropped/oversized edges).
     */
    fun loadAppIcon(
        context: Context,
        pkg: String,
        isDark: Boolean,
        sizePx: Int = 144,
    ): ImageBitmap? {
        return try {
            val drawable = context.packageManager.getApplicationIcon(pkg)
            renderDrawable(drawable, pkg, isDark, sizePx).asImageBitmap()
        } catch (_: Throwable) {
            null
        }
    }

    fun renderDrawable(
        drawable: Drawable,
        pkg: String,
        isDark: Boolean,
        sizePx: Int = 144,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        if (pkg.startsWith("sh.sandboxed") || pkg.startsWith("md.thomas.orb")) {
            canvas.drawColor(0xFF000000.toInt())
            val fg = (drawable as? AdaptiveIconDrawable)?.foreground ?: drawable
            // Orb's raw PNG sphere is 65.6% of its canvas. Target ~63% visible diameter on pure black:
            // - Updated Orb APK wraps orb_app_icon in an 18% InsetDrawable -> standard 1.5f adaptive scale yields 63%.
            // - Legacy Orb APK has raw BitmapDrawable -> 0.96f yields exact same 63%.
            val fgScale = if (drawable is AdaptiveIconDrawable && fg is InsetDrawable) 1.5f else 0.96f
            canvas.withScale(fgScale, fgScale, sizePx / 2f, sizePx / 2f) {
                fg.bounds = Rect(0, 0, sizePx, sizePx)
                fg.draw(canvas)
            }
            return bmp
        }

        if (drawable is AdaptiveIconDrawable) {
            val bg = drawable.background
            val fg = drawable.foreground
            if (bg != null) {
                canvas.withScale(1.5f, 1.5f, sizePx / 2f, sizePx / 2f) {
                    bg.bounds = Rect(0, 0, sizePx, sizePx)
                    bg.draw(canvas)
                }
            }
            val softenBg = isDark && bg != null && isBrightBackground(bmp)
            if (softenBg) {
                canvas.drawColor(0xFF0E0E10.toInt())
                if (fg != null) {
                    val fgBmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                    val fgCanvas = Canvas(fgBmp)
                    fgCanvas.withScale(1.5f, 1.5f, sizePx / 2f, sizePx / 2f) {
                        fg.bounds = Rect(0, 0, sizePx, sizePx)
                        fg.draw(fgCanvas)
                    }
                    val paint = if (isNearBlackMonochrome(fgBmp)) {
                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            colorFilter = PorterDuffColorFilter(0xFFF4F4F5.toInt(), PorterDuff.Mode.SRC_IN)
                        }
                    } else null
                    canvas.drawBitmap(fgBmp, 0f, 0f, paint)
                    fgBmp.recycle()
                }
            } else if (fg != null) {
                canvas.withScale(1.5f, 1.5f, sizePx / 2f, sizePx / 2f) {
                    fg.bounds = Rect(0, 0, sizePx, sizePx)
                    fg.draw(canvas)
                }
            }
            return bmp
        }

        drawable.bounds = Rect(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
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
                if (AndroidColor.alpha(px) < 200) continue
                val lum = (0.299f * AndroidColor.red(px) + 0.587f * AndroidColor.green(px) + 0.114f * AndroidColor.blue(px)) / 255f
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
                if (AndroidColor.alpha(px) > 120) {
                    val r = AndroidColor.red(px)
                    val g = AndroidColor.green(px)
                    val b = AndroidColor.blue(px)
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
}

data class WeatherBrief(
    val tempC: Int,
    val locationUpper: String,
    val condition: String,
) {
    val compactTemp: String get() = "${tempC}°"
    val cityTemp: String get() = if (locationUpper.isNotEmpty()) "$locationUpper · ${tempC}°" else "${tempC}°"
}

@Composable
fun rememberCurrentWeatherBrief(): WeatherBrief? {
    val repo = remember {
        try {
            GlobalContext.getOrNull()?.get<WeatherRepository>()
        } catch (_: Throwable) {
            null
        }
    }
    val forecasts by remember(repo) {
        repo?.getForecasts(1) ?: flowOf(emptyList())
    }.collectAsState(initial = emptyList())
    val first = forecasts.firstOrNull() ?: return null
    val tempC = (first.temperature - 273.15).roundToInt()
    val city = first.location.substringBefore(",").trim().uppercase(Locale.getDefault())
    return WeatherBrief(
        tempC = tempC,
        locationUpper = city,
        condition = first.condition,
    )
}

/**
 * Shared Orb / Folio tactile press physics: gentle 0.94x spring depression on press,
 * zero harsh Material ripple on frosted floating pills.
 */
fun Modifier.orbPressClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.94f,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "orbPressScale",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = null,
            onClick = onClick,
        )
}

/**
 * True when running on the Razr 60 Ultra external cover display (~412x360dp square/compact viewport),
 * where bottom floating islands must anchor BottomStart to clear the bottom-right twin cameras.
 */
@Composable
fun rememberIsRazrCoverScreen(): Boolean {
    val cfg = LocalConfiguration.current
    val h = cfg.screenHeightDp
    val w = cfg.screenWidthDp
    return h in 1..540 && w in 280..540
}
