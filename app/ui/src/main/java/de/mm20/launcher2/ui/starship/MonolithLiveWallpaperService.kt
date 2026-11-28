package de.mm20.launcher2.ui.starship

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
 * Reacts smoothly to Motorola Razr's Sensor.TYPE_HINGE_ANGLE (170° -> 95°):
 *  - Mode A (default): Organic hinge fold — bottom half stays sharp & anchored, top half
 *    progressively blurs & subtly recedes with a soft crease shadow along the center hinge.
 *  - Mode B: iOS-style top depth — progressive top-to-bottom blur & subtle localized top zoom.
 * Switch live without rebuilding: `adb shell setprop debug.monolith.hinge_mode B` (or A).
 */
class MonolithLiveWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = MonolithWallpaperEngine()

    inner class MonolithWallpaperEngine : Engine(), SensorEventListener {
        private var sensorManager: SensorManager? = null
        private var hingeSensor: Sensor? = null
        private var bitmap: Bitmap? = null
        private var loadedDark: Boolean? = null
        private var surfaceW = 0
        private var surfaceH = 0
        private var foldProgress = 0f // 0f = flat (170°+), 1f = folded (95°)
        private var isEngineVisible = false

        private val sharpNode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) RenderNode("wallSharp") else null
        private val blurNode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) RenderNode("wallBlur") else null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val creasePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val drawMatrix = Matrix()

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            hingeSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE)
            ensureWallpaperLoaded()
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
                ensureWallpaperLoaded()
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

        private fun isDarkTheme(): Boolean {
            return (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }

        private fun ensureWallpaperLoaded() {
            val dark = isDarkTheme()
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

        private fun currentMode(): String {
            return try {
                val p = Runtime.getRuntime().exec(arrayOf("getprop", "debug.monolith.hinge_mode"))
                val out = p.inputStream.bufferedReader().readText().trim().uppercase()
                p.waitFor()
                if (out == "B") "B" else "A"
            } catch (_: Throwable) {
                "A"
            }
        }

        private fun computeCenterCropMatrix(bmp: Bitmap, w: Float, h: Float, extraScale: Float = 1f, pivotY: Float = h * 0.5f) {
            val scale = maxOf(w / bmp.width.toFloat(), h / bmp.height.toFloat()) * extraScale
            val dx = (w - bmp.width * scale) * 0.5f
            val dy = (h - bmp.height * scale) * 0.5f
            drawMatrix.reset()
            drawMatrix.postScale(scale, scale)
            drawMatrix.postTranslate(dx, dy)
            if (extraScale != 1f) {
                drawMatrix.postScale(1f, 1f, w * 0.5f, pivotY)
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
                val p = foldProgress
                val mode = currentMode()

                canvas.drawColor(Color.BLACK)

                // Base sharp wallpaper (full screen)
                computeCenterCropMatrix(bmp, w, h)
                canvas.drawBitmap(bmp, drawMatrix, paint)

                if (p > 0.01f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurNode != null) {
                    val hingeY = h * 0.5f
                    val blurPx = (26f * p).coerceAtLeast(1f)

                    blurNode.setPosition(0, 0, surfaceW, surfaceH)
                    blurNode.setRenderEffect(RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP))
                    val rec = blurNode.beginRecording(surfaceW, surfaceH)
                    if (mode == "A") {
                        // Mode A: top half subtly recedes (scale 1.0 -> 0.965) anchored at the hinge
                        computeCenterCropMatrix(bmp, w, h, extraScale = 1f - 0.035f * p, pivotY = hingeY)
                    } else {
                        // Mode B: top half subtly zooms in (scale 1.0 -> 1.045)
                        computeCenterCropMatrix(bmp, w, h, extraScale = 1f + 0.045f * p, pivotY = 0f)
                    }
                    rec.drawBitmap(bmp, drawMatrix, paint)
                    blurNode.endRecording()

                    canvas.save()
                    if (mode == "A") {
                        // Clip blurred receding layer strictly to the upper half (above hinge)
                        canvas.clipRect(0f, 0f, w, hingeY)
                        canvas.drawRenderNode(blurNode)
                        canvas.restore()

                        // Soft crease shadow centered on the physical hinge line
                        val shadowAlpha = (95 * p).toInt().coerceIn(0, 255)
                        val band = h * 0.14f
                        creasePaint.shader = LinearGradient(
                            0f, hingeY - band, 0f, hingeY + band,
                            intArrayOf(Color.TRANSPARENT, Color.argb(shadowAlpha, 0, 0, 0), Color.TRANSPARENT),
                            floatArrayOf(0f, 0.5f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                        canvas.drawRect(0f, hingeY - band, w, hingeY + band, creasePaint)
                    } else {
                        // Mode B: top 65% blurred + subtle top-down dark veil
                        canvas.clipRect(0f, 0f, w, h * 0.65f)
                        canvas.drawRenderNode(blurNode)
                        canvas.restore()

                        val topAlpha = (70 * p).toInt().coerceIn(0, 255)
                        creasePaint.shader = LinearGradient(
                            0f, 0f, 0f, h * 0.65f,
                            intArrayOf(Color.argb(topAlpha, 0, 0, 0), Color.TRANSPARENT),
                            floatArrayOf(0f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                        canvas.drawRect(0f, 0f, w, h * 0.65f, creasePaint)
                    }
                }
            } finally {
                try {
                    holder.unlockCanvasAndPost(canvas)
                } catch (_: Throwable) {
                }
            }
        }
    }
}
