package de.mm20.launcher2.ui.starship.paloma

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.mm20.launcher2.ui.starship.MonolithDesign
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbMonoFontFamily
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Animated screen-perimeter aura tracing the Razr's rounded corners while Paloma is
 * listening or thinking/streaming. Smoothly disappears when Paloma collapses into the
 * Dynamic Island for phone control.
 */
@Composable
fun PalomaPerimeterAura(
    phase: PalomaPhase,
    amplitude: Float,
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    val active = phase == PalomaPhase.Listening || phase == PalomaPhase.Thinking || phase == PalomaPhase.Streaming
    val inf = rememberInfiniteTransition(label = "palomaAura")
    val angle by inf.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (phase == PalomaPhase.Listening) 2600 else 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "auraAngle",
    )

    AnimatedVisibility(
        visible = active,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(220)),
        modifier = modifier,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val rad = angle * (PI / 180.0)
            val cx = size.width / 2f
            val cy = size.height / 2f
            val dx = (cos(rad) * cx).toFloat()
            val dy = (sin(rad) * cy).toFloat()

            val primaryGlow = if (isDark) Color(0xFFEAE5DC) else Color(0xFF1C1A17)
            val accentGlow = if (isDark) Color(0xFF86AEE4) else Color(0xFF2D6FD1)
            val ampBoost = if (phase == PalomaPhase.Listening) (0.35f + 0.55f * amplitude) else 0.65f
            val strokePx = (3.5.dp.toPx() + (3.dp.toPx() * amplitude))

            val brush = Brush.linearGradient(
                colors = listOf(
                    primaryGlow.copy(alpha = 0.85f * ampBoost),
                    accentGlow.copy(alpha = 0.70f * ampBoost),
                    primaryGlow.copy(alpha = 0.25f * ampBoost),
                    accentGlow.copy(alpha = 0.75f * ampBoost),
                ),
                start = Offset(cx - dx, cy - dy),
                end = Offset(cx + dx, cy + dy),
            )
            val corner = 38.dp.toPx()
            drawRoundRect(
                brush = brush,
                topLeft = Offset(strokePx / 2f, strokePx / 2f),
                size = Size(size.width - strokePx, size.height - strokePx),
                cornerRadius = CornerRadius(corner, corner),
                style = Stroke(width = strokePx),
            )
        }
    }
}

/**
 * Clean, subtle frosted bottom reply card for Voice Overlay mode (prose only — never raw tool calls).
 * Tap the card to open full-screen PalomaChatActivity; tap outside to dismiss.
 */
@Composable
fun PalomaBottomOverlayCard(
    ui: PalomaUiState,
    isDark: Boolean,
    onOpenFullApp: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visible = ui.overlayVisible && ui.phase != PalomaPhase.ControllingPhone
    val surfaceColor = MonolithDesign.editorialSurface(isDark, alpha = if (isDark) 0.84f else 0.90f)
    val ink = MonolithDesign.cardInk(isDark)
    val meta = MonolithDesign.cardSecondary(isDark)
    val border = if (isDark) Color.White.copy(alpha = 0.16f) else Color(0xFF111318).copy(alpha = 0.12f)

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(150)) + slideInVertically(tween(180)) { it / 3 },
        exit = fadeOut(tween(160)) + slideOutVertically(tween(180)) { it / 3 },
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 22.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(surfaceColor)
                .border(1.dp, border, RoundedCornerShape(22.dp))
                .clickable(onClick = onOpenFullApp)
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val statusText = when (ui.phase) {
                    PalomaPhase.Listening -> "PALOMA · LISTENING"
                    PalomaPhase.Thinking -> "PALOMA · THINKING"
                    PalomaPhase.Streaming -> "PALOMA · REPLYING"
                    else -> "PALOMA · TAP TO OPEN"
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = OrbMonoFontFamily,
                        fontWeight = FontWeight.Medium,
                    ),
                    letterSpacing = 1.sp,
                    color = meta,
                )
                Text(
                    text = "×",
                    fontSize = 18.sp,
                    color = meta,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                )
            }

            val bodyText = when {
                ui.streamingReply.isNotBlank() -> ui.streamingReply
                ui.liveTranscript.isNotBlank() -> ui.liveTranscript
                ui.phase == PalomaPhase.Listening -> "Listening…"
                else -> "How can I help?"
            }
            Text(
                text = bodyText,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 16.sp,
                    lineHeight = 23.sp,
                ),
                color = ink,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Dynamic Island Phone-Control Pill:
 * - Left of camera punch-hole: animated breathing agent dot/bars.
 * - Right of camera punch-hole: compact Mute/Unmute + Stop controls.
 */
@Composable
fun PalomaDynamicIslandPill(
    ui: PalomaUiState,
    onToggleMute: () -> Unit,
    onStop: () -> Unit,
    onExpand: () -> Unit,
) {
    val inf = rememberInfiniteTransition(label = "islandPulse")
    val pulse by inf.animateFloat(
        initialValue = 0.45f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(750), RepeatMode.Reverse),
        label = "pulse",
    )

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0xFF0A0A0C))
            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
            .clickable(onClick = onExpand)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Left of camera: animated agent activity indicator
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(width = 3.dp, height = (8f + 6f * pulse).dp)
                    .clip(CircleShape)
                    .background(Color(0xFF199E70)),
            )
            Box(
                modifier = Modifier
                    .size(width = 3.dp, height = (14f - 5f * pulse).dp)
                    .clip(CircleShape)
                    .background(Color(0xFF86AEE4)),
            )
            Box(
                modifier = Modifier
                    .size(width = 3.dp, height = (7f + 7f * pulse).dp)
                    .clip(CircleShape)
                    .background(Color(0xFFEAE5DC)),
            )
        }

        // Camera punch-hole spacer
        Spacer(modifier = Modifier.width(34.dp))

        // Right of camera: Mute/Unmute + Stop
        Text(
            text = if (ui.isMuted) "MUTED" else "LIVE",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = OrbMonoFontFamily,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = if (ui.isMuted) Color(0xFF8E8E93) else Color(0xFFF4F4F5),
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onToggleMute)
                .padding(horizontal = 5.dp, vertical = 2.dp),
        )
        Box(
            modifier = Modifier
                .size(16.dp)
                .clip(CircleShape)
                .background(Color(0xFFE05D5D))
                .clickable(onClick = onStop),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(Color.White),
            )
        }
    }
}
