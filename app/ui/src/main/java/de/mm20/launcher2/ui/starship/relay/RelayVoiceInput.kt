package de.mm20.launcher2.ui.starship.relay

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import kotlin.math.sqrt
import kotlinx.coroutines.*

@Composable
internal fun VoiceMicrophone(palette: RelayPalette, open: () -> Unit) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) open() else Toast.makeText(context, "Microphone permission required", Toast.LENGTH_SHORT).show()
    }
    Canvas(Modifier.size(36.dp).semantics { contentDescription = "Record voice note" }
        .clickable(role = Role.Button) {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) open()
            else permission.launch(Manifest.permission.RECORD_AUDIO)
        }.padding(8.dp)) {
        val ink = palette.fgMuted
        val stroke = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round)
        val u = size.width / 20
        drawRoundRect(ink, Offset(7*u, u), Size(6*u, 11*u), CornerRadius(3*u), style = stroke)
        drawArc(ink, 0f, 180f, false, Offset(4*u, 3*u), Size(12*u, 12*u), style = stroke)
        drawLine(ink, Offset(10*u, 15*u), Offset(10*u, 19*u), stroke.width, StrokeCap.Round)
    }
}

internal fun voiceLevel(peak: Int) = sqrt(((peak - 100f) / 16000f).coerceIn(0f, 1f))

@Composable
@Suppress("DEPRECATION")
internal fun RowScope.VoiceInput(target: RelayIdentity, palette: RelayPalette, close: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var file by remember { mutableStateOf<File?>(null) }
    var started by remember { mutableLongStateOf(0L) }
    var elapsed by remember { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    val levels = remember { mutableStateListOf<Float>() }
    val playing by RelayAudioPlayer.playingPath.collectAsState()

    fun fail() {
        Toast.makeText(context, "Could not record voice note", Toast.LENGTH_SHORT).show()
        close()
    }
    fun stop() {
        val active = recorder ?: return
        recorder = null
        elapsed = SystemClock.elapsedRealtime() - started
        val saved = runCatching { active.stop() }.isSuccess
        active.release()
        if (!saved || (file?.length() ?: 0L) == 0L) fail()
    }
    BackHandler { if (!busy) close() }
    DisposableEffect(lifecycle, target.id) {
        RelayAudioPlayer.stop()
        runCatching {
            val output = File.createTempFile("voice_", ".ogg", context.cacheDir)
            file = output
            val mic = MediaRecorder()
            recorder = mic
            mic.setAudioSource(MediaRecorder.AudioSource.MIC)
            mic.setOutputFormat(MediaRecorder.OutputFormat.OGG)
            mic.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            mic.setAudioChannels(1)
            mic.setAudioSamplingRate(48000)
            mic.setAudioEncodingBitRate(32000)
            mic.setOutputFile(output)
            mic.prepare()
            mic.start()
            started = SystemClock.elapsedRealtime()
        }.onFailure { fail() }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                stop()
                RelayAudioPlayer.stop()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            recorder?.release()
            recorder = null
            RelayAudioPlayer.stop()
            file?.delete()
        }
    }
    LaunchedEffect(recorder) {
        val active = recorder ?: return@LaunchedEffect
        while (recorder === active) {
            elapsed = SystemClock.elapsedRealtime() - started
            if (elapsed >= 600_000L) {
                stop()
                break
            }
            val peak = try { active.maxAmplitude } catch (_: IllegalStateException) { fail(); break }
            if (levels.size >= 192) levels.removeAt(0)
            levels.add(voiceLevel(peak))
            delay(40)
        }
    }
    val clip = file ?: return
    val live = recorder != null
    if (live) {
        Box(Modifier.padding(horizontal = 10.dp).size(8.dp).background(palette.red, CircleShape))
    } else {
        Text(if (playing == clip.absolutePath) "Pause" else "Play", color = palette.fgStrong,
            fontSize = 13.sp, modifier = Modifier.clickable(enabled = !busy) {
                RelayAudioPlayer.toggle(clip.absolutePath)
            }.padding(8.dp))
    }
    Canvas(Modifier.weight(1f).height(24.dp)) {
        val count = (size.width / 4.dp.toPx()).toInt().coerceIn(1, 192)
        val step = size.width / count
        repeat(count) { i ->
            val level = levels.getOrNull(levels.size - count + i) ?: 0f
            val half = 1.dp.toPx() + level * 9.dp.toPx()
            val x = (i + .5f) * step
            drawLine(if (level == 0f) palette.fgSubtle else palette.fgStrong,
                Offset(x, center.y - half), Offset(x, center.y + half), 1.8.dp.toPx(), StrokeCap.Round)
        }
    }
    Text("%d:%02d".format(elapsed / 60000, elapsed / 1000 % 60), color = palette.fgMuted,
        fontSize = 12.sp, modifier = Modifier.padding(start = 6.dp))
    Text("×", color = palette.fgMuted, fontSize = 20.sp,
        modifier = Modifier.semantics { contentDescription = "Discard voice note" }
            .clickable(enabled = !busy, onClick = close).padding(horizontal = 10.dp, vertical = 4.dp))
    if (live) {
        Box(Modifier.size(32.dp).background(palette.red, CircleShape)
            .semantics { contentDescription = "Stop recording" }.clickable { stop() }, contentAlignment = Alignment.Center) {
            Box(Modifier.size(11.dp).background(palette.bg, RoundedCornerShape(2.dp)))
        }
    } else {
        Text(if (busy) "…" else "Send", color = palette.blue, fontSize = 14.sp,
            modifier = Modifier.clickable(enabled = !busy) {
                busy = true
                RelayAudioPlayer.stop()
                scope.launch {
                    val (sent, error) = withContext(Dispatchers.IO) {
                        runCatching {
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", clip)
                            RelayBridgeClient.sendAttachmentBlocking(context, target.contactId, target, uri,
                                voiceSeconds = ((elapsed + 999) / 1000).toInt().coerceIn(1, 600))
                        }.getOrElse { false to it.message }
                    }
                    busy = false
                    if (sent) close() else Toast.makeText(context, error ?: "Voice note failed", Toast.LENGTH_LONG).show()
                }
            }.padding(6.dp))
    }
}
