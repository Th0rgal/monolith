package de.mm20.launcher2.ui.starship

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.provider.AlarmClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.mm20.launcher2.ui.theme.LauncherTheme
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

private data class PaperClockPalette(
    val bg: Color,
    val surface: Color,
    val border: Color,
    val fgStrong: Color,
    val fgMuted: Color,
    val accent: Color,
    val ctaBg: Color,
    val ctaFg: Color,
)

// Exact thomas.md editorial Warm Paper (Light) & Warm Charcoal (Dark) palette
private val WarmPaperLight = PaperClockPalette(
    bg = Color(0xFFFBFAF6),      // rgb(251, 250, 246)
    surface = Color(0xFFF2EFE7), // warm paper card
    border = Color(0xFFE2DDD2),  // subtle stone hairline
    fgStrong = Color(0xFF1C1917),
    fgMuted = Color(0xFF6B655B),
    accent = Color(0xFF5B5748),  // hsl(45, 12%, 32%)
    ctaBg = Color(0xFF1C1917),
    ctaFg = Color(0xFFFBFAF6),
)

private val WarmCharcoalDark = PaperClockPalette(
    bg = Color(0xFF131110),      // rgb(19, 17, 16)
    surface = Color(0xFF1C1A18), // warm charcoal card
    border = Color(0xFF2B2724),  // warm stone hairline
    fgStrong = Color(0xFFF4F2EC),
    fgMuted = Color(0xFF9B958B),
    accent = Color(0xFFC4BFA8),  // hsl(45, 12%, 74%)
    ctaBg = Color(0xFFF4F2EC),
    ctaFg = Color(0xFF131110),
)

private data class WorldCity(val name: String, val zoneId: String)

private val THOMAS_WORLD_CITIES = listOf(
    WorldCity("Lisbon", "Europe/Lisbon"),
    WorldCity("Paris", "Europe/Paris"),
    WorldCity("San Francisco", "America/Los_Angeles"),
)

class MonolithClockActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        setContent {
            val useDark = (applicationContext.resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            SideEffect {
                enableEdgeToEdge(
                    statusBarStyle = if (useDark) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
                    navigationBarStyle = if (useDark) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
                )
            }
            LauncherTheme(darkThemeOverride = useDark) {
                MonolithClockScreen(
                    palette = if (useDark) WarmCharcoalDark else WarmPaperLight,
                )
            }
        }
    }
}

@Composable
private fun MonolithClockScreen(palette: PaperClockPalette) {
    val context = LocalContext.current
    var tab by remember { mutableIntStateOf(0) } // 0=World, 1=Timer, 2=Stopwatch

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    // Timer state
    var timerTotalSec by remember { mutableIntStateOf(5 * 60) }
    var timerRemainingSec by remember { mutableIntStateOf(5 * 60) }
    var timerRunning by remember { mutableStateOf(false) }
    LaunchedEffect(timerRunning) {
        while (timerRunning && timerRemainingSec > 0) {
            delay(1_000L)
            timerRemainingSec = (timerRemainingSec - 1).coerceAtLeast(0)
            if (timerRemainingSec == 0) timerRunning = false
        }
    }

    // Stopwatch state
    var swRunning by remember { mutableStateOf(false) }
    var swElapsedMs by remember { mutableLongStateOf(0L) }
    val laps = remember { mutableStateListOf<Long>() }
    LaunchedEffect(swRunning) {
        var last = System.currentTimeMillis()
        while (swRunning) {
            delay(33L)
            val cur = System.currentTimeMillis()
            swElapsedMs += (cur - last)
            last = cur
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 22.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // Header + System Alarms shortcut
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Clock",
                style = MaterialTheme.typography.displaySmall,
                color = palette.fgStrong,
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(palette.surface)
                    .border(1.dp, palette.border, RoundedCornerShape(999.dp))
                    .clickable {
                        try {
                            context.startActivity(
                                Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            )
                        } catch (_: Throwable) {
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "Alarms",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = palette.fgStrong,
                )
            }
        }

        // Calm segmented tabs
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf("World", "Timer", "Stopwatch").forEachIndexed { idx, label ->
                val active = tab == idx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) palette.bg else Color.Transparent)
                        .then(
                            if (active) Modifier.border(1.dp, palette.border, RoundedCornerShape(10.dp))
                            else Modifier
                        )
                        .clickable { tab = idx }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) palette.fgStrong else palette.fgMuted,
                    )
                }
            }
        }

        when (tab) {
            0 -> {
                val timeStr = remember(nowMs) {
                    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(nowMs))
                }
                val secStr = remember(nowMs) {
                    SimpleDateFormat(":ss", Locale.getDefault()).format(Date(nowMs))
                }
                val dateStr = remember(nowMs) {
                    SimpleDateFormat("EEEE, MMMM d", Locale.getDefault())
                        .format(Date(nowMs))
                        .uppercase(Locale.getDefault())
                }
                val localZone = remember { ZoneId.systemDefault() }
                val localNow = remember(nowMs) { ZonedDateTime.now(localZone) }
                val cityFmt = remember { DateTimeFormatter.ofPattern("HH:mm") }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = dateStr,
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 1.sp,
                        color = palette.fgMuted,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = timeStr,
                            style = MaterialTheme.typography.displayLarge.copy(fontSize = 68.sp),
                            color = palette.fgStrong,
                        )
                        Text(
                            text = secStr,
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum",
                            ),
                            color = palette.fgMuted,
                            modifier = Modifier.padding(bottom = 12.dp, start = 2.dp),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    THOMAS_WORLD_CITIES.forEach { city ->
                        val zdt = remember(nowMs, city.zoneId) {
                            ZonedDateTime.now(ZoneId.of(city.zoneId))
                        }
                        val diffHrs = (zdt.offset.totalSeconds - localNow.offset.totalSeconds) / 3600
                        val offsetLabel = when {
                            diffHrs == 0 -> "Local"
                            diffHrs > 0 -> "+${diffHrs}h"
                            else -> "${diffHrs}h"
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(palette.surface)
                                .border(1.dp, palette.border, RoundedCornerShape(16.dp))
                                .padding(horizontal = 18.dp, vertical = 16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Text(
                                    text = city.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.fgStrong,
                                )
                                Text(
                                    text = offsetLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.fgMuted,
                                )
                            }
                            Text(
                                text = zdt.format(cityFmt),
                                style = MaterialTheme.typography.headlineMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = palette.fgStrong,
                            )
                        }
                    }
                }
            }

            1 -> {
                val mins = timerRemainingSec / 60
                val secs = timerRemainingSec % 60
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = String.format(Locale.US, "%02d:%02d", mins, secs),
                        style = MaterialTheme.typography.displayLarge.copy(
                            fontSize = 64.sp,
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                        color = palette.fgStrong,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(1, 5, 10, 25).forEach { m ->
                            val selected = !timerRunning && timerTotalSec == m * 60
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) palette.ctaBg else palette.surface)
                                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                                    .clickable {
                                        timerRunning = false
                                        timerTotalSec = m * 60
                                        timerRemainingSec = m * 60
                                    }
                                    .padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "${m}m",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = if (selected) palette.ctaFg else palette.fgStrong,
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.ctaBg)
                                .clickable { timerRunning = !timerRunning },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (timerRunning) "Pause" else "Start",
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.ctaFg,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.surface)
                                .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                                .clickable {
                                    timerRunning = false
                                    timerRemainingSec = timerTotalSec
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Reset",
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.fgStrong,
                            )
                        }
                    }
                }
            }

            2 -> {
                val mins = (swElapsedMs / 60_000L).toInt()
                val secs = ((swElapsedMs / 1_000L) % 60L).toInt()
                val cs = ((swElapsedMs % 1_000L) / 10L).toInt()
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = String.format(Locale.US, "%02d:%02d.%02d", mins, secs, cs),
                        style = MaterialTheme.typography.displayLarge.copy(
                            fontSize = 56.sp,
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                        color = palette.fgStrong,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.ctaBg)
                                .clickable { swRunning = !swRunning },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (swRunning) "Pause" else "Start",
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.ctaFg,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.surface)
                                .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                                .clickable {
                                    if (swRunning) {
                                        laps.add(0, swElapsedMs)
                                    } else {
                                        swElapsedMs = 0L
                                        laps.clear()
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (swRunning) "Lap" else "Reset",
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.fgStrong,
                            )
                        }
                    }
                    if (laps.isNotEmpty()) {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            itemsIndexed(laps) { idx, ms ->
                                val lm = (ms / 60_000L).toInt()
                                val ls = ((ms / 1_000L) % 60L).toInt()
                                val lc = ((ms % 1_000L) / 10L).toInt()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(palette.surface)
                                        .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "Lap ${laps.size - idx}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.fgMuted,
                                    )
                                    Text(
                                        text = String.format(Locale.US, "%02d:%02d.%02d", lm, ls, lc),
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = palette.fgStrong,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
