package de.mm20.launcher2.ui.starship

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs
import kotlin.math.sin

/**
 * Public Dynamic Island API exposed by Monolith's [StarshipShellService].
 *
 * External apps (e.g. Scribe, Fuji Bridge, SideSystem) can publish live activities in two ways:
 * 1. Explicit Broadcast:
 *    - [ACTION_UPDATE] with the `monolith.island.*` extras below (supports live waveform/timer updates
 *      without hitting Android's NotificationManager rate limiter; auto-expires after [EXTRA_TTL_MS]).
 *    - [ACTION_DISMISS] with [EXTRA_ID] to clear immediately.
 * 2. Ongoing Notification extras:
 *    - Attach the same `monolith.island.*` extras (with `monolith.island.active = true`) to a
 *      foreground-service notification; lifecycle is automatically tied to the notification.
 */
object MonolithIslandContract {
    const val ACTION_UPDATE = "de.mm20.launcher2.action.ISLAND_UPDATE"
    const val ACTION_DISMISS = "de.mm20.launcher2.action.ISLAND_DISMISS"

    const val EXTRA_ACTIVE = "monolith.island.active"
    const val EXTRA_ID = "monolith.island.id"
    const val EXTRA_PACKAGE = "monolith.island.package"
    const val EXTRA_STYLE = "monolith.island.style" // "status" | "recording" | "progress"
    const val EXTRA_TITLE = "monolith.island.title"
    const val EXTRA_SUBTITLE = "monolith.island.subtitle"
    const val EXTRA_ACCENT_COLOR = "monolith.island.accent_color"
    const val EXTRA_SHOW_WAVEFORM = "monolith.island.show_waveform"
    const val EXTRA_WAVEFORM_LEVEL = "monolith.island.waveform_level"
    const val EXTRA_PROGRESS = "monolith.island.progress"
    const val EXTRA_DETAIL_TITLE = "monolith.island.detail_title"
    const val EXTRA_DETAIL_TEXT = "monolith.island.detail_text"
    const val EXTRA_PRIMARY_ACTION_LABEL = "monolith.island.primary_action_label"
    const val EXTRA_STOP_ACTION_LABEL = "monolith.island.stop_action_label"
    const val EXTRA_CONTENT_INTENT = "monolith.island.content_intent"
    const val EXTRA_STOP_INTENT = "monolith.island.stop_intent"
    const val EXTRA_PRIORITY = "monolith.island.priority"
    const val EXTRA_TTL_MS = "monolith.island.ttl_ms"
    const val EXTRA_COVER_LABEL = "monolith.island.cover_label"

    const val STYLE_STATUS = "status"
    const val STYLE_RECORDING = "recording"
    const val STYLE_PROGRESS = "progress"

    const val DEFAULT_TTL_MS = 15_000L
}

data class MonolithIslandItem(
    val id: String,
    val packageName: String,
    val style: String,
    val title: String,
    val subtitle: String,
    val accentColorArgb: Int,
    val showWaveform: Boolean,
    val waveformLevel: Float,
    val progress: Float,
    val detailTitle: String,
    val detailText: String,
    val primaryActionLabel: String,
    val stopActionLabel: String,
    val contentIntent: PendingIntent?,
    val stopIntent: PendingIntent?,
    val priority: Int,
    val coverLabel: String,
    val expiresAtMs: Long,
)

object MonolithIslandRegistry {
    private val _broadcastItems = MutableStateFlow<Map<String, MonolithIslandItem>>(emptyMap())
    val broadcastItems = _broadcastItems.asStateFlow()

    fun handleBroadcast(intent: Intent) {
        when (intent.action) {
            MonolithIslandContract.ACTION_DISMISS -> {
                val id = intent.getStringExtra(MonolithIslandContract.EXTRA_ID)
                    ?: intent.getStringExtra(MonolithIslandContract.EXTRA_PACKAGE)
                    ?: return
                dismiss(id)
            }
            MonolithIslandContract.ACTION_UPDATE -> {
                val extras = intent.extras ?: return
                val active = extras.getBoolean(MonolithIslandContract.EXTRA_ACTIVE, true)
                val pkg = extras.getString(MonolithIslandContract.EXTRA_PACKAGE).orEmpty()
                val id = extras.getString(MonolithIslandContract.EXTRA_ID)
                    ?.takeIf { it.isNotBlank() }
                    ?: pkg.takeIf { it.isNotBlank() }
                    ?: return
                if (!active) {
                    dismiss(id)
                    return
                }
                val ttlMs = extras.getLong(
                    MonolithIslandContract.EXTRA_TTL_MS,
                    MonolithIslandContract.DEFAULT_TTL_MS,
                ).coerceIn(2_000L, 120_000L)
                val item = parseBundle(
                    id = id,
                    packageName = pkg,
                    extras = extras,
                    fallbackContentIntent = null,
                    fallbackStopIntent = null,
                    expiresAtMs = System.currentTimeMillis() + ttlMs,
                )
                _broadcastItems.update { cur ->
                    val now = System.currentTimeMillis()
                    cur.filterValues { it.expiresAtMs > now } + (id to item)
                }
            }
        }
    }

    fun dismiss(id: String) {
        _broadcastItems.update { cur -> cur - id }
    }

    fun pruneExpired(nowMs: Long = System.currentTimeMillis()) {
        val current = _broadcastItems.value
        if (current.values.any { it.expiresAtMs <= nowMs }) {
            _broadcastItems.update { cur -> cur.filterValues { it.expiresAtMs > nowMs } }
        }
    }

    fun fromNotification(notif: de.mm20.launcher2.notifications.Notification): MonolithIslandItem? {
        val extras = notif.extras
        if (!extras.getBoolean(MonolithIslandContract.EXTRA_ACTIVE, false)) return null
        val id = extras.getString(MonolithIslandContract.EXTRA_ID)
            ?.takeIf { it.isNotBlank() }
            ?: notif.packageName
        val stopAction = notif.actions.firstOrNull {
            it.title?.toString()?.contains("stop", ignoreCase = true) == true
        }
        return parseBundle(
            id = id,
            packageName = notif.packageName,
            extras = extras,
            fallbackContentIntent = notif.contentIntent,
            fallbackStopIntent = stopAction?.actionIntent,
            expiresAtMs = Long.MAX_VALUE,
        )
    }

    fun resolveTopActivity(
        broadcasts: Map<String, MonolithIslandItem>,
        notifications: List<de.mm20.launcher2.notifications.Notification>,
        nowMs: Long = System.currentTimeMillis(),
    ): MonolithIslandItem? {
        val merged = LinkedHashMap<String, MonolithIslandItem>()
        for (n in notifications) {
            val item = fromNotification(n) ?: continue
            merged[item.id] = item
        }
        for ((id, item) in broadcasts) {
            if (item.expiresAtMs > nowMs) {
                // Live broadcast updates override notification fallback for the same id
                val fallback = merged[id]
                merged[id] = item.copy(
                    contentIntent = item.contentIntent ?: fallback?.contentIntent,
                    stopIntent = item.stopIntent ?: fallback?.stopIntent,
                )
            }
        }
        return merged.values.maxByOrNull { it.priority }
    }

    @Suppress("DEPRECATION")
    private fun getPendingIntentExtra(extras: Bundle, key: String): PendingIntent? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                extras.getParcelable(key, PendingIntent::class.java)
            } else {
                extras.getParcelable(key)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseBundle(
        id: String,
        packageName: String,
        extras: Bundle,
        fallbackContentIntent: PendingIntent?,
        fallbackStopIntent: PendingIntent?,
        expiresAtMs: Long,
    ): MonolithIslandItem {
        val style = extras.getString(MonolithIslandContract.EXTRA_STYLE)
            ?.lowercase()
            ?.takeIf {
                it == MonolithIslandContract.STYLE_RECORDING ||
                    it == MonolithIslandContract.STYLE_PROGRESS ||
                    it == MonolithIslandContract.STYLE_STATUS
            }
            ?: MonolithIslandContract.STYLE_STATUS
        val title = extras.getString(MonolithIslandContract.EXTRA_TITLE).orEmpty().trim().ifEmpty { "LIVE" }
        val subtitle = extras.getString(MonolithIslandContract.EXTRA_SUBTITLE).orEmpty().trim()
        val accentColorArgb = extras.getInt(MonolithIslandContract.EXTRA_ACCENT_COLOR, 0xFF199E70.toInt())
        // Waveform animation is strictly opt-in AND only permitted for "recording" style
        val showWaveform = style == MonolithIslandContract.STYLE_RECORDING &&
            extras.getBoolean(MonolithIslandContract.EXTRA_SHOW_WAVEFORM, false)
        val waveformLevel = extras.getFloat(MonolithIslandContract.EXTRA_WAVEFORM_LEVEL, 0f).coerceIn(0f, 1f)
        val progress = extras.getFloat(MonolithIslandContract.EXTRA_PROGRESS, -1f)
        val detailTitle = extras.getString(MonolithIslandContract.EXTRA_DETAIL_TITLE).orEmpty().ifBlank { title }
        val detailText = extras.getString(MonolithIslandContract.EXTRA_DETAIL_TEXT).orEmpty()
        val primaryLabel = extras.getString(MonolithIslandContract.EXTRA_PRIMARY_ACTION_LABEL).orEmpty().ifBlank { "Open" }
        val stopLabel = extras.getString(MonolithIslandContract.EXTRA_STOP_ACTION_LABEL).orEmpty().ifBlank { "Stop" }
        val contentIntent = getPendingIntentExtra(extras, MonolithIslandContract.EXTRA_CONTENT_INTENT)
            ?: fallbackContentIntent
        val stopIntent = getPendingIntentExtra(extras, MonolithIslandContract.EXTRA_STOP_INTENT)
            ?: fallbackStopIntent
        val priority = extras.getInt(MonolithIslandContract.EXTRA_PRIORITY, 50)
        val coverLabel = extras.getString(MonolithIslandContract.EXTRA_COVER_LABEL)
            ?.takeIf { it.isNotBlank() }
            ?: listOf(title, subtitle).filter { it.isNotBlank() }.joinToString(" · ")

        return MonolithIslandItem(
            id = id,
            packageName = packageName,
            style = style,
            title = title,
            subtitle = subtitle,
            accentColorArgb = accentColorArgb,
            showWaveform = showWaveform,
            waveformLevel = waveformLevel,
            progress = progress,
            detailTitle = detailTitle,
            detailText = detailText,
            primaryActionLabel = primaryLabel,
            stopActionLabel = stopLabel,
            contentIntent = contentIntent,
            stopIntent = stopIntent,
            priority = priority,
            coverLabel = coverLabel,
            expiresAtMs = expiresAtMs,
        )
    }
}

@Composable
internal fun UnifiedDynamicIslandPill(
    item: MonolithIslandItem,
    cutoutWidthDp: Float,
    pillHeightDp: Float,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onOpen: () -> Unit,
    onStop: (() -> Unit)?,
) {
    val accent = Color(item.accentColorArgb)
    val corner = if (expanded) 24.dp else 999.dp
    val borderColor = if (expanded) Color(0xFF2B2B2D) else Color.White.copy(alpha = 0.16f)
    val hasProgress = item.style == MonolithIslandContract.STYLE_PROGRESS && item.progress in 0f..1f

    Box(
        modifier = Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onToggleExpand,
        ),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(corner))
                .background(Color(0xFF000000))
                .border(1.dp, borderColor, RoundedCornerShape(corner))
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMedium,
                    )
                )
                .padding(horizontal = 12.dp, vertical = if (expanded) 10.dp else 0.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!expanded) {
                Row(
                    modifier = Modifier.height(pillHeightDp.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Left wing: accent dot + short status label
                    Row(
                        modifier = Modifier.width(62.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(accent),
                        )
                        Text(
                            text = item.title,
                            color = Color(0xFFF4F4F5),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    // Physical punch-hole camera dead-zone
                    Spacer(modifier = Modifier.width(cutoutWidthDp.dp))

                    // Right wing: live recording equalizer (ONLY when showWaveform == true) + subtitle
                    Row(
                        modifier = Modifier.width(62.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End,
                    ) {
                        if (item.showWaveform) {
                            CompactIslandWaveform(
                                level = item.waveformLevel,
                                color = accent,
                            )
                            if (item.subtitle.isNotEmpty()) {
                                Spacer(modifier = Modifier.width(5.dp))
                            }
                        }
                        if (item.subtitle.isNotEmpty()) {
                            Text(
                                text = item.subtitle,
                                color = Color(0xFFF4F4F5),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }

                if (hasProgress) {
                    Box(
                        modifier = Modifier
                            .padding(bottom = 3.dp)
                            .width((124f + cutoutWidthDp).dp)
                            .height(2.5.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.14f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(item.progress.coerceIn(0f, 1f))
                                .height(2.5.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(accent),
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier.widthIn(min = 264.dp, max = 324.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Spacer(modifier = Modifier.height((pillHeightDp - 10f).coerceAtLeast(16f).dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(accent),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = item.detailTitle.uppercase(),
                            color = Color(0xFF9A9A98),
                            fontSize = 10.sp,
                            letterSpacing = 0.7.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (item.subtitle.isNotEmpty()) {
                            Text(
                                text = item.subtitle,
                                color = Color(0xFFF4F4F5),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    if (item.detailText.isNotEmpty()) {
                        Text(
                            text = item.detailText,
                            color = Color(0xFFF4F4F5),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (hasProgress) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color(0xFF242426)),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(item.progress.coerceIn(0.05f, 1f))
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(accent),
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF141414))
                                .border(1.dp, Color(0xFF242426), RoundedCornerShape(10.dp))
                                .clickable(onClick = onOpen),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = item.primaryActionLabel,
                                color = Color(0xFFF4F4F5),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        if (onStop != null) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF2A1616))
                                    .border(1.dp, Color(0xFFE05D5D).copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                    .clickable(onClick = onStop),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = item.stopActionLabel,
                                    color = Color(0xFFE05D5D),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun UnifiedCoverIslandPill(
    item: MonolithIslandItem,
    onOpen: () -> Unit,
) {
    val accent = Color(item.accentColorArgb)
    Row(
        modifier = Modifier
            .padding(start = 10.dp, bottom = 10.dp)
            .widthIn(min = 120.dp, max = 196.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0xEE000000))
            .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(999.dp))
            .clickable(onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(accent),
        )
        Text(
            text = item.coverLabel,
            color = Color(0xFFFAFAFA),
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
private fun CompactIslandWaveform(
    level: Float,
    color: Color,
) {
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                if (lastNanos != 0L) {
                    val dt = ((now - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    phase += dt * 7.5f
                }
                lastNanos = now
            }
        }
    }
    val energy = level.coerceIn(0.18f, 1f)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(1.5.dp),
    ) {
        val weights = floatArrayOf(0.55f, 0.95f, 1.0f, 0.8f)
        for (i in weights.indices) {
            val wave = 0.45f + 0.55f * abs(sin(phase + i * 1.15f))
            val targetDp = (3.5f + 9.5f * energy * weights[i] * wave).dp
            val h by animateDpAsState(targetValue = targetDp, label = "islandWave$i")
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(h)
                    .clip(RoundedCornerShape(999.dp))
                    .background(color),
            )
        }
    }
}
