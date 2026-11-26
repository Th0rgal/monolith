package de.mm20.launcher2.ui.launcher.widgets.clock.parts

import android.content.Context
import android.content.Intent
import android.graphics.drawable.AdaptiveIconDrawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import kotlin.math.ceil
import kotlin.math.sqrt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import de.mm20.launcher2.preferences.ui.UiSettings
import de.mm20.launcher2.searchable.PinnedLevel
import de.mm20.launcher2.services.favorites.FavoritesService
import de.mm20.launcher2.ui.component.LauncherCard
import de.mm20.launcher2.ui.launcher.search.common.grid.SearchResultGrid
import de.mm20.launcher2.widgets.CalendarWidget
import de.mm20.launcher2.widgets.WidgetRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

private val DEFAULT_STARSHIP_DOCK_PACKAGES = listOf(
    "com.th0rgal.orbvoice",
    "com.motorola.camera5",
    "com.spotify.music",
    "com.google.android.youtube",
    "com.twitter.android",
)

class FavoritesPartProvider : PartProvider, KoinComponent {

    private val favoritesService: FavoritesService by inject()
    private val widgetRepository: WidgetRepository by inject()
    private val uiSettings: UiSettings by inject()

    override fun getRanking(context: Context): Flow<Int> = flow {
        emit(Int.MAX_VALUE)
    }

    @Composable
    override fun Component(compactLayout: Boolean) {
        val context = LocalContext.current
        val columns by remember {
            uiSettings.gridSettings.map {
                it.columnCount
            }
        }.collectAsState(5)
        val dockRows by uiSettings.dockRows.collectAsState(1)
        val excludeCalendar by remember { widgetRepository.exists(CalendarWidget.Type) }.collectAsState(
            true
        )

        val favorites by remember(columns, dockRows, excludeCalendar) {
            favoritesService.getFavorites(
                excludeTypes = if (excludeCalendar) listOf("calendar", "tag") else listOf("tag"),
                minPinnedLevel = PinnedLevel.FrequentlyUsed,
                limit = columns * dockRows
            )
        }.collectAsState(emptyList())

        if (favorites.isNotEmpty()) {
            if (compactLayout) {
                val squareCols = ceil(sqrt(favorites.size.toDouble())).toInt().coerceIn(2, 3)
                LauncherCard(
                    modifier = Modifier.width((squareCols * 68 + 24).dp),
                    backgroundOpacity = 0.35f,
                    shape = RoundedCornerShape(28.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .wrapContentHeight()
                            .padding(10.dp),
                    ) {
                        SearchResultGrid(
                            items = favorites,
                            showLabels = false,
                            columns = squareCols,
                            transitionKey = null,
                        )
                    }
                }
            } else {
                LauncherCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    backgroundOpacity = 0.35f,
                    shape = RoundedCornerShape(28.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .wrapContentHeight()
                            .padding(vertical = 8.dp, horizontal = 6.dp)
                    ) {
                        SearchResultGrid(
                            items = favorites,
                            showLabels = false,
                            columns = columns.coerceAtMost(favorites.size),
                            transitionKey = null,
                        )
                    }
                }
            }
        } else {
            // Default curated 5-app iOS/Orb frosted dock with theme-adaptive icon tiles
            val iconTileBg = MaterialTheme.colorScheme.surfaceContainerHigh
            val iconTileBorder = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
            val iconFgTint = MaterialTheme.colorScheme.onSurface
            val defaultApps = remember(context) {
                val pm = context.packageManager
                DEFAULT_STARSHIP_DOCK_PACKAGES.mapNotNull { pkg ->
                    val intent = pm.getLaunchIntentForPackage(pkg) ?: return@mapNotNull null
                    val raw = try {
                        pm.getApplicationIcon(pkg)
                    } catch (_: Throwable) {
                        null
                    } ?: return@mapNotNull null
                    val adaptive = raw as? AdaptiveIconDrawable
                    val mono = adaptive?.monochrome
                    val (bmp, isMono) = when {
                        mono != null -> mono.toBitmap(144, 144).asImageBitmap() to true
                        adaptive?.foreground != null -> adaptive.foreground.toBitmap(144, 144).asImageBitmap() to false
                        else -> raw.toBitmap(144, 144).asImageBitmap() to false
                    }
                    Triple(pkg, intent, bmp to isMono)
                }
            }
            if (defaultApps.isEmpty()) return

            @Composable
            fun ThemedDockIcon(pkg: String, intent: Intent, bmp: androidx.compose.ui.graphics.ImageBitmap, isMono: Boolean, tileDp: Int) {
                Box(
                    modifier = Modifier
                        .size(tileDp.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(iconTileBg)
                        .border(1.dp, iconTileBorder, RoundedCornerShape(14.dp))
                        .clickable {
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(intent)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = bmp,
                        contentDescription = pkg,
                        colorFilter = if (isMono) ColorFilter.tint(iconFgTint) else null,
                        modifier = Modifier.size((tileDp - 8).dp),
                    )
                }
            }

            if (compactLayout) {
                // Landscape right-side square frosted app pad (3x2 / 2x3 balanced grid)
                val gridCols = if (defaultApps.size <= 4) 2 else 3
                LauncherCard(
                    modifier = Modifier.wrapContentSize(),
                    backgroundOpacity = 0.35f,
                    shape = RoundedCornerShape(28.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        defaultApps.chunked(gridCols).forEach { rowApps ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                rowApps.forEach { (pkg, intent, pair) ->
                                    ThemedDockIcon(pkg, intent, pair.first, pair.second, 52)
                                }
                            }
                        }
                    }
                }
            } else {
                LauncherCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    backgroundOpacity = 0.35f,
                    shape = RoundedCornerShape(28.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        defaultApps.forEach { (pkg, intent, pair) ->
                            ThemedDockIcon(pkg, intent, pair.first, pair.second, 50)
                        }
                    }
                }
            }
        }
    }
}
