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

    private var activeEngine: MonolithWallpaperEngine? = null

    override fun onCreateEngine(): Engine {
        val engine = MonolithWallpaperEngine()
        activeEngine = engine
        return engine
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        activeEngine?.onThemeConfigChanged(newConfig)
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
            ensureWallpaperLoaded(newConfig)
            renderFrame()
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
            if (activeEngine === this) activeEngine = null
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

        private fun ensureWallpaperLoaded(cfg: Configuration) {
            val dark = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            if (loadedDark == dark && bitmap != null && !bitmap!!.isRecycled) return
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
        }

        private fun computeCenterCropMatrix(bmp: Bitmap, w: Float, h: Float) {
            val scale = maxOf(w / bmp.width.toFloat(), h / bmp.height.toFloat())
            val dx = (w - bmp.width * scale) * 0.5f
            val dy = (h - bmp.height * scale) * 0.5f
            drawMatrix.reset()
            drawMatrix.postScale(scale, scale)
            drawMatrix.postTranslate(dx, dy)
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
            val holder = surfaceHolder
            val canvas: Canvas = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) holder.lockHardwareCanvas() else holder.lockCanvas()
            } catch (_: Throwable) {
                return
            } ?: return

            try {
                val w = surfaceW.toFloat()
                val h = surfaceH.toFloat()
                val p = readSimulatedFold() ?: foldProgress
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

                // 2. Upper half: true trapezoid perspective homography anchored at the hinge + GPU blur
                val insetX = w * 0.16f * p
                val dropY = hingeY * 0.28f * p
                projMatrix.reset()
                projMatrix.setPolyToPoly(
                    floatArrayOf(0f, 0f, w, 0f, w, hingeY, 0f, hingeY), 0,
                    floatArrayOf(insetX, dropY, w - insetX, dropY, w, hingeY, 0f, hingeY), 0,
                    4,
                )

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurNode != null) {
                    val blurPx = (24f * p).coerceAtLeast(1f)
                    blurNode.setPosition(0, 0, surfaceW, surfaceH)
                    blurNode.setRenderEffect(RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP))
                    val rec = blurNode.beginRecording(surfaceW, surfaceH)
                    rec.drawColor(Color.BLACK)
                    rec.save()
                    rec.concat(projMatrix)
                    // CRITICAL: clip in local plane space BEFORE drawing the oversized bitmap
                    // so the left/right edges outside the trapezoid stay pure OLED black!
                    rec.clipRect(0f, 0f, w, hingeY)
                    rec.drawBitmap(bmp, drawMatrix, paint)
                    rec.restore()
                    blurNode.endRecording()

                    canvas.save()
                    canvas.clipRect(0f, 0f, w, hingeY)
                    canvas.drawRenderNode(blurNode)
                    canvas.restore()
                } else {
                    canvas.save()
                    canvas.clipRect(0f, 0f, w, hingeY)
                    canvas.concat(projMatrix)
                    canvas.clipRect(0f, 0f, w, hingeY)
                    canvas.drawBitmap(bmp, drawMatrix, paint)
                    canvas.restore()
                }

                // 3. Realistic black fold shadow deepening toward the hinge line
                val upperDarkAlpha = (145 * p).toInt().coerceIn(0, 255)
                val creaseAlpha = (175 * p).toInt().coerceIn(0, 255)
                shadowPaint.shader = LinearGradient(
                    0f, 0f, 0f, hingeY,
                    intArrayOf(
                        Color.argb((upperDarkAlpha * 0.55f).toInt(), 0, 0, 0),
                        Color.argb(upperDarkAlpha, 0, 0, 0),
                        Color.argb(creaseAlpha, 0, 0, 0),
                    ),
                    floatArrayOf(0f, 0.72f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(0f, 0f, w, hingeY, shadowPaint)

                // Soft cast shadow just below the hinge onto the lower half
                val lowerShadowH = h * 0.08f
                shadowPaint.shader = LinearGradient(
                    0f, hingeY, 0f, hingeY + lowerShadowH,
                    intArrayOf(Color.argb((creaseAlpha * 0.75f).toInt(), 0, 0, 0), Color.TRANSPARENT),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(0f, hingeY, w, hingeY + lowerShadowH, shadowPaint)
            } finally {
                try {
                    holder.unlockCanvasAndPost(canvas)
                } catch (_: Throwable) {
                }
            }
        }
    }
}
