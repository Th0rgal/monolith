package de.mm20.launcher2.ui.starship.paloma

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.mm20.launcher2.ui.locals.LocalDarkTheme
import de.mm20.launcher2.ui.starship.MonolithDesign
import de.mm20.launcher2.ui.theme.LauncherTheme
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbMonoFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen thomas.md Warm Paper / Warm Charcoal Paloma Chat App.
 * Launched on KEYCODE_F13 long press or by tapping the Paloma Voice Overlay.
 */
class PalomaChatActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PalomaHarness.ensureLoaded(this)
        PalomaConfig.prewarmConnections(this)
        val initialSharedUris = extractSharedUris(intent)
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
                PalomaChatScreen(
                    initialSharedUris = initialSharedUris,
                    onClose = { finish() },
                )
            }
        }
    }

    override fun onStop() {
        super.onStop()
        PalomaHarness.archiveConversationIfNeeded(this)
    }

    @Suppress("DEPRECATION")
    private fun extractSharedUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                listOfNotNull(uri)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                uris?.filterNotNull().orEmpty()
            }
            else -> emptyList()
        }
    }
}

@Composable
private fun PalomaChatScreen(
    initialSharedUris: List<Uri> = emptyList(),
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val isDark = LocalDarkTheme.current
    val isCoverScreen = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 620
    val ui by PalomaHarness.state.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var pendingAttachments by remember { mutableStateOf<List<PalomaAttachment>>(emptyList()) }
    var importingAttachments by remember { mutableStateOf(false) }
    var attachMenuExpanded by remember { mutableStateOf(false) }
    var showComposer by remember(isCoverScreen) { mutableStateOf(!isCoverScreen) }
    var modelMenuExpanded by remember { mutableStateOf(false) }
    var sessionMenuExpanded by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val bg = if (isDark) Color(0xFF131110) else Color(0xFFFBFAF6)
    val surface = if (isDark) Color(0xFF1B1917) else Color(0xFFFFFFFF)
    val ink = MonolithDesign.cardInk(isDark)
    val meta = MonolithDesign.cardSecondary(isDark)
    val rule = MonolithDesign.editorialRule(isDark)
    val accent = if (isDark) Color(0xFF199E70) else Color(0xFF10855B)
    val obliteratedTint = if (isDark) Color(0xFFE58A6E) else Color(0xFFB5492B)

    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val remaining = (PalomaAttachments.MAX_ATTACHMENTS_PER_MESSAGE - pendingAttachments.size).coerceAtLeast(0)
        if (remaining <= 0) return
        val batch = uris.take(remaining)
        importingAttachments = true
        coroutineScope.launch {
            val imported = withContext(Dispatchers.IO) {
                batch.mapNotNull { uri -> PalomaAttachments.importFromUri(context, uri) }
            }
            if (imported.isNotEmpty()) {
                pendingAttachments = (pendingAttachments + imported)
                    .take(PalomaAttachments.MAX_ATTACHMENTS_PER_MESSAGE)
            }
            importingAttachments = false
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(PalomaAttachments.MAX_ATTACHMENTS_PER_MESSAGE),
    ) { uris ->
        importUris(uris)
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        importUris(uris)
    }

    LaunchedEffect(initialSharedUris) {
        if (initialSharedUris.isNotEmpty()) {
            importUris(initialSharedUris)
        }
    }

    LaunchedEffect(ui.messages.size, ui.activeSessionId) {
        if (ui.messages.isNotEmpty()) {
            listState.animateScrollToItem(ui.messages.lastIndex)
        }
    }

    fun sendCurrent() {
        val text = input.trim()
        val attachmentsToSend = pendingAttachments
        if (text.isEmpty() && attachmentsToSend.isEmpty()) return
        input = ""
        pendingAttachments = emptyList()
        // Typed messages in PalomaChatActivity stay silent (text-only reply, no TTS audio).
        PalomaHarness.submitPrompt(
            context = context,
            rawPrompt = text,
            showOverlay = false,
            speak = false,
            attachments = attachmentsToSend,
        )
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
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Top bar: Left = Model selector (PALOMA · BUILTIN/FAST ▾) | Right = Session selector (SESSIONS ▾)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Left: Model selector (persisted per session)
                Box {
                    val isObliterated = ui.activeModel.equals(PalomaModels.OBLITERATED_MODEL, ignoreCase = true)
                    Text(
                        text = "PALOMA · ${ui.activeModel.uppercase()} ▾",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = OrbMonoFontFamily,
                            fontWeight = FontWeight.Medium,
                        ),
                        letterSpacing = 0.8.sp,
                        color = if (isObliterated) obliteratedTint else meta,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .border(
                                width = 1.dp,
                                color = if (isObliterated) obliteratedTint.copy(alpha = 0.45f) else rule,
                                shape = RoundedCornerShape(6.dp),
                            )
                            .clickable { modelMenuExpanded = true }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    DropdownMenu(
                        expanded = modelMenuExpanded,
                        onDismissRequest = { modelMenuExpanded = false },
                        modifier = Modifier
                            .background(surface)
                            .border(1.dp, rule, RoundedCornerShape(8.dp)),
                    ) {
                        PalomaModels.OPTIONS.forEach { opt ->
                            val selected = ui.activeModel.equals(opt.id, ignoreCase = true)
                            val optTint = if (opt.id == PalomaModels.OBLITERATED_MODEL) obliteratedTint else accent
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(
                                            text = if (selected) "● ${opt.label}" else opt.label,
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontFamily = OrbMonoFontFamily,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            ),
                                            color = if (selected) optTint else ink,
                                        )
                                        Text(
                                            text = opt.subtitle,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = meta,
                                        )
                                    }
                                },
                                onClick = {
                                    modelMenuExpanded = false
                                    PalomaHarness.setSessionModel(context, opt.id)
                                },
                            )
                        }
                    }
                }

                // Right: Session selector (parallel to model selector)
                Box {
                    val sessionBadge = if (ui.sessions.size > 1) {
                        "SESSIONS (${ui.sessions.size}) ▾"
                    } else {
                        "SESSIONS ▾"
                    }
                    Text(
                        text = sessionBadge,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = OrbMonoFontFamily,
                            fontWeight = FontWeight.Medium,
                        ),
                        letterSpacing = 0.8.sp,
                        color = meta,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .border(1.dp, rule, RoundedCornerShape(6.dp))
                            .clickable { sessionMenuExpanded = true }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    DropdownMenu(
                        expanded = sessionMenuExpanded,
                        onDismissRequest = { sessionMenuExpanded = false },
                        modifier = Modifier
                            .widthIn(min = 240.dp, max = 310.dp)
                            .background(surface)
                            .border(1.dp, rule, RoundedCornerShape(8.dp)),
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "+ New session",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontFamily = OrbMonoFontFamily,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = accent,
                                )
                            },
                            onClick = {
                                sessionMenuExpanded = false
                                PalomaHarness.createNewSession(context)
                            },
                        )
                        if (ui.sessions.isNotEmpty()) {
                            HorizontalDivider(thickness = 1.dp, color = rule)
                        }
                        ui.sessions.take(15).forEach { sess ->
                            val isActive = sess.id == ui.activeSessionId
                            val isSessionOblit = sess.model.equals(PalomaModels.OBLITERATED_MODEL, ignoreCase = true)
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                            Text(
                                                text = if (isActive) "● ${sess.title}" else sess.title,
                                                style = MaterialTheme.typography.bodyMedium.copy(
                                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                                ),
                                                color = if (isActive) ink else ink.copy(alpha = 0.85f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val metaParts = buildList {
                                                add(formatRelativeSessionAge(sess.updatedAtMs))
                                                add("${sess.messageCount} msg")
                                                if (isSessionOblit || sess.model != PalomaModels.DEFAULT_MODEL) {
                                                    add(sess.model)
                                                }
                                            }.joinToString(" · ")
                                            Text(
                                                text = metaParts,
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = OrbMonoFontFamily),
                                                color = if (isSessionOblit) obliteratedTint else meta,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (ui.sessions.size > 1) {
                                            Text(
                                                text = "✕",
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = OrbMonoFontFamily),
                                                color = meta.copy(alpha = 0.7f),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .clickable {
                                                        PalomaHarness.deleteSession(context, sess.id)
                                                    }
                                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                },
                                onClick = {
                                    sessionMenuExpanded = false
                                    PalomaHarness.selectSession(context, sess.id)
                                },
                            )
                        }
                    }
                }
            }

            // Title + action buttons row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = "Paloma",
                    style = MaterialTheme.typography.displaySmall,
                    color = ink,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (isCoverScreen) {
                        Text(
                            text = if (ui.phase == PalomaPhase.Listening) "Stop" else "Mic",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = OrbMonoFontFamily,
                                fontWeight = FontWeight.Medium,
                            ),
                            color = if (ui.phase == PalomaPhase.Listening) Color(0xFFE05D5D) else accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, rule, RoundedCornerShape(8.dp))
                                .clickable {
                                    if (ui.phase == PalomaPhase.Listening) {
                                        MonolithSpeechService.stopCapture()
                                        PalomaHarness.stopActiveRun()
                                    } else {
                                        MonolithSpeechService.captureAndTranscribe(
                                            context = context,
                                            onAmplitude = { amp -> PalomaHarness.updateListening(PalomaHarness.state.value.liveTranscript.ifBlank { "Listening…" }, amp) },
                                            onPartialTranscript = { partial -> PalomaHarness.updateListening(partial, PalomaHarness.state.value.micAmplitude) },
                                            onFinalTranscript = { text -> PalomaHarness.submitPrompt(context, text, showOverlay = false, speak = true) },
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
                                .clickable { PalomaHarness.createNewSession(context) }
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

            if (pendingAttachments.isNotEmpty() || importingAttachments) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items(pendingAttachments, key = { it.id }) { att ->
                        PendingAttachmentChip(
                            attachment = att,
                            surface = surface,
                            ink = ink,
                            meta = meta,
                            rule = rule,
                            onRemove = {
                                pendingAttachments = pendingAttachments.filterNot { it.id == att.id }
                                coroutineScope.launch(Dispatchers.IO) {
                                    PalomaAttachments.deleteLocalFile(att)
                                }
                            },
                        )
                    }
                    if (importingAttachments) {
                        item(key = "importing") {
                            Text(
                                text = "Attaching…",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = OrbMonoFontFamily),
                                color = meta,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(surface)
                                    .border(1.dp, rule, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }

            // Composer
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
            Box {
                val canAttachMore = pendingAttachments.size < PalomaAttachments.MAX_ATTACHMENTS_PER_MESSAGE
                Text(
                    text = "+",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = OrbMonoFontFamily,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = if (canAttachMore) ink else meta.copy(alpha = 0.45f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, rule, RoundedCornerShape(12.dp))
                        .clickable(enabled = canAttachMore) { attachMenuExpanded = true }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                )
                DropdownMenu(
                    expanded = attachMenuExpanded,
                    onDismissRequest = { attachMenuExpanded = false },
                    modifier = Modifier.background(surface),
                ) {
                    DropdownMenuItem(
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "Photos from library",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ink,
                                )
                                Text(
                                    text = "Up to ${PalomaAttachments.MAX_ATTACHMENTS_PER_MESSAGE} images",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = OrbMonoFontFamily),
                                    color = meta,
                                )
                            }
                        },
                        onClick = {
                            attachMenuExpanded = false
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "Files",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ink,
                                )
                                Text(
                                    text = "PDF, code, text, documents",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = OrbMonoFontFamily),
                                    color = meta,
                                )
                            }
                        },
                        onClick = {
                            attachMenuExpanded = false
                            filePickerLauncher.launch(arrayOf("*/*"))
                        },
                    )
                }
            }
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
                        text = if (pendingAttachments.isNotEmpty()) "Add a note or send…" else "Message Paloma…",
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
            Text(
                text = if (ui.phase == PalomaPhase.Listening) "Stop" else "Mic",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = OrbMonoFontFamily,
                    fontWeight = FontWeight.Medium,
                ),
                color = if (ui.phase == PalomaPhase.Listening) Color(0xFFE05D5D) else meta,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, rule, RoundedCornerShape(12.dp))
                    .clickable {
                        if (ui.phase == PalomaPhase.Listening) {
                            MonolithSpeechService.stopCapture()
                            PalomaHarness.stopActiveRun()
                        } else {
                            MonolithSpeechService.captureAndTranscribe(
                                context = context,
                                onAmplitude = { amp -> PalomaHarness.updateListening("Listening…", amp) },
                                onFinalTranscript = { text -> PalomaHarness.submitPrompt(context, text, showOverlay = false, speak = true) },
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
        if (msg.attachments.isNotEmpty()) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(msg.attachments, key = { it.id }) { att ->
                    SentAttachmentCard(
                        attachment = att,
                        surface = surface,
                        ink = ink,
                        meta = meta,
                        rule = rule,
                    )
                }
            }
        }
        if (msg.text.isNotBlank()) {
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
        }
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

@Composable
private fun PendingAttachmentChip(
    attachment: PalomaAttachment,
    surface: Color,
    ink: Color,
    meta: Color,
    rule: Color,
    onRemove: () -> Unit,
) {
    if (attachment.isImage) {
        val thumb by produceState<ImageBitmap?>(initialValue = null, key1 = attachment.localPath) {
            value = withContext(Dispatchers.IO) {
                PalomaAttachments.loadThumbnail(attachment.localPath, maxEdgePx = 220)?.asImageBitmap()
            }
        }
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(surface)
                .border(1.dp, rule, RoundedCornerShape(10.dp)),
        ) {
            val bmp = thumb
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = attachment.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = "IMG",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = OrbMonoFontFamily),
                    color = meta,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            Text(
                text = "✕",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = OrbMonoFontFamily,
                    fontSize = 10.sp,
                ),
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.68f))
                    .clickable(onClick = onRemove)
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
    } else {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(surface)
                .border(1.dp, rule, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.widthIn(max = 150.dp)) {
                Text(
                    text = attachment.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = PalomaAttachments.formatSize(attachment.sizeBytes),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = OrbMonoFontFamily),
                    color = meta,
                    maxLines = 1,
                )
            }
            Text(
                text = "✕",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = OrbMonoFontFamily),
                color = meta,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onRemove)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun SentAttachmentCard(
    attachment: PalomaAttachment,
    surface: Color,
    ink: Color,
    meta: Color,
    rule: Color,
) {
    if (attachment.isImage) {
        val thumb by produceState<ImageBitmap?>(initialValue = null, key1 = attachment.localPath) {
            value = withContext(Dispatchers.IO) {
                PalomaAttachments.loadThumbnail(attachment.localPath, maxEdgePx = 420)?.asImageBitmap()
            }
        }
        Box(
            modifier = Modifier
                .size(136.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(surface)
                .border(1.dp, rule, RoundedCornerShape(12.dp)),
        ) {
            val bmp = thumb
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = attachment.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = attachment.displayName,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = OrbMonoFontFamily),
                    color = meta,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(8.dp),
                )
            }
        }
    } else {
        Column(
            modifier = Modifier
                .widthIn(max = 220.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(surface)
                .border(1.dp, rule, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = attachment.displayName,
                style = MaterialTheme.typography.labelMedium,
                color = ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = PalomaAttachments.formatSize(attachment.sizeBytes),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = OrbMonoFontFamily),
                color = meta,
                maxLines = 1,
            )
        }
    }
}

private fun formatRelativeSessionAge(updatedAtMs: Long): String {
    val diffSec = ((System.currentTimeMillis() - updatedAtMs).coerceAtLeast(0L)) / 1000L
    return when {
        diffSec < 60L -> "now"
        diffSec < 3600L -> "${diffSec / 60L}m"
        diffSec < 86400L -> "${diffSec / 3600L}h"
        else -> "${diffSec / 86400L}d"
    }
}
