package de.mm20.launcher2.ui.launcher.scaffold.components

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.mm20.launcher2.ui.component.LauncherCard
import de.mm20.launcher2.ui.ktx.toIntOffset
import de.mm20.launcher2.ui.launcher.scaffold.LauncherScaffoldState
import de.mm20.launcher2.ui.locals.LocalDarkTheme
import de.mm20.launcher2.ui.starship.StarshipLiveState
import de.mm20.launcher2.ui.starship.StarshipShellService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Replaces the stock Google Discover / News left-swipe feed with a calm,
 * frosted-glass "Orb Today" operational panel tailored to Thomas's daily workflow.
 */
internal object FeedComponent : ScaffoldComponent() {

    override val drawBackground: Boolean = true
    override val survivesPause: Boolean = true

    @Composable
    override fun Component(
        modifier: Modifier,
        insets: PaddingValues,
        state: LauncherScaffoldState
    ) {
        val context = LocalContext.current
        val isDark = LocalDarkTheme.current
        val media by StarshipLiveState.media.collectAsState()

        val prefs = remember { context.getSharedPreferences("starship_today", Context.MODE_PRIVATE) }
        var scratchNote by remember { mutableStateOf(prefs.getString("scratch_note", "").orEmpty()) }

        var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
        var batteryPct by remember { mutableIntStateOf(readBatteryPct(context)) }
        LaunchedEffect(Unit) {
            while (true) {
                nowMs = System.currentTimeMillis()
                batteryPct = readBatteryPct(context)
                delay(15_000L)
            }
        }

        val dateHeader = remember(nowMs) {
            SimpleDateFormat("EEEE, MMMM d", Locale.getDefault())
                .format(Date(nowMs))
                .uppercase(Locale.getDefault())
        }
        val timeText = remember(nowMs) {
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(nowMs))
        }

        val green = if (isDark) Color(0xFF199E70) else Color(0xFF10855B)
        val blue = if (isDark) Color(0xFF86AEE4) else Color(0xFF2D6FD1)
        val red = if (isDark) Color(0xFFE05D5D) else Color(0xFFCC3B3B)

        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .padding(insets)
        ) {
            val isWide = maxWidth > maxHeight || maxWidth >= 600.dp
            if (isWide) {
                // Two-column horizontal / foldable layout:
                // Left: Date, Paloma title, battery, media & Quick Note. Right: All clickable controls.
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp, vertical = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(0.44f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column {
                            Text(
                                text = dateHeader,
                                style = MaterialTheme.typography.labelSmall,
                                letterSpacing = 0.8.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "Paloma",
                                style = MaterialTheme.typography.displaySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        LauncherCard(
                            backgroundOpacity = 0.42f,
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(green),
                                )
                                Text(
                                    text = "$timeText · $batteryPct%",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        Text(
                            text = "QUICK NOTE",
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 0.8.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        LauncherCard(
                            modifier = Modifier.fillMaxWidth(),
                            backgroundOpacity = 0.48f,
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                            ) {
                                if (scratchNote.isEmpty()) {
                                    Text(
                                        text = "Jot a quick thought or agent prompt…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                    )
                                }
                                BasicTextField(
                                    value = scratchNote,
                                    onValueChange = {
                                        scratchNote = it
                                        prefs.edit().putString("scratch_note", it).apply()
                                    },
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        color = MaterialTheme.colorScheme.onSurface,
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(84.dp),
                                )
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .weight(0.56f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OrbTodayCard(
                            title = "Ask Paloma",
                            subtitle = "Voice assistant & phone control inside Dynamic Island",
                            dotColor = blue,
                            onClick = {
                                context.startForegroundService(
                                    Intent(context, StarshipShellService::class.java).apply {
                                        action = StarshipShellService.ACTION_VOICE_AGENT
                                    }
                                )
                            },
                        )
                        OrbTodayCard(
                            title = "Scribe",
                            subtitle = "Voice capture, transcription & live translation",
                            dotColor = red,
                            onClick = { launchPackage(context, "com.th0rgal.orbvoice") },
                        )
                        OrbTodayCard(
                            title = "SideSystem",
                            subtitle = "NixOS + Hyprland pocket workstation",
                            dotColor = green,
                            onClick = { launchPackage(context, "com.th0rgal.sidesystem") },
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            QuickPill("ChatGPT", Modifier.weight(1f)) { launchPackage(context, "com.openai.chatgpt") }
                            QuickPill("Gemini", Modifier.weight(1f)) { launchPackage(context, "com.google.android.apps.bard") }
                            QuickPill("Google", Modifier.weight(1f)) { launchPackage(context, "com.android.chrome") }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            QuickPill("Spotify", Modifier.weight(1f)) { launchPackage(context, "com.spotify.music") }
                            QuickPill("YouTube", Modifier.weight(1f)) { launchPackage(context, "com.google.android.youtube") }
                            QuickPill("X", Modifier.weight(1f)) { launchPackage(context, "com.twitter.android") }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            QuickPill("Fonts & Theme", Modifier.weight(1f)) {
                                launchPackage(context, "com.motorola.personalize")
                            }
                            QuickPill("Sync Wallpaper", Modifier.weight(1f)) {
                                context.startForegroundService(
                                    Intent(context, StarshipShellService::class.java).apply {
                                        action = StarshipShellService.ACTION_SYNC_WALLPAPER
                                    }
                                )
                            }
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = dateHeader,
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 0.8.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Paloma",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                LauncherCard(
                    backgroundOpacity = 0.42f,
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(green),
                        )
                        Text(
                            text = "$timeText · $batteryPct%",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            // Live Spotify / Media card when active
            media?.let { m ->
                LauncherCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { launchPackage(context, "com.spotify.music") },
                    backgroundOpacity = 0.50f,
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(blue),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = m.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (m.artist.isNotEmpty()) {
                                Text(
                                    text = m.artist,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Text(
                            text = "⏸",
                            fontSize = 18.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.clickable { m.controller?.transportControls?.pause() },
                        )
                        Text(
                            text = "⏭",
                            fontSize = 18.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clickable { m.controller?.transportControls?.skipToNext() },
                        )
                    }
                }
            }

            // Core personal apps
            OrbTodayCard(
                title = "Ask Paloma",
                subtitle = "Voice assistant & phone control inside Dynamic Island",
                dotColor = blue,
                onClick = {
                    context.startForegroundService(
                        Intent(context, StarshipShellService::class.java).apply {
                            action = StarshipShellService.ACTION_VOICE_AGENT
                        }
                    )
                },
            )

            OrbTodayCard(
                title = "Scribe",
                subtitle = "Voice capture, transcription & live translation",
                dotColor = red,
                onClick = { launchPackage(context, "com.th0rgal.orbvoice") },
            )

            OrbTodayCard(
                title = "SideSystem",
                subtitle = "NixOS + Hyprland pocket workstation",
                dotColor = green,
                onClick = { launchPackage(context, "com.th0rgal.sidesystem") },
            )

            // AI & Media quick strip
            Text(
                text = "ASSISTANTS & MEDIA",
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 0.8.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuickPill("ChatGPT", Modifier.weight(1f)) { launchPackage(context, "com.openai.chatgpt") }
                QuickPill("Gemini", Modifier.weight(1f)) { launchPackage(context, "com.google.android.apps.bard") }
                QuickPill("Google", Modifier.weight(1f)) { launchPackage(context, "com.android.chrome") }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuickPill("Spotify", Modifier.weight(1f)) { launchPackage(context, "com.spotify.music") }
                QuickPill("YouTube", Modifier.weight(1f)) { launchPackage(context, "com.google.android.youtube") }
                QuickPill("X", Modifier.weight(1f)) { launchPackage(context, "com.twitter.android") }
            }

            // Inline Quick Scratchpad Note
            Text(
                text = "QUICK NOTE",
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 0.8.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            LauncherCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundOpacity = 0.48f,
                shape = RoundedCornerShape(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    if (scratchNote.isEmpty()) {
                        Text(
                            text = "Jot a quick thought or agent prompt…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        )
                    }
                    BasicTextField(
                        value = scratchNote,
                        onValueChange = {
                            scratchNote = it
                            prefs.edit().putString("scratch_note", it).apply()
                        },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(72.dp),
                    )
                }
            }

            // System shortcuts
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QuickPill("Fonts & Theme", Modifier.weight(1f)) {
                    launchPackage(context, "com.motorola.personalize")
                }
                QuickPill("Sync Wallpaper", Modifier.weight(1f)) {
                    context.startForegroundService(
                        Intent(context, StarshipShellService::class.java).apply {
                            action = StarshipShellService.ACTION_SYNC_WALLPAPER
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }

    @Composable
    private fun OrbTodayCard(
        title: String,
        subtitle: String,
        dotColor: Color,
        onClick: () -> Unit,
    ) {
        LauncherCard(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClick = onClick),
            backgroundOpacity = 0.48f,
            shape = RoundedCornerShape(16.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    @Composable
    private fun QuickPill(label: String, modifier: Modifier, onClick: () -> Unit) {
        LauncherCard(
            modifier = modifier
                .height(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick),
            backgroundOpacity = 0.44f,
            shape = RoundedCornerShape(12.dp),
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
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
