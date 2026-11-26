package de.mm20.launcher2.ui.starship

import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Typeface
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
 */
class MonolithSecondaryHomeHook : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        when (lpparam.packageName) {
            "android", "system" -> hookSystemServer(lpparam)
            "com.android.systemui", "com.motorola.clockface" -> hookLockscreenClock(lpparam)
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
    }

    private fun isGlobalDarkMode(): Boolean {
        val uiMode = Resources.getSystem().configuration.uiMode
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
                    // Use global Resources.getSystem() uiMode (Display #1 forces night in mot-cli).
                    if (!isGlobalDarkMode()) {
                        tv.setTextColor(0xFF111318.toInt())
                    }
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
                        if (isLockClockView(param.thisObject) && !isGlobalDarkMode()) {
                            param.args[0] = 0xFF111318.toInt()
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
        private const val MICHELANGELUS_PATH = "/product/fonts/Michelangelus-Regular.ttf"
    }
}
