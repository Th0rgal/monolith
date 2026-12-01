package de.mm20.launcher2.ui.starship.paloma

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.mm20.launcher2.ui.locals.LocalDarkTheme
import de.mm20.launcher2.ui.starship.MonolithDesign
import de.mm20.launcher2.ui.theme.LauncherTheme
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbMonoFontFamily

/**
 * Full-screen thomas.md Warm Paper / Warm Charcoal Paloma Chat App.
 * Launched on KEYCODE_F13 long press or by tapping the Paloma Voice Overlay.
 */
class PalomaChatActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PalomaConfig.prewarmConnections(this)
        setContent {
            LauncherTheme {
                val isDark = LocalDarkTheme.current
                SideEffect {
                    enableEdgeToEdge(
                        statusBarStyle = if (isDark) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                        else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
                        navigationBarStyle = if (isDark) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                        else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
                    )
                }
                PalomaChatScreen(onClose = { finish() })
            }
        }
    }

    override fun onStop() {
        super.onStop()
        PalomaHarness.archiveConversationIfNeeded(this)
    }
}

@Composable
private fun PalomaChatScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val isDark = LocalDarkTheme.current
    val isCoverScreen = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 620
    val ui by PalomaHarness.state.collectAsState()
    var input by remember { mutableStateOf("") }
    var showComposer by remember(isCoverScreen) { mutableStateOf(!isCoverScreen) }
    val listState = rememberLazyListState()

    val bg = if (isDark) Color(0xFF131110) else Color(0xFFFBFAF6)
    val surface = if (isDark) Color(0xFF1B1917) else Color(0xFFFFFFFF)
    val ink = MonolithDesign.cardInk(isDark)
    val meta = MonolithDesign.cardSecondary(isDark)
    val rule = MonolithDesign.editorialRule(isDark)
    val accent = if (isDark) Color(0xFF199E70) else Color(0xFF10855B)

    LaunchedEffect(ui.messages.size) {
        if (ui.messages.isNotEmpty()) {
            listState.animateScrollToItem(ui.messages.lastIndex)
        }
    }

    fun sendCurrent() {
        val text = input.trim()
        if (text.isEmpty()) return
        input = ""
        PalomaHarness.submitPrompt(context, text, showOverlay = false)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        // Editorial Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            Column {
                Text(
                    text = "PALOMA · BUILTIN/FAST",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = OrbMonoFontFamily,
                        fontWeight = FontWeight.Medium,
                    ),
                    letterSpacing = 1.sp,
                    color = meta,
                )
                Text(
                    text = "Paloma",
                    style = MaterialTheme.typography.displaySmall,
                    color = ink,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (isCoverScreen) {
                    val interruptible = ui.isSpeaking || ui.phase != PalomaPhase.Idle
                    Text(
                        text = if (interruptible) "Stop" else "Mic",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = OrbMonoFontFamily,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = if (interruptible) Color(0xFFE05D5D) else accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .border(1.dp, rule, RoundedCornerShape(8.dp))
                            .clickable {
                                if (PalomaHarness.isSpeakingNow() || PalomaHarness.state.value.phase != PalomaPhase.Idle) {
                                    MonolithSpeechService.stopCapture()
                                    PalomaHarness.stopActiveRun()
                                } else {
                                    MonolithSpeechService.captureAndTranscribe(
                                        context = context,
                                        onAmplitude = { amp -> PalomaHarness.updateListening(PalomaHarness.state.value.liveTranscript.ifBlank { "Listening…" }, amp) },
                                        onPartialTranscript = { partial -> PalomaHarness.updateListening(partial, PalomaHarness.state.value.micAmplitude) },
                                        onFinalTranscript = { text -> PalomaHarness.submitPrompt(context, text, showOverlay = false) },
                                        onError = { err -> if (err.isNotBlank()) PalomaHarness.showError(err) else PalomaHarness.stopActiveRun() },
                                    )
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                    Text(
                        text = if (showComposer) "Hide KB" else "Keyboard",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = OrbMonoFontFamily),
                        color = ink,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .border(1.dp, rule, RoundedCornerShape(8.dp))
                            .clickable { showComposer = !showComposer }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                    Text(
                        text = "✕",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = OrbMonoFontFamily),
                        color = meta,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onClose)
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                    )
                } else {
                    Text(
                        text = "New",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = OrbMonoFontFamily),
                        color = meta,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { PalomaHarness.clearConversation(context) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                    Text(
                        text = "Done",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = OrbMonoFontFamily,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = ink,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onClose)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
            }
        }
        HorizontalDivider(thickness = 1.dp, color = rule)

        // Conversation List
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (ui.messages.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier.padding(top = 36.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Ask anything, delegate an Orb mission, or control your Razr.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = meta,
                        )
                        Text(
                            text = "MCPs active: Hindsight · Orb · Phone Control · Web Search",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = OrbMonoFontFamily),
                            color = meta.copy(alpha = 0.75f),
                        )
                    }
                }
            } else {
                items(ui.messages, key = { it.id }) { msg ->
                    ChatMessageRow(msg = msg, ink = ink, meta = meta, surface = surface, rule = rule)
                }
            }

            if (ui.phase == PalomaPhase.Thinking || ui.phase == PalomaPhase.Streaming || ui.phase == PalomaPhase.ControllingPhone) {
                item {
                    if (ui.streamingReply.isNotBlank()) {
                        val codeBg = if (isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.07f)
                        val formatted = remember(ui.streamingReply, isDark) {
                            parsePalomaMarkdown(ui.streamingReply, codeBg)
                        }
                        Text(
                            text = formatted,
                            style = MaterialTheme.typography.bodyLarge,
                            color = ink,
                        )
                    } else {
                        PalomaThinkingDots(color = meta)
                    }
                }
            }
        }

        if (showComposer) {
            HorizontalDivider(thickness = 1.dp, color = rule)

            // Composer
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(surface)
                    .border(1.dp, rule, RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                if (input.isEmpty()) {
                    Text(
                        text = "Message Paloma…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = meta.copy(alpha = 0.7f),
                    )
                }
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = ink),
                    cursorBrush = SolidColor(accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { sendCurrent() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            val micInterruptible = ui.isSpeaking || ui.phase != PalomaPhase.Idle
            Text(
                text = if (micInterruptible) "Stop" else "Mic",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = OrbMonoFontFamily,
                    fontWeight = FontWeight.Medium,
                ),
                color = if (micInterruptible) Color(0xFFE05D5D) else meta,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, rule, RoundedCornerShape(12.dp))
                    .clickable {
                        if (PalomaHarness.isSpeakingNow() || PalomaHarness.state.value.phase != PalomaPhase.Idle) {
                            MonolithSpeechService.stopCapture()
                            PalomaHarness.stopActiveRun()
                        } else {
                            MonolithSpeechService.captureAndTranscribe(
                                context = context,
                                onAmplitude = { amp -> PalomaHarness.updateListening("Listening…", amp) },
                                onFinalTranscript = { text -> PalomaHarness.submitPrompt(context, text, showOverlay = false) },
                                onError = { PalomaHarness.stopActiveRun() },
                            )
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 11.dp),
            )
            Text(
                text = "Send",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = OrbMonoFontFamily,
                    fontWeight = FontWeight.Medium,
                ),
                color = if (isDark) Color(0xFF111318) else Color(0xFFFAFAFA),
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(ink)
                    .clickable { sendCurrent() }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
            )
            }
        }
    }
}

@Composable
private fun ChatMessageRow(
    msg: PalomaMessage,
    ink: Color,
    meta: Color,
    surface: Color,
    rule: Color,
) {
    var showTools by remember { mutableStateOf(false) }
    val isUser = msg.role == "user"

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = if (isUser) "YOU" else "PALOMA",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = OrbMonoFontFamily,
                fontWeight = FontWeight.Medium,
            ),
            letterSpacing = 0.8.sp,
            color = meta,
        )
        val codeBg = ink.copy(alpha = 0.08f)
        val formatted = remember(msg.text, codeBg) {
            if (isUser) androidx.compose.ui.text.AnnotatedString(msg.text)
            else parsePalomaMarkdown(msg.text, codeBg)
        }
        Text(
            text = formatted,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 16.sp,
                lineHeight = 24.sp,
            ),
            color = ink,
        )
        if (msg.tools.isNotEmpty()) {
            Text(
                text = if (showTools) "Hide ${msg.tools.size} tool calls" else "${msg.tools.size} tool call(s) · tap to inspect",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = OrbMonoFontFamily),
                color = meta.copy(alpha = 0.8f),
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { showTools = !showTools }
                    .padding(vertical = 2.dp),
            )
            if (showTools) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(surface)
                        .border(1.dp, rule, RoundedCornerShape(12.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    msg.tools.forEach { t ->
                        Text(
                            text = "${t.name}: ${t.summary}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = OrbMonoFontFamily),
                            color = meta,
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(2.dp))
    }
}
