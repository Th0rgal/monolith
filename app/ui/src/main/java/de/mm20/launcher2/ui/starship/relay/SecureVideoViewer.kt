package de.mm20.launcher2.ui.starship.relay

import android.media.MediaPlayer
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import de.mm20.launcher2.ui.R
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbMonoFontFamily
import kotlinx.coroutines.delay
import java.io.File

@Composable
internal fun SecureVideoViewer(initialFile: File, message: RelayMessage, onDismiss: () -> Unit, onPurge: (File) -> Unit) {
    val viewOnce = message.ephemeral == RelayAttachments.Ephemeral.VIEW_ONCE
    val context = LocalContext.current
    var file by remember(initialFile) { mutableStateOf(initialFile) }
    val poster = remember(file) { file.isVideoPoster() }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    var video by remember { mutableStateOf<VideoView?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var position by rememberSaveable { mutableIntStateOf(0) }
    var playing by rememberSaveable { mutableStateOf(true) }
    var duration by remember { mutableIntStateOf(0) }
    var failed by remember(file) { mutableStateOf(poster) }
    var checking by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        if (!poster || !RelayArchiveRetry.eligible(message)) return@LaunchedEffect
        checking = true
        try { RelayArchiveRetry.fetch(context, message, manual = attempt > 0)?.let { file = it } }
        finally { checking = false }
    }
    var visible by remember { mutableStateOf(true) }
    var drag by remember { mutableStateOf<Int?>(null) }
    var menu by remember { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val ready = player != null
    val ended = duration > 0 && position >= duration && !playing

    fun seek(ms: Int) {
        val mp = player ?: return
        position = ms.coerceIn(0, duration)
        mp.seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST)
        interaction++
    }

    fun toggle() {
        val view = video ?: return
        if (!ready) return
        if (playing) view.pause() else {
            if (duration > 0 && position >= duration) seek(0)
            view.start()
        }
        playing = !playing
        if (!playing) position = view.currentPosition.coerceAtLeast(0)
        visible = true
        interaction++
    }

    fun skip(forward: Boolean) {
        if (!ready) return
        seek(position + if (forward) 10_000 else -10_000)
        feedback = if (forward) "+10 s" else "−10 s"
    }

    LaunchedEffect(ready) { if (ready) focus.requestFocus() }
    LaunchedEffect(player, playing) {
        val view = video ?: return@LaunchedEffect
        while (player != null && playing) {
            delay(200)
            if (view.isPlaying) position = view.currentPosition.coerceAtLeast(0)
        }
    }
    LaunchedEffect(visible, ready, playing, drag, menu, interaction) {
        if (visible && ready && playing && drag == null && !menu) {
            delay(3000)
            visible = false
        }
    }
    LaunchedEffect(interaction) {
        delay(650)
        feedback = null
    }

    Box(Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent {
        if (it.type != KeyEventType.KeyDown || !ready) false else when (it.key) {
            Key.Spacebar, Key.MediaPlayPause -> { toggle(); true }
            Key.DirectionLeft -> { skip(false); true }
            Key.DirectionRight -> { skip(true); true }
            else -> false
        }
    }.focusRequester(focus).focusable()) {
        if (failed) {
            // Some older archive entries marked as video contain only a JPEG preview.
            val preview = remember(file) {
                ImageRequest.Builder(context).data(file).diskCachePolicy(CachePolicy.DISABLED)
                    .memoryCachePolicy(CachePolicy.DISABLED).build()
            }
            AsyncImage(preview, "Video preview", Modifier.fillMaxSize())
        } else if (lifecycle.isAtLeast(Lifecycle.State.RESUMED)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    RelayAudioPlayer.stop()
                    FrameLayout(context).apply {
                        val view = VideoView(context)
                        video = view
                        // VideoView measures to the movie aspect ratio within the full-size host.
                        addView(view, FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            Gravity.CENTER,
                        ))
                        view.setOnPreparedListener { mp ->
                            if (video !== view) return@setOnPreparedListener
                            player = mp
                            duration = mp.duration.coerceAtLeast(0)
                            if (position > 0) seek(position)
                            if (playing) view.start()
                        }
                        view.setOnCompletionListener {
                            if (video === view) {
                                playing = false
                                position = duration
                                visible = true
                            }
                        }
                        view.setOnErrorListener { _, _, _ ->
                            if (video === view) {
                                failed = true
                                playing = false
                                visible = true
                            }
                            true
                        }
                        view.setVideoPath(file.absolutePath)
                    }
                },
                onRelease = { holder ->
                    val view = holder.getChildAt(0) as VideoView
                    if (video === view) {
                        player = null
                        video = null
                        drag = null
                    }
                    view.stopPlayback()
                },
                update = {},
            )
        }

        Box(Modifier.fillMaxSize().pointerInput(ready) {
            detectTapGestures(
                onTap = { if (ready) visible = !visible },
                onDoubleTap = {
                    when {
                        it.x < size.width * 0.4f -> skip(false)
                        it.x > size.width * 0.6f -> skip(true)
                        else -> toggle()
                    }
                },
            )
        })
        if (!ready && !failed) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
        AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onDismiss, Modifier.background(Color.Black.copy(.48f), CircleShape)) {
                        Icon(painterResource(R.drawable.close_24px), "Close", tint = Color.White)
                    }
                    if (viewOnce) Text("View once", Modifier.background(Color.Black.copy(.65f), CircleShape)
                        .padding(horizontal = 12.dp, vertical = 6.dp), color = Color.White)
                    Spacer(Modifier.weight(1f))
                    Box {
                        IconButton({ menu = true }, Modifier.background(Color.Black.copy(.48f), CircleShape)) {
                            Icon(painterResource(R.drawable.more_vert_24px), "More options", tint = Color.White)
                        }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text("Purge") }, onClick = { menu = false; onPurge(file) })
                        }
                    }
                }
                if (ready && !failed) {
                    IconButton(::toggle, Modifier.align(Alignment.Center).size(68.dp)
                        .background(Color.Black.copy(.54f), CircleShape)) {
                        val icon = when {
                            ended -> R.drawable.restart_alt_24px
                            playing -> R.drawable.pause_24px_filled
                            else -> R.drawable.play_arrow_24px
                        }
                        Icon(painterResource(icon), if (ended) "Replay" else if (playing) "Pause" else "Play",
                            Modifier.size(36.dp), tint = Color.White)
                    }
                    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.84f))))
                        .padding(start = 16.dp, end = 16.dp, top = 32.dp, bottom = 8.dp)) {
                        Text(formatDurationMs(drag ?: position) + " / " + formatDurationMs(duration),
                            Modifier.padding(horizontal = 6.dp), color = Color.White,
                            fontFamily = OrbMonoFontFamily, fontSize = 13.sp)
                        val slider = rememberSliderState(
                            value = position.toFloat(),
                            trackRange = 0f..duration.coerceAtLeast(1).toFloat(),
                        )
                        SideEffect { if (drag == null) slider.value = position.toFloat() }
                        Slider(
                            state = slider,
                            onValueChange = { slider.value = it; drag = it.toInt() },
                            onValueChangeFinished = { drag?.let(::seek); drag = null },
                            enabled = duration > 0,
                            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Seek video" },
                            thumb = { Box(Modifier.size(14.dp).background(Color.White, CircleShape)) },
                            track = { state ->
                                Box(Modifier.fillMaxWidth().height(4.dp).background(Color.White.copy(.34f), CircleShape)) {
                                    Box(Modifier.fillMaxHeight().fillMaxWidth(state.value / duration.coerceAtLeast(1))
                                        .background(Color.White, CircleShape))
                                }
                            },
                        )
                    }
                }
                if (failed) Column(Modifier.align(Alignment.BottomCenter).padding(16.dp)
                    .background(Color.Black.copy(.78f), RoundedCornerShape(12.dp)).padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(when {
                        checking -> "Checking for the original video…"
                        poster -> "Only a still preview is available."
                        else -> "Android couldn’t decode this video."
                    }, color = Color.White)
                    Row {
                        if (poster && RelayArchiveRetry.eligible(message)) {
                            TextButton(onClick = { attempt++ }, enabled = !checking) { Text("Retry") }
                        }
                        if (message.channel == RelayChannel.WHATSAPP) {
                            TextButton(onClick = { openWhatsAppChat(context, message.contactId) }) {
                                Text("Open WhatsApp")
                            }
                        }
                    }
                }
            }
        }
        feedback?.let {
            Text(it, Modifier.align(if (it.startsWith("+")) Alignment.CenterEnd else Alignment.CenterStart)
                .padding(24.dp).background(Color.Black.copy(.6f), CircleShape).padding(14.dp), color = Color.White)
        }
    }
}
