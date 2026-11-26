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
import de.mm20.launcher2.ui.starship.StarshipShellService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Replaces the stock Google Discover / News left-swipe feed with a calm,
 * frosted-glass Paloma operational panel tailored to Thomas's daily workflow.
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
                // Left: Date, Paloma title, status pill & Quick Note.
                // Right: Clickable actions & assistants.
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp, vertical = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(0.44f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        PalomaHeader(
                            dateHeader = dateHeader,
                            timeText = timeText,
                            batteryPct = batteryPct,
                            dotColor = green,
                            compactStatusBelow = true,
                        )
                        QuickNoteCard(
                            value = scratchNote,
                            minHeightDp = 96,
                            onValueChange = {
                                scratchNote = it
                                prefs.edit().putString("scratch_note", it).apply()
                            },
                        )
                    }

                    Column(
                        modifier = Modifier
                            .weight(0.56f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        PalomaActionsSection(
                            context = context,
                            blue = blue,
                            red = red,
                            green = green,
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    PalomaHeader(
                        dateHeader = dateHeader,
                        timeText = timeText,
                        batteryPct = batteryPct,
                        dotColor = green,
                        compactStatusBelow = false,
                    )

                    PalomaActionsSection(
                        context = context,
                        blue = blue,
                        red = red,
                        green = green,
                    )

                    QuickNoteCard(
                        value = scratchNote,
                        minHeightDp = 76,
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
    private fun PalomaHeader(
        dateHeader: String,
        timeText: String,
        batteryPct: Int,
        dotColor: Color,
        compactStatusBelow: Boolean,
    ) {
        if (compactStatusBelow) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = dateHeader,
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 0.9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Paloma",
                        style = MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                StatusChip(timeText = timeText, batteryPct = batteryPct, dotColor = dotColor)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = dateHeader,
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 0.9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Paloma",
                        style = MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                StatusChip(timeText = timeText, batteryPct = batteryPct, dotColor = dotColor)
            }
        }
    }

    @Composable
    private fun StatusChip(timeText: String, batteryPct: Int, dotColor: Color) {
        LauncherCard(
            backgroundOpacity = 0.42f,
            shape = RoundedCornerShape(999.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    text = "$timeText · $batteryPct%",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }

    @Composable
    private fun PalomaActionsSection(
        context: Context,
        blue: Color,
        red: Color,
        green: Color,
    ) {
        // Primary assistant action
        PalomaActionCard(
            title = "Ask Paloma",
            subtitle = "Voice assistant & phone control",
            dotColor = blue,
            onClick = {
                context.startForegroundService(
                    Intent(context, StarshipShellService::class.java).apply {
                        action = StarshipShellService.ACTION_VOICE_AGENT
                    }
                )
            },
        )

        // Compact 2-column core workstation tools
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CompactToolCard(
                title = "Scribe",
                subtitle = "Voice & notes",
                dotColor = red,
                modifier = Modifier.weight(1f),
                onClick = { launchPackage(context, "com.th0rgal.orbvoice") },
            )
            CompactToolCard(
                title = "SideSystem",
                subtitle = "NixOS desktop",
                dotColor = green,
                modifier = Modifier.weight(1f),
                onClick = { launchPackage(context, "com.th0rgal.sidesystem") },
            )
        }

        // Assistants quick strip
        Text(
            text = "ASSISTANTS",
            style = MaterialTheme.typography.labelSmall,
            letterSpacing = 0.9.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QuickPill("ChatGPT", Modifier.weight(1f)) { launchPackage(context, "com.openai.chatgpt") }
            QuickPill("Gemini", Modifier.weight(1f)) { launchPackage(context, "com.google.android.apps.bard") }
            QuickPill("Browser", Modifier.weight(1f)) { launchPackage(context, "com.android.chrome") }
        }

        // Subtle system utilities
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            QuickPill("Theme", Modifier.weight(1f)) {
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

    @Composable
    private fun QuickNoteCard(
        value: String,
        minHeightDp: Int,
        onValueChange: (String) -> Unit,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "QUICK NOTE",
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 0.9.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LauncherCard(
                modifier = Modifier.fillMaxWidth(),
                backgroundOpacity = 0.44f,
                shape = RoundedCornerShape(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    if (value.isEmpty()) {
                        Text(
                            text = "Jot a quick thought or prompt…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        )
                    }
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(minHeightDp.dp),
                    )
                }
            }
        }
    }

    @Composable
    private fun PalomaActionCard(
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
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    @Composable
    private fun CompactToolCard(
        title: String,
        subtitle: String,
        dotColor: Color,
        modifier: Modifier = Modifier,
        onClick: () -> Unit,
    ) {
        LauncherCard(
            modifier = modifier
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClick = onClick),
            backgroundOpacity = 0.44f,
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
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
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    @Composable
    private fun QuickPill(label: String, modifier: Modifier, onClick: () -> Unit) {
        LauncherCard(
            modifier = modifier
                .height(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick),
            backgroundOpacity = 0.40f,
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
                    softWrap = false,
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
