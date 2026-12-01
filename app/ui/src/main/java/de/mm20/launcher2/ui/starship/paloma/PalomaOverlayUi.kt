package de.mm20.launcher2.ui.starship.paloma

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
            animation = tween(durationMillis = 9000, easing = LinearEasing),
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
    val isControlling = ui.phase == PalomaPhase.ControllingPhone
    val showCard = ui.overlayVisible && !isControlling
    val showControlPill = ui.overlayVisible && isControlling && ui.activeStepLabel.isNotBlank()
    val cardAlpha = if (ui.backdropBlurEnabled) {
        if (isDark) 0.82f else 0.88f
    } else {
        if (isDark) 0.94f else 0.96f
    }
    val surfaceColor = MonolithDesign.editorialSurface(isDark, alpha = cardAlpha)
    val ink = MonolithDesign.cardInk(isDark)
    val meta = MonolithDesign.cardSecondary(isDark)
    val border = if (isDark) Color.White.copy(alpha = 0.16f) else Color(0xFF111318).copy(alpha = 0.12f)

    // Compact live status pill during phone control (non-blocking, single-line)
    AnimatedVisibility(
        visible = showControlPill,
        enter = fadeIn(tween(140)) + slideInVertically(tween(160)) { it / 2 },
        exit = fadeOut(tween(140)) + slideOutVertically(tween(160)) { it / 2 },
        modifier = modifier,
    ) {
        val pillInf = rememberInfiniteTransition(label = "controlPillPulse")
        val pillDotAlpha by pillInf.animateFloat(
            initialValue = 0.35f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(tween(1500), RepeatMode.Reverse),
            label = "pillDotAlpha",
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 18.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xE60B0B0E))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFE0A96D).copy(alpha = pillDotAlpha)),
                )
                Text(
                    text = ui.activeStepLabel,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = OrbMonoFontFamily,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = Color(0xFFF4F4F5),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (ui.externalAgent) {
                    Text(
                        text = "Stop",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = OrbMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = Color(0xFFFF8A80),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }
    }

    AnimatedVisibility(
        visible = showCard,
        enter = fadeIn(tween(150)) + slideInVertically(tween(180)) { it / 3 },
        exit = fadeOut(tween(160)) + slideOutVertically(tween(180)) { it / 3 },
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(surfaceColor)
                .border(1.dp, border, RoundedCornerShape(22.dp))
                .clickable(onClick = onOpenFullApp)
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val isBusy = ui.phase == PalomaPhase.Listening ||
                ui.phase == PalomaPhase.Thinking ||
                ui.phase == PalomaPhase.Streaming ||
                ui.isSpeaking
            val dotColor = when {
                ui.phase == PalomaPhase.Listening -> Color(0xFF86AEE4)
                ui.phase == PalomaPhase.Thinking -> Color(0xFFE0A96D)
                ui.phase == PalomaPhase.Streaming || ui.isSpeaking -> Color(0xFF6BCB8B)
                else -> meta
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val statusText = when {
                    ui.phase == PalomaPhase.Listening -> "PALOMA · LISTENING"
                    ui.phase == PalomaPhase.Thinking -> "PALOMA · THINKING"
                    ui.phase == PalomaPhase.Streaming -> "PALOMA · REPLYING"
                    ui.isSpeaking -> "PALOMA · SPEAKING"
                    else -> "PALOMA · TAP TO OPEN"
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (isBusy) {
                        PalomaStatusDot(color = dotColor)
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = OrbMonoFontFamily,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        letterSpacing = 1.1.sp,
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

            val codeBg = if (isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.07f)
            val bodyTextStyle = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 17.5.sp,
                lineHeight = 25.sp,
            )
            val userVoiceColor = meta.copy(alpha = 0.78f)
            val trimmedReply = ui.streamingReply.trim()
            val trimmedTranscript = ui.liveTranscript.trim()

            androidx.compose.runtime.SideEffect {
                android.util.Log.d(
                    "PalomaRedraw",
                    "phase=${ui.phase} replyLen=${trimmedReply.length} transcriptLen=${trimmedTranscript.length} head='${(trimmedReply.ifBlank { trimmedTranscript }).take(28)}'"
                )
            }

            when {
                trimmedReply.isNotBlank() && ui.phase != PalomaPhase.Listening -> {
                    val formatted = remember(trimmedReply, isDark) {
                        parsePalomaMarkdown(trimmedReply, codeBg)
                    }
                    Text(
                        text = formatted,
                        style = bodyTextStyle,
                        color = ink,
                        maxLines = 6,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ui.phase == PalomaPhase.Thinking -> {
                    if (trimmedTranscript.isNotBlank()) {
                        Text(
                            text = trimmedTranscript,
                            style = bodyTextStyle,
                            color = userVoiceColor,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    PalomaThinkingDots(color = meta)
                }
                trimmedTranscript.isNotBlank() -> {
                    Text(
                        text = trimmedTranscript,
                        style = bodyTextStyle,
                        color = userVoiceColor,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ui.phase == PalomaPhase.Listening -> {
                    PalomaThinkingDots(color = Color(0xFF86AEE4))
                }
                else -> {
                    Text(
                        text = "How can I help?",
                        style = bodyTextStyle,
                        color = userVoiceColor,
                    )
                }
            }
        }
    }
}

@Composable
private fun PalomaStatusDot(color: Color) {
    val inf = rememberInfiniteTransition(label = "palomaDotPulse")
    val dotAlpha by inf.animateFloat(
        initialValue = 0.30f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(1500), RepeatMode.Reverse),
        label = "dotAlpha",
    )
    Box(
        modifier = Modifier
            .size(7.dp)
            .graphicsLayer { alpha = dotAlpha }
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
fun PalomaThinkingDots(
    color: Color,
    modifier: Modifier = Modifier,
) {
    val inf = rememberInfiniteTransition(label = "thinkingDots")
    val phase by inf.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "thinkingPhase",
    )
    Row(
        modifier = modifier
            .height(20.dp)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0..2) {
            val dist = kotlin.math.abs(((phase - i + 3f) % 3f).let { if (it > 1.5f) 3f - it else it })
            val factor = (1f - (dist / 1.1f).coerceIn(0f, 1f))
            val alpha = factor * 0.72f + 0.28f
            val scale = 0.85f + (0.30f * factor)
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .clip(CircleShape)
                    .background(color.copy(alpha = alpha)),
            )
        }
    }
}

/**
 * Lightweight inline Markdown renderer for Paloma replies:
 * supports **bold**, *italic*, `code`, # headings, and - / * bullet lists.
 */
fun parsePalomaMarkdown(
    raw: String,
    codeBg: Color,
): androidx.compose.ui.text.AnnotatedString {
    return androidx.compose.ui.text.buildAnnotatedString {
        val lines = raw.split('\n')
        lines.forEachIndexed { lineIdx, rawLine ->
            if (lineIdx > 0) append('\n')
            var line = rawLine
            var isHeading = false
            when {
                line.startsWith("### ") -> { line = line.removePrefix("### "); isHeading = true }
                line.startsWith("## ") -> { line = line.removePrefix("## "); isHeading = true }
                line.startsWith("# ") -> { line = line.removePrefix("# "); isHeading = true }
                line.startsWith("- ") -> line = "• " + line.removePrefix("- ")
                line.startsWith("* ") -> line = "• " + line.removePrefix("* ")
            }
            if (isHeading) {
                pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.SemiBold))
            }
            var i = 0
            while (i < line.length) {
                when {
                    line.startsWith("**", i) -> {
                        val end = line.indexOf("**", i + 2)
                        if (end > i + 2) {
                            pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.SemiBold))
                            append(line.substring(i + 2, end))
                            pop()
                            i = end + 2
                        } else {
                            append(line[i]); i++
                        }
                    }
                    line[i] == '`' -> {
                        val end = line.indexOf('`', i + 1)
                        if (end > i + 1) {
                            pushStyle(
                                androidx.compose.ui.text.SpanStyle(
                                    fontFamily = OrbMonoFontFamily,
                                    background = codeBg,
                                )
                            )
                            append(line.substring(i + 1, end))
                            pop()
                            i = end + 1
                        } else {
                            append(line[i]); i++
                        }
                    }
                    line[i] == '*' && (i == 0 || line[i - 1] != '*') -> {
                        val end = line.indexOf('*', i + 1)
                        if (end > i + 1 && !line.substring(i + 1, end).contains(' ').let { false }) {
                            pushStyle(androidx.compose.ui.text.SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic))
                            append(line.substring(i + 1, end))
                            pop()
                            i = end + 1
                        } else {
                            append(line[i]); i++
                        }
                    }
                    else -> {
                        append(line[i])
                        i++
                    }
                }
            }
            if (isHeading) pop()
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
    // Continuous monotonic clock so the Orb shader flows smoothly forever without ever resetting.
    var timeSec by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val startNanos = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                timeSec = (now - startNanos) / 1_000_000_000f
            }
        }
    }

    // Expand briefly when phone control starts, then retract smoothly to a minimal pill.
    var expandedIntro by remember { androidx.compose.runtime.mutableStateOf(true) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(1800L)
        expandedIntro = false
    }
    val wingWidth by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (expandedIntro) 52.dp else 32.dp,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = 0.78f,
            stiffness = 260f,
        ),
        label = "islandWingWidth",
    )
    val orbSize by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (expandedIntro) 30.dp else 25.dp,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = 0.78f,
            stiffness = 260f,
        ),
        label = "islandOrbSize",
    )

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0xFF000000))
            .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(999.dp))
            .clickable(onClick = onExpand)
            .padding(horizontal = 7.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left wing: larger pure circular Orb (no squircle/icon background)
        Box(
            modifier = Modifier.width(wingWidth),
            contentAlignment = Alignment.CenterStart,
        ) {
            OrbShaderMini(timeSec = timeSec, size = orbSize)
        }

        // Camera punch-hole spacer (dead center)
        Spacer(modifier = Modifier.width(34.dp))

        // Right wing: subtle monochrome glass Stop button (instead of a loud red circle)
        Box(
            modifier = Modifier.width(wingWidth),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.14f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.20f), CircleShape)
                    .clickable(onClick = onStop),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(6.5.dp)
                        .clip(RoundedCornerShape(1.5.dp))
                        .background(Color.White.copy(alpha = 0.85f)),
                )
            }
        }
    }
}

private const val ORB_SHADER_AGSL = """
    uniform shader uOrbTex;
    uniform float2 uRes;
    uniform float uTime;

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
            valueNoise(p * 2.4 + float2(uTime * 0.55, -uTime * 0.42)),
            valueNoise(p * 2.4 + float2(-uTime * 0.45, uTime * 0.52) + float2(11.3, 7.1))
        ) * (0.065 * smoothstep(1.0, 0.12, r));

        // Zoom into the inner metallic orb (cropping out the outer squircle icon background)
        float2 innerUv = (uv - 0.5) * 0.58 + 0.5;
        float2 sampleCoord = clamp((innerUv + flow) * uRes, float2(0.0), uRes - float2(1.0));
        half4 base = uOrbTex.eval(sampleCoord);

        // Smooth, calm monochrome liquid-metal relighting (no strobing)
        float env = evalStudioEnv(p * 0.85 + float2(cos(uTime * 0.8) * 0.28, sin(uTime * 0.8) * 0.28));
        float3 rgb = float3(base.rgb) * (0.86 + 0.28 * env);
        float circleMask = 1.0 - smoothstep(0.92, 1.0, r);
        float alpha = base.a * circleMask;
        return half4(half3(clamp(rgb, 0.0, 1.0)) * alpha, alpha);
    }
"""

@Composable
fun OrbShaderMini(
    timeSec: Float,
    size: androidx.compose.ui.unit.Dp = 24.dp,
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
