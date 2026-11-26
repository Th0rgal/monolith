package de.mm20.launcher2.ui.starship

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.BatteryManager
import android.provider.CalendarContract
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import de.mm20.launcher2.ui.component.LauncherCard
import de.mm20.launcher2.ui.locals.LocalDarkTheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Elevated Razr 60 Ultra Back/Cover Screen ("Pocket Mode") home experience:
 * - Raw, unfiltered bottom crop of the active Light/Dark wallpaper.
 * - Large Michelangelus display clock + crisp date & battery pill.
 * - Real app icons for Scribe, Camera, and Paloma Assistant in a compact
 *   bottom-left frosted dock (avoiding the bottom-right twin camera rings).
 * - Swipe right (page 1 in MonolithCoverActivity) reveals the full app list.
 */
@Composable
fun StarshipPocketHome(
    cameraSafeEndPadding: Dp,
    onOpenSearch: () -> Unit,
) {
    val context = LocalContext.current
    val isDark = LocalDarkTheme.current
    val media by StarshipLiveState.media.collectAsState()

    val wallpaperBmp = remember(isDark) {
        val name = if (isDark) "omarchnix-dark.jpg" else "omarchnix-light.jpg"
        val file = File("/sdcard/Pictures/OmarchnixWallpapers/$name")
        if (file.exists()) {
            try {
                BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
            } catch (_: Throwable) {
                null
            }
        } else null
    }

    val scribeIcon = remember(context, isDark) { loadAppIconBitmap(context, "com.th0rgal.orbvoice") }
    val cameraIcon = remember(context, isDark) { loadAppIconBitmap(context, "com.motorola.camera5") }
    val assistantIcon = remember(context, isDark) { loadAppIconBitmap(context, context.packageName) }

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var batteryPct by remember { mutableIntStateOf(readBatteryPct(context)) }
    var nextEvent by remember { mutableStateOf<Triple<Long, String, String>?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            batteryPct = readBatteryPct(context)
            nextEvent = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                queryNextCoverEvent(context)
            }
            delay(30_000L)
        }
    }

    val timeText = remember(nowMs) { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(nowMs)) }
    val dateText = remember(nowMs) {
        SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date(nowMs)).uppercase(Locale.getDefault())
    }
    val clockColor = if (isDark) Color(0xFFF4F4F5) else Color(0xFF111318)
    val subColor = if (isDark) Color(0xFFD4D4D8) else Color(0xFF2B2F38)
    val green = if (isDark) Color(0xFF199E70) else Color(0xFF10855B)
    val blue = if (isDark) Color(0xFF86AEE4) else Color(0xFF2D6FD1)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isLandscape = maxWidth > maxHeight

        // Raw, unfiltered bottom crop of the active main-screen wallpaper
        if (wallpaperBmp != null) {
            Image(
                bitmap = wallpaperBmp,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.BottomCenter,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
            )
        }

        if (isLandscape) {
            // Two-column horizontal / tent-mode layout:
            // Left: Big Michelangelus clock & date. Right: Live glance + real-icon dock.
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(0.5f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = dateText,
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 1.sp,
                        color = subColor,
                    )
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.displayLarge.copy(
                            fontSize = 68.sp,
                            lineHeight = 72.sp,
                        ),
                        color = clockColor,
                        modifier = Modifier.clickable {
                            context.startActivity(
                                Intent(context, MonolithClockActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            )
                        },
                    )
                    Spacer(Modifier.size(8.dp))
                    BatteryChip(batteryPct = batteryPct, dotColor = green)
                }

                Column(
                    modifier = Modifier
                        .weight(0.5f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (media != null) {
                        media?.let { m -> CoverMediaCard(m = m, dotColor = blue, context = context) }
                    } else {
                        nextEvent?.let { (id, title, timeLabel) ->
                            CoverCalendarGlance(id, title, timeLabel, green, context)
                        }
                    }
                    CoverRealIconDock(
                        scribeIcon = scribeIcon,
                        cameraIcon = cameraIcon,
                        assistantIcon = assistantIcon,
                        context = context,
                    )
                }
            }
        } else {
            // Portrait Razr 60 Ultra cover layout:
            // Top: Big editorial Michelangelus clock + date + battery pill.
            // Middle: Live Media or Next Calendar Event glance card.
            // Bottom-left (camera-safe): Real-icon frosted dock (Scribe · Camera · Paloma).
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = dateText,
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 1.sp,
                            color = subColor,
                        )
                        BatteryChip(batteryPct = batteryPct, dotColor = green)
                    }
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.displayLarge.copy(
                            fontSize = 78.sp,
                            lineHeight = 82.sp,
                        ),
                        color = clockColor,
                        modifier = Modifier.clickable {
                            context.startActivity(
                                Intent(context, MonolithClockActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            )
                        },
                    )
                }

                if (media != null) {
                    media?.let { m -> CoverMediaCard(m = m, dotColor = blue, context = context) }
                } else {
                    nextEvent?.let { (id, title, timeLabel) ->
                        CoverCalendarGlance(id, title, timeLabel, green, context)
                    }
                }

                // Bottom-left camera-safe zone: 3 real app icons + swipe-right hint
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = (cameraSafeEndPadding - 20.dp).coerceAtLeast(180.dp)),
                ) {
                    CoverRealIconDock(
                        scribeIcon = scribeIcon,
                        cameraIcon = cameraIcon,
                        assistantIcon = assistantIcon,
                        context = context,
                    )
                }
            }
        }
    }
}

@Composable
private fun BatteryChip(batteryPct: Int, dotColor: Color) {
    LauncherCard(
        backgroundOpacity = 0.44f,
        shape = RoundedCornerShape(999.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = "$batteryPct%",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun CoverMediaCard(
    m: StarshipMedia,
    dotColor: Color,
    context: Context,
) {
    LauncherCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable { launchPkg(context, "com.spotify.music") },
        backgroundOpacity = 0.48f,
        shape = RoundedCornerShape(18.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = m.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (m.artist.isNotEmpty()) {
                    Text(
                        text = m.artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                text = "⏸",
                fontSize = 16.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.clickable { m.controller?.transportControls?.pause() },
            )
        }
    }
}

@Composable
private fun CoverRealIconDock(
    scribeIcon: ImageBitmap?,
    cameraIcon: ImageBitmap?,
    assistantIcon: ImageBitmap?,
    context: Context,
) {
    LauncherCard(
        backgroundOpacity = 0.38f,
        shape = RoundedCornerShape(24.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverIconButton(
                icon = scribeIcon,
                fallbackLabel = "S",
                contentDescription = "Scribe",
            ) {
                launchPkg(context, "com.th0rgal.orbvoice")
            }
            CoverIconButton(
                icon = cameraIcon,
                fallbackLabel = "C",
                contentDescription = "Camera",
            ) {
                launchPkg(context, "com.motorola.camera5")
            }
            CoverIconButton(
                icon = assistantIcon,
                fallbackLabel = "P",
                contentDescription = "Paloma",
            ) {
                context.startForegroundService(
                    Intent(context, StarshipShellService::class.java).apply {
                        action = StarshipShellService.ACTION_VOICE_AGENT
                    }
                )
            }
        }
    }
}

@Composable
private fun CoverIconButton(
    icon: ImageBitmap?,
    fallbackLabel: String,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(50.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Image(
                bitmap = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(50.dp),
            )
        } else {
            Text(
                text = fallbackLabel,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun CoverCalendarGlance(
    eventId: Long,
    title: String,
    timeLabel: String,
    dotColor: Color,
    context: Context,
) {
    LauncherCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable {
                try {
                    val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, uri).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                } catch (_: Throwable) {
                }
            },
        backgroundOpacity = 0.46f,
        shape = RoundedCornerShape(18.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun queryNextCoverEvent(context: Context): Triple<Long, String, String>? {
    return try {
        val now = System.currentTimeMillis()
        val end = now + 7L * 24L * 60L * 60L * 1000L
        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, now)
        ContentUris.appendId(builder, end)
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.ALL_DAY,
        )
        context.contentResolver.query(
            builder.build(),
            projection,
            "${CalendarContract.Instances.VISIBLE} = 1",
            null,
            "${CalendarContract.Instances.BEGIN} ASC",
        )?.use { c ->
            if (c.moveToFirst()) {
                val id = c.getLong(0)
                val title = c.getString(1)?.takeIf { it.isNotBlank() } ?: return null
                val begin = c.getLong(2)
                val allDay = c.getInt(3) != 0
                val fmt = if (allDay) {
                    SimpleDateFormat("EEE · All day", Locale.getDefault())
                } else {
                    SimpleDateFormat("EEE · HH:mm", Locale.getDefault())
                }
                Triple(id, title, fmt.format(Date(begin)))
            } else null
        }
    } catch (_: Throwable) {
        null
    }
}

private fun loadAppIconBitmap(context: Context, pkg: String): ImageBitmap? {
    return try {
        context.packageManager.getApplicationIcon(pkg).toBitmap(144, 144).asImageBitmap()
    } catch (_: Throwable) {
        null
    }
}

private fun launchPkg(context: Context, pkg: String) {
    val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}

private fun readBatteryPct(context: Context): Int {
    val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
}
