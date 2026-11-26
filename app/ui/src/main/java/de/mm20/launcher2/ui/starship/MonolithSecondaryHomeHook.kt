package de.mm20.launcher2.ui.starship

import android.content.ComponentName
import android.content.Intent
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * Vector / LSPosed hook scoped ONLY to `android` (system_server).
 *
 * Motorola's Razr 60 Ultra services.jar hardcodes
 * `pkg=com.motorola.launcher.secondarydisplay` inside
 * `ActivityTaskManagerService.getSecondaryHomeIntent(...)`, bypassing
 * `config_secondaryHomePackage` and `config_secondaryHomeComponent`.
 *
 * This hook overrides both `getSecondaryHomeIntent` overloads so
 * `system_server` natively registers `MonolithCoverActivity` as the real
 * `SECONDARY_HOME` (`ACTIVITY_TYPE_HOME`) on Display #1 with zero flash
 * and without ever starting Motorola's stock cover launcher.
 */
class MonolithSecondaryHomeHook : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != "android" && lpparam.packageName != "system") return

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

    companion object {
        private const val MONOLITH_PKG = "de.mm20.launcher2.debug"
        private const val MONOLITH_COVER_CLS = "de.mm20.launcher2.ui.starship.MonolithCoverActivity"
    }
}
