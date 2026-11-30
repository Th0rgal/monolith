package de.mm20.launcher2.ui.starship

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.service.notification.StatusBarNotification
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbBodyFontFamily
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbMonoFontFamily
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Ephemeral over-screen frosted-glass priority banner model.
 * Rendered via [StarshipShellService]'s TYPE_APPLICATION_OVERLAY on both Display 0 (main)
 * and Display 1 (Razr cover screen), so Priority local alerts (Relay Favorites, Orb Needs You,
 * Razr AirDrop incoming transfers) appear temporarily over any app even while Android DND is active.
 */
data class StarshipBanner(
    val id: String,
    val badge: String,
    val accentColor: Long,
    val title: String,
    val body: String,
    val actionLabel: String? = null,
    val onTap: () -> Unit,
    val onAction: (() -> Unit)? = null,
    val durationMs: Long = 5_500L,
)

object StarshipBannerBus {
    const val EXTRA_MONOLITH_BANNER = "monolith_banner"
    const val EXTRA_MONOLITH_TIER = "monolith_tier"
    const val EXTRA_MONOLITH_BADGE = "monolith_badge"
    const val EXTRA_MONOLITH_ACCENT = "monolith_accent"

    private const val DEDUP_WINDOW_MS = 8_000L
    private const val STALE_NOTIFICATION_MS = 15_000L
    private const val MAX_QUEUE_SIZE = 4

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue = ArrayDeque<StarshipBanner>()
    private val recentFingerprints = ConcurrentHashMap<String, Long>()
    private var autoDismissJob: Job? = null

    private val _current = MutableStateFlow<StarshipBanner?>(null)
    val current: StateFlow<StarshipBanner?> = _current.asStateFlow()

    fun post(banner: StarshipBanner) {
        val now = System.currentTimeMillis()
        val fp = "${banner.badge}|${banner.title}|${banner.body}"
        val prev = recentFingerprints[fp]
        if (prev != null && now - prev < DEDUP_WINDOW_MS) return
        recentFingerprints[fp] = now
        if (recentFingerprints.size > 64) {
            recentFingerprints.entries.removeIf { now - it.value > DEDUP_WINDOW_MS * 4 }
        }

        scope.launch {
            if (_current.value == null) {
                showNow(banner)
            } else {
                while (queue.size >= MAX_QUEUE_SIZE) queue.removeFirst()
                queue.addLast(banner)
            }
        }
    }

    fun dismissCurrent() {
        scope.launch {
            autoDismissJob?.cancel()
            autoDismissJob = null
            val next = if (queue.isNotEmpty()) queue.removeFirst() else null
            if (next != null) {
                _current.value = null
                delay(180L)
                showNow(next)
            } else {
                _current.value = null
            }
        }
    }

    private fun showNow(banner: StarshipBanner) {
        autoDismissJob?.cancel()
        _current.value = banner
        autoDismissJob = scope.launch {
            delay(banner.durationMs)
            dismissCurrent()
        }
    }

    /**
     * Evaluates system notifications from local custom apps (Orb, Razr AirDrop, Fuji Bridge,
     * or any app setting `monolith_banner = true`) and promotes Priority notifications to the
     * DND-bypassing ephemeral over-screen banner while leaving Quiet tray notifications untouched.
     */
    fun onExternalNotificationPosted(context: Context, sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        // Relay posts directly via RelayNotifications so we never double-trigger on our own package.
        if (pkg == context.packageName) return

        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if (!sbn.isClearable) return

        // Ignore listener-reconnect replay of older notifications sitting in the shade.
        val ageMs = System.currentTimeMillis() - sbn.postTime
        if (ageMs > STALE_NOTIFICATION_MS) return

        val extras = notif.extras ?: return
        val explicitTier = extras.getString(EXTRA_MONOLITH_TIER)?.lowercase()
        if (explicitTier == "quiet") return

        val explicitPopup = extras.getBoolean(EXTRA_MONOLITH_BANNER, false) || explicitTier == "priority"
        val channelId = notif.channelId.orEmpty()

        val isOrb = pkg.startsWith("sh.sandboxed") || pkg.startsWith("md.thomas.orb")
        val isAirDrop = pkg == "com.th0rgal.razrairdrop" ||
            pkg == "md.thomas.airdrop" ||
            pkg == "md.thomas.omdrop" ||
            pkg.contains("airdrop", ignoreCase = true) ||
            pkg.contains("omdrop", ignoreCase = true)
        val isFuji = pkg == "md.thomas.fujibridge"

        val shouldPopup = when {
            explicitPopup -> true
            isOrb -> channelId == "orb_inbox_needs_you" || channelId == "orb_inbox_needs_you_priority"
            isAirDrop -> true
            isFuji -> !extras.getBoolean("fuji_active", false)
            else -> false
        }
        if (!shouldPopup) return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val body = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isBlank() && body.isBlank()) return

        val badge = extras.getString(EXTRA_MONOLITH_BADGE)?.takeIf { it.isNotBlank() } ?: when {
            isOrb -> "ORB"
            isAirDrop -> "AIRDROP"
            isFuji -> "FUJI"
            else -> pkg.substringAfterLast('.').uppercase()
        }
        val accent = if (extras.containsKey(EXTRA_MONOLITH_ACCENT)) {
            extras.getLong(EXTRA_MONOLITH_ACCENT)
        } else {
            when {
                isOrb -> 0xFF86AEE4L
                isAirDrop -> 0xFF6B9498L
                isFuji -> 0xFFC9A04CL
                else -> 0xFFEAE5DCL
            }
        }

        // Prefer a non-RemoteInput quick action (e.g., AirDrop "Accept" / "Open") if available
        val quickAction = notif.actions?.firstOrNull { act ->
            act.actionIntent != null && (act.remoteInputs == null || act.remoteInputs.isEmpty()) &&
                !act.title.isNullOrBlank() &&
                !act.title.toString().contains("dismiss", ignoreCase = true) &&
                !act.title.toString().contains("decline", ignoreCase = true) &&
                !act.title.toString().contains("reject", ignoreCase = true)
        }
        val contentPi: PendingIntent? = notif.contentIntent

        post(
            StarshipBanner(
                id = "${sbn.key}:${sbn.postTime}",
                badge = badge,
                accentColor = accent,
                title = title.ifBlank { badge },
                body = body,
                actionLabel = quickAction?.title?.toString()?.take(14),
                onTap = {
                    runCatching { contentPi?.send() }.onFailure {
                        context.packageManager.getLaunchIntentForPackage(pkg)?.let { intent ->
                            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { context.startActivity(intent) }
                        }
                    }
                    dismissCurrent()
                },
                onAction = quickAction?.actionIntent?.let { actPi ->
                    {
                        runCatching { actPi.send() }
                        dismissCurrent()
                    }
                },
            ),
        )
    }
}

@Composable
fun StarshipBannerCard(
    banner: StarshipBanner?,
    isDark: Boolean,
    compact: Boolean = false,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = banner != null,
        enter = slideInVertically(
            initialOffsetY = { -it },
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        ) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
        modifier = modifier,
    ) {
        val item = banner ?: return@AnimatedVisibility
        val shape = RoundedCornerShape(if (compact) 18.dp else 22.dp)
        val glassBg = if (isDark) Color(0xF0161413) else Color(0xF5FBFAF6)
        val borderColor = if (isDark) {
            Color(0xFFEAE5DC).copy(alpha = 0.22f)
        } else {
            Color(0xFF171614).copy(alpha = 0.14f)
        }
        val fgStrong = if (isDark) Color(0xFFF3F0EA) else Color(0xFF141414)
        val fgMuted = if (isDark) Color(0xFFA8A298) else Color(0xFF5C574D)
        val chipBg = if (isDark) {
            Color(0xFFEAE5DC).copy(alpha = 0.14f)
        } else {
            Color(0xFF171614).copy(alpha = 0.08f)
        }
        val accent = Color(item.accentColor)

        Box(
            modifier = Modifier
                .widthIn(min = if (compact) 236.dp else 300.dp, max = if (compact) 340.dp else 388.dp)
                .clip(shape)
                .background(glassBg)
                .border(0.75.dp, borderColor, shape)
                .pointerInput(item.id) {
                    var totalDy = 0f
                    detectVerticalDragGestures(
                        onDragEnd = {
                            if (totalDy < -28f) onDismiss()
                            totalDy = 0f
                        },
                        onVerticalDrag = { _, dragAmount ->
                            totalDy += dragAmount
                        },
                    )
                }
                .orbPressClickable(pressedScale = 0.97f, onClick = item.onTap)
                .padding(
                    horizontal = if (compact) 12.dp else 15.dp,
                    vertical = if (compact) 10.dp else 12.dp,
                ),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Accent status dot
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(accent),
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = item.badge,
                            fontFamily = OrbMonoFontFamily,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accent,
                            maxLines = 1,
                        )
                        Text(
                            text = item.title,
                            fontFamily = OrbBodyFontFamily,
                            fontSize = if (compact) 12.5.sp else 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = fgStrong,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (item.body.isNotBlank()) {
                        Text(
                            text = item.body,
                            fontFamily = OrbBodyFontFamily,
                            fontSize = if (compact) 11.5.sp else 12.5.sp,
                            fontWeight = FontWeight.Normal,
                            color = fgMuted,
                            maxLines = if (compact) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (!item.actionLabel.isNullOrBlank() && item.onAction != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(chipBg)
                            .border(0.5.dp, borderColor, RoundedCornerShape(999.dp))
                            .orbPressClickable(onClick = item.onAction)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = item.actionLabel,
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = fgStrong,
                            maxLines = 1,
                        )
                    }
                } else {
                    Spacer(Modifier.width(2.dp))
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(chipBg)
                            .orbPressClickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "×",
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = fgMuted,
                        )
                    }
                }
            }
        }
    }
}
