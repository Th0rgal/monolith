package de.mm20.launcher2.ui.starship.relay

import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Build
import android.widget.ImageView
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Decode static or animated WebP/APNG in a bounded preview, off the UI thread. */
@RequiresApi(Build.VERSION_CODES.P)
@Composable
internal fun RelaySticker(file: File) {
    var artwork by remember(file) { mutableStateOf<Drawable?>(null) }
    var failed by remember(file) { mutableStateOf(false) }
    LaunchedEffect(file) {
        artwork = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val edge = maxOf(info.size.width, info.size.height)
                    if (edge > 512) decoder.setTargetSampleSize((edge + 511) / 512)
                }
            }.getOrNull()
        }
        failed = artwork == null
    }
    if (failed) {
        Text("Sticker unavailable")
    } else {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context -> ImageView(context).apply {
                contentDescription = "Sticker"
                scaleType = ImageView.ScaleType.FIT_CENTER
            } },
            update = { view ->
                if (view.drawable !== artwork) {
                    (view.drawable as? Animatable)?.stop()
                    view.setImageDrawable(artwork)
                    (artwork as? Animatable)?.start()
                }
            },
            onRelease = { (it.drawable as? Animatable)?.stop() },
        )
    }
}
