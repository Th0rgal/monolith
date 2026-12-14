package de.mm20.launcher2.ui.starship.relay

import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbBodyFontFamily
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbMonoFontFamily
import java.io.File

/**
 * Full-screen FLAG_SECURE viewer for locally stored Relay image attachments,
 * with an option to remove the local copy.
 */
class SecureImageActivity : ComponentActivity() {
    @Volatile
    private var purged = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Set FLAG_SECURE before setContent.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )

        val rowId = intent?.getLongExtra(EXTRA_ROW_ID, -1L) ?: -1L
        if (rowId <= 0L) {
            finish()
            return
        }

        RelayStore.init(this)
        val message = RelayStore.getMessageById(this, rowId)
        val mediaFile = message?.mediaPath
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it) }

        if (
            message == null ||
            message.state == RelayAttachments.State.PURGED ||
            mediaFile == null ||
            !mediaFile.isFile ||
            !mediaFile.canRead()
        ) {
            finish()
            return
        }

        val isViewOnce = message.ephemeral == RelayAttachments.Ephemeral.VIEW_ONCE
        val archiveMsgId = message.mediaMsgId
        setContent {
            SecureImageViewer(
                mediaFile = mediaFile,
                isViewOnce = isViewOnce,
                onDismiss = { finish() },
                onPurge = { purgeAndFinish(rowId, mediaFile, archiveMsgId) },
            )
        }
    }

    private fun purgeAndFinish(rowId: Long, mediaFile: File, archiveMsgId: String?) {
        if (purged) return
        purged = true
        runCatching {
            if (mediaFile.exists()) {
                mediaFile.delete()
            }
        }
        RelayStore.markPurged(this, rowId)
        if (!archiveMsgId.isNullOrBlank()) {
            RelayMediaClient.purgeRemoteAsync(this, archiveMsgId)
        }
        Toast.makeText(this, "Local copy removed", Toast.LENGTH_SHORT).show()
        finish()
    }

    companion object {
        const val EXTRA_ROW_ID = "row_id"
    }
}

@Composable
private fun SecureImageViewer(
    mediaFile: File,
    isViewOnce: Boolean,
    onDismiss: () -> Unit,
    onPurge: () -> Unit,
) {
    val context = LocalContext.current
    val imageRequest = remember(mediaFile.absolutePath) {
        ImageRequest.Builder(context)
            .data(mediaFile)
            .diskCachePolicy(CachePolicy.DISABLED)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .build()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        var scale by remember(mediaFile) { mutableFloatStateOf(1f) }
        var offset by remember(mediaFile) { mutableStateOf(Offset.Zero) }
        var aspect by remember(mediaFile) { mutableFloatStateOf(1f) }
        var animation by remember { mutableStateOf<Job?>(null) }
        val scope = rememberCoroutineScope()
        fun transform(center: Offset, pan: Offset, next: Float, width: Float, height: Float) {
            val focus = center - Offset(width / 2, height / 2)
            val moved = focus + (offset - focus) * (next / scale) + pan
            val limitX = ((minOf(width, height * aspect) * next - width) / 2).coerceAtLeast(0f)
            val limitY = ((minOf(height, width / aspect) * next - height) / 2).coerceAtLeast(0f)
            offset = Offset(moved.x.coerceIn(-limitX, limitX), moved.y.coerceIn(-limitY, limitY))
            scale = next
        }
        Box(
            modifier = Modifier.fillMaxSize().navigationBarsPadding()
                .pointerInput(mediaFile) {
                    detectTapGestures(
                        onTap = { onDismiss() },
                        onDoubleTap = { point ->
                            animation?.cancel()
                            val target = if (scale > 1.05f) 1f else 2.4f
                            val width = size.width.toFloat()
                            val height = size.height.toFloat()
                            animation = scope.launch {
                                animate(scale, target, animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow,
                                )) { value, _ -> transform(point, Offset.Zero, value, width, height) }
                            }
                        },
                    )
                }
                .pointerInput(mediaFile) {
                    detectTransformGestures { center, pan, zoom, _ ->
                        animation?.cancel()
                        transform(center, pan, (scale * zoom).coerceIn(1f, 5f),
                            size.width.toFloat(), size.height.toFloat())
                    }
                },
        ) {
            AsyncImage(
                model = imageRequest,
                contentDescription = "Attachment",
                contentScale = ContentScale.Fit,
                onSuccess = { state ->
                    val drawable = state.result.drawable
                    if (drawable.intrinsicHeight > 0 && drawable.intrinsicWidth > 0) {
                        aspect = drawable.intrinsicWidth.toFloat() / drawable.intrinsicHeight
                    }
                },
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.65f))
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isViewOnce) {
                    Text(
                        text = "①",
                        fontFamily = OrbMonoFontFamily,
                        fontSize = 10.5.sp,
                        color = Color(0xFFF4F4F5),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0xFF181818).copy(alpha = 0.85f))
                            .border(1.dp, Color(0xFF262626), RoundedCornerShape(999.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = "Attachment",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFFF4F4F5),
                )
            }

            Text(
                text = "Purge",
                fontFamily = OrbMonoFontFamily,
                fontSize = 10.5.sp,
                letterSpacing = 0.6.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFFE05D5D),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xFF181818).copy(alpha = 0.9f))
                    .border(1.dp, Color(0xFF262626), RoundedCornerShape(999.dp))
                    .clickable(onClick = onPurge)
                    .padding(horizontal = 11.dp, vertical = 5.dp),
            )
        }
    }
}
