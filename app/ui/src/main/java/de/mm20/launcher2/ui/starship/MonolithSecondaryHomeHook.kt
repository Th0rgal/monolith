package de.mm20.launcher2.ui.starship

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.BatteryManager
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File

/**
 * Vector / LSPosed hook scoped ONLY to `system`, `com.android.systemui`, and `com.motorola.clockface`
 * (never injected into Play Services or user/banking apps).
 *
 * 1. `system` (`system_server`): Overrides Motorola's hardcoded `getSecondaryHomeIntent`
 *    so Display #1 boots natively into `MonolithCoverActivity` as the real `SECONDARY_HOME`.
 * 2. `com.android.systemui` & `com.motorola.clockface`: Applies `Michelangelus` display font
 *    to the large lockscreen clock (`TextClock` / `StrokeTextClock` / `AnimatableClockView`)
 *    on both Display #0 and Display #1, and syncs its Light/Dark color to `#111318` / `#F4F4F5`
 *    so the lockscreen matches Monolith Home seamlessly.
 * 3. `com.android.systemui`: Simplifies status bar icons:
 *    - Compact horizontal pill battery with percentage (`100` / `84`) knocked out inside the icon
 *      (hides separate `%` text view to save space).
 *    - Nests `4G+`/`5G` mobile type crisply inside the top-left of the signal triangle instead of
 *      gray to the left of it.
 */
class MonolithSecondaryHomeHook : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        when (lpparam.packageName) {
            "android", "system" -> hookSystemServer(lpparam)
            "com.android.systemui" -> {
                hookLockscreenClock(lpparam)
                hookStatusBarIcons(lpparam)
                hookHideLauncherFromFgsManager(lpparam)
            }
            "com.motorola.clockface" -> hookLockscreenClock(lpparam)
            // Disabled per user request: no wallpaper blur behind Recents (long swipe-up app switcher)
            // "com.motorola.launcher3" -> hookRecentsBlurredWallpaper(lpparam)
        }
    }

    private fun hookSystemServer(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            val atmsClass = XposedHelpers.findClass(
                "com.android.server.wm.ActivityTaskManagerService",
                lpparam.classLoader,
            )

            val redirectHook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.args.isNotEmpty()) {
                        param.args[0] = MONOLITH_PKG
                    }
                    if (param.args.size >= 2) {
                        param.args[1] = "$MONOLITH_PKG/$MONOLITH_COVER_CLS"
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val intent = param.result as? Intent ?: return
                    intent.setPackage(MONOLITH_PKG)
                    intent.component = ComponentName(MONOLITH_PKG, MONOLITH_COVER_CLS)
                }
            }

            XposedHelpers.findAndHookMethod(
                atmsClass,
                "getSecondaryHomeIntent",
                String::class.java,
                redirectHook,
            )
            XposedHelpers.findAndHookMethod(
                atmsClass,
                "getSecondaryHomeIntent",
                String::class.java,
                String::class.java,
                redirectHook,
            )

            XposedBridge.log("MonolithSecondaryHomeHook: hooked ActivityTaskManagerService.getSecondaryHomeIntent -> $MONOLITH_PKG/$MONOLITH_COVER_CLS")
        } catch (t: Throwable) {
            XposedBridge.log("MonolithSecondaryHomeHook: failed to hook getSecondaryHomeIntent")
            XposedBridge.log(t)
        }

        // Hook hardware AI key (scancode 217 -> KEYCODE_F13) in PhoneWindowManager:
        // - ACTION_DOWN: pre-warm Cloudflare Anycast OrbRouter & Hindsight TLS connections,
        //   and arm a 400ms timer so long-press launches PalomaChatActivity IMMEDIATELY on hold
        //   without waiting for the user to release the button.
        // - Short press (released before 400ms): spawn Paloma Voice Overlay (or stop if active).
        try {
            val pwmClass = XposedHelpers.findClass(
                "com.android.server.policy.PhoneWindowManager",
                lpparam.classLoader,
            )
            val f13Handler = android.os.Handler(android.os.Looper.getMainLooper())
            var f13LongPressFired = false
            var f13LongPressRunnable: Runnable? = null
            XposedBridge.hookAllMethods(
                pwmClass,
                "interceptKeyBeforeQueueing",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val event = param.args.firstOrNull() as? KeyEvent ?: return
                        if (event.keyCode != KeyEvent.KEYCODE_F13 && event.scanCode != 217) return
                        val ctx = try {
                            XposedHelpers.getObjectField(param.thisObject, "mContext") as? Context
                        } catch (_: Throwable) {
                            null
                        } ?: return

                        when (event.action) {
                            KeyEvent.ACTION_DOWN -> {
                                if (event.repeatCount == 0) {
                                    f13LongPressRunnable?.let { f13Handler.removeCallbacks(it) }
                                    f13LongPressFired = false
                                    try {
                                        val prewarm = Intent("de.mm20.launcher2.PALOMA_PREWARM").apply {
                                            component = ComponentName(MONOLITH_PKG, STARSHIP_SERVICE_CLS)
                                        }
                                        ctx.startService(prewarm)
                                    } catch (_: Throwable) {
                                    }
                                    val runnable = Runnable {
                                        f13LongPressFired = true
                                        try {
                                            val chatIntent = Intent().apply {
                                                component = ComponentName(MONOLITH_PKG, PALOMA_CHAT_CLS)
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                            ctx.startActivity(chatIntent)
                                        } catch (_: Throwable) {
                                        }
                                    }
                                    f13LongPressRunnable = runnable
                                    f13Handler.postDelayed(runnable, 400L)
                                }
                            }
                            KeyEvent.ACTION_UP -> {
                                f13LongPressRunnable?.let { f13Handler.removeCallbacks(it) }
                                f13LongPressRunnable = null
                                if (f13LongPressFired) {
                                    f13LongPressFired = false
                                } else {
                                    try {
                                        val voiceIntent = Intent("de.mm20.launcher2.MONOLITH_VOICE_AGENT").apply {
                                            component = ComponentName(MONOLITH_PKG, STARSHIP_SERVICE_CLS)
                                        }
                                        ctx.startForegroundService(voiceIntent)
                                    } catch (_: Throwable) {
                                    }
                                }
                            }
                        }
                        param.result = 0
                    }
                },
            )
            XposedBridge.log("MonolithSecondaryHomeHook: hooked PhoneWindowManager.interceptKeyBeforeQueueing for KEYCODE_F13 -> Paloma (immediate long-press)")
        } catch (t: Throwable) {
            XposedBridge.log("MonolithSecondaryHomeHook: F13 key hook error")
            XposedBridge.log(t)
        }
    }

    private fun hookRecentsBlurredWallpaper(lpparam: XC_LoadPackage.LoadPackageParam) {
        var lastRecentsBlur = -1
        // 1. Enable live wallpaper + blur-behind flag on Motorola Quickstep RecentsActivity
        try {
            val recentsCls = XposedHelpers.findClass(
                "com.android.quickstep.RecentsActivity",
                lpparam.classLoader,
            )
            XposedBridge.hookAllMethods(
                recentsCls,
                "onResume",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? android.app.Activity ?: return
                        val w = act.window ?: return
                        w.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
                        w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                            try {
                                w.attributes = w.attributes.apply { blurBehindRadius = 0 }
                                w.setBackgroundBlurRadius(0)
                            } catch (_: Throwable) {
                            }

                            // Subtle iPhone NameDrop-inspired luminous bloom expanding from the bottom gesture origin
                            val decor = w.decorView
                            val isDark = isGlobalDarkMode(decor)
                            val bloomProgress = floatArrayOf(0f)
                            val bloomPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                            val bloomDrawable = object : android.graphics.drawable.Drawable() {
                                override fun draw(canvas: android.graphics.Canvas) {
                                    val t = bloomProgress[0]
                                    if (t <= 0.001f || t >= 0.999f) return
                                    val bw = bounds.width().toFloat()
                                    val bh = bounds.height().toFloat()
                                    if (bw <= 0f || bh <= 0f) return
                                    // Bell-curve alpha: rises softly then dissolves cleanly
                                    val env = kotlin.math.sin(t * kotlin.math.PI).toFloat()
                                    val peakAlpha = if (isDark) 0.16f else 0.22f
                                    val aCore = (255f * peakAlpha * env).toInt().coerceIn(0, 255)
                                    val aMid = (255f * peakAlpha * 0.55f * env).toInt().coerceIn(0, 255)
                                    val radius = (bh * (0.22f + 1.15f * t)).coerceAtLeast(1f)
                                    val cx = bw * 0.5f
                                    val cy = bh * (1.02f - 0.18f * t)
                                    val rCol = if (isDark) 244 else 255
                                    val gCol = if (isDark) 240 else 252
                                    val bCol = if (isDark) 232 else 245
                                    bloomPaint.shader = android.graphics.RadialGradient(
                                        cx, cy, radius,
                                        intArrayOf(
                                            android.graphics.Color.TRANSPARENT,
                                            android.graphics.Color.argb(aMid, rCol, gCol, bCol),
                                            android.graphics.Color.argb(aCore, rCol, gCol, bCol),
                                            android.graphics.Color.TRANSPARENT,
                                        ),
                                        floatArrayOf(0f, 0.55f, 0.78f, 1f),
                                        android.graphics.Shader.TileMode.CLAMP,
                                    )
                                    canvas.drawRect(0f, 0f, bw, bh, bloomPaint)
                                }
                                override fun setAlpha(alpha: Int) {}
                                override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
                                @Deprecated("Deprecated in Java")
                                override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
                            }
                            bloomDrawable.setBounds(0, 0, decor.width.coerceAtLeast(1224), decor.height.coerceAtLeast(2992))
                            try {
                                decor.overlay.add(bloomDrawable)
                            } catch (_: Throwable) {
                            }

                            val easeOutQuint = android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f)
                            android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                                startDelay = 120L
                                duration = 640L
                                interpolator = easeOutQuint
                                addUpdateListener { va ->
                                    val t = va.animatedValue as Float
                                    bloomProgress[0] = t
                                    bloomDrawable.invalidateSelf()
                                    val r = (64f * t).toInt()
                                    if (r != lastRecentsBlur) {
                                        lastRecentsBlur = r
                                        try {
                                            w.attributes = w.attributes.apply { blurBehindRadius = r }
                                            w.setBackgroundBlurRadius(r)
                                        } catch (_: Throwable) {
                                        }
                                    }
                                }
                                addListener(object : android.animation.AnimatorListenerAdapter() {
                                    override fun onAnimationEnd(animation: android.animation.Animator) {
                                        try {
                                            decor.overlay.remove(bloomDrawable)
                                        } catch (_: Throwable) {
                                        }
                                    }
                                })
                                start()
                            }
                        }
                    }
                },
            )
            XposedBridge.hookAllMethods(
                recentsCls,
                "onPause",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? android.app.Activity ?: return
                        val w = act.window ?: return
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                            try {
                                lastRecentsBlur = 0
                                w.attributes = w.attributes.apply { blurBehindRadius = 0 }
                                w.setBackgroundBlurRadius(0)
                            } catch (_: Throwable) {
                            }
                        }
                    }
                },
            )
            XposedBridge.log("MonolithSecondaryHomeHook: hooked RecentsActivity for blurred wallpaper")
        } catch (t: Throwable) {
            XposedBridge.log("MonolithSecondaryHomeHook: RecentsActivity hook error: ${t.message}")
        }

        // 2. Drive window blur radius 1:1 with the swipe-up gesture progress (ScrimView alpha 0..255)
        //    and replace the opaque brown Material You scrim with a subtle translucent frosted veil.
        try {
            val scrimCls = XposedHelpers.findClass(
                "com.android.launcher3.views.ScrimView",
                lpparam.classLoader,
            )
            XposedHelpers.findAndHookMethod(
                scrimCls,
                "setBackgroundColor",
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val color = param.args[0] as? Int ?: return
                        val alpha = android.graphics.Color.alpha(color)
                        val progress = (alpha / 255f).coerceIn(0f, 1f)
                        val view = param.thisObject as? View
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S && view != null) {
                            val targetBlur = (56f * progress).toInt()
                            if (targetBlur != lastRecentsBlur) {
                                lastRecentsBlur = targetBlur
                                var ctx = view.context
                                while (ctx is android.content.ContextWrapper && ctx !is android.app.Activity) {
                                    ctx = ctx.baseContext
                                }
                                (ctx as? android.app.Activity)?.window?.let { w ->
                                    try {
                                        w.addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                                        w.attributes = w.attributes.apply {
                                            blurBehindRadius = targetBlur
                                        }
                                        w.setBackgroundBlurRadius(targetBlur)
                                    } catch (_: Throwable) {
                                    }
                                }
                            }
                        }
                        if (alpha > 8) {
                            val dark = isGlobalDarkMode(view)
                            val veilAlpha = ((if (dark) 0x38 else 0x28) * progress).toInt().coerceIn(0, 255)
                            param.args[0] = if (dark) {
                                android.graphics.Color.argb(veilAlpha, 0, 0, 0)
                            } else {
                                android.graphics.Color.argb(veilAlpha, 255, 255, 255)
                            }
                        }
                    }
                },
            )
            XposedBridge.log("MonolithSecondaryHomeHook: hooked ScrimView for gesture-driven blur")
        } catch (t: Throwable) {
            XposedBridge.log("MonolithSecondaryHomeHook: ScrimView hook error: ${t.message}")
        }
    }

    private fun hookHideLauncherFromFgsManager(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            val observerCls = XposedHelpers.findClass(
                "com.android.systemui.qs.FgsManagerControllerImpl\$ForegroundServiceObserver",
                lpparam.classLoader,
            )
            XposedBridge.hookAllMethods(
                observerCls,
                "onForegroundStateChanged",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val pkg = param.args.getOrNull(1) as? String
                        if (pkg == "de.mm20.launcher2.debug" || pkg == "de.mm20.launcher2") {
                            param.result = null
                        }
                    }
                },
            )
            XposedBridge.log("MonolithSecondaryHomeHook: hooked FgsManagerControllerImpl.ForegroundServiceObserver to hide Monolith")
        } catch (t: Throwable) {
            XposedBridge.log("MonolithSecondaryHomeHook: FgsManager hook error: ${t.message}")
        }
    }

    private fun isGlobalDarkMode(view: View? = null): Boolean {
        val ctxUiMode = view?.context?.applicationContext?.resources?.configuration?.uiMode
        val uiMode = ctxUiMode ?: Resources.getSystem().configuration.uiMode
        return (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    private fun isLockClockView(obj: Any): Boolean {
        val cls = obj.javaClass.name
        return obj is TextClock ||
            cls.contains("AnimatableClockView") ||
            cls.contains("StrokeTextClock")
    }

    private fun hookLockscreenClock(lpparam: XC_LoadPackage.LoadPackageParam) {
        val michelangelus = loadMichelangelus() ?: run {
            XposedBridge.log("MonolithSecondaryHomeHook: Michelangelus font not found at $MICHELANGELUS_PATH")
            return
        }

        // 1. Hook TextClock (covers Motorola's StrokeTextClock #cf_time on main & cover lockscreens)
        try {
            val applyClockStyle = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val tv = param.thisObject as? TextView ?: return
                    if (tv.typeface !== michelangelus) {
                        tv.typeface = michelangelus
                    }
                    val dark = isGlobalDarkMode(tv)
                    tv.setTextColor(if (dark) 0xFFF4F4F5.toInt() else 0xFF111318.toInt())
                }
            }

            XposedHelpers.findAndHookMethod(
                TextClock::class.java,
                "onAttachedToWindow",
                applyClockStyle,
            )
            XposedHelpers.findAndHookMethod(
                TextView::class.java,
                "setTextColor",
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (isLockClockView(param.thisObject)) {
                            val dark = isGlobalDarkMode(param.thisObject as? View)
                            param.args[0] = if (dark) 0xFFF4F4F5.toInt() else 0xFF111318.toInt()
                        }
                    }
                },
            )
            XposedHelpers.findAndHookMethod(
                TextView::class.java,
                "setTypeface",
                Typeface::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (isLockClockView(param.thisObject)) {
                            param.args[0] = michelangelus
                        }
                    }
                },
            )
            XposedHelpers.findAndHookMethod(
                TextView::class.java,
                "setTypeface",
                Typeface::class.java,
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (isLockClockView(param.thisObject)) {
                            param.args[0] = michelangelus
                            param.args[1] = Typeface.NORMAL
                        }
                    }
                },
            )
            XposedBridge.log("MonolithSecondaryHomeHook: hooked lockscreen clock typography & Light/Dark color in ${lpparam.packageName} -> Michelangelus")
        } catch (t: Throwable) {
            XposedBridge.log("MonolithSecondaryHomeHook: lockscreen clock hook error in ${lpparam.packageName}")
            XposedBridge.log(t)
        }
    }

    private fun hookStatusBarIcons(lpparam: XC_LoadPackage.LoadPackageParam) {
        // A. Compact horizontal pill battery with percentage inside (no separate % TextView)
        try {
            val batteryCls = XposedHelpers.findClass(
                "com.android.systemui.battery.BatteryMeterView",
                lpparam.classLoader,
            )
            val batteryHook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? ViewGroup ?: return
                    applyPillBattery(view)
                }
            }
            for (method in listOf(
                "onAttachedToWindow",
                "onBatteryLevelChanged",
                "updatePercentView",
                "updateShowPercent",
                "updateColors",
                "onDarkChanged",
            )) {
                try {
                    XposedBridge.hookAllMethods(batteryCls, method, batteryHook)
                } catch (_: Throwable) {
                }
            }
            XposedBridge.log("MonolithSecondaryHomeHook: hooked BatteryMeterView -> PillBatteryDrawable")
        } catch (t: Throwable) {
            XposedBridge.log("MonolithSecondaryHomeHook: BatteryMeterView hook error")
            XposedBridge.log(t)
        }

        // B. Nest 4G+/5G mobile_type crisply inside the top-left of mobile_signal (not gray to its left)
        try {
            val mobileCls = XposedHelpers.findClass(
                "com.android.systemui.statusbar.pipeline.mobile.ui.view.ModernStatusBarMobileView",
                lpparam.classLoader,
            )
            val mobileHook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? ViewGroup ?: return
                    applyCompactMobileView(view)
                }
            }
            for (method in listOf("onLayout", "onAttachedToWindow", "onDarkChanged")) {
                try {
                    XposedBridge.hookAllMethods(mobileCls, method, mobileHook)
                } catch (_: Throwable) {
                }
            }
            XposedBridge.log("MonolithSecondaryHomeHook: hooked ModernStatusBarMobileView -> compact nested type")
        } catch (t: Throwable) {
            XposedBridge.log("MonolithSecondaryHomeHook: ModernStatusBarMobileView hook error")
            XposedBridge.log(t)
        }
    }

    private fun applyPillBattery(view: ViewGroup) {
        try {
            // Hide separate percentage TextView (100% now lives inside the pill icon)
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i)
                if (child is TextView) {
                    if (child.visibility != View.GONE) {
                        child.visibility = View.GONE
                    }
                }
            }

            var iconView: ImageView? = null
            try {
                iconView = XposedHelpers.getObjectField(view, "mBatteryIconView") as? ImageView
            } catch (_: Throwable) {
            }
            if (iconView == null) {
                for (i in 0 until view.childCount) {
                    val child = view.getChildAt(i)
                    if (child is ImageView) {
                        iconView = child
                        break
                    }
                }
            }
            val iv = iconView ?: return

            val level = try {
                XposedHelpers.getIntField(view, "mLevel").coerceIn(0, 100)
            } catch (_: Throwable) {
                100
            }
            val pluggedIn = try {
                XposedHelpers.getBooleanField(view, "mPluggedIn")
            } catch (_: Throwable) {
                try {
                    XposedHelpers.getBooleanField(view, "mCharging")
                } catch (_: Throwable) {
                    try {
                        val bm = view.context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                        bm?.isCharging == true
                    } catch (_: Throwable) {
                        false
                    }
                }
            }
            var fgColor = try {
                XposedHelpers.getIntField(view, "mTextColor")
            } catch (_: Throwable) {
                Color.WHITE
            }
            if (fgColor == 0) fgColor = Color.WHITE

            val density = view.resources.displayMetrics.density
            val targetW = ((if (pluggedIn) 35f else 27f) * density + 0.5f).toInt()
            val targetH = (13.5f * density + 0.5f).toInt()
            val lp = iv.layoutParams
            if (lp != null && (lp.width != targetW || lp.height != targetH)) {
                lp.width = targetW
                lp.height = targetH
                iv.layoutParams = lp
            }
            iv.scaleType = ImageView.ScaleType.FIT_CENTER

            val existing = iv.drawable as? PillBatteryDrawable
            if (existing != null) {
                existing.update(level, pluggedIn, fgColor)
            } else {
                val pill = PillBatteryDrawable(density).apply {
                    update(level, pluggedIn, fgColor)
                }
                iv.setImageDrawable(pill)
            }
        } catch (_: Throwable) {
        }
    }

    private fun applyCompactMobileView(root: ViewGroup) {
        try {
            val res = root.resources
            val pkg = root.context.packageName
            val typeId = res.getIdentifier("mobile_type", "id", pkg)
            val signalId = res.getIdentifier("mobile_signal", "id", pkg)
            if (typeId == 0 || signalId == 0) return

            val typeView = root.findViewById<ImageView>(typeId) ?: return
            val signalView = root.findViewById<ImageView>(signalId) ?: return
            val density = res.displayMetrics.density

            // Match full crisp tint of the signal icon (remove gray/dimmed look)
            typeView.alpha = 1.0f
            val signalTint = signalView.imageTintList
            if (signalTint != null && typeView.imageTintList != signalTint) {
                typeView.imageTintList = signalTint
            }

            if (typeView.visibility == View.VISIBLE) {
                root.clipChildren = false
                root.clipToPadding = false
                (typeView.parent as? ViewGroup)?.let { p ->
                    p.clipChildren = false
                    p.clipToPadding = false
                }
                typeView.pivotX = 0f
                typeView.pivotY = 0f
                typeView.scaleX = 0.62f
                typeView.scaleY = 0.62f
                typeView.translationY = -1.5f * density
                typeView.translationX = 2f * density

                val lp = typeView.layoutParams as? ViewGroup.MarginLayoutParams
                val overlap = (-14f * density).toInt()
                if (lp != null && lp.marginEnd != overlap) {
                    lp.marginEnd = overlap
                    typeView.layoutParams = lp
                }
            }
        } catch (_: Throwable) {
        }
    }

    private class PillBatteryDrawable(private val density: Float) : Drawable() {
        private var level: Int = 100
        private var pluggedIn: Boolean = false
        private var fgColor: Int = Color.WHITE

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            fontFeatureSettings = "tnum"
        }
        private val filledTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            fontFeatureSettings = "tnum"
        }
        private val bodyRect = RectF()
        private val capRect = RectF()
        private val boltPath = Path()

        fun update(level: Int, pluggedIn: Boolean, fgColor: Int) {
            if (this.level == level && this.pluggedIn == pluggedIn && this.fgColor == fgColor) return
            this.level = level
            this.pluggedIn = pluggedIn
            this.fgColor = fgColor
            invalidateSelf()
        }

        override fun getIntrinsicWidth(): Int =
            ((if (pluggedIn) 35f else 27f) * density + 0.5f).toInt()
        override fun getIntrinsicHeight(): Int = (13.5f * density + 0.5f).toInt()

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return

            val boltW = if (pluggedIn) 6.2f * density else 0f
            val boltGap = if (pluggedIn) 1.5f * density else 0f
            val capW = 1.6f * density
            val capGap = 1.0f * density
            val bodyRight = b.right - boltW - boltGap - capW - capGap
            bodyRect.set(b.left.toFloat(), b.top.toFloat(), bodyRight, b.bottom.toFloat())
            val radius = 3.5f * density

            val baseRgb = fgColor and 0x00FFFFFF
            val isLow = !pluggedIn && level <= 15
            val solidColor = if (isLow) 0xFFEF4444.toInt() else (0xFF000000.toInt() or baseRgb)

            // Pick crisp contrasting ink for digits drawn on top of the solid fill
            val r = (solidColor shr 16) and 0xFF
            val g = (solidColor shr 8) and 0xFF
            val bl = solidColor and 0xFF
            val luminance = (0.299f * r + 0.587f * g + 0.114f * bl) / 255f
            val inverseColor = if (luminance > 0.5f) 0xFF09090B.toInt() else 0xFFFAFAFA.toInt()

            // 1. Translucent rounded capsule background + positive terminal cap
            trackPaint.color = (0x55000000) or baseRgb
            canvas.drawRoundRect(bodyRect, radius, radius, trackPaint)

            val capH = bodyRect.height() * 0.36f
            val capTop = bodyRect.centerY() - capH / 2f
            capRect.set(bodyRight + capGap, capTop, bodyRight + capGap + capW, capTop + capH)
            canvas.drawRoundRect(capRect, capW, capW, trackPaint)

            // 2. Centered bold tabular percentage text (visible in the unfilled right portion)
            val label = level.toString()
            val textSize = bodyRect.height() * (if (level >= 100) 0.68f else 0.74f)
            textPaint.textSize = textSize
            textPaint.color = solidColor
            filledTextPaint.textSize = textSize
            filledTextPaint.color = inverseColor

            val fm = textPaint.fontMetrics
            val textX = bodyRect.centerX()
            val textY = bodyRect.centerY() - (fm.ascent + fm.descent) / 2f
            canvas.drawText(label, textX, textY, textPaint)

            // 3. Solid fill bar clipped to charge level with crisp contrasting digits inside
            val fillWidth = bodyRect.width() * (level / 100f)
            if (fillWidth > 0.5f) {
                val clipSaved = canvas.save()
                canvas.clipRect(bodyRect.left, bodyRect.top, bodyRect.left + fillWidth, bodyRect.bottom)
                fillPaint.color = solidColor
                canvas.drawRoundRect(bodyRect, radius, radius, fillPaint)
                canvas.drawText(label, textX, textY, filledTextPaint)
                canvas.restoreToCount(clipSaved)
            }

            // 4. Crisp charging bolt immediately to the right of the terminal cap
            if (pluggedIn) {
                val boltH = bodyRect.height() * 0.80f
                val boltLeft = capRect.right + boltGap
                val boltTop = bodyRect.centerY() - boltH / 2f
                boltPath.reset()
                boltPath.moveTo(boltLeft + boltW * 0.62f, boltTop)
                boltPath.lineTo(boltLeft + boltW * 0.08f, boltTop + boltH * 0.56f)
                boltPath.lineTo(boltLeft + boltW * 0.48f, boltTop + boltH * 0.56f)
                boltPath.lineTo(boltLeft + boltW * 0.36f, boltTop + boltH)
                boltPath.lineTo(boltLeft + boltW * 0.92f, boltTop + boltH * 0.44f)
                boltPath.lineTo(boltLeft + boltW * 0.52f, boltTop + boltH * 0.44f)
                boltPath.close()
                fillPaint.color = solidColor
                canvas.drawPath(boltPath, fillPaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            trackPaint.alpha = alpha
            fillPaint.alpha = alpha
            textPaint.alpha = alpha
            filledTextPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private fun loadMichelangelus(): Typeface? {
        return try {
            val f = File(MICHELANGELUS_PATH)
            if (f.exists()) Typeface.createFromFile(f) else null
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        private const val MONOLITH_PKG = "de.mm20.launcher2.debug"
        private const val MONOLITH_COVER_CLS = "de.mm20.launcher2.ui.starship.MonolithCoverActivity"
        private const val STARSHIP_SERVICE_CLS = "de.mm20.launcher2.ui.starship.StarshipShellService"
        private const val PALOMA_CHAT_CLS = "de.mm20.launcher2.ui.starship.paloma.PalomaChatActivity"
        private const val MICHELANGELUS_PATH = "/product/fonts/Michelangelus-Regular.ttf"
    }
}
