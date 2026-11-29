package de.mm20.launcher2.ui.launcher.helper

import android.app.Activity
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import de.mm20.launcher2.ktx.isAtLeastApiLevel

@Composable
fun WallpaperBlur(blurRadius: () -> Int) {
    if (!isAtLeastApiLevel(31)) return
    val context = LocalContext.current
    val density = LocalDensity.current

    val radius = blurRadius()
    LaunchedEffect(radius) {
        val window = (context as Activity).window
        val windowAttributes = window.attributes
        if (radius > 0) {
            windowAttributes.flags =
                windowAttributes.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            windowAttributes.blurBehindRadius = radius
            window.attributes = windowAttributes
            window.setBackgroundBlurRadius(radius)
        } else {
            windowAttributes.flags =
                windowAttributes.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
            windowAttributes.blurBehindRadius = 0
            window.attributes = windowAttributes
            window.setBackgroundBlurRadius(0)
        }
    }
}