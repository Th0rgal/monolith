package de.mm20.launcher2.ui.launcher.scaffold.components

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import de.mm20.launcher2.ui.component.LauncherCard
import de.mm20.launcher2.ui.ktx.toIntOffset
import de.mm20.launcher2.ui.launcher.scaffold.LauncherScaffoldState
import de.mm20.launcher2.ui.locals.LocalDarkTheme
import de.mm20.launcher2.ui.starship.MonolithDesign
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbMonoFontFamily

private data class CuratedAppInfo(
    val key: String,
    val pkg: String,
    val className: String? = null,
    val label: String,
    val icon: ImageBitmap,
)

/**
 * Normal-launcher curated app page on the right screen (swipe left from Home).
 * Lets the user choose, add, remove, and reorder exactly which apps live here.
 */
internal object CuratedAppsComponent : ScaffoldComponent() {

    override val drawBackground: Boolean = false
    override val survivesPause: Boolean = true
    override val hasIme: Boolean = true

    internal var editMode by mutableStateOf(false)
        private set
    internal var showPicker by mutableStateOf(false)
        private set
    internal var pickerQuery by mutableStateOf("")
        private set
    internal var onPickerSubmitFirstMatch: (() -> Unit)? = null

    internal fun openPickerFromSearchBar() {
        showPicker = true
    }

    internal fun updatePickerQuery(query: String) {
        pickerQuery = query
        if (query.isNotEmpty() && !showPicker) {
            showPicker = true
        }
    }

    internal fun closePicker(state: LauncherScaffoldState? = null) {
        showPicker = false
        pickerQuery = ""
        if (state != null) {
            state.isSearchBarFocused = false
        }
    }

    internal fun exitEditMode(state: LauncherScaffoldState? = null) {
        closePicker(state)
        editMode = false
    }

    private const val PREFS_NAME = "monolith_curated_apps"
    private const val KEY_PACKAGES = "pinned_packages"

    private val DEFAULT_SEED_PACKAGES = listOf(
        "com.th0rgal.orbvoice",
        "sh.sandboxed.dashboard.preview",
        "com.th0rgal.sidesystem",
        "com.motorola.camera5",
        "com.spotify.music",
        "com.google.android.calendar",
        "com.android.chrome",
        "com.android.settings",
    )

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    override fun Component(
        modifier: Modifier,
        insets: PaddingValues,
        state: LauncherScaffoldState,
    ) {
        val context = LocalContext.current
        val isDark = LocalDarkTheme.current
        val prefs = remember { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

        val allInstalled = remember(context, isDark) { loadAllLauncherApps(context, isDark) }
        val byKey = remember(allInstalled) { allInstalled.associateBy { it.key } }

        var pinnedPkgs by remember(allInstalled) {
            val saved = prefs.getString(KEY_PACKAGES, null)
            val initial = if (saved != null) {
                saved.split(",").filter { it.isNotBlank() && byKey.containsKey(it) }
            } else {
                DEFAULT_SEED_PACKAGES.filter { byKey.containsKey(it) }
            }
            mutableStateOf(initial)
        }

        fun persist(updated: List<String>) {
            pinnedPkgs = updated
            prefs.edit().putString(KEY_PACKAGES, updated.joinToString(",")).apply()
        }

        val focusManager = LocalFocusManager.current

        BackHandler(enabled = showPicker || editMode) {
            if (showPicker) {
                closePicker(state)
                focusManager.clearFocus()
            } else {
                exitEditMode(state)
                focusManager.clearFocus()
            }
        }

        val pinnedApps = remember(pinnedPkgs, byKey) {
            pinnedPkgs.mapNotNull { byKey[it] }
        }

        val hairline = if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)
        val wallInk = MonolithDesign.wallpaperInk(isDark)
        val wallEyebrow = MonolithDesign.wallpaperEyebrow(isDark)

        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .background(MonolithDesign.pageFrostVeil(isDark))
                .padding(insets),
        ) {
            val columns = if (maxWidth > maxHeight || maxWidth >= 600.dp) 6 else 4

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                // Header: subtle title + Edit / + Add actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = if (editMode) "TAP × TO REMOVE · + TO ADD" else "WORKSPACE",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = OrbMonoFontFamily,
                                fontWeight = FontWeight.Medium,
                            ),
                            letterSpacing = 1.sp,
                            color = wallEyebrow,
                        )
                        Text(
                            text = "Apps",
                            style = MaterialTheme.typography.displaySmall,
                            color = wallInk,
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (editMode || pinnedApps.isEmpty()) {
                            LauncherCard(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable { showPicker = true },
                                backgroundOpacity = 0.46f,
                                shape = RoundedCornerShape(999.dp),
                            ) {
                                Text(
                                    text = "+ Add",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                        LauncherCard(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable {
                                    if (editMode) {
                                        exitEditMode(state)
                                        focusManager.clearFocus()
                                    } else {
                                        editMode = true
                                    }
                                },
                            backgroundOpacity = 0.40f,
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Text(
                                text = if (editMode) "Done" else "Edit",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }

                if (pinnedApps.isEmpty()) {
                    LauncherCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .clickable { showPicker = true },
                        backgroundOpacity = 0.46f,
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Choose your apps",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Tap to pick which apps live on this screen",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(columns),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        itemsIndexed(pinnedApps, key = { _, app -> app.key }) { idx, app ->
                            Column(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .combinedClickable(
                                        onClick = {
                                            if (!editMode) {
                                                launchApp(context, app)
                                            }
                                        },
                                        onLongClick = {
                                            if (editMode) {
                                                exitEditMode(state)
                                                focusManager.clearFocus()
                                            } else {
                                                editMode = true
                                            }
                                        },
                                    )
                                    .padding(vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(contentAlignment = Alignment.TopEnd) {
                                    Image(
                                        bitmap = app.icon,
                                        contentDescription = app.label,
                                        modifier = Modifier
                                            .size(56.dp)
                                            .clip(RoundedCornerShape(15.dp)),
                                    )
                                    if (editMode) {
                                        Box(
                                            modifier = Modifier
                                                .offset(x = 5.dp, y = (-5).dp)
                                                .size(20.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f))
                                                .border(1.dp, hairline, CircleShape)
                                                .clickable {
                                                    persist(pinnedPkgs.filterNot { it == app.key })
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = "×",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = app.label,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    color = wallInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                )
                                if (editMode) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (idx > 0) {
                                            Text(
                                                text = "‹",
                                                fontSize = 15.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .clickable {
                                                        val list = pinnedPkgs.toMutableList()
                                                        val tmp = list[idx - 1]
                                                        list[idx - 1] = list[idx]
                                                        list[idx] = tmp
                                                        persist(list)
                                                    }
                                                    .padding(horizontal = 4.dp),
                                            )
                                        }
                                        if (idx < pinnedApps.lastIndex) {
                                            Text(
                                                text = "›",
                                                fontSize = 15.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .clickable {
                                                        val list = pinnedPkgs.toMutableList()
                                                        val tmp = list[idx + 1]
                                                        list[idx + 1] = list[idx]
                                                        list[idx] = tmp
                                                        persist(list)
                                                    }
                                                    .padding(horizontal = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Frosted app picker overlay
            AnimatedVisibility(
                visible = showPicker,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                val filteredApps = remember(pickerQuery, allInstalled) {
                    val q = pickerQuery.trim().lowercase()
                    if (q.isEmpty()) allInstalled
                    else allInstalled.filter {
                        it.label.lowercase().contains(q) || it.key.lowercase().contains(q)
                    }
                }
                DisposableEffect(filteredApps, pinnedPkgs) {
                    onPickerSubmitFirstMatch = {
                        val candidate = filteredApps.firstOrNull { !pinnedPkgs.contains(it.key) }
                            ?: filteredApps.firstOrNull()
                        if (candidate != null) {
                            if (!pinnedPkgs.contains(candidate.key)) {
                                persist(pinnedPkgs + candidate.key)
                            }
                            pickerQuery = ""
                        }
                    }
                    onDispose {
                        onPickerSubmitFirstMatch = null
                    }
                }
                AppPickerSheet(
                    filteredApps = filteredApps,
                    query = pickerQuery,
                    onQueryChange = { pickerQuery = it },
                    showInlineFilter = !editMode,
                    selectedPkgs = pinnedPkgs.toSet(),
                    onToggle = { pkg ->
                        val next = if (pinnedPkgs.contains(pkg)) {
                            pinnedPkgs.filterNot { it == pkg }
                        } else {
                            pinnedPkgs + pkg
                        }
                        persist(next)
                    },
                    onClose = {
                        closePicker(state)
                        focusManager.clearFocus()
                    },
                )
            }
        }
    }

    @Composable
    private fun AppPickerSheet(
        filteredApps: List<CuratedAppInfo>,
        query: String,
        onQueryChange: (String) -> Unit,
        showInlineFilter: Boolean,
        selectedPkgs: Set<String>,
        onToggle: (String) -> Unit,
        onClose: () -> Unit,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
                .clickable(onClick = onClose)
                .padding(horizontal = 16.dp, vertical = 20.dp),
        ) {
            LauncherCard(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(enabled = false, onClick = {}),
                backgroundOpacity = 0.94f,
                shape = RoundedCornerShape(22.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Choose apps",
                            style = MaterialTheme.typography.displaySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Done",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onClose)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }

                    if (showInlineFilter) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            if (query.isEmpty()) {
                                Text(
                                    text = "Filter apps…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            BasicTextField(
                                value = query,
                                onValueChange = onQueryChange,
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        items(filteredApps, key = { it.key }) { app ->
                            val checked = selectedPkgs.contains(app.key)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onToggle(app.key) }
                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Image(
                                    bitmap = app.icon,
                                    contentDescription = app.label,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(RoundedCornerShape(10.dp)),
                                )
                                Text(
                                    text = app.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (checked) MaterialTheme.colorScheme.primary
                                            else Color.Transparent,
                                        )
                                        .border(
                                            width = 1.5.dp,
                                            color = if (checked) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                                            shape = CircleShape,
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (checked) {
                                        Text(
                                            text = "✓",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onPrimary,
                                        )
                                    }
                                }
                            }
                            HorizontalDivider(
                                thickness = 1.dp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f),
                            )
                        }
                    }
                }
            }
        }
    }

    private fun loadAllLauncherApps(context: Context, isDark: Boolean): List<CuratedAppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .mapNotNull { ri ->
                val pkg = ri.activityInfo.packageName
                val cls = ri.activityInfo.name
                val isOwnPkg = pkg == context.packageName
                // Skip only the Home launcher activity itself; include built-in apps like Relay & Wallpapers
                if (isOwnPkg && cls.endsWith(".LauncherActivity")) return@mapNotNull null
                val key = if (isOwnPkg) "$pkg/$cls" else pkg
                val label = ri.loadLabel(pm).toString()
                val bmp = try {
                    MonolithDesign.renderDrawable(ri.loadIcon(pm), pkg, isDark, 144).asImageBitmap()
                } catch (_: Throwable) {
                    return@mapNotNull null
                }
                CuratedAppInfo(
                    key = key,
                    pkg = pkg,
                    className = if (isOwnPkg) cls else null,
                    label = label,
                    icon = bmp,
                )
            }
            .distinctBy { it.key }
            .sortedBy { it.label.lowercase() }
    }

    private fun launchApp(context: Context, app: CuratedAppInfo) {
        try {
            val intent = if (!app.className.isNullOrBlank()) {
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(ComponentName(app.pkg, app.className))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            } else {
                context.packageManager.getLaunchIntentForPackage(app.pkg)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            if (intent != null) {
                context.startActivity(intent)
            }
        } catch (_: Throwable) {
        }
    }

    @SuppressLint("ModifierFactoryExtensionFunction")
    override fun homePageModifier(
        state: LauncherScaffoldState,
        defaultModifier: Modifier,
    ): Modifier {
        return defaultModifier
            .offset {
                state.currentOffset.toIntOffset()
            }
            .alpha(1f - state.currentProgress)
    }

    override suspend fun onDismiss(state: LauncherScaffoldState) {
        exitEditMode(state)
        super.onDismiss(state)
    }
}
