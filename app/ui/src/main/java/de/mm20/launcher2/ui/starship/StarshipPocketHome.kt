package de.mm20.launcher2.ui.starship

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.os.BatteryManager
import android.provider.CalendarContract
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import de.mm20.launcher2.notifications.Notification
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
    notifications: List<Notification> = emptyList(),
    onOpenNotifications: () -> Unit = {},
) {
    val context = LocalContext.current
    val isDark = LocalDarkTheme.current
    val media by StarshipLiveState.media.collectAsState()

    val scribeIcon = remember(context, isDark) { loadAppIconBitmap(context, "com.th0rgal.orbvoice") }
    val cameraIcon = remember(context, isDark) { loadAppIconBitmap(context, "com.motorola.camera5") }
    val assistantIcon = remember(context, isDark) { loadAppIconBitmap(context, context.packageName) }

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var batteryPct by remember { mutableIntStateOf(readBatteryPct(context)) }
    var isCharging by remember { mutableStateOf(readIsCharging(context)) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            batteryPct = readBatteryPct(context)
            isCharging = readIsCharging(context)
            delay(15_000L)
        }
    }

    val timeText = remember(nowMs) { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(nowMs)) }
    val dateText = remember(nowMs) {
        SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date(nowMs)).uppercase(Locale.getDefault())
    }
    val clockColor = if (isDark) Color(0xFFF4F4F5) else Color(0xFF111318)
    val subColor = if (isDark) Color(0xFFD4D4D8) else Color(0xFF2B2F38)
    val green = if (isDark) Color(0xFF199E70) else Color(0xFF10855B)
    val amber = if (isDark) Color(0xFFE5A04B) else Color(0xFFC27803)
    val blue = if (isDark) Color(0xFF86AEE4) else Color(0xFF2D6FD1)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isLandscape = maxWidth > maxHeight

        if (isLandscape) {
            // Two-column horizontal / tent-mode layout:
            // Left: Big centered Michelangelus clock & date. Right: Live media + floating icon dock.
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
                        style = MaterialTheme.typography.labelMedium,
                        letterSpacing = 1.2.sp,
                        color = subColor,
                    )
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.displayLarge.copy(
                            fontSize = 76.sp,
                            lineHeight = 80.sp,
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
                    Spacer(Modifier.size(10.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BatteryRingGauge(
                            batteryPct = batteryPct,
                            isCharging = isCharging,
                            ringColor = when {
                                isCharging -> blue
                                batteryPct <= 20 -> amber
                                else -> green
                            },
                            textColor = clockColor,
                        )
                        NotificationTrayTrigger(
                            notifications = notifications,
                            textColor = clockColor,
                            onClick = onOpenNotifications,
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(0.5f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    media?.let { m -> CoverMediaCard(m = m, dotColor = blue, context = context) }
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
            // Top-center: Big centered Michelangelus clock + date.
            // Lower-center (above twin cameras): Borderless floating real-icon dock (Scribe · Camera · Paloma).
            // Bottom-left (left of twin cameras): Minimal Battery ring + Motorola-style Notifications trigger.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(horizontal = 20.dp),
            ) {
                // Upper-center: Date + Big Michelangelus Clock
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = dateText,
                        style = MaterialTheme.typography.labelMedium,
                        letterSpacing = 1.2.sp,
                        color = subColor,
                    )
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.displayLarge.copy(
                            fontSize = 94.sp,
                            lineHeight = 98.sp,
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

                // Lower-center (cleanly above the bottom-right twin cameras):
                // Optional live media card + borderless floating app icon dock.
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 172.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    media?.let { m -> CoverMediaCard(m = m, dotColor = blue, context = context) }
                    CoverRealIconDock(
                        scribeIcon = scribeIcon,
                        cameraIcon = cameraIcon,
                        assistantIcon = assistantIcon,
                        context = context,
                    )
                }

                // Bottom-left (left of the twin cameras, camera-safe zone):
                // Minimal hairline battery ring + Motorola-style notifications pill.
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(bottom = 26.dp, end = (cameraSafeEndPadding - 20.dp).coerceAtLeast(180.dp)),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BatteryRingGauge(
                        batteryPct = batteryPct,
                        isCharging = isCharging,
                        ringColor = when {
                            isCharging -> blue
                            batteryPct <= 20 -> amber
                            else -> green
                        },
                        textColor = clockColor,
                    )
                    NotificationTrayTrigger(
                        notifications = notifications,
                        textColor = clockColor,
                        onClick = onOpenNotifications,
                    )
                }
            }
        }
    }
}

@Composable
private fun BatteryRingGauge(
    batteryPct: Int,
    isCharging: Boolean,
    ringColor: Color,
    textColor: Color,
) {
    val sweep = (batteryPct.coerceIn(0, 100) / 100f) * 360f
    Box(
        modifier = Modifier.size(34.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 2.4.dp.toPx()
            drawArc(
                color = textColor.copy(alpha = 0.16f),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = strokePx),
            )
            drawArc(
                color = ringColor,
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
        }
        Text(
            text = if (isCharging) "⚡$batteryPct" else "$batteryPct",
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = if (isCharging) 9.sp else 10.sp,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum",
            ),
            color = textColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun NotificationTrayTrigger(
    notifications: List<Notification>,
    textColor: Color,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val distinctPkgs = remember(notifications) {
        notifications.map { it.packageName }.distinct().take(3)
    }
    val icons = remember(distinctPkgs) {
        distinctPkgs.mapNotNull { pkg -> loadAppIconBitmap(context, pkg) }
    }
    val count = notifications.size

    if (count == 0) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(textColor.copy(alpha = 0.08f))
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(16.dp)) {
                val stroke = 1.6.dp.toPx()
                val tint = textColor.copy(alpha = 0.7f)
                // Minimal bell silhouette: dome + base line + clapper dot
                drawArc(
                    color = tint,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.2f, size.height * 0.14f),
                    size = androidx.compose.ui.geometry.Size(size.width * 0.6f, size.height * 0.62f),
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
                drawLine(
                    color = tint,
                    start = androidx.compose.ui.geometry.Offset(size.width * 0.16f, size.height * 0.72f),
                    end = androidx.compose.ui.geometry.Offset(size.width * 0.84f, size.height * 0.72f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
                drawCircle(
                    color = tint,
                    radius = 1.3.dp.toPx(),
                    center = androidx.compose.ui.geometry.Offset(size.width * 0.5f, size.height * 0.88f),
                )
            }
        }
    } else {
        LauncherCard(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .clickable(onClick = onClick),
            backgroundOpacity = 0.36f,
            shape = RoundedCornerShape(999.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                icons.forEach { bmp ->
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        modifier = Modifier
                            .size(18.dp)
                            .clip(RoundedCornerShape(5.dp)),
                    )
                }
                if (count > icons.size || icons.isEmpty()) {
                    Text(
                        text = if (icons.isEmpty()) "$count" else "+${count - icons.size}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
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
    Row(
        horizontalArrangement = Arrangement.spacedBy(20.dp),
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

@Composable
private fun CoverIconButton(
    icon: ImageBitmap?,
    fallbackLabel: String,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(52.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Image(
                bitmap = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(52.dp),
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

private fun readIsCharging(context: Context): Boolean {
    return try {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    } catch (_: Throwable) {
        false
    }
}
