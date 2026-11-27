package de.mm20.launcher2.ui.starship

import android.content.ContentUris
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.provider.CalendarContract
import android.view.Display
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import de.mm20.launcher2.notifications.Notification
import de.mm20.launcher2.notifications.NotificationRepository
import de.mm20.launcher2.ui.component.LauncherCard
import de.mm20.launcher2.ui.locals.LocalDarkTheme
import de.mm20.launcher2.ui.theme.LauncherTheme
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbMonoFontFamily
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max as mathMax
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext

/**
 * Dedicated Back/Cover Screen ("Pocket Mode") launcher activity for Motorola Razr 60 Ultra.
 * Runs natively as Display #1 SECONDARY_HOME via MonolithSecondaryHomeHook.
 *
 * - Smooth 220ms fade-in from pure #000000 OLED black AOD on resume/unlock.
 * - Page 0: StarshipPocketHome (big Michelangelus clock + real icons for Scribe, Camera, Paloma).
 * - Page 1 (swipe right -> app list): Clean frosted app grid with real icons + search.
 */
class MonolithCoverActivity : ComponentActivity() {

    private var resumePulse by mutableIntStateOf(0)
    private var isDarkMode by mutableStateOf(false)

    private fun refreshDarkMode() {
        isDarkMode = (applicationContext.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }
    private var homeResetPulse by mutableIntStateOf(0)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        homeResetPulse++
    }

    private fun dismissIfOnMainDisplay(): Boolean {
        val currentDisplayId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.displayId ?: Display.DEFAULT_DISPLAY
        } else {
            Display.DEFAULT_DISPLAY
        }
        if (currentDisplayId == Display.DEFAULT_DISPLAY) {
            finishAndRemoveTask()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            return true
        }
        return false
    }

    override fun onResume() {
        super.onResume()
        refreshDarkMode()
        if (!dismissIfOnMainDisplay()) {
            resumePulse++
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshDarkMode()
        dismissIfOnMainDisplay()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (dismissIfOnMainDisplay()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }

        refreshDarkMode()
        setContent {
            // Motorola forces uiMode=night on Display #1 (mot-cli) even when the phone is
            // in Light mode. Track applicationContext's real Light/Dark theme reactively.
            val useDark = isDarkMode
            SideEffect {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    window.setBackgroundBlurRadius(24)
                }
                enableEdgeToEdge(
                    statusBarStyle = if (useDark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    },
                    navigationBarStyle = if (useDark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    },
                )
            }

            // Smooth cross-fade from pure #000000 OLED black AOD on unlock/resume
            val fadeAlpha = remember { Animatable(0f) }
            LaunchedEffect(resumePulse) {
                fadeAlpha.snapTo(0.08f)
                fadeAlpha.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                )
            }

            LauncherTheme(darkThemeOverride = useDark) {
                val cutoutPad = WindowInsets.displayCutout.asPaddingValues()
                val cutoutEnd = cutoutPad.calculateEndPadding(LocalLayoutDirection.current)
                val cameraSafeEndPadding = max(230.dp, cutoutEnd + 14.dp)
                // 3-page cover layout matching the main launcher:
                // 0 = Calendar (left), 1 = Home (center), 2 = Apps (right)
                val pagerState = rememberPagerState(initialPage = 1, pageCount = { 3 })
                val scope = rememberCoroutineScope()
                var showNotifications by remember { mutableStateOf(false) }

                val notifRepo = remember {
                    try {
                        GlobalContext.getOrNull()?.get<NotificationRepository>()
                    } catch (_: Throwable) {
                        null
                    }
                }
                val rawNotifications by remember(notifRepo) {
                    notifRepo?.notifications ?: flowOf(emptyList())
                }.collectAsState(initial = emptyList())
                val notifications = remember(rawNotifications, packageName) {
                    rawNotifications
                        .filter { n ->
                            !n.isGroupSummary &&
                                n.packageName != packageName &&
                                (!n.title.isNullOrBlank() || !n.text.isNullOrBlank())
                        }
                        .sortedByDescending { it.postTime }
                }

                val goHome: () -> Unit = {
                    showNotifications = false
                    if (pagerState.currentPage != 1) {
                        scope.launch { pagerState.animateScrollToPage(1) }
                    }
                }
                LaunchedEffect(homeResetPulse) {
                    if (homeResetPulse > 0) {
                        showNotifications = false
                        if (pagerState.currentPage != 1) {
                            pagerState.animateScrollToPage(1)
                        }
                    }
                }
                // Slide down when at the top of Calendar/Apps/Notifications returns smoothly to center Home
                val pullDownHomeConnection = remember(pagerState) {
                    var dragDownAccum = 0f
                    object : NestedScrollConnection {
                        override fun onPostScroll(
                            consumed: Offset,
                            available: Offset,
                            source: NestedScrollSource,
                        ): Offset {
                            if (source == NestedScrollSource.UserInput && available.y > 0f) {
                                dragDownAccum += available.y
                                if (dragDownAccum > 140f) {
                                    dragDownAccum = 0f
                                    goHome()
                                }
                            } else if (available.y < 0f) {
                                dragDownAccum = 0f
                            }
                            return Offset.Zero
                        }
                    }
                }

                val wallpaperBmp = remember(useDark) {
                    val name = if (useDark) "omarchnix-dark.jpg" else "omarchnix-light.jpg"
                    val file = File("/sdcard/Pictures/OmarchnixWallpapers/$name")
                    if (file.exists()) {
                        try {
                            BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
                        } catch (_: Throwable) {
                            null
                        }
                    } else null
                }

                // 0f on Home (sharp wallpaper), smoothly approaches 1f on Calendar/Apps/Notifications (frosted blur)
                val sideProgress = abs(
                    (pagerState.currentPage - 1) + pagerState.currentPageOffsetFraction
                ).coerceIn(0f, 1f)
                val notifBlurProgress by animateFloatAsState(
                    targetValue = if (showNotifications) 1f else 0f,
                    animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                    label = "notifBlur",
                )
                val blurProgress = mathMax(sideProgress, notifBlurProgress)
                val blurRadius = (26f * blurProgress).dp

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(fadeAlpha.value),
                    ) {
                        androidx.compose.animation.Crossfade(
                            targetState = useDark,
                            animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
                            label = "coverWallpaperCrossfade",
                            modifier = Modifier.fillMaxSize(),
                        ) { dark ->
                            val bmp = remember(dark) { MonolithDesign.loadWallpaperBitmap(dark) }
                            if (bmp != null) {
                                // Match the exact zoom & bottom crop of the main screen's wallpaper
                                // (instead of zooming out to fit the shorter cover screen height).
                                val mainAspectScale = remember {
                                    object : ContentScale {
                                        override fun computeScaleFactor(
                                            srcSize: androidx.compose.ui.geometry.Size,
                                            dstSize: androidx.compose.ui.geometry.Size,
                                        ): androidx.compose.ui.layout.ScaleFactor {
                                            val mainHeightRatio = 2992f / 1224f
                                            val virtualMainHeight = dstSize.width * mainHeightRatio
                                            val scale = maxOf(
                                                dstSize.width / srcSize.width,
                                                virtualMainHeight / srcSize.height,
                                            )
                                            return androidx.compose.ui.layout.ScaleFactor(scale, scale)
                                        }
                                    }
                                }
                                Image(
                                    bitmap = bmp,
                                    contentDescription = null,
                                    contentScale = mainAspectScale,
                                    alignment = Alignment.BottomCenter,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .then(if (blurRadius > 0.5.dp) Modifier.blur(blurRadius) else Modifier),
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(MaterialTheme.colorScheme.background),
                                )
                            }
                        }
                        if (blurProgress > 0.01f) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        MaterialTheme.colorScheme.background.copy(
                                            alpha = (if (useDark) 0.30f else 0.34f) * blurProgress,
                                        )
                                    ),
                            )
                        }

                        // Subtle top status-bar gradient scrim (light in Light mode, dark in Dark mode)
                        val topScrimBase = if (useDark) Color(0xFF09090B) else Color(0xFFF7F7F5)
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .height(68.dp)
                                .background(
                                    androidx.compose.ui.graphics.Brush.verticalGradient(
                                        colorStops = arrayOf(
                                            0.0f to topScrimBase.copy(alpha = if (useDark) 0.54f else 0.60f),
                                            0.55f to topScrimBase.copy(alpha = if (useDark) 0.20f else 0.24f),
                                            1.0f to Color.Transparent,
                                        )
                                    )
                                ),
                        )

                        HorizontalPager(
                            state = pagerState,
                            userScrollEnabled = !showNotifications,
                            modifier = Modifier
                                .fillMaxSize()
                                .alpha(1f - notifBlurProgress),
                        ) { page ->
                            when (page) {
                                0 -> Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .nestedScroll(pullDownHomeConnection)
                                        .pointerInput(Unit) {
                                            var downAccum = 0f
                                            detectVerticalDragGestures(
                                                onDragEnd = { downAccum = 0f },
                                                onDragCancel = { downAccum = 0f },
                                            ) { _, dragAmount ->
                                                if (dragAmount > 0f) {
                                                    downAccum += dragAmount
                                                    if (downAccum > 140f) {
                                                        downAccum = 0f
                                                        goHome()
                                                    }
                                                } else {
                                                    downAccum = 0f
                                                }
                                            }
                                        },
                                ) {
                                    CoverCalendarPage()
                                }
                                1 -> Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .pointerInput(Unit) {
                                            var upAccum = 0f
                                            detectVerticalDragGestures(
                                                onDragEnd = { upAccum = 0f },
                                                onDragCancel = { upAccum = 0f },
                                            ) { _, dragAmount ->
                                                if (dragAmount < 0f) {
                                                    upAccum += -dragAmount
                                                    if (upAccum > 120f) {
                                                        upAccum = 0f
                                                        showNotifications = true
                                                    }
                                                } else {
                                                    upAccum = 0f
                                                }
                                            }
                                        },
                                ) {
                                    StarshipPocketHome(
                                        cameraSafeEndPadding = cameraSafeEndPadding,
                                        notifications = notifications,
                                        onOpenNotifications = { showNotifications = true },
                                        onOpenSearch = {
                                            scope.launch { pagerState.animateScrollToPage(2) }
                                        },
                                    )
                                }
                                2 -> Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .nestedScroll(pullDownHomeConnection),
                                ) {
                                    CoverAppsPage()
                                }
                            }
                        }

                        val palomaUi by de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.collectAsState()
                        val palomaDark = de.mm20.launcher2.ui.locals.LocalDarkTheme.current
                        if (palomaUi.overlayVisible) {
                            de.mm20.launcher2.ui.starship.paloma.PalomaPerimeterAura(
                                phase = palomaUi.phase,
                                amplitude = palomaUi.micAmplitude,
                                isDark = palomaDark,
                                topCornerRadius = 0.dp,
                                bottomCornerRadius = 36.dp,
                            )
                            // Contoured cover card: stops cleanly before the camera lenses (`cameraSafeEndPadding`),
                            // with its right border curving gracefully around the circular flash module.
                            val flashContourShape = remember {
                                androidx.compose.foundation.shape.GenericShape { size, _ ->
                                    val w = size.width
                                    val h = size.height
                                    val r = 22f * (w / 220f).coerceIn(0.8f, 1.3f)
                                    val flashR = (h * 0.24f).coerceIn(18f, 34f)
                                    val flashCy = (h * 0.56f).coerceIn(r + flashR + 4f, h - r - flashR - 4f)
                                    val notchDepth = (flashR * 0.85f).coerceAtMost(w * 0.16f)

                                    moveTo(r, 0f)
                                    lineTo(w - r, 0f)
                                    quadraticTo(w, 0f, w, r)
                                    // Right edge down to the flash module curve
                                    lineTo(w, flashCy - flashR)
                                    // Smooth concave contour around the circular flash module
                                    cubicTo(
                                        w, flashCy - flashR * 0.45f,
                                        w - notchDepth, flashCy - flashR * 0.55f,
                                        w - notchDepth, flashCy,
                                    )
                                    cubicTo(
                                        w - notchDepth, flashCy + flashR * 0.55f,
                                        w, flashCy + flashR * 0.45f,
                                        w, flashCy + flashR,
                                    )
                                    // Continue down to bottom-right
                                    lineTo(w, h - r)
                                    quadraticTo(w, h, w - r, h)
                                    // Bottom edge to bottom-left
                                    lineTo(r, h)
                                    quadraticTo(0f, h, 0f, h - r)
                                    // Left edge up to top-left
                                    lineTo(0f, r)
                                    quadraticTo(0f, 0f, r, 0f)
                                    close()
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(start = 10.dp, end = cameraSafeEndPadding, bottom = 10.dp),
                                contentAlignment = Alignment.BottomStart,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(flashContourShape)
                                        .border(
                                            1.dp,
                                            if (palomaDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.12f),
                                            flashContourShape,
                                        ),
                                ) {
                                    de.mm20.launcher2.ui.starship.paloma.PalomaBottomOverlayCard(
                                        ui = palomaUi,
                                        isDark = palomaDark,
                                        onOpenFullApp = {
                                            val chatIntent = Intent(
                                                this@MonolithCoverActivity,
                                                de.mm20.launcher2.ui.starship.paloma.PalomaChatActivity::class.java,
                                            ).apply {
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                            startActivity(chatIntent)
                                            de.mm20.launcher2.ui.starship.paloma.PalomaHarness.dismissOverlay(this@MonolithCoverActivity)
                                        },
                                        onDismiss = {
                                            de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService.stopCapture()
                                            de.mm20.launcher2.ui.starship.paloma.PalomaHarness.dismissOverlay(this@MonolithCoverActivity)
                                        },
                                    )
                                }
                            }
                        }

                        AnimatedVisibility(
                            visible = showNotifications,
                            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 5 },
                            exit = fadeOut(tween(160)) + slideOutVertically(tween(200)) { it / 5 },
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .nestedScroll(pullDownHomeConnection)
                                    .pointerInput(Unit) {
                                        var downAccum = 0f
                                        detectVerticalDragGestures(
                                            onDragEnd = { downAccum = 0f },
                                            onDragCancel = { downAccum = 0f },
                                        ) { _, dragAmount ->
                                            if (dragAmount > 0f) {
                                                downAccum += dragAmount
                                                if (downAccum > 130f) {
                                                    downAccum = 0f
                                                    showNotifications = false
                                                }
                                            } else {
                                                downAccum = 0f
                                            }
                                        }
                                    },
                            ) {
                                CoverNotificationsSheet(
                                    notifications = notifications,
                                    onDismissOne = { n -> notifRepo?.cancelNotification(n) },
                                    onClearAll = {
                                        notifications.filter { it.isClearable }.forEach { n ->
                                            notifRepo?.cancelNotification(n)
                                        }
                                    },
                                    onOpened = { showNotifications = false },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class CoverCalendarEvent(
    val eventId: Long,
    val title: String,
    val beginMs: Long,
    val endMs: Long,
    val allDay: Boolean,
    val colorInt: Int?,
)

@Composable
private fun CoverCalendarPage() {
    val context = LocalContext.current
    val isDark = LocalDarkTheme.current
    val wallInk = MonolithDesign.wallpaperInk(isDark)
    val wallEyebrow = MonolithDesign.wallpaperEyebrow(isDark)
    val cardInk = MonolithDesign.cardInk(isDark)
    val cardMeta = MonolithDesign.cardSecondary(isDark)
    val paperAlpha = if (isDark) 0.62f else 0.70f
    val paperSurface = MonolithDesign.editorialSurface(isDark, alpha = paperAlpha)
    var events by remember { mutableStateOf<List<CoverCalendarEvent>>(emptyList()) }
    LaunchedEffect(Unit) {
        events = withContext(Dispatchers.IO) { queryCoverCalendarEvents(context) }
    }

    val dateHeader = remember {
        SimpleDateFormat("EEEE, MMM d", Locale.getDefault())
            .format(Date())
            .uppercase(Locale.getDefault())
    }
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
    val accent = MaterialTheme.colorScheme.primary

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column {
            Text(
                text = dateHeader,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = OrbMonoFontFamily,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
                letterSpacing = 1.sp,
                color = wallEyebrow,
            )
            Text(
                text = if (events.any { it.beginMs <= todayEndMs }) "Today" else "Upcoming",
                style = MaterialTheme.typography.displaySmall,
                color = wallInk,
            )
        }

        if (events.isEmpty()) {
            LauncherCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .clickable {
                        try {
                            val uri = CalendarContract.CONTENT_URI.buildUpon().appendPath("time").build()
                            context.startActivity(Intent(Intent.ACTION_VIEW, uri).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            })
                        } catch (_: Throwable) {
                        }
                    },
                backgroundOpacity = paperAlpha,
                color = paperSurface,
                shape = RoundedCornerShape(18.dp),
            ) {
                Text(
                    text = "Clear schedule",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cardMeta,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 18.dp),
                )
            }
        } else {
            LauncherCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                backgroundOpacity = paperAlpha,
                color = paperSurface,
                shape = RoundedCornerShape(18.dp),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 6.dp, bottom = 150.dp),
                ) {
                    itemsIndexed(events) { idx, ev ->
                        val barColor = ev.colorInt?.let { Color(it) } ?: accent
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
                                        context.startActivity(Intent(Intent.ACTION_VIEW, uri).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        })
                                    } catch (_: Throwable) {
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(30.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(barColor),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = ev.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = cardInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = timeLabel,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = OrbMonoFontFamily,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = cardMeta,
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

private fun queryCoverCalendarEvents(context: android.content.Context): List<CoverCalendarEvent> {
    fun runQuery(startMs: Long, endMs: Long, limit: Int): List<CoverCalendarEvent> {
        return try {
            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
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
            val out = mutableListOf<CoverCalendarEvent>()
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
                    out.add(CoverCalendarEvent(id, title, begin, end, allDay, color))
                }
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }

    val cal = Calendar.getInstance()
    cal.set(Calendar.HOUR_OF_DAY, 0)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    val startMs = cal.timeInMillis
    cal.add(Calendar.DAY_OF_MONTH, 1)
    val todayEndMs = cal.timeInMillis - 1L
    val today = runQuery(startMs, todayEndMs, 8)
    if (today.isNotEmpty()) return today
    val now = System.currentTimeMillis()
    return runQuery(now, now + 7L * 24L * 60L * 60L * 1000L, 6)
}

private data class CoverAppEntry(
    val label: String,
    val pkg: String,
    val icon: ImageBitmap,
)

@Composable
private fun CoverAppsPage() {
    val context = LocalContext.current
    val isDark = LocalDarkTheme.current
    val wallInk = MonolithDesign.wallpaperInk(isDark)
    val wallEyebrow = MonolithDesign.wallpaperEyebrow(isDark)
    val rule = MonolithDesign.editorialRule(isDark)
    var query by remember { mutableStateOf("") }

    val apps = remember(context, isDark) {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(mainIntent, 0)
            .mapNotNull { ri ->
                val pkg = ri.activityInfo.packageName
                if (pkg == context.packageName) return@mapNotNull null
                val label = ri.loadLabel(pm).toString()
                val bmp = try {
                    MonolithDesign.renderDrawable(ri.loadIcon(pm), pkg, isDark, 128).asImageBitmap()
                } catch (_: Throwable) {
                    return@mapNotNull null
                }
                CoverAppEntry(label, pkg, bmp)
            }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }
    val byPkg = remember(apps) { apps.associateBy { it.pkg } }
    val curatedApps = remember(apps) {
        MonolithDesign.readCuratedPackages(context).mapNotNull { byPkg[it] }
    }
    val curatedSet = remember(curatedApps) { curatedApps.map { it.pkg }.toSet() }
    val otherApps = remember(apps, curatedSet) { apps.filterNot { curatedSet.contains(it.pkg) } }

    val filtered = remember(query, apps) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) apps
        else apps.filter { it.label.lowercase().contains(q) || it.pkg.lowercase().contains(q) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LauncherCard(
            modifier = Modifier.fillMaxWidth(),
            backgroundOpacity = if (isDark) 0.56f else 0.68f,
            shape = RoundedCornerShape(20.dp),
        ) {
            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp)) {
                if (query.isEmpty()) {
                    Text(
                        text = "Search apps…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MonolithDesign.cardSecondary(isDark),
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MonolithDesign.cardInk(isDark),
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(top = 4.dp, bottom = 165.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (query.isBlank() && curatedApps.isNotEmpty()) {
                item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(4) }) {
                    Text(
                        text = "WORKSPACE",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = OrbMonoFontFamily,
                            fontWeight = FontWeight.Medium,
                        ),
                        letterSpacing = 1.sp,
                        color = wallEyebrow,
                        modifier = Modifier.padding(start = 4.dp, top = 2.dp),
                    )
                }
                items(curatedApps, key = { "cur_${it.pkg}" }) { app ->
                    CoverAppTile(app = app, labelColor = wallInk, context = context)
                }
                if (otherApps.isNotEmpty()) {
                    item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(4) }) {
                        Column(
                            modifier = Modifier.padding(top = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            HorizontalDivider(thickness = 1.dp, color = rule)
                            Text(
                                text = "ALL APPS",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = OrbMonoFontFamily,
                                    fontWeight = FontWeight.Medium,
                                ),
                                letterSpacing = 1.sp,
                                color = wallEyebrow,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                    }
                    items(otherApps, key = { it.pkg }) { app ->
                        CoverAppTile(app = app, labelColor = wallInk, context = context)
                    }
                }
            } else {
                items(filtered, key = { it.pkg }) { app ->
                    CoverAppTile(app = app, labelColor = wallInk, context = context)
                }
            }
        }
    }
}

@Composable
private fun CoverAppTile(app: CoverAppEntry, labelColor: Color, context: android.content.Context) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable {
                val launch = context.packageManager.getLaunchIntentForPackage(app.pkg)
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launch)
                }
            }
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Image(
            bitmap = app.icon,
            contentDescription = app.label,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(12.dp)),
        )
        Text(
            text = app.label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Medium,
            ),
            color = labelColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun CoverNotificationsSheet(
    notifications: List<Notification>,
    onDismissOne: (Notification) -> Unit,
    onClearAll: () -> Unit,
    onOpened: () -> Unit,
) {
    val context = LocalContext.current
    val isDark = LocalDarkTheme.current
    val wallInk = MonolithDesign.wallpaperInk(isDark)
    val wallEyebrow = MonolithDesign.wallpaperEyebrow(isDark)
    val cardInk = MonolithDesign.cardInk(isDark)
    val cardMeta = MonolithDesign.cardSecondary(isDark)
    val paperAlpha = if (isDark) 0.64f else 0.72f
    val paperSurface = MonolithDesign.editorialSurface(isDark, alpha = paperAlpha)
    val pm = context.packageManager
    val hasClearable = remember(notifications) { notifications.any { it.isClearable } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Column {
                Text(
                    text = if (notifications.isEmpty()) "ALL CAUGHT UP" else "${notifications.size} UNREAD",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = OrbMonoFontFamily,
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    letterSpacing = 1.sp,
                    color = wallEyebrow,
                )
                Text(
                    text = "Notifications",
                    style = MaterialTheme.typography.displaySmall,
                    color = wallInk,
                )
            }
            if (hasClearable) {
                Text(
                    text = "Clear all",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = wallEyebrow,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onClearAll)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }

        if (notifications.isEmpty()) {
            LauncherCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundOpacity = paperAlpha,
                color = paperSurface,
                shape = RoundedCornerShape(18.dp),
            ) {
                Text(
                    text = "No active notifications",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cardMeta,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 20.dp),
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(top = 2.dp, bottom = 155.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(notifications, key = { _, n -> n.key }) { _, n ->
                    val appLabel = remember(n.packageName) {
                        try {
                            pm.getApplicationLabel(pm.getApplicationInfo(n.packageName, 0)).toString()
                        } catch (_: Throwable) {
                            n.packageName.substringAfterLast('.')
                        }
                    }
                    val appIcon = remember(n.packageName, isDark) {
                        MonolithDesign.loadAppIcon(context, n.packageName, isDark, 96)
                    }
                    val relTime = remember(n.postTime) { formatRelativeTime(n.postTime) }

                    LauncherCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .clickable {
                                try {
                                    val pi = n.contentIntent
                                    if (pi != null) {
                                        pi.send()
                                    } else {
                                        pm.getLaunchIntentForPackage(n.packageName)?.let { launch ->
                                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            context.startActivity(launch)
                                        }
                                    }
                                } catch (_: Throwable) {
                                    pm.getLaunchIntentForPackage(n.packageName)?.let { launch ->
                                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        context.startActivity(launch)
                                    }
                                }
                                onOpened()
                            },
                        backgroundOpacity = paperAlpha,
                        color = paperSurface,
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            if (appIcon != null) {
                                Image(
                                    bitmap = appIcon,
                                    contentDescription = appLabel,
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(RoundedCornerShape(9.dp)),
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = appLabel.uppercase(Locale.getDefault()),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = OrbMonoFontFamily,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        letterSpacing = 0.6.sp,
                                        color = cardMeta,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = relTime,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = OrbMonoFontFamily,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = cardMeta,
                                    )
                                }
                                n.title?.let { title ->
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = cardInk,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                n.text?.let { body ->
                                    Text(
                                        text = body,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cardMeta,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (n.isClearable) {
                                Text(
                                    text = "×",
                                    fontSize = 18.sp,
                                    color = cardMeta.copy(alpha = 0.85f),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { onDismissOne(n) }
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatRelativeTime(postTimeMs: Long): String {
    val diffSec = ((System.currentTimeMillis() - postTimeMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "now"
        diffSec < 3600L -> "${diffSec / 60L}m"
        diffSec < 86400L -> "${diffSec / 3600L}h"
        else -> "${diffSec / 86400L}d"
    }
}
