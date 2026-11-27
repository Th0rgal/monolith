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
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asImageBitmap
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
    topCornerRadius: androidx.compose.ui.unit.Dp = 38.dp,
    bottomCornerRadius: androidx.compose.ui.unit.Dp = 38.dp,
) {
    val active = phase == PalomaPhase.Listening ||
        phase == PalomaPhase.Thinking ||
        phase == PalomaPhase.Streaming ||
        phase == PalomaPhase.ControllingPhone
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
            val topR = topCornerRadius.toPx()
            val botR = bottomCornerRadius.toPx()
            val inset = strokePx / 2f
            val path = androidx.compose.ui.graphics.Path().apply {
                addRoundRect(
                    androidx.compose.ui.geometry.RoundRect(
                        left = inset,
                        top = inset,
                        right = size.width - inset,
                        bottom = size.height - inset,
                        topLeftCornerRadius = CornerRadius(topR, topR),
                        topRightCornerRadius = CornerRadius(topR, topR),
                        bottomRightCornerRadius = CornerRadius(botR, botR),
                        bottomLeftCornerRadius = CornerRadius(botR, botR),
                    )
                )
            }
            drawPath(
                path = path,
                brush = brush,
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
            val isBusy = ui.phase == PalomaPhase.Listening ||
                ui.phase == PalomaPhase.Thinking ||
                ui.phase == PalomaPhase.Streaming
            val statusInf = rememberInfiniteTransition(label = "palomaCardPulse")
            val dotAlpha by statusInf.animateFloat(
                initialValue = 0.30f,
                targetValue = 1.0f,
                animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
                label = "dotAlpha",
            )
            val dotColor = when (ui.phase) {
                PalomaPhase.Listening -> Color(0xFF86AEE4)
                PalomaPhase.Thinking -> Color(0xFFE0A96D)
                PalomaPhase.Streaming -> Color(0xFF6BCB8B)
                else -> meta
            }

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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (isBusy) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(dotColor.copy(alpha = dotAlpha)),
                        )
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = OrbMonoFontFamily,
                            fontWeight = FontWeight.Medium,
                        ),
                        letterSpacing = 1.sp,
                        color = meta,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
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
                ui.phase == PalomaPhase.Thinking && ui.liveTranscript.isNotBlank() -> "“${ui.liveTranscript}”\nThinking…"
                ui.phase == PalomaPhase.Thinking -> "Thinking…"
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

    val orbTransition = rememberInfiniteTransition(label = "orbShader")
    val phaseAngle by orbTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "orbShaderAngle",
    )

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0xFF0A0A0C))
            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
            .clickable(onClick = onExpand)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left wing (equal 68.dp width to right wing so the center spacer aligns dead-center on the camera)
        Box(
            modifier = Modifier.width(68.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            OrbShaderMini(angleDeg = phaseAngle, pulse = pulse, size = 20.dp)
        }

        // Camera punch-hole spacer (dead center)
        Spacer(modifier = Modifier.width(44.dp))

        // Right wing: Mute/Unmute + Stop (equal 68.dp width)
        Row(
            modifier = Modifier.width(68.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            Text(
                text = if (ui.isMuted) "MUTE" else "LIVE",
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
            Spacer(modifier = Modifier.width(4.dp))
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
}

private const val ORB_SHADER_AGSL = """
    uniform shader uOrbTex;
    uniform float2 uRes;
    uniform float uTime;
    uniform float uPulse;

    float evalStudioEnv(float2 p) {
        float u = p.x;
        float v = p.y;
        float u2 = u * u;
        float v2 = v * v;
        return 0.5468
             + 0.2844 * u + 0.0884 * v
             + 0.0175 * u2 + 0.0027 * u * v + 0.1152 * v2
             - 0.4393 * u2 * u - 0.2080 * u2 * v - 0.3023 * u * v2 - 0.3974 * v2 * v;
    }

    float hash12(float2 p) {
        float3 p3 = fract(float3(p.xyx) * 0.1031);
        p3 += dot(p3, p3.yzx + 33.33);
        return fract((p3.x + p3.y) * p3.z);
    }

    float valueNoise(float2 x) {
        float2 i = floor(x);
        float2 f = fract(x);
        float2 u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
        float a = hash12(i + float2(0.0, 0.0));
        float b = hash12(i + float2(1.0, 0.0));
        float c = hash12(i + float2(0.0, 1.0));
        float d = hash12(i + float2(1.0, 1.0));
        return mix(mix(a, b, u.x), mix(c, d, u.x), u.y) * 2.0 - 1.0;
    }

    half4 main(float2 fragCoord) {
        float2 uv = fragCoord / max(uRes, float2(1.0));
        float2 p = uv * 2.0 - 1.0;
        float r = length(p);
        float2 flow = float2(
            valueNoise(p * 2.6 + float2(uTime * 0.65, -uTime * 0.45)),
            valueNoise(p * 2.6 + float2(-uTime * 0.50, uTime * 0.60) + float2(11.3, 7.1))
        ) * (0.045 * smoothstep(1.0, 0.15, r));

        float2 sampleCoord = clamp((uv + flow) * uRes, float2(0.0), uRes - float2(1.0));
        half4 base = uOrbTex.eval(sampleCoord);

        // Studio environment relighting + iridescent metallic sheen from Th0rgal/orb-shader
        float env = evalStudioEnv(p * 0.85 + float2(cos(uTime) * 0.25, sin(uTime) * 0.25));
        float rim = smoothstep(0.45, 0.98, r) * (1.0 - smoothstep(0.95, 1.02, r));
        float3 irid = 0.5 + 0.5 * cos(6.28318 * (r * 0.9 - uTime * 0.28 + float3(0.0, 0.33, 0.67)));
        float3 rgb = float3(base.rgb) * (0.88 + 0.26 * env + 0.10 * uPulse);
        rgb += irid * rim * (0.28 + 0.16 * uPulse);
        return half4(half3(clamp(rgb, 0.0, 1.0)), base.a);
    }
"""

@Composable
fun OrbShaderMini(
    angleDeg: Float,
    pulse: Float,
    size: androidx.compose.ui.unit.Dp = 20.dp,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val orbBitmap = remember {
        android.graphics.BitmapFactory.decodeResource(
            context.resources,
            de.mm20.launcher2.ui.R.drawable.paloma_orb_base,
        )
    }
    if (android.os.Build.VERSION.SDK_INT >= 33 && orbBitmap != null) {
        val runtimeShader = remember { android.graphics.RuntimeShader(ORB_SHADER_AGSL) }
        val timeSec = angleDeg / 60f
        Canvas(modifier = Modifier.size(size).clip(CircleShape)) {
            val w = this.size.width.coerceAtLeast(1f)
            val h = this.size.height.coerceAtLeast(1f)
            val scaled = android.graphics.BitmapShader(
                orbBitmap,
                android.graphics.Shader.TileMode.CLAMP,
                android.graphics.Shader.TileMode.CLAMP,
            ).apply {
                val m = android.graphics.Matrix()
                m.setScale(w / orbBitmap.width.toFloat(), h / orbBitmap.height.toFloat())
                setLocalMatrix(m)
            }
            runtimeShader.setInputShader("uOrbTex", scaled)
            runtimeShader.setFloatUniform("uRes", w, h)
            runtimeShader.setFloatUniform("uTime", timeSec)
            runtimeShader.setFloatUniform("uPulse", pulse)
            drawRect(brush = androidx.compose.ui.graphics.ShaderBrush(runtimeShader))
        }
    } else if (orbBitmap != null) {
        androidx.compose.foundation.Image(
            bitmap = orbBitmap.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.size(size).clip(CircleShape),
        )
    }
}
