package de.mm20.launcher2.ui.starship

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import java.io.File

/**
 * GPU-accelerated Live Wallpaper for Monolith (active on BOTH Lock Screen & Home Screen).
 * Reacts to Motorola Razr's Sensor.TYPE_HINGE_ANGLE (170° -> 95°) with:
 *  - True 3D perspective projection (android.graphics.Camera) on the upper half anchored at the hinge,
 *    creating the physical sensation that the upper plane tilts/projects in 3D space.
 *  - Progressive GPU RenderEffect blur + realistic dark crease shadow into the fold.
 *  - Instant Dark / Light theme wallpaper switching via onConfigurationChanged.
 */
class MonolithLiveWallpaperService : WallpaperService() {

    private val engines = java.util.concurrent.CopyOnWriteArraySet<MonolithWallpaperEngine>()

    companion object {
        @Volatile
        private var instance: MonolithLiveWallpaperService? = null

        fun requestReload() {
            instance?.reloadAll()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun reloadAll() {
        engines.forEach { it.forceReloadWallpaper() }
    }

    override fun onCreateEngine(): Engine {
        val engine = MonolithWallpaperEngine()
        engines.add(engine)
        return engine
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        engines.forEach { it.onThemeConfigChanged(newConfig) }
    }

    inner class MonolithWallpaperEngine : Engine(), SensorEventListener {
        private var sensorManager: SensorManager? = null
        private var hingeSensor: Sensor? = null
        private var bitmap: Bitmap? = null
        private var loadedDark: Boolean? = null
        private var surfaceW = 0
        private var surfaceH = 0
        private var foldProgress = 0f // 0f = flat (170°+), 1f = folded (95°)
        private var isEngineVisible = false

        private val blurNode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) RenderNode("wallBlur3d") else null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
        }
        private val drawMatrix = Matrix()
        private val projMatrix = Matrix()
        private val camera3d = Camera()

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            hingeSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE)
            ensureWallpaperLoaded(resources.configuration)
        }

        fun onThemeConfigChanged(newConfig: Configuration) {
            ensureWallpaperLoaded(newConfig, force = false)
            renderFrame()
        }

        fun forceReloadWallpaper() {
            lastDrawnKey = null
            ensureWallpaperLoaded(applicationContext.resources.configuration, force = true)
            renderFrame()
        }

        override fun onComputeColors(): android.app.WallpaperColors? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return null
            val dark = loadedDark ?: ((applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (dark) {
                    // Dark theme: hints = 0 (no HINT_SUPPORTS_DARK_TEXT) -> crisp LIGHT/WHITE lockscreen font
                    android.app.WallpaperColors(Color.valueOf(0xFF0A0C10.toInt()), null, null, 0)
                } else {
                    // Light theme: HINT_SUPPORTS_DARK_TEXT -> crisp DARK lockscreen font
                    android.app.WallpaperColors(
                        Color.valueOf(0xFFF4F1EA.toInt()),
                        null,
                        null,
                        android.app.WallpaperColors.HINT_SUPPORTS_DARK_TEXT,
                    )
                }
            } else {
                android.app.WallpaperColors(
                    Color.valueOf(if (dark) 0xFF0A0C10.toInt() else 0xFFF4F1EA.toInt()),
                    null,
                    null,
                )
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            surfaceW = width
            surfaceH = height
            renderFrame()
        }

        override fun onVisibilityChanged(visible: Boolean) {
            isEngineVisible = visible
            if (visible) {
                simulatedFold = readSimulatedFold()
                ensureWallpaperLoaded(resources.configuration)
                hingeSensor?.let { s ->
                    sensorManager?.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
                }
                renderFrame()
            } else {
                sensorManager?.unregisterListener(this)
            }
        }

        override fun onDestroy() {
            sensorManager?.unregisterListener(this)
            bitmap?.recycle()
            bitmap = null
            engines.remove(this)
            super.onDestroy()
        }

        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type != Sensor.TYPE_HINGE_ANGLE) return
            val angle = event.values.firstOrNull() ?: 180f
            val next = ((170f - angle) / 75f).coerceIn(0f, 1f)
            if (kotlin.math.abs(next - foldProgress) > 0.004f) {
                foldProgress = next
                renderFrame()
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

        private fun ensureWallpaperLoaded(cfg: Configuration, force: Boolean = false) {
            val dark = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            val modeChanged = loadedDark != dark
            if (!force && !modeChanged && bitmap != null && !bitmap!!.isRecycled) return
            loadedDark = dark
            val name = if (dark) "omarchnix-dark.jpg" else "omarchnix-light.jpg"
            val file = File("/sdcard/Pictures/OmarchnixWallpapers/$name")
            if (file.exists()) {
                try {
                    val decoded = BitmapFactory.decodeFile(file.absolutePath)
                    if (decoded != null) {
                        bitmap?.recycle()
                        bitmap = decoded
                    }
                } catch (_: Throwable) {
                }
            }
            if ((modeChanged || force) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                try {
                    notifyColorsChanged()
                } catch (_: Throwable) {
                }
            }
        }

        private fun computeCenterCropMatrix(bmp: Bitmap, w: Float, h: Float) {
            val dark = loadedDark ?: true
            val isCover = h < 1600f
            val cfg = if (isCover) {
                CoverWallpaperPrefs.load(applicationContext, dark)
            } else {
                CoverWallpaperPrefs.loadMain(applicationContext, dark)
            }
            CoverWallpaperPrefs.framingMatrix(bmp.width, bmp.height, w, h, cfg, drawMatrix)
        }

        // Debug-only hinge override, read once per visibility change instead of forking a
        // `getprop` process on every frame.
        private var simulatedFold: Float? = null

        // Signature of the last frame actually posted; lets us skip redundant full redraws
        // (e.g. every time Home becomes visible again) when nothing changed.
        private var lastDrawnKey: Any? = null

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            super.onSurfaceRedrawNeeded(holder)
            lastDrawnKey = null
            renderFrame()
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            lastDrawnKey = null
            super.onSurfaceDestroyed(holder)
        }

        private fun readSimulatedFold(): Float? {
            return try {
                val p = Runtime.getRuntime().exec(arrayOf("getprop", "debug.monolith.hinge_sim"))
                val raw = p.inputStream.bufferedReader().readText().trim()
                p.waitFor()
                val angle = raw.toFloatOrNull() ?: return null
                ((170f - angle) / 75f).coerceIn(0f, 1f)
            } catch (_: Throwable) {
                null
            }
        }

        private fun renderFrame() {
            if (!isEngineVisible || surfaceW <= 0 || surfaceH <= 0) return
            val bmp = bitmap ?: return
            val isCoverSurface = surfaceH < 1600
            val key = listOf(
                System.identityHashCode(bmp), surfaceW, surfaceH,
                if (isCoverSurface) 0f else (simulatedFold ?: foldProgress),
                if (isCoverSurface) CoverWallpaperPrefs.load(applicationContext, loadedDark ?: true)
                else CoverWallpaperPrefs.loadMain(applicationContext, loadedDark ?: true),
            )
            if (key == lastDrawnKey) return
            val holder = surfaceHolder
            val canvas: Canvas = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) holder.lockHardwareCanvas() else holder.lockCanvas()
            } catch (_: Throwable) {
                return
            } ?: return
            lastDrawnKey = key

            try {
                val w = surfaceW.toFloat()
                val h = surfaceH.toFloat()
                val isCover = h < 1600f
                val p = if (isCover) 0f else (simulatedFold ?: foldProgress)
                val hingeY = h * 0.5f

                // Pure OLED black backdrop so 3D trapezoid foreshortening reveals deep black edges
                canvas.drawColor(Color.BLACK)

                computeCenterCropMatrix(bmp, w, h)

                if (p <= 0.01f) {
                    canvas.drawBitmap(bmp, drawMatrix, paint)
                    return
                }

                // 1. Lower half: stays sharp, anchored, flat
                canvas.save()
                canvas.clipRect(0f, hingeY, w, h)
                canvas.drawBitmap(bmp, drawMatrix, paint)
                canvas.restore()

                // 2. Upper half: true trapezoid perspective homography anchored at the hinge
                //    + depth-of-field tilt-shift blur proportional to distance from hingeY
                val insetX = w * 0.16f * p
                val dropY = hingeY * 0.28f * p
                projMatrix.reset()
                projMatrix.setPolyToPoly(
                    floatArrayOf(0f, 0f, w, 0f, w, hingeY, 0f, hingeY), 0,
                    floatArrayOf(insetX, dropY, w - insetX, dropY, w, hingeY, 0f, hingeY), 0,
                    4,
                )

                // 2a. Sharp upper trapezoid base (100% sharp at hingeY -> zero center seam)
                canvas.save()
                canvas.clipRect(0f, 0f, w, hingeY)
                canvas.concat(projMatrix)
                canvas.clipRect(0f, 0f, w, hingeY)
                canvas.drawBitmap(bmp, drawMatrix, paint)
                canvas.restore()

                // 2b. Deep GPU Gaussian blur blended proportionally to distance from hingeY
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurNode != null) {
                    val blurPx = (72f * p).coerceAtLeast(1f)
                    blurNode.setPosition(0, 0, surfaceW, surfaceH)
                    blurNode.setRenderEffect(RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP))
                    val rec = blurNode.beginRecording(surfaceW, surfaceH)
                    rec.drawColor(Color.BLACK)
                    rec.save()
                    rec.clipRect(0f, hingeY, w, h)
                    rec.drawBitmap(bmp, drawMatrix, paint)
                    rec.restore()
                    rec.save()
                    rec.concat(projMatrix)
                    rec.clipRect(0f, 0f, w, hingeY)
                    rec.drawBitmap(bmp, drawMatrix, paint)
                    rec.restore()
                    blurNode.endRecording()

                    val layer = canvas.saveLayer(0f, 0f, w, hingeY, null)
                    canvas.clipRect(0f, 0f, w, hingeY)
                    canvas.drawRenderNode(blurNode)
                    maskPaint.shader = LinearGradient(
                        0f, dropY, 0f, hingeY,
                        intArrayOf(
                            Color.BLACK,
                            Color.argb(230, 0, 0, 0),
                            Color.argb(95, 0, 0, 0),
                            Color.TRANSPARENT,
                        ),
                        floatArrayOf(0f, 0.42f, 0.78f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                    canvas.drawRect(0f, 0f, w, hingeY, maskPaint)
                    canvas.restoreToCount(layer)
                }

                // 3. Soft ambient dimming on the receding upper plane (no harsh black line at hingeY)
                val upperDarkAlpha = (95 * p).toInt().coerceIn(0, 255)
                shadowPaint.shader = LinearGradient(
                    0f, 0f, 0f, hingeY,
                    intArrayOf(
                        Color.argb(upperDarkAlpha, 0, 0, 0),
                        Color.argb((upperDarkAlpha * 0.45f).toInt(), 0, 0, 0),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.7f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(0f, 0f, w, hingeY, shadowPaint)
            } finally {
                try {
                    holder.unlockCanvasAndPost(canvas)
                } catch (_: Throwable) {
                }
            }
        }
    }
}
