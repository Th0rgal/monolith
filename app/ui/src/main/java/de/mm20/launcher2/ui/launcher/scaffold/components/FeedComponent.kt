package de.mm20.launcher2.ui.launcher.scaffold.components

import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.BatteryManager
import android.provider.CalendarContract
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.mm20.launcher2.ui.component.LauncherCard
import de.mm20.launcher2.ui.component.weather.WeatherIcon
import de.mm20.launcher2.ui.ktx.toIntOffset
import de.mm20.launcher2.ui.launcher.scaffold.LauncherScaffoldState
import de.mm20.launcher2.ui.launcher.widgets.weather.weatherIconById
import de.mm20.launcher2.ui.locals.LocalDarkTheme
import de.mm20.launcher2.ui.starship.MonolithDesign
import de.mm20.launcher2.ui.starship.StarshipShellService
import de.mm20.launcher2.ui.starship.WeatherBrief
import de.mm20.launcher2.ui.starship.rememberCurrentWeatherBrief
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbDisplaySerifFontFamily
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbMonoFontFamily
import de.mm20.launcher2.weather.Forecast
import de.mm20.launcher2.weather.WeatherRepository
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext

private data class TodayEvent(
    val eventId: Long,
    val title: String,
    val beginMs: Long,
    val endMs: Long,
    val allDay: Boolean,
    val colorInt: Int?,
)

/**
 * Minimal, serene left-swipe Paloma panel:
 * Header (Date + Michelangelus "Paloma" + status chip), Ask Paloma,
 * Scribe & SideSystem quick pair, and a clean Quick Note scratchpad.
 */
internal object FeedComponent : ScaffoldComponent() {

    override val drawBackground: Boolean = false
    override val survivesPause: Boolean = true

    @Composable
    override fun Component(
        modifier: Modifier,
        insets: PaddingValues,
        state: LauncherScaffoldState
    ) {
        val context = LocalContext.current
        val isDark = LocalDarkTheme.current
        val focusManager = LocalFocusManager.current
        val keyboardController = LocalSoftwareKeyboardController.current

        val prefs = remember { context.getSharedPreferences("starship_today", Context.MODE_PRIVATE) }
        var scratchNote by remember { mutableStateOf(prefs.getString("scratch_note", "").orEmpty()) }
        var isNoteFocused by remember { mutableStateOf(false) }
        val weatherBrief = rememberCurrentWeatherBrief()
        val weatherRepo = remember {
            try {
                GlobalContext.getOrNull()?.get<WeatherRepository>()
            } catch (_: Throwable) {
                null
            }
        }
        val forecasts by remember(weatherRepo) {
            weatherRepo?.getForecasts(12) ?: flowOf(emptyList())
        }.collectAsState(initial = emptyList())

        var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
        var todayEvents by remember { mutableStateOf<List<TodayEvent>>(emptyList()) }
        LaunchedEffect(Unit) {
            while (true) {
                nowMs = System.currentTimeMillis()
                todayEvents = withContext(Dispatchers.IO) { queryTodayEvents(context) }
                delay(30_000L)
            }
        }

        val dateHeader = remember(nowMs) {
            SimpleDateFormat("EEEE, MMMM d", Locale.getDefault())
                .format(Date(nowMs))
                .uppercase(Locale.getDefault())
        }

        val blue = if (isDark) Color(0xFF86AEE4) else Color(0xFF2D6FD1)
        val wallInk = MonolithDesign.wallpaperInk(isDark)
        val wallEyebrow = MonolithDesign.wallpaperEyebrow(isDark)
        val cardInk = MonolithDesign.cardInk(isDark)
        val cardMeta = MonolithDesign.cardSecondary(isDark)
        val ruleColor = MonolithDesign.editorialRule(isDark)
        val paperAlpha = if (isDark) 0.62f else 0.70f
        val paperSurface = MonolithDesign.editorialSurface(isDark, alpha = paperAlpha)

        val dismissNoteFocus: () -> Unit = {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
            isNoteFocused = false
        }

        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .background(MonolithDesign.pageFrostVeil(isDark))
                .padding(insets)
                .imePadding()
                .pointerInput(focusManager, keyboardController) {
                    var lastTapMs = 0L
                    var lastTapPos = Offset.Zero
                    val maxDistPx = 56.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val up = waitForUpOrCancellation(pass = PointerEventPass.Initial)
                        if (up != null) {
                            val now = System.currentTimeMillis()
                            val dist = (up.position - lastTapPos).getDistance()
                            if (now - lastTapMs <= 340L && dist <= maxDistPx) {
                                dismissNoteFocus()
                                lastTapMs = 0L
                            } else {
                                lastTapMs = now
                                lastTapPos = up.position
                            }
                        }
                    }
                }
        ) {
            val isWide = maxWidth > maxHeight || maxWidth >= 600.dp
            if (isWide) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 28.dp, vertical = 22.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(0.45f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        AnimatedVisibility(
                            visible = !isNoteFocused,
                            enter = fadeIn(tween(150)) + expandVertically(tween(170)),
                            exit = fadeOut(tween(110)) + shrinkVertically(tween(140)),
                        ) {
                            EditorialHeader(dateHeader, weatherBrief, wallInk, wallEyebrow, ruleColor, compactBelow = true)
                        }
                        QuickNoteCard(
                            value = scratchNote,
                            isFocused = isNoteFocused,
                            minHeightDp = if (isNoteFocused) 200 else 104,
                            maxHeightDp = if (isNoteFocused) 300 else 160,
                            eyebrowColor = wallEyebrow,
                            inkColor = cardInk,
                            metaColor = cardMeta,
                            paperAlpha = paperAlpha,
                            paperColor = paperSurface,
                            onFocusChanged = { isNoteFocused = it },
                            onDone = dismissNoteFocus,
                            onValueChange = {
                                scratchNote = it
                                prefs.edit().putString("scratch_note", it).apply()
                            },
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(0.55f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        EditorialWeatherCard(forecasts, cardInk, cardMeta, ruleColor, paperAlpha, paperSurface, context)
                        TodayCalendarCard(todayEvents, blue, wallEyebrow, cardInk, cardMeta, paperAlpha, paperSurface, context)
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = if (isNoteFocused) 16.dp else 28.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    AnimatedVisibility(
                        visible = !isNoteFocused,
                        enter = fadeIn(tween(150)) + expandVertically(tween(180)),
                        exit = fadeOut(tween(110)) + shrinkVertically(tween(150)),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                            EditorialHeader(dateHeader, weatherBrief, wallInk, wallEyebrow, ruleColor, compactBelow = false)
                            EditorialWeatherCard(forecasts, cardInk, cardMeta, ruleColor, paperAlpha, paperSurface, context)
                            TodayCalendarCard(todayEvents, blue, wallEyebrow, cardInk, cardMeta, paperAlpha, paperSurface, context)
                        }
                    }
                    QuickNoteCard(
                        value = scratchNote,
                        isFocused = isNoteFocused,
                        minHeightDp = if (isNoteFocused) 260 else 96,
                        maxHeightDp = if (isNoteFocused) 420 else 180,
                        eyebrowColor = wallEyebrow,
                        inkColor = cardInk,
                        metaColor = cardMeta,
                        paperAlpha = paperAlpha,
                        paperColor = paperSurface,
                        onFocusChanged = { isNoteFocused = it },
                        onDone = dismissNoteFocus,
                        onValueChange = {
                            scratchNote = it
                            prefs.edit().putString("scratch_note", it).apply()
                        },
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }
        }
    }

    @Composable
    private fun EditorialWeatherCard(
        forecasts: List<Forecast>,
        inkColor: Color,
        metaColor: Color,
        ruleColor: Color,
        paperAlpha: Float,
        paperColor: Color,
        context: Context,
    ) {
        val current = forecasts.firstOrNull() ?: return
        val tempC = (current.temperature - 273.15).roundToInt()
        val todayTemps = remember(forecasts) {
            forecasts.take(8).map { (it.temperature - 273.15).roundToInt() }
        }
        val highC = current.maxTemp?.let { (it - 273.15).roundToInt() } ?: todayTemps.maxOrNull() ?: tempC
        val lowC = current.minTemp?.let { (it - 273.15).roundToInt() } ?: todayTemps.minOrNull() ?: tempC
        val hourly = remember(forecasts) { forecasts.drop(1).take(5) }
        val hourFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

        LauncherCard(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .clickable {
                    val url = current.providerUrl
                    if (url.isNotBlank()) {
                        try {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            )
                        } catch (_: Throwable) {
                        }
                    }
                },
            backgroundOpacity = paperAlpha,
            color = paperColor,
            shape = RoundedCornerShape(18.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "${tempC}°",
                            style = MaterialTheme.typography.displayMedium.copy(
                                fontSize = 44.sp,
                                lineHeight = 46.sp,
                                fontFeatureSettings = "tnum",
                            ),
                            color = inkColor,
                        )
                        Column(
                            modifier = Modifier.padding(bottom = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = current.condition,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                                color = inkColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "H:${highC}°  L:${lowC}°",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = OrbMonoFontFamily,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = metaColor,
                            )
                        }
                    }
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        WeatherIcon(
                            icon = weatherIconById(current.icon),
                            night = current.night,
                            modifier = Modifier.size(32.dp),
                        )
                        val rainPct = current.precipProbability ?: 0
                        if (rainPct > 0) {
                            Text(
                                text = "$rainPct%",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = OrbMonoFontFamily,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = metaColor,
                            )
                        }
                    }
                }

                if (hourly.isNotEmpty()) {
                    HorizontalDivider(thickness = 1.dp, color = ruleColor)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        hourly.forEach { fc ->
                            val tC = (fc.temperature - 273.15).roundToInt()
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = hourFmt.format(Date(fc.timestamp)),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = OrbMonoFontFamily,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = metaColor,
                                )
                                WeatherIcon(
                                    icon = weatherIconById(fc.icon),
                                    night = fc.night,
                                    modifier = Modifier.size(22.dp),
                                )
                                Text(
                                    text = "${tC}°",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontFamily = OrbMonoFontFamily,
                                        fontWeight = FontWeight.Medium,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = inkColor,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun WeatherGlyph(
        iconCode: Int,
        color: Color,
        modifier: Modifier = Modifier,
    ) {
        Canvas(modifier = modifier) {
            val w = size.width
            val h = size.height
            val stroke = Stroke(width = (w * 0.085f).coerceAtLeast(1.4.dp.toPx()), cap = StrokeCap.Round)
            when (iconCode) {
                Forecast.CLEAR, Forecast.EXTREME_HEAT -> {
                    val r = w * 0.24f
                    val c = Offset(w * 0.5f, h * 0.5f)
                    drawCircle(color = color, radius = r, center = c, style = stroke)
                    for (i in 0 until 8) {
                        val rad = Math.toRadians(i * 45.0)
                        val start = Offset(
                            c.x + (r * 1.45f * cos(rad)).toFloat(),
                            c.y + (r * 1.45f * sin(rad)).toFloat(),
                        )
                        val end = Offset(
                            c.x + (r * 1.85f * cos(rad)).toFloat(),
                            c.y + (r * 1.85f * sin(rad)).toFloat(),
                        )
                        drawLine(color = color, start = start, end = end, strokeWidth = stroke.width, cap = StrokeCap.Round)
                    }
                }
                Forecast.LIGHT_RAIN, Forecast.RAIN, Forecast.HEAVY_RAIN, Forecast.THUNDER, Forecast.THUNDERSTORM, Forecast.SLEET -> {
                    // Minimal cloud arc + 3 rain drops
                    drawArc(
                        color = color,
                        startAngle = 180f,
                        sweepAngle = 180f,
                        useCenter = false,
                        topLeft = Offset(w * 0.16f, h * 0.16f),
                        size = Size(w * 0.68f, h * 0.44f),
                        style = stroke,
                    )
                    drawLine(color, Offset(w * 0.16f, h * 0.54f), Offset(w * 0.84f, h * 0.54f), stroke.width, StrokeCap.Round)
                    listOf(0.32f, 0.52f, 0.72f).forEach { rx ->
                        drawLine(
                            color = color,
                            start = Offset(w * rx, h * 0.68f),
                            end = Offset(w * (rx - 0.06f), h * 0.86f),
                            strokeWidth = stroke.width,
                            cap = StrokeCap.Round,
                        )
                    }
                }
                Forecast.FOG, Forecast.HAZE, Forecast.WIND -> {
                    listOf(0.30f, 0.52f, 0.74f).forEachIndexed { idx, ry ->
                        val inset = if (idx == 1) 0.12f else 0.22f
                        drawLine(
                            color = color,
                            start = Offset(w * inset, h * ry),
                            end = Offset(w * (1f - inset), h * ry),
                            strokeWidth = stroke.width,
                            cap = StrokeCap.Round,
                        )
                    }
                }
                else -> {
                    // Minimal overcast / partly cloudy silhouette
                    drawArc(
                        color = color,
                        startAngle = 180f,
                        sweepAngle = 180f,
                        useCenter = false,
                        topLeft = Offset(w * 0.16f, h * 0.26f),
                        size = Size(w * 0.68f, h * 0.46f),
                        style = stroke,
                    )
                    drawLine(color, Offset(w * 0.16f, h * 0.68f), Offset(w * 0.84f, h * 0.68f), stroke.width, StrokeCap.Round)
                }
            }
        }
    }

    @Composable
    private fun EditorialHeader(
        dateHeader: String,
        weather: WeatherBrief?,
        inkColor: Color,
        eyebrowColor: Color,
        ruleColor: Color,
        compactBelow: Boolean,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (compactBelow) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = dateHeader,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = OrbMonoFontFamily,
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                        letterSpacing = 1.sp,
                        color = eyebrowColor,
                    )
                    Text(
                        text = "Today",
                        style = MaterialTheme.typography.displayMedium,
                        color = inkColor,
                    )
                    if (weather != null) {
                        Text(
                            text = weather.cityTemp,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = OrbMonoFontFamily,
                                fontWeight = FontWeight.Medium,
                                fontFeatureSettings = "tnum",
                            ),
                            letterSpacing = 0.8.sp,
                            color = eyebrowColor,
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = dateHeader,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = OrbMonoFontFamily,
                                fontWeight = FontWeight.Medium,
                                fontFeatureSettings = "tnum",
                            ),
                            letterSpacing = 1.sp,
                            color = eyebrowColor,
                        )
                        Text(
                            text = "Today",
                            style = MaterialTheme.typography.displayMedium,
                            color = inkColor,
                        )
                    }
                    if (weather != null) {
                        Text(
                            text = weather.cityTemp,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = OrbMonoFontFamily,
                                fontWeight = FontWeight.Medium,
                                fontFeatureSettings = "tnum",
                            ),
                            letterSpacing = 0.8.sp,
                            color = eyebrowColor,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                    }
                }
            }
            HorizontalDivider(thickness = 1.dp, color = ruleColor)
        }
    }

    @Composable
    private fun MinimalActions(
        context: Context,
        blue: Color,
        red: Color,
        green: Color,
    ) {
        LauncherCard(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .clickable {
                    context.startForegroundService(
                        Intent(context, StarshipShellService::class.java).apply {
                            action = StarshipShellService.ACTION_VOICE_AGENT
                        }
                    )
                },
            backgroundOpacity = 0.46f,
            shape = RoundedCornerShape(18.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(blue),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Ask Paloma",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Voice assistant & phone control",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MinimalToolCard(
                title = "Scribe",
                dotColor = red,
                modifier = Modifier.weight(1f),
                onClick = { launchPackage(context, "com.th0rgal.orbvoice") },
            )
            MinimalToolCard(
                title = "SideSystem",
                dotColor = green,
                modifier = Modifier.weight(1f),
                onClick = { launchPackage(context, "com.th0rgal.sidesystem") },
            )
        }
    }

    @Composable
    private fun MinimalToolCard(
        title: String,
        dotColor: Color,
        modifier: Modifier = Modifier,
        onClick: () -> Unit,
    ) {
        LauncherCard(
            modifier = modifier
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClick = onClick),
            backgroundOpacity = 0.42f,
            shape = RoundedCornerShape(16.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    @Composable
    private fun QuickNoteCard(
        value: String,
        isFocused: Boolean,
        minHeightDp: Int,
        maxHeightDp: Int,
        eyebrowColor: Color,
        inkColor: Color,
        metaColor: Color,
        paperAlpha: Float,
        paperColor: Color,
        onFocusChanged: (Boolean) -> Unit,
        onDone: () -> Unit,
        onValueChange: (String) -> Unit,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "NOTE",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = OrbMonoFontFamily,
                        fontWeight = FontWeight.Medium,
                    ),
                    letterSpacing = 1.sp,
                    color = eyebrowColor,
                )
                AnimatedVisibility(
                    visible = isFocused,
                    enter = fadeIn(tween(120)),
                    exit = fadeOut(tween(100)),
                ) {
                    Text(
                        text = "Done",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Medium,
                        ),
                        color = eyebrowColor,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onDone)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            LauncherCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundOpacity = if (isFocused) (paperAlpha + 0.14f).coerceAtMost(0.92f) else paperAlpha,
                color = if (isFocused) paperColor.copy(alpha = (paperAlpha + 0.14f).coerceAtMost(0.92f)) else paperColor,
                shape = RoundedCornerShape(18.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = minHeightDp.dp, max = maxHeightDp.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                ) {
                    if (value.isEmpty()) {
                        Text(
                            text = "Write a thought…",
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontFamily = OrbDisplaySerifFontFamily,
                                fontSize = 17.sp,
                                lineHeight = 25.sp,
                            ),
                            color = metaColor.copy(alpha = 0.78f),
                        )
                    }
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            fontFamily = OrbDisplaySerifFontFamily,
                            fontSize = 17.sp,
                            lineHeight = 25.sp,
                            color = inkColor,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = (minHeightDp - 32).coerceAtLeast(64).dp)
                            .onFocusChanged { onFocusChanged(it.isFocused) },
                    )
                }
            }
        }
    }

    @Composable
    private fun TodayCalendarCard(
        events: List<TodayEvent>,
        fallbackAccent: Color,
        eyebrowColor: Color,
        inkColor: Color,
        metaColor: Color,
        paperAlpha: Float,
        paperColor: Color,
        context: Context,
    ) {
        val isDark = LocalDarkTheme.current
        val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
        val dayFmt = remember { SimpleDateFormat("EEE · HH:mm", Locale.getDefault()) }
        val todayEndMs = remember {
            Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 23)
                set(Calendar.MINUTE, 59)
                set(Calendar.SECOND, 59)
                set(Calendar.MILLISECOND, 999)
            }.timeInMillis
        }
        val headerLabel = if (events.any { it.beginMs <= todayEndMs }) "TODAY" else "UPCOMING"
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = headerLabel,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = OrbMonoFontFamily,
                    fontWeight = FontWeight.Medium,
                ),
                letterSpacing = 1.sp,
                color = eyebrowColor,
            )
            LauncherCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundOpacity = paperAlpha,
                color = paperColor,
                shape = RoundedCornerShape(18.dp),
            ) {
                if (events.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { openCalendarApp(context) }
                            .padding(horizontal = 18.dp, vertical = 16.dp),
                    ) {
                        Text(
                            text = "No upcoming events",
                            style = MaterialTheme.typography.bodyMedium,
                            color = metaColor,
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                    ) {
                        events.forEachIndexed { idx, ev ->
                            val barColor = ev.colorInt?.let { Color(it) } ?: fallbackAccent
                            val isToday = ev.beginMs <= todayEndMs
                            val timeLabel = when {
                                ev.allDay && isToday -> "All day"
                                ev.allDay -> SimpleDateFormat("EEE · All day", Locale.getDefault()).format(Date(ev.beginMs))
                                isToday -> "${timeFmt.format(Date(ev.beginMs))} – ${timeFmt.format(Date(ev.endMs))}"
                                else -> dayFmt.format(Date(ev.beginMs))
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        try {
                                            val uri = ContentUris.withAppendedId(
                                                CalendarContract.Events.CONTENT_URI,
                                                ev.eventId,
                                            )
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW, uri).apply {
                                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                }
                                            )
                                        } catch (_: Throwable) {
                                            openCalendarApp(context)
                                        }
                                    }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .height(32.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(barColor),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = ev.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = inkColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = timeLabel,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = OrbMonoFontFamily,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = metaColor,
                                    )
                                }
                            }
                            if (idx < events.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    thickness = 1.dp,
                                    color = MonolithDesign.editorialRule(isDark),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun queryTodayEvents(context: Context): List<TodayEvent> {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val startMs = cal.timeInMillis
        cal.add(Calendar.DAY_OF_MONTH, 1)
        val todayEndMs = cal.timeInMillis - 1L
        val today = queryEventsInRange(context, startMs, todayEndMs, limit = 8)
        if (today.isNotEmpty()) return today
        // If today is clear, show up to 4 upcoming events in the next 7 days
        val nowMs = System.currentTimeMillis()
        val weekEndMs = nowMs + 7L * 24L * 60L * 60L * 1000L
        return queryEventsInRange(context, nowMs, weekEndMs, limit = 4)
    }

    private fun queryEventsInRange(context: Context, startMs: Long, endMs: Long, limit: Int): List<TodayEvent> {
        return try {
            val builder: Uri.Builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, startMs)
            ContentUris.appendId(builder, endMs)

            val projection = arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.DISPLAY_COLOR,
            )
            val out = mutableListOf<TodayEvent>()
            context.contentResolver.query(
                builder.build(),
                projection,
                "${CalendarContract.Instances.VISIBLE} = 1",
                null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { c ->
                while (c.moveToNext() && out.size < limit) {
                    val id = c.getLong(0)
                    val title = c.getString(1)?.takeIf { it.isNotBlank() } ?: continue
                    val begin = c.getLong(2)
                    val end = c.getLong(3)
                    val allDay = c.getInt(4) != 0
                    val color = if (c.isNull(5)) null else c.getInt(5)
                    out.add(TodayEvent(id, title, begin, end, allDay, color))
                }
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun openCalendarApp(context: Context) {
        try {
            val uri = CalendarContract.CONTENT_URI.buildUpon().appendPath("time").build()
            context.startActivity(
                Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        } catch (_: Throwable) {
        }
    }

    private fun launchPackage(context: Context, pkg: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    private fun readBatteryPct(context: Context): Int {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
    }

    @SuppressLint("ModifierFactoryExtensionFunction")
    override fun homePageModifier(
        state: LauncherScaffoldState,
        defaultModifier: Modifier
    ): Modifier {
        return defaultModifier.alpha(1f - state.currentProgress)
    }

    @SuppressLint("ModifierFactoryExtensionFunction")
    override fun searchBarModifier(
        state: LauncherScaffoldState,
        defaultModifier: Modifier
    ): Modifier {
        return defaultModifier
            .offset { state.currentOffset.toIntOffset() }
            .alpha(1f - state.currentProgress)
    }
}
