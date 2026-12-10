package de.mm20.launcher2.ui.launcher

import android.app.WallpaperManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.ui.draw.blur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.ui.draw.blur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import de.mm20.launcher2.ktx.isAtLeastApiLevel
import de.mm20.launcher2.preferences.GestureAction
import de.mm20.launcher2.preferences.SearchBarColors
import de.mm20.launcher2.preferences.SearchBarStyle
import de.mm20.launcher2.preferences.SystemBarColors
import de.mm20.launcher2.preferences.WidgetScreenTarget
import de.mm20.launcher2.search.SavableSearchable
import de.mm20.launcher2.ui.base.BaseActivity
import de.mm20.launcher2.ui.base.ProvideCompositionLocals
import de.mm20.launcher2.ui.component.NavBarEffects
import de.mm20.launcher2.ui.ktx.animateTo
import de.mm20.launcher2.ui.launcher.scaffold.Gesture
import de.mm20.launcher2.ui.launcher.scaffold.LauncherScaffold
import de.mm20.launcher2.ui.launcher.scaffold.ScaffoldAnimation
import de.mm20.launcher2.ui.launcher.scaffold.ScaffoldConfiguration
import de.mm20.launcher2.ui.launcher.scaffold.ScaffoldGesture
import de.mm20.launcher2.ui.launcher.scaffold.SearchBarPosition
import de.mm20.launcher2.ui.launcher.scaffold.components.ClockAndWidgetsHomeComponent
import de.mm20.launcher2.ui.launcher.scaffold.components.ClockHomeComponent
import de.mm20.launcher2.ui.launcher.scaffold.components.CuratedAppsComponent
import de.mm20.launcher2.ui.launcher.scaffold.components.DismissComponent
import de.mm20.launcher2.ui.launcher.scaffold.components.FeedComponent
import de.mm20.launcher2.ui.launcher.scaffold.components.LaunchComponent
import de.mm20.launcher2.ui.launcher.scaffold.components.LauncherSettingsComponent
import de.mm20.launcher2.ui.launcher.scaffold.components.NotificationsComponent
import de.mm20.launcher2.ui.launcher.scaffold.components.PowerMenuComponent
import de.mm20.launcher2.ui.launcher.scaffold.components.QuickSettingsComponent
import de.mm20.launcher2.ui.launcher.scaffold.components.RecentsComponent
import de.mm20.launcher2.ui.launcher.scaffold.components.ScreenOffComponent
import de.mm20.launcher2.ui.launcher.scaffold.components.SearchComponent
import de.mm20.launcher2.ui.launcher.scaffold.components.SecretComponent
import de.mm20.launcher2.ui.launcher.scaffold.components.WidgetsComponent
import de.mm20.launcher2.ui.launcher.sheets.LauncherBottomSheetManager
import de.mm20.launcher2.ui.launcher.sheets.LauncherBottomSheets
import de.mm20.launcher2.ui.launcher.sheets.LocalBottomSheetManager
import de.mm20.launcher2.ui.launcher.transitions.EnterHomeTransition
import de.mm20.launcher2.ui.launcher.transitions.EnterHomeTransitionManager
import de.mm20.launcher2.ui.launcher.transitions.LocalEnterHomeTransitionManager
import de.mm20.launcher2.ui.locals.LocalDarkTheme
import de.mm20.launcher2.ui.locals.LocalPreferDarkContentOverWallpaper
import de.mm20.launcher2.ui.locals.LocalSnackbarHostState
import de.mm20.launcher2.ui.locals.LocalWallpaperColors
import de.mm20.launcher2.ui.locals.LocalWindowSize
import de.mm20.launcher2.ui.overlays.OverlayHost
import de.mm20.launcher2.ui.theme.LauncherTheme
import de.mm20.launcher2.ui.theme.wallpaperColorsAsState


abstract class SharedLauncherActivity(
    private val mode: LauncherActivityMode
) : BaseActivity() {

    private val viewModel: LauncherScaffoldVM by viewModels()

    internal val enterHomeTransitionManager = EnterHomeTransitionManager()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        if (isAtLeastApiLevel(29)) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        super.onCreate(savedInstanceState)

        if (savedInstanceState != null) {
            pauseOnHome = savedInstanceState.getBoolean("pauseOnHome")
            pauseTime = savedInstanceState.getLong("pauseTime")
            isNewIntent = savedInstanceState.getBoolean("isNewIntent")
        }

        val wallpaperManager = WallpaperManager.getInstance(this)

        val windowSize = Resources.getSystem().displayMetrics.let {
            Size(it.widthPixels.toFloat(), it.heightPixels.toFloat())
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)

        viewModel.setSystemInDarkMode(resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)

        val bottomSheetManager = LauncherBottomSheetManager(this)

        setContent {
            val snackbarHostState = remember { SnackbarHostState() }
            val wallpaperColors by wallpaperColorsAsState()
            val dimBackground by viewModel.dimBackground.collectAsState()
            val preferDarkOverWallpaper = !dimBackground &&
                (!androidx.compose.foundation.isSystemInDarkTheme() || wallpaperColors.supportsDarkText)
            CompositionLocalProvider(
                LocalEnterHomeTransitionManager provides enterHomeTransitionManager,
                LocalWindowSize provides windowSize,
                LocalSnackbarHostState provides snackbarHostState,
                LocalWallpaperColors provides wallpaperColors,
                LocalPreferDarkContentOverWallpaper provides preferDarkOverWallpaper,
                LocalBottomSheetManager provides bottomSheetManager,
            ) {
                LauncherTheme {
                    ProvideCompositionLocals {
                        val statusBarColor by viewModel.statusBarColor.collectAsState()
                        val navBarColor by viewModel.navBarColor.collectAsState()

                        val chargingAnimation by viewModel.chargingAnimation.collectAsState()

                        val darkTheme = LocalDarkTheme.current
                        val preferDarkSystemIcons = !darkTheme || wallpaperColors.supportsDarkText
                        val lightStatus =
                            !dimBackground && (statusBarColor == SystemBarColors.Dark || statusBarColor == SystemBarColors.Auto && preferDarkSystemIcons)
                        val lightNav =
                            !dimBackground && (navBarColor == SystemBarColors.Dark || navBarColor == SystemBarColors.Auto && preferDarkSystemIcons)

                        val hideStatus by viewModel.hideStatusBar.collectAsState()
                        val hideNav by viewModel.hideNavBar.collectAsState()
                        val bottomSearchBar by viewModel.bottomSearchBar.collectAsState()
                        val reverseSearchResults by viewModel.reverseSearchResults.collectAsState()
                        val fixedSearchBar by viewModel.fixedSearchBar.collectAsState()
                        val gestures by viewModel.gestureState.collectAsState()
                        val searchBarStyle by viewModel.searchBarStyle.collectAsState()
                        val searchBarColor by viewModel.searchBarColor.collectAsState()
                        val searchBarAutofocus by viewModel.autoFocusSearch.collectAsState(false)
                        val widgetsOnHomeScreen by viewModel.widgetsOnHomeScreen.collectAsState()
                        val wallpaperBlur by viewModel.wallpaperBlur.collectAsState()
                        val wallpaperBlurRadius by viewModel.wallpaperBlurRadius.collectAsState()

                        val fixedRotation by viewModel.fixedRotation.collectAsState()

                        val backgroundColor = MaterialTheme.colorScheme.surfaceContainer

                        if (gestures == null || widgetsOnHomeScreen == null) return@ProvideCompositionLocals

                        LaunchedEffect(Unit) {
                            try {
                                startForegroundService(
                                    Intent(
                                        this@SharedLauncherActivity,
                                        de.mm20.launcher2.ui.starship.StarshipShellService::class.java
                                    )
                                )
                            } catch (_: Throwable) {
                            }
                        }

                        LaunchedEffect(fixedRotation) {
                            requestedOrientation = if (fixedRotation) {
                                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                            } else {
                                ActivityInfo.SCREEN_ORIENTATION_USER
                            }
                        }

                        val darkSearchBar = LocalPreferDarkContentOverWallpaper.current
                                && searchBarColor == SearchBarColors.Auto || searchBarColor == SearchBarColors.Dark

                        /*LaunchedEffect(dimBackground && darkTheme) {
                            if (dimBackground && darkTheme) {
                                val windowAttributes = window.attributes
                                windowAttributes.flags =
                                    windowAttributes.flags or WindowManager.LayoutParams.FLAG_DIM_BEHIND
                                window.attributes = windowAttributes
                                window.setDimAmount(0.3f)
                            } else {
                                val windowAttributes = window.attributes
                                windowAttributes.flags =
                                    windowAttributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
                                window.attributes = windowAttributes
                                window.setDimAmount(0f)
                            }
                        }*/

                        val enterTransitionProgress = remember { mutableStateOf(100f) }
                        var enterTransition by remember {
                            mutableStateOf<EnterHomeTransition?>(
                                null
                            )
                        }

                        val animMotionSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
                        LaunchedEffect(null) {
                            enterHomeTransitionManager
                                .currentTransition
                                .flowWithLifecycle(lifecycle, Lifecycle.State.RESUMED)
                                .collect {
                                    if (it != null) {
                                        enterTransitionProgress.value = 0f
                                        enterTransition = it
                                        enterTransitionProgress.animateTo(
                                            100f,
                                            animationSpec = animMotionSpec
                                        )
                                        enterTransition = null
                                    }
                                }
                        }

                        OverlayHost(
                            modifier = Modifier
                                .background(
                                    if (dimBackground && darkTheme) Color(0f, 0f, 0f, 0.3f)
                                    else Color.Transparent
                                )
                                .fillMaxSize(),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            if (chargingAnimation == true) {
                                NavBarEffects(modifier = Modifier.fillMaxSize())
                            }

                            val config = remember(
                                mode,
                                reverseSearchResults,
                                bottomSearchBar,
                                fixedSearchBar,
                                gestures,
                                searchBarStyle,
                                darkSearchBar,
                                backgroundColor,
                                lightStatus,
                                lightNav,
                                hideStatus,
                                hideNav,
                                widgetsOnHomeScreen,
                                searchBarAutofocus,
                                wallpaperBlur,
                                wallpaperBlurRadius,
                            ) {
                                if (mode == LauncherActivityMode.Assistant) {
                                    val searchComponent = SearchComponent(
                                        reverse = reverseSearchResults,
                                        openKeyboard = searchBarAutofocus,
                                    )
                                    val swipeUpSpotlightComponent = SearchComponent(
                                        reverse = reverseSearchResults,
                                        openKeyboard = false,
                                    )
                                    val dismissComponent =
                                        DismissComponent(this@SharedLauncherActivity)
                                    ScaffoldConfiguration(
                                        homeComponent = searchComponent,
                                        searchComponent = searchComponent,
                                        swipeDown = ScaffoldGesture(
                                            component = dismissComponent,
                                            animation = ScaffoldAnimation.Push
                                        ),
                                        swipeUp = ScaffoldGesture(
                                            component = dismissComponent,
                                            animation = ScaffoldAnimation.Push
                                        ),
                                        fixedSearchBar = fixedSearchBar,
                                        searchBarStyle = SearchBarStyle.Solid,
                                        searchBarPosition = if (bottomSearchBar) SearchBarPosition.Bottom else SearchBarPosition.Top,
                                        finishOnBack = true,
                                        backgroundColor = backgroundColor,
                                    )
                                } else {
                                    // Spotlight / search gestures (swipe-up drawer included) focus
                                    // the search bar and open the IME only when Settings → Search →
                                    // "Open keyboard" is on.
                                    val searchComponent = SearchComponent(
                                        reverse = reverseSearchResults,
                                        openKeyboard = searchBarAutofocus,
                                    )
                                    val swipeUpSpotlightComponent = SearchComponent(
                                        reverse = reverseSearchResults,
                                        openKeyboard = searchBarAutofocus,
                                    )

                                    fun getScaffoldGesture(
                                        action: GestureAction?,
                                        searchable: SavableSearchable?,
                                        gesture: Gesture
                                    ): ScaffoldGesture? {
                                        return when (action) {
                                            is GestureAction.Search -> ScaffoldGesture(
                                                component = searchComponent,
                                                animation = when (gesture) {
                                                    Gesture.SwipeDown -> ScaffoldAnimation.Rubberband
                                                    Gesture.LongPress -> ScaffoldAnimation.ZoomIn
                                                    Gesture.DoubleTap -> ScaffoldAnimation.ZoomIn
                                                    else -> ScaffoldAnimation.Push
                                                },
                                            )

                                            is GestureAction.Widgets ->
                                                if (widgetsOnHomeScreen == true && action.target == WidgetScreenTarget.Default) {
                                                    null
                                                } else {
                                                    ScaffoldGesture(
                                                        component = WidgetsComponent.forTarget(
                                                            action.target
                                                        ),
                                                        animation = if (gesture.orientation == null) ScaffoldAnimation.ZoomIn else ScaffoldAnimation.Push,
                                                    )
                                                }

                                            is GestureAction.Notifications -> ScaffoldGesture(
                                                component = NotificationsComponent,
                                                animation = if (gesture.orientation == null) ScaffoldAnimation.ZoomIn else ScaffoldAnimation.Push,
                                            )

                                            is GestureAction.QuickSettings -> ScaffoldGesture(
                                                component = QuickSettingsComponent,
                                                animation = if (gesture.orientation == null) ScaffoldAnimation.ZoomIn else ScaffoldAnimation.Push,
                                            )

                                            is GestureAction.Recents -> ScaffoldGesture(
                                                component = RecentsComponent,
                                                animation = if (gesture.orientation == null) ScaffoldAnimation.ZoomIn else ScaffoldAnimation.Push,
                                            )

                                            is GestureAction.PowerMenu -> ScaffoldGesture(
                                                component = PowerMenuComponent,
                                                animation = if (gesture.orientation == null) ScaffoldAnimation.ZoomIn else ScaffoldAnimation.Push,
                                            )

                                            is GestureAction.ScreenLock -> ScaffoldGesture(
                                                component = ScreenOffComponent,
                                                animation = if (gesture.orientation == null) ScaffoldAnimation.ZoomIn else ScaffoldAnimation.Push,
                                            )

                                            is GestureAction.Feed -> ScaffoldGesture(
                                                component = FeedComponent,
                                                animation = if (gesture.orientation == null) ScaffoldAnimation.ZoomIn else ScaffoldAnimation.Push,
                                            )

                                            is GestureAction.Launch if (searchable != null) -> ScaffoldGesture(
                                                component = LaunchComponent(
                                                    this@SharedLauncherActivity,
                                                    searchable
                                                ),
                                                animation = if (gesture.orientation == null) ScaffoldAnimation.ZoomIn else ScaffoldAnimation.Push,
                                            )

                                            is GestureAction.LauncherSettings -> ScaffoldGesture(
                                                component = LauncherSettingsComponent(this@SharedLauncherActivity),
                                                animation = if (gesture.orientation == null) ScaffoldAnimation.ZoomIn else ScaffoldAnimation.Push,
                                            )

                                            else -> null
                                        }
                                    }

                                    val gestures = gestures!!

                                    val config = ScaffoldConfiguration(
                                        homeComponent = if (widgetsOnHomeScreen == true) {
                                            ClockAndWidgetsHomeComponent
                                        } else {
                                            ClockHomeComponent
                                        },
                                        searchComponent = searchComponent,
                                        swipeUp = ScaffoldGesture(
                                            component = swipeUpSpotlightComponent,
                                            animation = ScaffoldAnimation.Push,
                                        ),
                                        swipeDown = getScaffoldGesture(
                                            gestures.swipeDownAction,
                                            gestures.swipeDownApp,
                                            Gesture.SwipeDown,
                                        ),
                                        swipeLeft = ScaffoldGesture(
                                            component = CuratedAppsComponent,
                                            animation = ScaffoldAnimation.Push,
                                        ),
                                        swipeRight = getScaffoldGesture(
                                            gestures.swipeRightAction,
                                            gestures.swipeRightApp,
                                            Gesture.SwipeRight,
                                        ),
                                        doubleTap = getScaffoldGesture(
                                            gestures.doubleTapAction,
                                            gestures.doubleTapApp,
                                            Gesture.DoubleTap,
                                        ),
                                        longPress = getScaffoldGesture(
                                            gestures.longPressAction,
                                            gestures.longPressApp,
                                            Gesture.LongPress,
                                        ),
                                        homeButton = getScaffoldGesture(
                                            gestures.homeButtonAction,
                                            gestures.homeButtonApp,
                                            Gesture.HomeButton,
                                        ),
                                        fixedSearchBar = fixedSearchBar,
                                        searchBarStyle = searchBarStyle,
                                        searchBarPosition = if (bottomSearchBar) SearchBarPosition.Bottom else SearchBarPosition.Top,
                                        darkStatusBarIcons = lightStatus,
                                        darkNavBarIcons = lightNav,
                                        backgroundColor = backgroundColor,
                                        showStatusBar = !hideStatus,
                                        showNavBar = !hideNav,
                                        darkSearchBar = darkSearchBar,
                                        wallpaperBlurRadius = if (wallpaperBlur) wallpaperBlurRadius.dp else 0.dp,
                                    )

                                    if (config.isUseless()) config.copy(
                                        homeComponent = SecretComponent,
                                    ) else config
                                }
                            }

                            androidx.compose.foundation.layout.BoxWithConstraints(
                                modifier = Modifier.fillMaxSize()
                            ) {
                                val cutoutPad = androidx.compose.foundation.layout.WindowInsets.displayCutout.asPaddingValues()
                                val cutoutBottom = cutoutPad.calculateBottomPadding()
                                val cutoutEnd = cutoutPad.calculateEndPadding(androidx.compose.ui.platform.LocalLayoutDirection.current)
                                val isWideScreen = maxWidth >= 640.dp
                                val isCoverScreen = !isWideScreen &&
                                    (maxHeight < 620.dp || maxWidth < 380.dp || cutoutBottom > 0.dp)
                                val cameraSafeEndPadding = androidx.compose.ui.unit.max(230.dp, cutoutEnd + 14.dp)
                                var coverSearchOpen by remember { mutableStateOf(false) }

                                if (isCoverScreen && !coverSearchOpen) {
                                    de.mm20.launcher2.ui.starship.StarshipPocketHome(
                                        cameraSafeEndPadding = cameraSafeEndPadding,
                                        onOpenSearch = { coverSearchOpen = true },
                                    )
                                    val coverPalomaUi by de.mm20.launcher2.ui.starship.paloma.PalomaHarness.state.collectAsState()
                                    if (coverPalomaUi.overlayVisible) {
                                        de.mm20.launcher2.ui.starship.paloma.PalomaPerimeterAura(
                                            phase = coverPalomaUi.phase,
                                            amplitude = coverPalomaUi.micAmplitude,
                                            isDark = LocalDarkTheme.current,
                                        )
                                        androidx.compose.foundation.layout.Box(
                                            modifier = Modifier.fillMaxSize(),
                                            contentAlignment = androidx.compose.ui.Alignment.BottomCenter,
                                        ) {
                                            de.mm20.launcher2.ui.starship.paloma.PalomaBottomOverlayCard(
                                                ui = coverPalomaUi,
                                                isDark = LocalDarkTheme.current,
                                                onOpenFullApp = {
                                                    val chatIntent = android.content.Intent(
                                                        this@SharedLauncherActivity,
                                                        de.mm20.launcher2.ui.starship.paloma.PalomaChatActivity::class.java,
                                                    ).apply {
                                                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    }
                                                    startActivity(chatIntent)
                                                    de.mm20.launcher2.ui.starship.paloma.PalomaHarness.dismissOverlay(this@SharedLauncherActivity)
                                                },
                                                onDismiss = {
                                                    de.mm20.launcher2.ui.starship.paloma.MonolithSpeechService.stopCapture()
                                                    de.mm20.launcher2.ui.starship.paloma.PalomaHarness.dismissOverlay(this@SharedLauncherActivity)
                                                },
                                            )
                                        }
                                    }
                                } else {
                                    // Live wallpaper backdrop registered as Haze source so frosted
                                    // glass cards on Home (bottom dock bar, search bar) blur the
                                    // exact wallpaper pixels behind them, AND full-screen blur
                                    // engages smoothly on Search, Apps, and Today.
                                    val wallpaperHazeState = rememberHazeState()
                                    val homeBlurProgress by de.mm20.launcher2.ui.starship.MonolithDesign.homeBlurProgress.collectAsState()
                                    val homeBlurRadius = (28f * homeBlurProgress.coerceIn(0f, 1f)).dp
                                    // When the system wallpaper already is the Monolith wallpaper (live engine
                                    // or our pre-framed static bitmap), Home lets it show through and only
                                    // records this copy as the Haze/blur source: no second full-screen
                                    // wallpaper draw, and Recents shows the very same pixels.
                                    val systemIsMonolith by systemShowsMonolithWallpaper
                                    val composeWallAlpha = if (systemIsMonolith) {
                                        (homeBlurProgress * 1.4f).coerceIn(0f, 1f)
                                    } else {
                                        1f
                                    }
                                    androidx.compose.foundation.layout.Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .graphicsLayer { alpha = composeWallAlpha }
                                            .hazeSource(state = wallpaperHazeState)
                                    ) {
                                        androidx.compose.animation.Crossfade(
                                            targetState = LocalDarkTheme.current,
                                            animationSpec = androidx.compose.animation.core.tween(
                                                durationMillis = 380,
                                                easing = androidx.compose.animation.core.FastOutSlowInEasing,
                                            ),
                                            label = "homeWallpaperCrossfade",
                                            modifier = Modifier.fillMaxSize(),
                                        ) { dark ->
                                            val bmp = remember(dark) {
                                                de.mm20.launcher2.ui.starship.MonolithDesign.loadWallpaperBitmap(dark)
                                            }
                                            if (bmp != null) {
                                                val framing = remember(dark, wallpaperResumeTick.intValue) {
                                                    de.mm20.launcher2.ui.starship.CoverWallpaperPrefs.loadMain(this@SharedLauncherActivity, dark)
                                                }
                                                val nativeBmp = remember(bmp) { bmp.asAndroidBitmap() }
                                                val matrix = remember { android.graphics.Matrix() }
                                                val paint = remember {
                                                    android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
                                                }
                                                androidx.compose.foundation.Canvas(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .then(if (homeBlurRadius > 0.5.dp) Modifier.blur(homeBlurRadius) else Modifier),
                                                ) {
                                                    // Same framing as the system wallpaper, so the frosted
                                                    // glass samples exactly the pixels behind it.
                                                    de.mm20.launcher2.ui.starship.CoverWallpaperPrefs.framingMatrix(
                                                        nativeBmp.width, nativeBmp.height,
                                                        size.width, size.height, framing, matrix,
                                                    )
                                                    drawIntoCanvas {
                                                        it.nativeCanvas.drawColor(android.graphics.Color.BLACK)
                                                        it.nativeCanvas.drawBitmap(nativeBmp, matrix, paint)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    CompositionLocalProvider(
                                        de.mm20.launcher2.ui.starship.LocalWallpaperHazeState provides wallpaperHazeState
                                    ) {
                                        LauncherScaffold(
                                            config = config,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .graphicsLayer {
                                                    scaleX =
                                                        0.5f + enterTransitionProgress.value * 0.005f
                                                    scaleY =
                                                        0.5f + enterTransitionProgress.value * 0.005f
                                                    alpha = enterTransitionProgress.value * 0.01f
                                                }
                                        )
                                    }
                                }

                                // Subtle top status-bar gradient scrim so status bar time & icons
                                // stay crisp over bright/busy wallpaper details (inverted per theme).
                                val scrimBase = if (LocalDarkTheme.current) {
                                    androidx.compose.ui.graphics.Color(0xFF09090B)
                                } else {
                                    androidx.compose.ui.graphics.Color(0xFFF7F7F5)
                                }
                                androidx.compose.foundation.layout.Box(
                                    modifier = Modifier
                                        .align(androidx.compose.ui.Alignment.TopCenter)
                                        .fillMaxWidth()
                                        .height(80.dp)
                                        .background(
                                            androidx.compose.ui.graphics.Brush.verticalGradient(
                                                colorStops = arrayOf(
                                                    0.0f to scrimBase.copy(alpha = if (LocalDarkTheme.current) 0.58f else 0.80f),
                                                    0.52f to scrimBase.copy(alpha = if (LocalDarkTheme.current) 0.24f else 0.38f),
                                                    1.0f to androidx.compose.ui.graphics.Color.Transparent,
                                                )
                                            )
                                        )
                                )
                            }

                            SnackbarHost(
                                snackbarHostState,
                                modifier = Modifier
                                    .navigationBarsPadding()
                                    .imePadding()
                            )
                            enterTransition?.let {
                                if (it.startBounds == null || it.targetBounds == null) return@let
                                val dX = it.startBounds.center.x - it.targetBounds.center.x
                                val dY = it.startBounds.center.y - it.targetBounds.center.y
                                val s =
                                    (it.startBounds.minDimension / it.targetBounds.minDimension - 1f) * 0.5f
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .graphicsLayer {
                                            val p = (enterTransitionProgress.value * 0.01f)
                                            transformOrigin = TransformOrigin.Center
                                            translationX = it.targetBounds.left + dX * (1 - p)
                                            translationY = it.targetBounds.top + dY * (1 - p)
                                            alpha = p
                                            scaleX = 1f + s * (1 - p)
                                            scaleY = 1f + s * (1 - p)
                                        }) {
                                    it.icon?.invoke(
                                        IntOffset(
                                            dX,
                                            dY
                                        )
                                    ) { enterTransitionProgress.value * 0.01f }
                                }
                            }
                            LauncherBottomSheets()
                        }
                    }
                }
            }
        }
    }

    var pauseTime = 0L

    /**
     * True if the scaffold was on home screen when the activity was paused.
     */
    var pauseOnHome = false
    var isNewIntent = false
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        isNewIntent = true
    }

    private val systemShowsMonolithWallpaper = mutableStateOf(false)
    private val wallpaperResumeTick = androidx.compose.runtime.mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        wallpaperResumeTick.intValue++
        systemShowsMonolithWallpaper.value =
            de.mm20.launcher2.ui.starship.CoverWallpaperPrefs.systemShowsMonolithWallpaper(this)
    }

    override fun onPause() {
        super.onPause()
        isNewIntent = false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("pauseOnHome", pauseOnHome)
        outState.putBoolean("isNewIntent", isNewIntent)
        outState.putLong("pauseTime", pauseTime)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val windowController = WindowCompat.getInsetsController(window, window.decorView.rootView)
        windowController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    enum class LauncherActivityMode {
        Launcher,
        Assistant
    }
}
