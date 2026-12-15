package de.mm20.launcher2.ui.starship.relay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.util.Base64
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbBodyFontFamily
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbDisplaySerifFontFamily
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbMonoFontFamily
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import de.mm20.launcher2.ui.R
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class RelayPalette(
    val isDark: Boolean,
    val bg: Color,
    val surface: Color,
    val surfaceHover: Color,
    val border: Color,
    val divider: Color,
    val fgStrong: Color,
    val fgMuted: Color,
    val fgSubtle: Color,
    val blue: Color,
    val red: Color,
    val amber: Color,
    val green: Color,
    val unreadMeBubble: Color,
    val unseenSenderBubble: Color,
    val unseenSenderDot: Color,
    val readIncomingBubble: Color,
    val outgoingBubble: Color,
    val outgoingBorder: Color,
)

private fun relayPalette(isDark: Boolean): RelayPalette = if (isDark) {
    RelayPalette(
        isDark = true,
        bg = Color(0xFF141414),
        surface = Color(0xFF1A1A1D),
        surfaceHover = Color(0xFF232327),
        border = Color(0xFF28282D),
        divider = Color(0xFF212125),
        fgStrong = Color(0xFFF4F4F5),
        fgMuted = Color(0xFF94949B),
        fgSubtle = Color(0xFF66666D),
        blue = Color(0xFF86AEE4),
        red = Color(0xFFE05D5D),
        amber = Color(0xFFE5A43B),
        green = Color(0xFF199E70),
        // Calm slate-blue tint for messages unread by Thomas
        unreadMeBubble = Color(0xFF182436),
        // Subtle elevated slate for messages read by Thomas, unseen by sender
        unseenSenderBubble = Color(0xFF222228),
        unseenSenderDot = Color(0xFFA1A1AA),
        // Clean Obsidian card for incoming messages
        readIncomingBubble = Color(0xFF1B1B1F),
        // Distinct elevated charcoal + hairline border so outgoing pops immediately
        outgoingBubble = Color(0xFF292930),
        outgoingBorder = Color(0xFF393943),
    )
} else {
    RelayPalette(
        isDark = false,
        bg = Color(0xFFF5F6F8),
        surface = Color(0xFFFFFFFF),
        surfaceHover = Color(0xFFECEEF2),
        border = Color(0xFFDCE0E6),
        divider = Color(0xFFE6E9EF),
        fgStrong = Color(0xFF111318),
        fgMuted = Color(0xFF5A6070),
        fgSubtle = Color(0xFF8890A0),
        blue = Color(0xFF2D6FD1),
        red = Color(0xFFCC3B3B),
        amber = Color(0xFFD08312),
        green = Color(0xFF10855B),
        // Calm sky tint for messages unread by Thomas
        unreadMeBubble = Color(0xFFEAF2FE),
        // Subtle cool tint for messages read by Thomas, unseen by sender
        unseenSenderBubble = Color(0xFFEDEFF4),
        unseenSenderDot = Color(0xFF949CAE),
        // Crisp white card for incoming messages
        readIncomingBubble = Color(0xFFFFFFFF),
        // Distinct cool alabaster + crisp hairline for outgoing messages
        outgoingBubble = Color(0xFFE6EAF0),
        outgoingBorder = Color(0xFFD0D6E0),
    )
}

private val URL_REGEX = Regex(
    "(?:https?://|(?:www\\.|(?:mobile\\.)?(?:x|twitter)\\.com/))[^\\s<>\"'\\)]+",
    RegexOption.IGNORE_CASE,
)
private val MONOLITH_HEART_ROSE = Color(0xFFEF7F8B)
private val MONOLITH_FROSTED_HAIRLINE_DARK = Color(0xFFEAE5DC).copy(alpha = 0.20f)
private val MONOLITH_FROSTED_HAIRLINE_LIGHT = Color(0xFF171614).copy(alpha = 0.12f)

private sealed interface InboxFilter {
    data object All : InboxFilter
    data object Unread : InboxFilter
    data object Favorites : InboxFilter
    data object Alerts : InboxFilter
    data object Archived : InboxFilter
}

/** Single-clip audio playback coordinator for inline voice notes inside Relay threads. */
private object RelayAudioPlayer {
    private var player: MediaPlayer? = null
    private var activePath: String? = null
    private val _playingPath = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val playingPath: kotlinx.coroutines.flow.StateFlow<String?> = _playingPath

    fun toggle(path: String): Boolean {
        val current = player
        if (activePath == path && current != null) {
            return try {
                if (current.isPlaying) {
                    current.pause()
                    _playingPath.value = null
                    false
                } else {
                    current.start()
                    _playingPath.value = path
                    true
                }
            } catch (_: Throwable) {
                stop()
                false
            }
        }
        stop()
        return try {
            val mp = MediaPlayer().apply {
                setDataSource(path)
                setOnCompletionListener {
                    _playingPath.value = null
                    runCatching { seekTo(0) }
                }
                prepare()
                start()
            }
            player = mp
            activePath = path
            _playingPath.value = path
            true
        } catch (_: Throwable) {
            stop()
            false
        }
    }

    fun progressFor(path: String): Pair<Int, Int>? {
        val mp = player ?: return null
        if (activePath != path) return null
        return try {
            mp.currentPosition.coerceAtLeast(0) to mp.duration.coerceAtLeast(1)
        } catch (_: Throwable) {
            null
        }
    }

    fun stop() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        activePath = null
        _playingPath.value = null
    }
}

/**
 * Unified messaging inbox for WhatsApp, Signal, Telegram, and SMS.
 */
class RelayInboxActivity : ComponentActivity() {
    companion object {
        private val pendingOpenContactId = kotlinx.coroutines.flow.MutableStateFlow<Long?>(null)
    }

    private val searchRequests = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_F && event.isShiftPressed &&
            (event.isCtrlPressed || event.isMetaPressed) && !event.isAltPressed
        ) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) searchRequests.tryEmit(Unit)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        enableEdgeToEdge(
            statusBarStyle = if (isDark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = if (isDark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        RelayStore.init(this)
        RelayNotificationPoster.ensureChannel(this)
        RelayStore.purgeSystemNoiseContacts(this)
        RelayAvatars.backfillShortcutAvatarsAsync(this)
        RelayMediaClient.pruneMediaCacheAsync(this)
        RelayBridgeClient.refreshStatusAsync(this)
        handleOpenIntent(intent)
        setContent {
            RelayInboxRoot(
                palette = relayPalette(isDark),
                pendingContactIdFlow = pendingOpenContactId,
                searchRequests = searchRequests,
                onConsumePendingContactId = { pendingOpenContactId.value = null },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenIntent(intent)
    }

    private fun handleOpenIntent(intent: Intent?) {
        val cid = intent?.getLongExtra(RelayNotificationPoster.EXTRA_CONTACT_ID, -1L) ?: -1L
        if (cid > 0L) {
            pendingOpenContactId.value = cid
            RelayNotificationPoster.cancelForContact(this, cid)
        }
    }

    private val syncPollHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val syncPollRunnable = object : Runnable {
        override fun run() {
            RelayTextSync.syncFastAsync(this@RelayInboxActivity)
            syncPollHandler.postDelayed(this, 3_000L)
        }
    }

    override fun onResume() {
        super.onResume()
        RelayTextSync.syncFastAsync(this)
        RelaySmsSync.syncAsync(this)
        RelayMediaClient.syncPendingAsync(this)
        RelayAvatars.backfillShortcutAvatarsAsync(this)
        RelayBridgeClient.refreshStatusAsync(this)
        syncPollHandler.removeCallbacks(syncPollRunnable)
        syncPollHandler.postDelayed(syncPollRunnable, 3_000L)
    }

    override fun onPause() {
        super.onPause()
        syncPollHandler.removeCallbacks(syncPollRunnable)
    }

    override fun onStop() {
        super.onStop()
        RelayNotificationPoster.activeVisibleContactId = null
        RelayAudioPlayer.stop()
    }
}

@Composable
private fun RelayInboxRoot(
    palette: RelayPalette,
    pendingContactIdFlow: kotlinx.coroutines.flow.StateFlow<Long?>,
    onConsumePendingContactId: () -> Unit,
    searchRequests: kotlinx.coroutines.flow.Flow<Unit>,
) {
    val context = LocalContext.current
    val contacts by RelayStore.contacts.collectAsState()
    val msgVersion by RelayStore.messagesVersion.collectAsState()
    val bridges by RelayBridgeClient.bridges.collectAsState()
    val pendingOpenId by pendingContactIdFlow.collectAsState()
    var selectedContactId by remember { mutableStateOf<Long?>(null) }
    var targetMessageId by remember { mutableStateOf<Long?>(null) }
    var unreadOnEntryIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var showMergeDialogFor by remember { mutableStateOf<RelayContact?>(null) }
    var showUnmergeDialogFor by remember { mutableStateOf<RelayContact?>(null) }
    var showDeleteDialogFor by remember { mutableStateOf<RelayContact?>(null) }
    var showBridgesDialog by remember { mutableStateOf(false) }
    var autoReconnectChannel by remember { mutableStateOf<String?>(null) }

    var searchRequest by remember { mutableStateOf(0) }
    LaunchedEffect(searchRequests) {
        searchRequests.collect { searchRequest++ }
    }

    LaunchedEffect(pendingOpenId) {
        val cid = pendingOpenId ?: return@LaunchedEffect
        searchRequest = 0
        unreadOnEntryIds = RelayStore.getUnreadLocalMessageIds(context, cid)
        RelayStore.markReadLocally(context, cid)
        RelayNotificationPoster.cancelForContact(context, cid)
        selectedContactId = cid
        onConsumePendingContactId()
    }

    val visibleContactId = selectedContactId.takeIf { searchRequest == 0 }
    DisposableEffect(visibleContactId) {
        RelayNotificationPoster.activeVisibleContactId = visibleContactId
        visibleContactId?.let { RelayNotificationPoster.cancelForContact(context, it) }
        onDispose {
            if (RelayNotificationPoster.activeVisibleContactId == visibleContactId) {
                RelayNotificationPoster.activeVisibleContactId = null
            }
        }
    }

    val selectedContact = contacts.firstOrNull { it.id == selectedContactId }

    BackHandler(enabled = selectedContact != null) {
        RelayAudioPlayer.stop()
        selectedContactId = null
        targetMessageId = null
        unreadOnEntryIds = emptySet()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
            .statusBarsPadding()
            // One inset pass: the IME inset already spans the navigation-bar area, so padding
            // both left the composer floating a nav-bar height above the keyboard.
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars)),
    ) {
        if (selectedContact != null) {
            LaunchedEffect(selectedContact.id) {
                RelayMediaClient.syncContactAsync(context, selectedContact.id)
                RelayTextSync.syncFastAsync(context)
                RelaySmsSync.syncAsync(context)
            }
            val messages = remember(selectedContact.id, msgVersion) {
                RelayStore.getMessagesForContact(context, selectedContact.id)
            }
            val dbReactions = remember(selectedContact.id, msgVersion) {
                RelayStore.getReactionsForContact(context, selectedContact.id)
            }
            RelayThreadView(
                contact = selectedContact,
                allContacts = contacts,
                messages = messages,
                dbReactions = dbReactions,
                unreadOnEntryIds = unreadOnEntryIds,
                initialHighlightMessageId = targetMessageId,
                palette = palette,
                onBack = {
                    RelayAudioPlayer.stop()
                    selectedContactId = null
                    targetMessageId = null
                    unreadOnEntryIds = emptySet()
                },
                onMarkSeenRemote = {
                    RelayNotificationIngestor.sendMarkAsRead(context, selectedContact)
                    unreadOnEntryIds = emptySet()
                },
                onTogglePin = {
                    RelayStore.setContactPinned(context, selectedContact.id, !selectedContact.isPinned)
                },
                onToggleArchive = {
                    val archiving = !selectedContact.isArchived
                    RelayStore.setContactArchived(context, selectedContact.id, archiving)
                    if (archiving) {
                        RelayAudioPlayer.stop()
                        selectedContactId = null
                        targetMessageId = null
                        unreadOnEntryIds = emptySet()
                    }
                },
                onRequestMerge = { showMergeDialogFor = selectedContact },
                onRequestUnmerge = { showUnmergeDialogFor = selectedContact },
                onRequestDelete = { showDeleteDialogFor = selectedContact },
                onSend = { identity, text, replyToSender, replyToText ->
                    val (ok, err) = withContext(Dispatchers.IO) {
                        RelayNotificationIngestor.sendReplyBlocking(
                            context = context,
                            contactId = selectedContact.id,
                            identity = identity,
                            text = text,
                            replyToSender = replyToSender,
                            replyToText = replyToText,
                        )
                    }
                    if (ok) unreadOnEntryIds = emptySet()
                    ok to err
                },
            )
        }
        // Keep the thread composed behind search so closing it preserves unsent drafts.
        BackHandler(enabled = selectedContact != null && searchRequest != 0) { searchRequest = 0 }
        if (selectedContact == null || searchRequest != 0) {
            RelayConversationList(
                contacts = contacts,
                searchRequest = searchRequest,
                bridges = bridges,
                palette = palette,
                onSelect = { c, jumpToMsgId ->
                    unreadOnEntryIds = RelayStore.getUnreadLocalMessageIds(context, c.id)
                    RelayStore.markReadLocally(context, c.id)
                    searchRequest = 0
                    targetMessageId = jumpToMsgId
                    selectedContactId = c.id
                },
                onOpenBridges = { initialChannel ->
                    autoReconnectChannel = initialChannel
                    showBridgesDialog = true
                },
                onTogglePin = { c ->
                    RelayStore.setContactPinned(context, c.id, !c.isPinned)
                },
                onToggleArchive = { c ->
                    RelayStore.setContactArchived(context, c.id, !c.isArchived)
                },
                onMarkReadRemote = { c ->
                    RelayNotificationIngestor.sendMarkAsRead(context, c)
                },
                onRequestDelete = { c ->
                    showDeleteDialogFor = c
                },
                onRefresh = {
                    RelayTextSync.syncNowAsync(context)
                    RelaySmsSync.syncNowAsync(context)
                    RelayMediaClient.syncPendingAsync(context)
                    RelayAvatars.backfillShortcutAvatarsAsync(context, forceGatewayRefresh = true)
                    RelayBridgeClient.refreshStatusAsync(context)
                },
            )
        }
    }

    val deleteTarget = showDeleteDialogFor
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { showDeleteDialogFor = null },
            containerColor = palette.surface,
            titleContentColor = palette.fgStrong,
            textContentColor = palette.fgMuted,
            title = {
                Text(
                    text = "Remove “${deleteTarget.displayName}”?",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Text(
                    text = "Removes the local copy in Relay only. WhatsApp, Telegram, Signal, and SMS are untouched.",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        RelayStore.deleteContact(context, deleteTarget.id)
                        if (selectedContactId == deleteTarget.id) {
                            selectedContactId = null
                            targetMessageId = null
                            unreadOnEntryIds = emptySet()
                        }
                        showDeleteDialogFor = null
                    },
                ) {
                    Text("Remove", fontFamily = OrbBodyFontFamily, color = palette.red)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialogFor = null }) {
                    Text("Cancel", fontFamily = OrbBodyFontFamily, color = palette.fgMuted)
                }
            },
        )
    }

    val unmergeTarget = showUnmergeDialogFor
    if (unmergeTarget != null && unmergeTarget.identities.size > 1) {
        AlertDialog(
            onDismissRequest = { showUnmergeDialogFor = null },
            containerColor = palette.surface,
            titleContentColor = palette.fgStrong,
            textContentColor = palette.fgMuted,
            title = {
                Text(
                    text = "Unlink channel from “${unmergeTarget.displayName}”",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(unmergeTarget.identities, key = { it.id }) { id ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.surfaceHover)
                                .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                                .clickable {
                                    RelayStore.unmergeIdentity(context, id.id)
                                    showUnmergeDialogFor = null
                                }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = id.rawTitle.ifBlank { unmergeTarget.displayName },
                                    fontFamily = OrbBodyFontFamily,
                                    color = palette.fgStrong,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = id.channel.label,
                                    fontFamily = OrbMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = palette.fgSubtle,
                                )
                            }
                            Text(
                                text = "Split",
                                fontFamily = OrbBodyFontFamily,
                                fontSize = 12.5.sp,
                                color = palette.blue,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showUnmergeDialogFor = null }) {
                    Text("Cancel", fontFamily = OrbBodyFontFamily, color = palette.fgMuted)
                }
            },
        )
    }

    val mergeSource = showMergeDialogFor
    if (mergeSource != null) {
        val candidates = contacts.filter { it.id != mergeSource.id }
        AlertDialog(
            onDismissRequest = { showMergeDialogFor = null },
            containerColor = palette.surface,
            titleContentColor = palette.fgStrong,
            textContentColor = palette.fgMuted,
            title = {
                Text(
                    text = "Link “${mergeSource.displayName}” with…",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                if (candidates.isEmpty()) {
                    Text("No other contacts available.", fontFamily = OrbBodyFontFamily, fontSize = 13.5.sp)
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(candidates) { target ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.surfaceHover)
                                    .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                                    .clickable {
                                        RelayStore.mergeContacts(context, mergeSource.id, target.id)
                                        selectedContactId = target.id
                                        showMergeDialogFor = null
                                    }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = target.displayName,
                                    fontFamily = OrbBodyFontFamily,
                                    color = palette.fgStrong,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = target.identities.map { it.channel.code }.distinct().joinToString(" · "),
                                    fontFamily = OrbMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = palette.fgSubtle,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showMergeDialogFor = null }) {
                    Text("Cancel", fontFamily = OrbBodyFontFamily, color = palette.fgMuted)
                }
            },
        )
    }

    if (showBridgesDialog) {
        RelayBridgesDialog(
            bridges = bridges,
            initialReconnectChannel = autoReconnectChannel,
            palette = palette,
            onDismiss = {
                showBridgesDialog = false
                autoReconnectChannel = null
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RelayConversationList(
    searchRequest: Int,
    contacts: List<RelayContact>,
    bridges: List<RelayBridgeStatus>,
    palette: RelayPalette,
    onSelect: (RelayContact, Long?) -> Unit,
    onOpenBridges: (String?) -> Unit,
    onTogglePin: (RelayContact) -> Unit,
    onToggleArchive: (RelayContact) -> Unit,
    onMarkReadRemote: (RelayContact) -> Unit,
    onRequestDelete: (RelayContact) -> Unit,
    onRefresh: () -> Unit,
) {
    val context = LocalContext.current
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.US) }
    val shortDateFmt = remember { SimpleDateFormat("MMM d", Locale.US) }
    var activeFilter by remember { mutableStateOf<InboxFilter>(InboxFilter.All) }
    var searchQuery by remember { mutableStateOf("") }
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(searchRequest) {
        if (searchRequest != 0) searchFocus.requestFocus()
    }
    var messageHits by remember { mutableStateOf<List<RelaySearchHit>>(emptyList()) }

    val contactsById = remember(contacts) { contacts.associateBy { it.id } }
    val transactionalIds = remember(contacts) {
        contacts.filter { c ->
            isTransactionalSmsSender(c.displayName, c.identities, c.lastMessage?.body)
        }.map { it.id }.toSet()
    }
    val favoritesCount = remember(contacts) {
        contacts.count { !it.isArchived && it.isPinned }
    }
    val archivedCount = remember(contacts) { contacts.count { it.isArchived } }
    val alertsCount = remember(contacts, transactionalIds) {
        contacts.count { !it.isArchived && it.id in transactionalIds }
    }
    val unreadThreadsCount = remember(contacts, transactionalIds) {
        contacts.count { !it.isArchived && it.id !in transactionalIds && it.unreadLocalCount > 0 }
    }

    val trimmedQuery = searchQuery.trim()
    LaunchedEffect(trimmedQuery, contacts) {
        messageHits = emptyList()
        if (trimmedQuery.length < 2) return@LaunchedEffect
        delay(180)
        // Cancelling a coroutine alone leaves a blocking SQLite LIKE scan running.
        val signal = android.os.CancellationSignal()
        val scan = async(Dispatchers.IO) {
            try {
                RelayStore.searchMessages(context, trimmedQuery, limit = 30, signal = signal)
            } catch (cancelled: android.os.OperationCanceledException) {
                if (!signal.isCanceled) throw cancelled
                emptyList()
            }
        }
        try {
            messageHits = scan.await()
        } finally {
            signal.cancel()
        }
    }

    val filtered = remember(contacts, activeFilter, trimmedQuery, transactionalIds) {
        contacts.filter { c ->
            val isAlert = c.id in transactionalIds
            val matchesFilter = when (activeFilter) {
                InboxFilter.All -> !c.isArchived && (trimmedQuery.isNotEmpty() || !isAlert)
                InboxFilter.Unread -> !c.isArchived && !isAlert && c.unreadLocalCount > 0
                InboxFilter.Favorites -> !c.isArchived && c.isPinned
                InboxFilter.Alerts -> !c.isArchived && isAlert
                InboxFilter.Archived -> c.isArchived
            }
            val matchesQuery = trimmedQuery.isEmpty() ||
                c.displayName.contains(trimmedQuery, ignoreCase = true) ||
                c.lastMessage?.body?.contains(trimmedQuery, ignoreCase = true) == true
            matchesFilter && matchesQuery
        }
    }

    val listHazeState = rememberHazeState()

    Box(modifier = Modifier.fillMaxSize()) {
        // Block taps on the conversation underneath the search overlay.
        if (searchRequest != 0) {
            androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = palette.bg) {}
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(state = listHazeState)
                .padding(top = 12.dp),
        ) {
        // Header
        val totalUnread = contacts.filter { !it.isArchived && it.id !in transactionalIds }.sumOf { it.unreadLocalCount }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 12.dp),
        ) {
            Text(
                text = "RELAY",
                fontFamily = OrbMonoFontFamily,
                fontSize = 10.sp,
                letterSpacing = 1.4.sp,
                color = palette.fgSubtle,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
            ) {
                Text(
                    text = "Messages",
                    fontFamily = OrbDisplaySerifFontFamily,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Normal,
                    color = palette.fgStrong,
                    modifier = Modifier.alignByBaseline(),
                )
                Spacer(modifier = Modifier.weight(1f))
                if (totalUnread > 0) {
                    Text(
                        text = "$totalUnread unread",
                        fontFamily = OrbMonoFontFamily,
                        fontSize = 10.sp,
                        color = palette.fgSubtle,
                        modifier = Modifier.alignByBaseline(),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                }
                val disconnectedBridges = remember(bridges) { bridges.filter { !it.connected } }
                val bridgeDotColor = when {
                    bridges.isEmpty() -> palette.fgSubtle
                    disconnectedBridges.isEmpty() -> palette.green
                    disconnectedBridges.any { it.status == "needs_link" || it.status == "offline" } -> palette.amber
                    else -> palette.amber
                }
                Row(
                    modifier = Modifier
                        .alignByBaseline()
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.surface)
                        .border(0.75.dp, if (disconnectedBridges.isNotEmpty()) palette.amber.copy(alpha = 0.55f) else palette.border, RoundedCornerShape(999.dp))
                        .clickable { onOpenBridges(null) }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(bridgeDotColor),
                    )
                    Text(
                        text = "Sync",
                        fontFamily = OrbMonoFontFamily,
                        fontSize = 9.5.sp,
                        color = if (disconnectedBridges.isNotEmpty()) palette.fgStrong else palette.fgMuted,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "⟳",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 16.sp,
                    color = palette.fgMuted,
                    modifier = Modifier
                        .alignByBaseline()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onRefresh)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }

        // Actionable Bridge Disconnection Warning Banner (Signal / WhatsApp / Telegram)
        val offlineBridges = remember(bridges) { bridges.filter { !it.connected } }
        if (offlineBridges.isNotEmpty()) {
            val primaryOffline = offlineBridges.first()
            val names = offlineBridges.joinToString(" & ") { it.label }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surface)
                    .border(0.75.dp, palette.amber.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                    .clickable { onOpenBridges(primaryOffline.channel) }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(palette.amber),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "$names disconnected",
                        fontFamily = OrbBodyFontFamily,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.fgStrong,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = primaryOffline.detail.ifBlank { "Desktop outgoing messages & media won't sync" },
                        fontFamily = OrbBodyFontFamily,
                        fontSize = 11.5.sp,
                        color = palette.fgMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "Reconnect",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.bg,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.fgStrong)
                        .clickable { onOpenBridges(primaryOffline.channel) }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        // Compact Search Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.surface)
                .border(0.75.dp, palette.border, RoundedCornerShape(12.dp))
                .padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f)) {
                if (searchQuery.isEmpty()) {
                    Text(
                        text = "Search contacts or full history…",
                        fontFamily = OrbBodyFontFamily,
                        color = palette.fgSubtle,
                        fontSize = 13.5.sp,
                    )
                }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    textStyle = TextStyle(
                        fontFamily = OrbBodyFontFamily,
                        color = palette.fgStrong,
                        fontSize = 13.5.sp,
                    ),
                    cursorBrush = SolidColor(palette.fgStrong),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(searchFocus),
                )
            }
            if (searchQuery.isNotEmpty()) {
                Text(
                    text = "×",
                    fontFamily = OrbBodyFontFamily,
                    color = palette.fgMuted,
                    fontSize = 15.sp,
                    modifier = Modifier.clickable { searchQuery = "" }.padding(start = 8.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Box(modifier = Modifier.fillMaxWidth().height(0.5.dp).background(palette.divider))

        val showMessageHits = trimmedQuery.length >= 2 && messageHits.isNotEmpty()
        if (filtered.isEmpty() && !showMessageHits) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 76.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = when {
                        contacts.isEmpty() -> "Waiting for WhatsApp, Signal, Telegram, or SMS messages.\nReading here never sends read receipts."
                        activeFilter is InboxFilter.Favorites -> "No favorites yet.\nLong-press any conversation to add it to Favorites."
                        activeFilter is InboxFilter.Unread -> "All caught up."
                        activeFilter is InboxFilter.Archived -> "No archived conversations."
                        activeFilter is InboxFilter.Alerts -> "No automated SMS alerts."
                        else -> "No conversations match your search."
                    },
                    fontFamily = OrbBodyFontFamily,
                    color = palette.fgMuted,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 86.dp),
            ) {
                itemsIndexed(filtered, key = { _, c -> "c_${c.id}" }) { idx, contact ->
                    var showRowMenu by remember(contact.id) { mutableStateOf(false) }
                    val channelsText = contact.identities.map { it.channel.code }.distinct().joinToString("·")
                    val lastTs = contact.lastMessage?.timestamp
                    val timeLabel = if (lastTs != null) {
                        if (isSameDay(lastTs, System.currentTimeMillis())) {
                            timeFmt.format(Date(lastTs))
                        } else {
                            shortDateFmt.format(Date(lastTs))
                        }
                    } else {
                        ""
                    }
                    val previewText = contact.lastMessage?.let { lm ->
                        val prefix = if (lm.isOutgoing) "You: " else ""
                        val content = lm.body.ifBlank {
                            if (lm.kind != RelayAttachments.Kind.TEXT) attachmentKindLabel(lm.kind) else ""
                        }
                        prefix + content
                    }.orEmpty()

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = { onSelect(contact, null) },
                                onLongClick = { showRowMenu = true },
                            ),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val primaryChannel = contact.lastMessage?.channel
                                    ?: contact.identities.firstOrNull()?.channel
                                Box(modifier = Modifier.size(46.dp)) {
                                    RelayContactAvatar(
                                        contact = contact,
                                        size = 46.dp,
                                        fontSize = 16.sp,
                                        palette = palette,
                                    )
                                    if (primaryChannel != null) {
                                        RelayChannelBadgeDot(
                                            channel = primaryChannel,
                                            ringColor = palette.bg,
                                            modifier = Modifier.align(Alignment.BottomEnd),
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = contact.displayName,
                                            fontFamily = OrbBodyFontFamily,
                                            color = palette.fgStrong,
                                            fontSize = 15.5.sp,
                                            fontWeight = if (contact.unreadLocalCount > 0) FontWeight.SemiBold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        if (contact.isPinned) {
                                            RelayHeartIcon(
                                                filled = true,
                                                tint = MONOLITH_HEART_ROSE.copy(alpha = 0.85f),
                                                modifier = Modifier.size(11.dp),
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                        }
                                        if (timeLabel.isNotEmpty()) {
                                            Text(
                                                text = timeLabel,
                                                fontFamily = OrbMonoFontFamily,
                                                fontSize = 11.sp,
                                                color = if (contact.unreadLocalCount > 0) palette.blue else palette.fgSubtle,
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        Text(
                                            text = previewText,
                                            fontFamily = OrbBodyFontFamily,
                                            color = if (contact.unreadLocalCount > 0) palette.fgStrong.copy(alpha = 0.88f) else palette.fgMuted,
                                            fontSize = 13.5.sp,
                                            lineHeight = 18.5.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Box(modifier = Modifier.padding(top = 4.dp)) {
                                            when {
                                                contact.unreadLocalCount > 1 -> {
                                                    Box(
                                                        modifier = Modifier
                                                            .clip(CircleShape)
                                                            .background(palette.blue)
                                                            .padding(horizontal = 6.dp, vertical = 1.dp),
                                                    ) {
                                                        Text(
                                                            text = contact.unreadLocalCount.toString(),
                                                            fontFamily = OrbMonoFontFamily,
                                                            fontSize = 10.sp,
                                                            color = palette.bg,
                                                            fontWeight = FontWeight.SemiBold,
                                                        )
                                                    }
                                                }
                                                contact.unreadLocalCount == 1 -> {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(8.dp)
                                                            .clip(CircleShape)
                                                            .background(palette.blue),
                                                    )
                                                }
                                                contact.hasUnacknowledgedRemote -> {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(6.dp)
                                                            .clip(CircleShape)
                                                            .background(palette.unseenSenderDot),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            if (idx < filtered.lastIndex) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 78.dp, end = 18.dp)
                                        .height(0.5.dp)
                                        .background(palette.divider),
                                )
                            }
                        }

                        DropdownMenu(
                            expanded = showRowMenu,
                            onDismissRequest = { showRowMenu = false },
                            containerColor = palette.surface,
                        ) {
                            if (!contact.isArchived) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (contact.isPinned) "Remove from favorites" else "Add to favorites",
                                            fontFamily = OrbBodyFontFamily,
                                            fontSize = 14.sp,
                                            color = palette.fgStrong,
                                        )
                                    },
                                    onClick = {
                                        showRowMenu = false
                                        onTogglePin(contact)
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (contact.isArchived) "Unarchive" else "Archive",
                                        fontFamily = OrbBodyFontFamily,
                                        fontSize = 14.sp,
                                        color = palette.fgStrong,
                                    )
                                },
                                onClick = {
                                    showRowMenu = false
                                    onToggleArchive(contact)
                                },
                            )
                            if (contact.hasUnacknowledgedRemote || contact.unreadLocalCount > 0) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "Mark read",
                                            fontFamily = OrbBodyFontFamily,
                                            fontSize = 14.sp,
                                            color = palette.fgStrong,
                                        )
                                    },
                                    onClick = {
                                        showRowMenu = false
                                        onMarkReadRemote(contact)
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "Remove thread",
                                        fontFamily = OrbBodyFontFamily,
                                        fontSize = 14.sp,
                                        color = palette.red,
                                    )
                                },
                                onClick = {
                                    showRowMenu = false
                                    onRequestDelete(contact)
                                },
                            )
                        }
                    }
                }

                // Full-Text Message History Search Results
                if (showMessageHits) {
                    item(key = "msg_search_header") {
                        Text(
                            text = "MESSAGES · ${messageHits.size}",
                            fontFamily = OrbMonoFontFamily,
                            fontSize = 10.sp,
                            letterSpacing = 1.2.sp,
                            color = palette.fgSubtle,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 6.dp),
                        )
                    }
                    items(messageHits, key = { "hit_${it.message.id}" }) { hit ->
                        val hitContact = contactsById[hit.contactId]
                        val tsLabel = if (isSameDay(hit.message.timestamp, System.currentTimeMillis())) {
                            timeFmt.format(Date(hit.message.timestamp))
                        } else {
                            shortDateFmt.format(Date(hit.message.timestamp))
                        }
                        val snippet = remember(hit.message.body, trimmedQuery, palette.blue, palette.fgStrong) {
                            buildHighlightedSnippet(
                                body = hit.message.body.replace('\n', ' '),
                                query = trimmedQuery,
                                highlightColor = palette.blue,
                            )
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = hitContact != null) {
                                    if (hitContact != null) onSelect(hitContact, hit.message.id)
                                }
                                .padding(horizontal = 18.dp, vertical = 9.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = hit.contactName,
                                    fontFamily = OrbBodyFontFamily,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.fgStrong,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "${hit.message.channel.code} · $tsLabel",
                                    fontFamily = OrbMonoFontFamily,
                                    fontSize = 9.5.sp,
                                    color = palette.fgSubtle,
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = snippet,
                                fontFamily = OrbBodyFontFamily,
                                fontSize = 13.sp,
                                color = palette.fgMuted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp)
                                .height(0.5.dp)
                                .background(palette.divider),
                        )
                    }
                }

                // Quiet footer links for OTP SMS Alerts & Archived threads (zero top-bar clutter)
                if (trimmedQuery.isEmpty() && activeFilter is InboxFilter.All && (alertsCount > 0 || archivedCount > 0)) {
                    item(key = "inbox_footer_links") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 18.dp, bottom = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (alertsCount > 0) {
                                Text(
                                    text = "SMS Alerts · $alertsCount",
                                    fontFamily = OrbMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = palette.fgSubtle,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { activeFilter = InboxFilter.Alerts }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                            if (alertsCount > 0 && archivedCount > 0) {
                                Text(
                                    text = "·",
                                    fontFamily = OrbMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = palette.fgSubtle,
                                )
                            }
                            if (archivedCount > 0) {
                                Text(
                                    text = "Archived · $archivedCount",
                                    fontFamily = OrbMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = palette.fgSubtle,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { activeFilter = InboxFilter.Archived }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        }

        // Floating Monolith frosted-glass bottom island (matching Folio Photos FolioBottomPillBar)
        RelayBottomPillBar(
            activeFilter = activeFilter,
            unreadCount = unreadThreadsCount,
            favoritesCount = favoritesCount,
            palette = palette,
            hazeState = listHazeState,
            onSelect = { activeFilter = it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp),
        )
    }
}

private fun buildHighlightedSnippet(
    body: String,
    query: String,
    highlightColor: Color,
) = buildAnnotatedString {
    val clean = body.trim()
    val idx = clean.indexOf(query, ignoreCase = true)
    val startOffset = if (idx > 32) idx - 24 else 0
    val prefix = if (startOffset > 0) "…" else ""
    val slice = clean.substring(startOffset, minOf(clean.length, startOffset + 140))
    append(prefix)
    append(slice)
    if (idx >= 0) {
        val matchStart = prefix.length + (idx - startOffset)
        val matchEnd = (matchStart + query.length).coerceAtMost(prefix.length + slice.length)
        if (matchStart in 0 until matchEnd) {
            addStyle(
                SpanStyle(color = highlightColor, fontWeight = FontWeight.SemiBold),
                start = matchStart,
                end = matchEnd,
            )
        }
    }
}

/**
 * Floating Monolith frosted-glass bottom island matching Folio Photos (`FolioBottomPillBar` + `FrostedGlassPill`):
 * - Real-time Haze 2.1.0 backdrop blur (22dp) + subtle obsidian/alabaster tint + 0.75dp hairline border
 * - Three compact pill tabs: All, Unread (with count badge), Favorites (with Folio heart rose tint)
 */
@Composable
private fun RelayBottomPillBar(
    activeFilter: InboxFilter,
    unreadCount: Int,
    favoritesCount: Int,
    palette: RelayPalette,
    hazeState: HazeState,
    onSelect: (InboxFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(999.dp)
    val glassBg = if (palette.isDark) Color(0xFF161413) else Color(0xFFFBFAF6)
    val glassTint = if (palette.isDark) glassBg.copy(alpha = 0.54f) else glassBg.copy(alpha = 0.70f)
    val borderColor = if (palette.isDark) MONOLITH_FROSTED_HAIRLINE_DARK else MONOLITH_FROSTED_HAIRLINE_LIGHT

    Box(
        modifier = modifier
            .clip(shape)
            .hazeBlur(
                input = HazeInput.Backdrop(hazeState),
                style = HazeBlurStyle {
                    backgroundColor(glassBg)
                    blurRadius(22.dp)
                    colorEffects(listOf(HazeColorEffect.tint(glassTint)))
                },
            )
            .border(0.75.dp, borderColor, shape),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RelayBottomPillTab(
                label = "All",
                selected = activeFilter is InboxFilter.All || activeFilter is InboxFilter.Alerts || activeFilter is InboxFilter.Archived,
                badge = null,
                palette = palette,
                icon = { fg ->
                    RelayAllChatIcon(tint = fg, modifier = Modifier.size(15.dp))
                },
                onClick = { onSelect(InboxFilter.All) },
            )
            RelayBottomPillTab(
                label = "Unread",
                selected = activeFilter is InboxFilter.Unread,
                badge = unreadCount.takeIf { it > 0 }?.toString(),
                palette = palette,
                icon = { fg ->
                    val tint = if (activeFilter is InboxFilter.Unread || unreadCount > 0) palette.blue else fg
                    RelayUnreadDotIcon(
                        filled = activeFilter is InboxFilter.Unread || unreadCount > 0,
                        tint = tint,
                        modifier = Modifier.size(15.dp),
                    )
                },
                onClick = {
                    onSelect(if (activeFilter is InboxFilter.Unread) InboxFilter.All else InboxFilter.Unread)
                },
            )
            RelayBottomPillTab(
                label = "Favorites",
                selected = activeFilter is InboxFilter.Favorites,
                badge = favoritesCount.takeIf { it > 0 }?.toString(),
                palette = palette,
                icon = { fg ->
                    val hasFavs = activeFilter is InboxFilter.Favorites || favoritesCount > 0
                    val tint = when {
                        activeFilter is InboxFilter.Favorites -> MONOLITH_HEART_ROSE
                        favoritesCount > 0 -> MONOLITH_HEART_ROSE.copy(alpha = 0.85f)
                        else -> fg
                    }
                    RelayHeartIcon(
                        filled = hasFavs,
                        tint = tint,
                        modifier = Modifier.size(15.dp),
                    )
                },
                onClick = {
                    onSelect(if (activeFilter is InboxFilter.Favorites) InboxFilter.All else InboxFilter.Favorites)
                },
            )
        }
    }
}

@Composable
private fun RelayBottomPillTab(
    label: String,
    selected: Boolean,
    badge: String?,
    palette: RelayPalette,
    icon: @Composable (Color) -> Unit,
    onClick: () -> Unit,
) {
    val selectedBg = if (palette.isDark) {
        Color(0xFFEAE5DC).copy(alpha = 0.14f)
    } else {
        Color(0xFF171614).copy(alpha = 0.08f)
    }
    val selectedBorder = if (palette.isDark) {
        Color(0xFFEAE5DC).copy(alpha = 0.18f)
    } else {
        Color(0xFF171614).copy(alpha = 0.10f)
    }
    val fg = when {
        selected -> palette.fgStrong
        palette.isDark -> Color(0xFFD2CBC0).copy(alpha = 0.72f)
        else -> palette.fgMuted
    }
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = Modifier
            .clip(shape)
            .then(
                if (selected) {
                    Modifier
                        .background(selectedBg)
                        .border(0.5.dp, selectedBorder, shape)
                } else {
                    Modifier
                },
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        icon(fg)
        Text(
            text = label,
            fontFamily = OrbBodyFontFamily,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
        )
        if (!badge.isNullOrBlank()) {
            Text(
                text = badge,
                fontFamily = OrbMonoFontFamily,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                color = fg.copy(alpha = 0.72f),
            )
        }
    }
}

@Composable
private fun RelayAllChatIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val stroke = Stroke(width = size.minDimension * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.10f, h * 0.14f),
            size = Size(w * 0.80f, h * 0.62f),
            cornerRadius = CornerRadius(w * 0.22f, w * 0.22f),
            style = stroke,
        )
        val tail = Path().apply {
            moveTo(w * 0.28f, h * 0.76f)
            lineTo(w * 0.20f, h * 0.90f)
            lineTo(w * 0.44f, h * 0.76f)
        }
        drawPath(path = tail, color = tint, style = stroke)
    }
}

@Composable
private fun RelayUnreadDotIcon(filled: Boolean, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val r = size.minDimension * 0.34f
        if (filled) {
            drawCircle(color = tint, radius = r)
        } else {
            drawCircle(
                color = tint,
                radius = r,
                style = Stroke(width = size.minDimension * 0.11f),
            )
        }
    }
}

@Composable
private fun RelayHeartIcon(filled: Boolean, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.50f, h * 0.84f)
            cubicTo(w * 0.14f, h * 0.58f, w * 0.08f, h * 0.30f, w * 0.26f, h * 0.18f)
            cubicTo(w * 0.37f, h * 0.11f, w * 0.46f, h * 0.18f, w * 0.50f, h * 0.27f)
            cubicTo(w * 0.54f, h * 0.18f, w * 0.63f, h * 0.11f, w * 0.74f, h * 0.18f)
            cubicTo(w * 0.92f, h * 0.30f, w * 0.86f, h * 0.58f, w * 0.50f, h * 0.84f)
            close()
        }
        if (filled) {
            drawPath(path = path, color = tint)
        } else {
            drawPath(
                path = path,
                color = tint,
                style = Stroke(width = size.minDimension * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RelayThreadView(
    contact: RelayContact,
    allContacts: List<RelayContact>,
    messages: List<RelayMessage>,
    dbReactions: Map<Long, List<RelayReactionEntry>> = emptyMap(),
    unreadOnEntryIds: Set<Long>,
    initialHighlightMessageId: Long?,
    palette: RelayPalette,
    onBack: () -> Unit,
    onMarkSeenRemote: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleArchive: () -> Unit,
    onRequestMerge: () -> Unit,
    onRequestUnmerge: () -> Unit,
    onRequestDelete: () -> Unit,
    onSend: suspend (RelayIdentity, String, String, String) -> Pair<Boolean, String?>,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val hideKeyboard: () -> Unit = {
        focusManager.clearFocus()
        keyboardController?.hide()
    }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.US) }
    val fullDateTimeFmt = remember { SimpleDateFormat("MMM d, yyyy · HH:mm:ss", Locale.US) }
    var draft by remember(contact.id) { mutableStateOf("") }
    val pendingFiles = remember(contact.id) { androidx.compose.runtime.mutableStateListOf<Uri>() }
    var replyTarget by remember(contact.id) { mutableStateOf<RelayMessage?>(null) }
    val composerFocusRequester = remember { FocusRequester() }
    var isSending by remember { mutableStateOf(false) }
    var showAttachMenu by remember(contact.id) { mutableStateOf(false) }
    var showLocationSubmenu by remember(contact.id) { mutableStateOf(false) }
    var isSharingLocation by remember { mutableStateOf(false) }
    val activeLiveShare by RelayLocationSharer.activeShare.collectAsState()
    var showOverflowMenu by remember { mutableStateOf(false) }
    var highlightedMessageId by remember(contact.id, initialHighlightMessageId) {
        mutableStateOf(initialHighlightMessageId)
    }
    var expandedEditIds by remember(contact.id) { mutableStateOf<Set<Long>>(emptySet()) }
    var infoDialogMessage by remember { mutableStateOf<RelayMessage?>(null) }

    DisposableEffect(contact.id) {
        onDispose { RelayAudioPlayer.stop() }
    }

    val processed = remember(messages, dbReactions) { RelayReactions.processThreadReactions(messages, dbReactions) }
    val displayMessages = processed.displayMessages
    val reactionsByMessageId = processed.reactionsByMessageId
    val myReactionsByMessageId = processed.myReactionsByMessageId

    val firstUnreadIdx = remember(displayMessages, unreadOnEntryIds) {
        if (unreadOnEntryIds.isEmpty()) {
            -1
        } else {
            val idx = displayMessages.indexOfFirst { !it.isOutgoing && it.id in unreadOnEntryIds }
            if (idx > 0) idx else -1
        }
    }

    val channelIdentities = remember(contact.identities, contact.lastMessage) {
        RelayStore.canonicalIdentitiesByChannel(contact.identities, contact.lastMessage)
    }

    // Keep the channel stable while composing, but always use its latest synced address.
    var selectedChannel by remember(contact.id) {
        mutableStateOf(messages.lastOrNull { !it.isOutgoing }?.channel ?: contact.lastMessage?.channel)
    }
    val selectedIdentity = channelIdentities.firstOrNull { it.channel == selectedChannel }
        ?: channelIdentities.firstOrNull()

    val distinctChannels = remember(contact.identities) {
        contact.identities.map { it.channel }.distinct()
    }
    val isMultiChannel = distinctChannels.size > 1
    val headerSubtitle = remember(distinctChannels) {
        distinctChannels.joinToString(" · ") { it.label }
    }

    // Detect group thread (any incoming message whose sender differs from the thread display name, or @g.us identity)
    val isGroupThread = remember(contact.id, contact.displayName, contact.identities, messages) {
        contact.identities.any { it.externalKey.endsWith("@g.us", ignoreCase = true) || it.conversationKey.startsWith("group:", ignoreCase = true) } ||
            messages.any { m ->
                !m.isOutgoing &&
                    m.sender.isNotBlank() &&
                    !m.sender.equals(contact.displayName, ignoreCase = true)
            }
    }

    LaunchedEffect(contact.id, displayMessages.size, initialHighlightMessageId) {
        if (displayMessages.isEmpty()) return@LaunchedEffect
        val targetId = initialHighlightMessageId
        if (targetId != null) {
            val idx = displayMessages.indexOfFirst { it.id == targetId }
            if (idx >= 0) {
                listState.scrollToItem(idx + 1)
                highlightedMessageId = targetId
                delay(2400L)
                if (highlightedMessageId == targetId) highlightedMessageId = null
                return@LaunchedEffect
            }
        }
        listState.scrollToItem(displayMessages.size)
    }

    // The root inset padding shrinks this column's viewport when the keyboard opens, and a
    // top-anchored LazyColumn keeps its scroll anchor — which left the message being replied
    // to below the fold. Follow the IME inset so the newest messages rise with the keyboard.
    val imeBottomPx = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(imeBottomPx) {
        if (imeBottomPx <= 0 || displayMessages.isEmpty()) return@LaunchedEffect
        listState.scrollToItem(displayMessages.size)
    }

    val showScrollToBottom by remember(displayMessages.size) {
        derivedStateOf {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            displayMessages.size > 6 && lastVisible < displayMessages.size - 2
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Minimal Thread Header — Mark read pill + clean overflow menu so title breathes
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Text(
                    text = "←",
                    fontFamily = OrbBodyFontFamily,
                    color = palette.fgStrong,
                    fontSize = 19.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onBack)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
                Spacer(modifier = Modifier.width(2.dp))
                RelayContactAvatar(
                    contact = contact,
                    size = 36.dp,
                    fontSize = 14.sp,
                    palette = palette,
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = contact.displayName,
                        fontFamily = OrbBodyFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.fgStrong,
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (headerSubtitle.isNotEmpty()) {
                        Text(
                            text = headerSubtitle,
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 11.5.sp,
                            color = palette.fgSubtle,
                            maxLines = 1,
                        )
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (contact.hasUnacknowledgedRemote) {
                    Text(
                        text = "Mark read",
                        fontFamily = OrbBodyFontFamily,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.fgStrong,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.surface)
                            .border(0.75.dp, palette.border, RoundedCornerShape(999.dp))
                            .clickable(onClick = onMarkSeenRemote)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
                Box {
                    Text(
                        text = "⋯",
                        fontFamily = OrbBodyFontFamily,
                        fontSize = 18.sp,
                        color = palette.fgMuted,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showOverflowMenu = true }
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                    DropdownMenu(
                        expanded = showOverflowMenu,
                        onDismissRequest = { showOverflowMenu = false },
                        containerColor = palette.surface,
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (contact.isPinned) "Remove from favorites" else "Add to favorites",
                                    fontFamily = OrbBodyFontFamily,
                                    fontSize = 14.sp,
                                    color = palette.fgStrong,
                                )
                            },
                            onClick = {
                                showOverflowMenu = false
                                onTogglePin()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (contact.isArchived) "Unarchive" else "Archive thread",
                                    fontFamily = OrbBodyFontFamily,
                                    fontSize = 14.sp,
                                    color = palette.fgStrong,
                                )
                            },
                            onClick = {
                                showOverflowMenu = false
                                onToggleArchive()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Link contact",
                                    fontFamily = OrbBodyFontFamily,
                                    fontSize = 14.sp,
                                    color = palette.fgStrong,
                                )
                            },
                            onClick = {
                                showOverflowMenu = false
                                onRequestMerge()
                            },
                        )
                        if (contact.identities.size > 1) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "Unlink channel",
                                        fontFamily = OrbBodyFontFamily,
                                        fontSize = 14.sp,
                                        color = palette.fgStrong,
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    onRequestUnmerge()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Remove thread",
                                    fontFamily = OrbBodyFontFamily,
                                    fontSize = 14.sp,
                                    color = palette.red,
                                )
                            },
                            onClick = {
                                showOverflowMenu = false
                                onRequestDelete()
                            },
                        )
                    }
                }
            }
        }

        Box(modifier = Modifier.fillMaxWidth().height(0.5.dp).background(palette.divider))

        // Message Stream + subtle floating jump-to-bottom pill
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = { hideKeyboard() })
                    }
                    .padding(horizontal = 14.dp),
            ) {
                item(key = "top_pad") { Spacer(modifier = Modifier.height(12.dp)) }

                itemsIndexed(displayMessages, key = { _, m -> m.id }) { idx, m ->
                    val prev = if (idx > 0) displayMessages[idx - 1] else null
                    val next = if (idx < displayMessages.lastIndex) displayMessages[idx + 1] else null

                    val showDateDivider = prev == null || !isSameDay(prev.timestamp, m.timestamp)
                    val showUnreadDivider = idx == firstUnreadIdx
                    val showChannelSwitch = isMultiChannel && prev != null && prev.channel != m.channel

                    val reactionParsed = remember(m.id, m.body, m.kind) {
                        if (m.kind == RelayAttachments.Kind.TEXT && !m.isOutgoing) RelayReactions.parseReaction(m.body) else null
                    }
                    val prevIsReaction = prev != null && !prev.isOutgoing && prev.kind == RelayAttachments.Kind.TEXT && RelayReactions.parseReaction(prev.body) != null
                    val nextIsReaction = next != null && !next.isOutgoing && next.kind == RelayAttachments.Kind.TEXT && RelayReactions.parseReaction(next.body) != null

                    val groupedWithPrev = prev != null && prev.kind != RelayAttachments.Kind.CALL &&
                        !showDateDivider &&
                        !showUnreadDivider &&
                        !showChannelSwitch &&
                        reactionParsed == null &&
                        !prevIsReaction &&
                        prev.isOutgoing == m.isOutgoing &&
                        prev.sender.equals(m.sender, ignoreCase = true) &&
                        (m.timestamp - prev.timestamp) in 0L..180_000L

                    val groupedWithNext = next != null && next.kind != RelayAttachments.Kind.CALL &&
                        (idx + 1) != firstUnreadIdx &&
                        isSameDay(m.timestamp, next.timestamp) &&
                        (!isMultiChannel || m.channel == next.channel) &&
                        reactionParsed == null &&
                        !nextIsReaction &&
                        next.isOutgoing == m.isOutgoing &&
                        next.sender.equals(m.sender, ignoreCase = true) &&
                        (next.timestamp - m.timestamp) in 0L..180_000L

                    if (showDateDivider) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = if (idx == 0) 2.dp else 18.dp, bottom = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = formatDateDivider(m.timestamp),
                                fontFamily = OrbMonoFontFamily,
                                fontSize = 10.sp,
                                color = palette.fgSubtle,
                            )
                        }
                    }

                    if (showUnreadDivider) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(modifier = Modifier.weight(1f).height(0.5.dp).background(palette.blue.copy(alpha = 0.45f)))
                            Text(
                                text = "New messages",
                                fontFamily = OrbMonoFontFamily,
                                fontSize = 9.5.sp,
                                color = palette.blue,
                            )
                            Box(modifier = Modifier.weight(1f).height(0.5.dp).background(palette.blue.copy(alpha = 0.45f)))
                        }
                    }

                    if (showChannelSwitch) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "via ${m.channel.label}",
                                fontFamily = OrbMonoFontFamily,
                                fontSize = 9.5.sp,
                                color = palette.fgSubtle,
                            )
                        }
                    }

                    val topSpacing = when {
                        showDateDivider || showUnreadDivider || showChannelSwitch -> 0.dp
                        reactionParsed != null -> 6.dp
                        groupedWithPrev -> 4.dp
                        else -> 14.dp
                    }

                    val isUnreadByMe = !m.isOutgoing && (!m.isReadLocally || m.id in unreadOnEntryIds)
                    val isUnseenBySender = !m.isOutgoing && !isUnreadByMe && !m.isReadReceiptSent
                    val isHighlighted = highlightedMessageId == m.id
                    val timeStr = timeFmt.format(Date(m.timestamp))
                    if (m.kind == RelayAttachments.Kind.CALL) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("☎︎  ", color = if (m.body.startsWith("Missed")) palette.red else palette.fgMuted)
                            Text(m.body, fontFamily = OrbBodyFontFamily, fontSize = 13.sp, color = palette.fgStrong)
                            Text("   $timeStr · ${m.channel.code}", fontFamily = OrbMonoFontFamily,
                                fontSize = 11.sp, color = palette.fgMuted)
                        }
                        return@itemsIndexed
                    }

                    // Fallback compact muted pill ONLY for orphaned reactions whose target message isn't in view
                    if (reactionParsed != null) {
                        val senderPrefix = if (isGroupThread && m.sender.isNotBlank()) "${m.sender} " else ""
                        val clipped = if (reactionParsed.snippet.length > 40) reactionParsed.snippet.take(39) + "…" else reactionParsed.snippet
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = topSpacing, start = if (isGroupThread) 34.dp else 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .widthIn(max = 280.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(palette.surface)
                                    .border(0.5.dp, palette.border, RoundedCornerShape(999.dp))
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text(
                                    text = "$senderPrefix${reactionParsed.emoji}" + if (clipped.isNotEmpty()) " “$clipped”" else "",
                                    fontFamily = OrbBodyFontFamily,
                                    fontSize = 11.5.sp,
                                    color = palette.fgMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Text(
                                    text = timeStr,
                                    fontFamily = OrbMonoFontFamily,
                                    fontSize = 9.sp,
                                    color = palette.fgSubtle,
                                )
                            }
                        }
                        return@itemsIndexed
                    }

                    // v2 (Orb transcript + Signal calm): incoming text sits on the canvas with a
                    // 3dp accent rail while unread; outgoing is an Orb user card (radius 10, hairline).
                    val sticker = m.kind == RelayAttachments.Kind.IMAGE && RelayAttachments.isSticker(m.body)
                    val bubbleBg = if (m.isOutgoing && !sticker) palette.outgoingBubble else Color.Transparent
                    val bubbleBorder: Color? = when {
                        isHighlighted -> palette.blue
                        m.isOutgoing && !sticker -> palette.outgoingBorder
                        else -> null
                    }
                    val bubbleBorderWidth = if (isHighlighted) 1.25.dp else 0.75.dp
                    val bubbleShape = if (m.isOutgoing) {
                        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 5.dp, bottomStart = 18.dp)
                    } else {
                        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 18.dp, bottomStart = 5.dp)
                    }
                    val railColor = palette.blue

                    val showSenderName = isGroupThread &&
                        !m.isOutgoing &&
                        !groupedWithPrev &&
                        m.sender.isNotBlank() &&
                        !m.sender.equals(contact.displayName, ignoreCase = true)

                    val showMemberAvatar = isGroupThread && !m.isOutgoing && !groupedWithNext
                    val reactions = reactionsByMessageId[m.id].orEmpty()
                    val hasReplyQuote = !m.replyToText.isNullOrBlank()
                    val hasEditHistory = m.editHistory.isNotEmpty()
                    val isEditExpanded = hasEditHistory && m.id in expandedEditIds
                    val firstUrl = remember(m.body) { URL_REGEX.find(m.body)?.value }
                    var showBubbleMenu by remember(m.id) { mutableStateOf(false) }

                    val toggleEditExpanded: () -> Unit = {
                        if (hasEditHistory) {
                            expandedEditIds = if (m.id in expandedEditIds) {
                                expandedEditIds - m.id
                            } else {
                                expandedEditIds + m.id
                            }
                        }
                    }

                    val bubbleMaxWidth = if (isGroupThread && !m.isOutgoing) 278.dp else 310.dp
                    val showTimestamp = sticker || !groupedWithNext || hasEditHistory || isUnreadByMe
                    val isShortSingleLineText = !hasReplyQuote &&
                        !hasEditHistory &&
                        m.kind == RelayAttachments.Kind.TEXT &&
                        m.state == RelayAttachments.State.FINAL &&
                        !m.body.contains('\n') &&
                        m.body.length <= 26 &&
                        firstUrl == null

                    val bubbleModifier = Modifier
                        .widthIn(max = bubbleMaxWidth)
                        .clip(bubbleShape)
                        .background(bubbleBg)
                        .let { base ->
                            if (bubbleBorder != null) base.border(bubbleBorderWidth, bubbleBorder, bubbleShape) else base
                        }
                        .let { base ->
                            if (!m.isOutgoing && isUnreadByMe) {
                                base.drawBehind {
                                    drawRoundRect(
                                        color = railColor,
                                        size = Size(3.dp.toPx(), size.height),
                                        cornerRadius = CornerRadius(1.5.dp.toPx()),
                                    )
                                }
                            } else base
                        }
                        .combinedClickable(
                            onClick = toggleEditExpanded,
                            onDoubleClick = hideKeyboard,
                            onLongClick = { showBubbleMenu = true },
                        )
                        .padding(
                            start = if (m.isOutgoing) 12.dp else 11.dp,
                            end = if (m.isOutgoing) 12.dp else 4.dp,
                            top = if (m.isOutgoing) 8.dp else 3.dp,
                            bottom = if (m.isOutgoing) 8.dp else 3.dp,
                        )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                top = topSpacing,
                                bottom = if (reactions.isNotEmpty()) 11.dp else 0.dp,
                            ),
                        horizontalAlignment = if (m.isOutgoing) Alignment.End else Alignment.Start,
                    ) {
                        if (showSenderName) {
                            Text(
                                text = m.sender,
                                fontFamily = OrbBodyFontFamily,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.fgMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 38.dp, bottom = 3.dp),
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = if (m.isOutgoing) Arrangement.End else Arrangement.Start,
                        ) {
                            if (isGroupThread && !m.isOutgoing) {
                                Box(
                                    modifier = Modifier.width(34.dp),
                                    contentAlignment = Alignment.BottomStart,
                                ) {
                                    if (showMemberAvatar) {
                                        RelaySenderAvatar(
                                            senderName = m.sender,
                                            channel = m.channel,
                                            allContacts = allContacts,
                                            size = 26.dp,
                                            palette = palette,
                                        )
                                    }
                                }
                            }

                            Box {
                                if (isShortSingleLineText) {
                                    Row(
                                        modifier = bubbleModifier,
                                        verticalAlignment = Alignment.Bottom,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        Text(
                                            text = m.body,
                                            fontFamily = OrbBodyFontFamily,
                                            color = palette.fgStrong,
                                            fontSize = 15.sp,
                                            lineHeight = 21.5.sp,
                                        )
                                        if (showTimestamp) {
                                            MessageTimestampMeta(
                                                timeStr = timeStr,
                                                isUnreadByMe = isUnreadByMe,
                                                isUnseenBySender = isUnseenBySender,
                                                palette = palette,
                                                modifier = Modifier.padding(bottom = 1.dp),
                                            )
                                        }
                                    }
                                } else {
                                    Column(modifier = bubbleModifier) {
                                        if (hasReplyQuote) {
                                            val quoteText = m.replyToText.orEmpty()
                                            val quoteSender = m.replyToSender.orEmpty()
                                            QuotedReplyBlock(
                                                sender = quoteSender,
                                                text = quoteText,
                                                accentColor = palette.fgMuted.copy(alpha = 0.55f),
                                                palette = palette,
                                                onClick = {
                                                    val normQ = RelayReactions.normalizeForMatch(quoteText)
                                                    val targetIdx = displayMessages.indexOfLast { cand ->
                                                        cand.id != m.id &&
                                                            cand.timestamp < m.timestamp &&
                                                            RelayReactions.normalizeForMatch(cand.body).let { b ->
                                                                b == normQ || (normQ.length >= 6 && (b.contains(normQ) || normQ.contains(b)))
                                                            }
                                                    }
                                                    if (targetIdx >= 0) {
                                                        val targetMsgId = displayMessages[targetIdx].id
                                                        coroutineScope.launch {
                                                            listState.animateScrollToItem(targetIdx + 1)
                                                            highlightedMessageId = targetMsgId
                                                            delay(1800L)
                                                            if (highlightedMessageId == targetMsgId) highlightedMessageId = null
                                                        }
                                                    }
                                                },
                                            )
                                            Spacer(modifier = Modifier.height(6.dp))
                                        }
                                        RelayMessageBubbleContent(message = m, palette = palette)
                                        if (isEditExpanded) {
                                            Spacer(modifier = Modifier.height(7.dp))
                                            EditedHistoryBlock(
                                                versions = m.editHistory,
                                                timeFmt = timeFmt,
                                                palette = palette,
                                            )
                                        }
                                        if (showTimestamp) {
                                            Spacer(modifier = Modifier.height(4.dp))
                                            MessageTimestampMeta(
                                                timeStr = timeStr,
                                                isUnreadByMe = isUnreadByMe,
                                                isUnseenBySender = isUnseenBySender,
                                                editCount = m.editHistory.size,
                                                isEditExpanded = isEditExpanded,
                                                onToggleEdit = if (hasEditHistory) toggleEditExpanded else null,
                                                palette = palette,
                                                modifier = Modifier.align(Alignment.End),
                                            )
                                        }
                                    }
                                }

                                DropdownMenu(
                                    expanded = showBubbleMenu,
                                    onDismissRequest = { showBubbleMenu = false },
                                    containerColor = palette.surface,
                                ) {
                                    if (m.channel == RelayChannel.SIGNAL) {
                                        val myEmojis = myReactionsByMessageId[m.id].orEmpty()
                                        val quickEmojis = listOf("❤️", "👍", "😂", "😮", "😢", "🙏")
                                        Row(
                                            modifier = Modifier
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            for (emoji in quickEmojis) {
                                                val alreadyReacted = emoji in myEmojis
                                                Box(
                                                    modifier = Modifier
                                                        .size(34.dp)
                                                        .clip(CircleShape)
                                                        .background(
                                                            if (alreadyReacted) Color(0xFF60A5FA).copy(alpha = 0.25f)
                                                            else palette.bg.copy(alpha = 0.6f),
                                                        )
                                                        .clickable {
                                                            showBubbleMenu = false
                                                            val remove = alreadyReacted
                                                            // Optimistic local update
                                                            RelayStore.upsertReaction(
                                                                context = context,
                                                                contactId = contact.id,
                                                                channel = m.channel,
                                                                targetMessageId = m.id,
                                                                sender = "Thomas",
                                                                emoji = emoji,
                                                                isOutgoing = true,
                                                                remove = remove,
                                                            )
                                                            val chatJid = contact.identities
                                                                .firstOrNull { it.channel == RelayChannel.SIGNAL && it.externalKey.isNotBlank() }
                                                                ?.externalKey
                                                                ?.ifBlank { m.conversationKey }
                                                                ?: m.conversationKey
                                                            coroutineScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                                                val res = RelayBridgeClient.sendReactionBlocking(
                                                                    context = context,
                                                                    channelCode = m.channel.code,
                                                                    chatJid = chatJid,
                                                                    targetTsMs = m.timestamp,
                                                                    emoji = emoji,
                                                                    remove = remove,
                                                                    senderHint = m.sender,
                                                                    bodyHint = m.body,
                                                                )
                                                                if (res.isFailure) {
                                                                    // Rollback optimistic change on error
                                                                    RelayStore.upsertReaction(
                                                                        context = context,
                                                                        contactId = contact.id,
                                                                        channel = m.channel,
                                                                        targetMessageId = m.id,
                                                                        sender = "Thomas",
                                                                        emoji = emoji,
                                                                        isOutgoing = true,
                                                                        remove = !remove,
                                                                    )
                                                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                                                        android.widget.Toast.makeText(
                                                                            context,
                                                                            "Reaction failed: ${res.exceptionOrNull()?.message ?: "error"}",
                                                                            android.widget.Toast.LENGTH_SHORT,
                                                                        ).show()
                                                                    }
                                                                }
                                                            }
                                                        },
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Text(text = emoji, fontSize = 18.sp)
                                                }
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(0.75.dp)
                                                .background(palette.border),
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "Reply",
                                                fontFamily = OrbBodyFontFamily,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = palette.fgStrong,
                                            )
                                        },
                                        onClick = {
                                            showBubbleMenu = false
                                            replyTarget = m
                                            channelIdentities.firstOrNull { it.channel == m.channel }?.let {
                                                selectedChannel = it.channel
                                            }
                                            runCatching { composerFocusRequester.requestFocus() }
                                        },
                                    )
                                    if (m.body.isNotBlank()) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = "Copy text",
                                                    fontFamily = OrbBodyFontFamily,
                                                    fontSize = 14.sp,
                                                    color = palette.fgStrong,
                                                )
                                            },
                                            onClick = {
                                                showBubbleMenu = false
                                                copyToClipboard(context, m.body)
                                            },
                                        )
                                    }
                                    if (firstUrl != null) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = "Copy link",
                                                    fontFamily = OrbBodyFontFamily,
                                                    fontSize = 14.sp,
                                                    color = palette.fgStrong,
                                                )
                                            },
                                            onClick = {
                                                showBubbleMenu = false
                                                copyToClipboard(context, firstUrl)
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "Message info",
                                                fontFamily = OrbBodyFontFamily,
                                                fontSize = 14.sp,
                                                color = palette.fgMuted,
                                            )
                                        },
                                        onClick = {
                                            showBubbleMenu = false
                                            infoDialogMessage = m
                                        },
                                    )
                                }

                                // Floating reaction pill overlapping bottom-right of the target bubble
                                if (reactions.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .offset(x = (-6).dp, y = 11.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(palette.surface)
                                            .border(0.75.dp, palette.border, RoundedCornerShape(999.dp))
                                            .padding(horizontal = 7.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        for ((emoji, count) in reactions) {
                                            Text(
                                                text = if (count > 1) "$emoji $count" else emoji,
                                                fontFamily = OrbBodyFontFamily,
                                                fontSize = 11.5.sp,
                                                color = palette.fgStrong,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "bottom_pad") { Spacer(modifier = Modifier.height(14.dp)) }
            }

            if (showScrollToBottom) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 14.dp, bottom = 10.dp)
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(palette.surface)
                        .border(0.75.dp, palette.border, CircleShape)
                        .clickable {
                            coroutineScope.launch {
                                if (displayMessages.isNotEmpty()) {
                                    listState.animateScrollToItem(displayMessages.size)
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "↓",
                        fontFamily = OrbBodyFontFamily,
                        fontSize = 15.sp,
                        color = palette.fgStrong,
                    )
                }
            }
        }

        val infoMsg = infoDialogMessage
        if (infoMsg != null) {
            val statusLabel = when {
                infoMsg.isOutgoing -> "Sent"
                infoMsg.isReadReceiptSent -> "Read"
                infoMsg.isReadLocally -> "Read in Relay (unseen by sender)"
                else -> "Unread"
            }
            AlertDialog(
                onDismissRequest = { infoDialogMessage = null },
                containerColor = palette.surface,
                titleContentColor = palette.fgStrong,
                textContentColor = palette.fgMuted,
                title = {
                    Text(
                        text = "Message info",
                        fontFamily = OrbBodyFontFamily,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Channel: ${infoMsg.channel.label}",
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 13.5.sp,
                            color = palette.fgStrong,
                        )
                        Text(
                            text = "From: ${if (infoMsg.isOutgoing) "You" else infoMsg.sender}",
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 13.5.sp,
                            color = palette.fgStrong,
                        )
                        Text(
                            text = "Time: ${fullDateTimeFmt.format(Date(infoMsg.timestamp))}",
                            fontFamily = OrbMonoFontFamily,
                            fontSize = 11.5.sp,
                            color = palette.fgMuted,
                        )
                        Text(
                            text = "State: $statusLabel",
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 13.sp,
                            color = palette.fgMuted,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { infoDialogMessage = null }) {
                        Text("Close", fontFamily = OrbBodyFontFamily, color = palette.fgStrong)
                    }
                },
            )
        }

        // Sleek Pill Composer
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (channelIdentities.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    channelIdentities.forEach { id ->
                        val active = selectedIdentity?.id == id.id
                        Text(
                            text = id.channel.label,
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 11.sp,
                            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                            color = if (active) palette.bg else palette.fgMuted,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (active) palette.fgStrong else palette.surface)
                                .border(0.75.dp, if (active) palette.fgStrong else palette.border, RoundedCornerShape(999.dp))
                                .clickable { selectedChannel = id.channel }
                                .padding(horizontal = 10.dp, vertical = 3.dp),
                        )
                    }
                }
            }
            val activeReply = replyTarget
            if (activeReply != null) {
                val replySender = if (activeReply.isOutgoing) {
                    "You"
                } else {
                    activeReply.sender.ifBlank { contact.displayName }
                }
                val replyPreview = activeReply.body.trim().ifBlank {
                    when (activeReply.kind) {
                        RelayAttachments.Kind.IMAGE -> "Photo"
                        RelayAttachments.Kind.VIDEO -> "Video"
                        RelayAttachments.Kind.AUDIO -> "Voice message"
                        RelayAttachments.Kind.DOCUMENT -> "Attachment"
                        else -> "Message"
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.surface)
                        .border(0.75.dp, palette.border, RoundedCornerShape(14.dp))
                        .padding(start = 10.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(2.5.dp)
                            .height(28.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(palette.blue),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Replying to $replySender",
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.fgStrong,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = replyPreview,
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 12.sp,
                            color = palette.fgMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = "✕",
                        fontFamily = OrbBodyFontFamily,
                        fontSize = 13.sp,
                        color = palette.fgMuted,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { replyTarget = null }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            val currentLive = activeLiveShare?.takeIf { it.contactId == contact.id }
            if (currentLive != null) {
                val minsLeft = ((currentLive.expiresAtMs - System.currentTimeMillis()) / 60_000L).coerceAtLeast(1L)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.surface)
                        .border(0.75.dp, palette.border, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(palette.green),
                        )
                        Text(
                            text = "Live location (${currentLive.channel.code}) · ${minsLeft}m left",
                            fontFamily = OrbMonoFontFamily,
                            fontSize = 11.5.sp,
                            color = palette.fgStrong,
                        )
                    }
                    Text(
                        text = "Stop",
                        fontFamily = OrbBodyFontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.red,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable {
                                RelayLocationSharer.stopLiveShare(context)
                                Toast.makeText(context, "Stopped live location", Toast.LENGTH_SHORT).show()
                            }
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
            val attachBusy = isSharingLocation || isSending
            val stageFiles: (List<Uri>) -> Unit = { uris ->
                if (uris.isNotEmpty()) {
                    pendingFiles.addAll(uris.distinct().filterNot { it in pendingFiles })
                    showAttachMenu = false
                    showLocationSubmenu = false
                }
            }
            val photoPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.GetMultipleContents(), stageFiles,
            )
            val filePickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenMultipleDocuments(), stageFiles,
            )

            if (showAttachMenu && selectedIdentity != null) {
                val target = selectedIdentity
                val supportsLocation = target.channel != RelayChannel.SMS || target.phoneOrHandle.isNotBlank()
                val supportsLive = RelayLocationSharer.supportsLiveLocation(target.channel)
                if (!showLocationSubmenu) {
                    androidx.compose.foundation.lazy.LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        item(key = "attach_photo") {
                            Text(
                                text = "Photo",
                                fontFamily = OrbBodyFontFamily,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.fgStrong,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(palette.surface)
                                    .border(0.75.dp, palette.border, RoundedCornerShape(999.dp))
                                    .clickable(enabled = !attachBusy) {
                                        photoPickerLauncher.launch("image/*")
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                        item(key = "attach_file") {
                            Text(
                                text = "File",
                                fontFamily = OrbBodyFontFamily,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.fgStrong,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(palette.surface)
                                    .border(0.75.dp, palette.border, RoundedCornerShape(999.dp))
                                    .clickable(enabled = !attachBusy) {
                                        filePickerLauncher.launch(arrayOf("*/*"))
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                        if (supportsLocation) {
                            item(key = "attach_location") {
                                Text(
                                    text = "Location",
                                    fontFamily = OrbBodyFontFamily,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.fgStrong,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(palette.surface)
                                        .border(0.75.dp, palette.border, RoundedCornerShape(999.dp))
                                        .clickable(enabled = !attachBusy) {
                                            showLocationSubmenu = true
                                        }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                } else {
                    val options: List<Pair<String, Int>> = buildList {
                        add("Current pin" to 0)
                        if (supportsLive) {
                            add("Live 15m" to 900)
                            add("Live 1h" to 3600)
                            add("Live 8h" to 28800)
                        }
                    }
                    androidx.compose.foundation.lazy.LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        item(key = "loc_back") {
                            Text(
                                text = "←",
                                fontFamily = OrbBodyFontFamily,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.fgMuted,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(palette.surface)
                                    .border(0.75.dp, palette.border, RoundedCornerShape(999.dp))
                                    .clickable(enabled = !attachBusy) { showLocationSubmenu = false }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                        items(options) { (label, durationSec) ->
                            Text(
                                text = if (isSharingLocation) "…" else label,
                                fontFamily = OrbBodyFontFamily,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.fgStrong,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(palette.surface)
                                    .border(0.75.dp, palette.border, RoundedCornerShape(999.dp))
                                    .clickable(enabled = !attachBusy) {
                                        isSharingLocation = true
                                        coroutineScope.launch {
                                            val (ok, err) = RelayLocationSharer.shareLocation(
                                                context = context,
                                                contactId = contact.id,
                                                identity = target,
                                                liveDurationSec = durationSec,
                                            )
                                            isSharingLocation = false
                                            showLocationSubmenu = false
                                            showAttachMenu = false
                                            if (!ok) {
                                                Toast.makeText(
                                                    context,
                                                    err ?: "Could not share location",
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            }
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
            if (pendingFiles.isNotEmpty()) {
                androidx.compose.foundation.lazy.LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                ) {
                    items(pendingFiles, key = { it.toString() }) { uri ->
                        var name by remember(uri) { mutableStateOf("Attachment") }
                        var photo by remember(uri) { mutableStateOf(false) }
                        LaunchedEffect(uri) {
                            val metadata = withContext(Dispatchers.IO) {
                                RelayBridgeClient.queryDisplayName(context, uri) to
                                    runCatching { context.contentResolver.getType(uri)?.startsWith("image/") == true }
                                        .getOrDefault(false)
                            }
                            name = metadata.first
                            photo = metadata.second
                        }
                        Row(
                            modifier = Modifier.clip(RoundedCornerShape(14.dp))
                                .background(palette.surface).border(0.75.dp, palette.border, RoundedCornerShape(14.dp))
                                .padding(start = 6.dp, top = 5.dp, bottom = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (photo) {
                                AsyncImage(
                                    model = uri, contentDescription = name, contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)),
                                )
                            }
                            Text(
                                text = name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = palette.fgStrong, fontSize = 13.sp, fontFamily = OrbBodyFontFamily,
                                modifier = Modifier.padding(start = 8.dp).widthIn(max = 144.dp),
                            )
                            Box(
                                modifier = Modifier.size(44.dp).clip(CircleShape)
                                    .clickable(enabled = !isSending, onClickLabel = "Remove $name") { pendingFiles.remove(uri) },
                                contentAlignment = Alignment.Center,
                            ) { Text("×", color = palette.fgMuted, fontSize = 21.sp) }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(palette.surface)
                    .border(0.75.dp, palette.border, RoundedCornerShape(24.dp))
                    .padding(start = 8.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(if (showAttachMenu) palette.fgStrong else Color.Transparent)
                        .clickable(enabled = selectedIdentity != null && !attachBusy) {
                            showAttachMenu = !showAttachMenu
                            if (!showAttachMenu) showLocationSubmenu = false
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val plusColor = if (showAttachMenu) palette.bg else palette.fgMuted
                    androidx.compose.foundation.Canvas(modifier = Modifier.size(14.dp)) {
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val strokeW = 1.7.dp.toPx()
                        if (showAttachMenu) {
                            val d = size.width * 0.28f
                            drawLine(
                                color = plusColor,
                                start = androidx.compose.ui.geometry.Offset(cx - d, cy - d),
                                end = androidx.compose.ui.geometry.Offset(cx + d, cy + d),
                                strokeWidth = strokeW,
                                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                            )
                            drawLine(
                                color = plusColor,
                                start = androidx.compose.ui.geometry.Offset(cx + d, cy - d),
                                end = androidx.compose.ui.geometry.Offset(cx - d, cy + d),
                                strokeWidth = strokeW,
                                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                            )
                        } else {
                            val arm = size.width * 0.36f
                            drawLine(
                                color = plusColor,
                                start = androidx.compose.ui.geometry.Offset(cx - arm, cy),
                                end = androidx.compose.ui.geometry.Offset(cx + arm, cy),
                                strokeWidth = strokeW,
                                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                            )
                            drawLine(
                                color = plusColor,
                                start = androidx.compose.ui.geometry.Offset(cx, cy - arm),
                                end = androidx.compose.ui.geometry.Offset(cx, cy + arm),
                                strokeWidth = strokeW,
                                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.width(6.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (draft.isEmpty()) {
                        Text(
                            text = "Message via ${selectedIdentity?.channel?.label ?: "Relay"}…",
                            fontFamily = OrbBodyFontFamily,
                            color = palette.fgSubtle,
                            fontSize = 15.sp,
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        textStyle = TextStyle(
                            fontFamily = OrbBodyFontFamily,
                            color = palette.fgStrong,
                            fontSize = 15.sp,
                            lineHeight = 20.5.sp,
                        ),
                        maxLines = 4,
                        cursorBrush = SolidColor(palette.fgStrong),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(composerFocusRequester),
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                val canSend = (draft.isNotBlank() || pendingFiles.isNotEmpty()) && selectedIdentity != null && !attachBusy
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(if (canSend) palette.fgStrong else palette.surfaceHover)
                        .clickable(enabled = canSend) {
                            val target = selectedIdentity ?: return@clickable
                            val textToSend = draft
                            if (pendingFiles.isNotEmpty()) {
                                val files = pendingFiles.toList()
                                if (target.channel == RelayChannel.SMS && files.size > 1) {
                                    Toast.makeText(context, "Attach one file at a time for MMS", Toast.LENGTH_SHORT).show()
                                    return@clickable
                                }
                                isSending = true
                                coroutineScope.launch {
                                    try {
                                        for ((index, uri) in files.withIndex()) {
                                            val (ok, error) = withContext(Dispatchers.IO) {
                                                runCatching {
                                                    RelayBridgeClient.sendAttachmentBlocking(
                                                        context, contact.id, target, uri,
                                                        caption = if (index == 0) textToSend else "",
                                                    )
                                                }.getOrElse { false to it.message }
                                            }
                                            if (!ok) {
                                                Toast.makeText(context, error ?: "Attachment failed", Toast.LENGTH_LONG).show()
                                                break
                                            }
                                            pendingFiles.remove(uri)
                                            if (index == 0 && draft == textToSend) draft = ""
                                        }
                                    } finally {
                                        isSending = false
                                    }
                                }
                                return@clickable
                            }
                            val replyingTo = replyTarget
                            val replySender = replyingTo?.let { rt ->
                                if (rt.isOutgoing) "You" else rt.sender.ifBlank { contact.displayName }
                            }.orEmpty()
                            val replySnippet = replyingTo?.let { rt ->
                                rt.body.trim().ifBlank {
                                    when (rt.kind) {
                                        RelayAttachments.Kind.IMAGE -> "Photo"
                                        RelayAttachments.Kind.VIDEO -> "Video"
                                        RelayAttachments.Kind.AUDIO -> "Voice message"
                                        RelayAttachments.Kind.DOCUMENT -> "Attachment"
                                        else -> "Message"
                                    }
                                }
                            }.orEmpty()
                            isSending = true
                            coroutineScope.launch {
                                val (ok, err) = try {
                                    onSend(target, textToSend, replySender, replySnippet)
                                } finally {
                                    isSending = false
                                }
                                if (ok) {
                                    if (draft == textToSend) draft = ""
                                    if (replyTarget == replyingTo) replyTarget = null
                                } else {
                                    Toast.makeText(
                                        context,
                                        err ?: "Send failed",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSending) {
                        Text(
                            text = "…",
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 13.sp,
                            color = palette.fgMuted,
                        )
                    } else {
                        val arrowColor = if (canSend) palette.bg else palette.fgSubtle
                        androidx.compose.foundation.Canvas(modifier = Modifier.size(14.dp)) {
                            val cx = size.width / 2f
                            val top = size.height * 0.18f
                            val bottom = size.height * 0.84f
                            val wing = size.width * 0.30f
                            val strokeW = 1.8.dp.toPx()
                            drawLine(
                                color = arrowColor,
                                start = androidx.compose.ui.geometry.Offset(cx, bottom),
                                end = androidx.compose.ui.geometry.Offset(cx, top),
                                strokeWidth = strokeW,
                                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                            )
                            val head = androidx.compose.ui.graphics.Path().apply {
                                moveTo(cx - wing, top + wing)
                                lineTo(cx, top)
                                lineTo(cx + wing, top + wing)
                            }
                            drawPath(
                                path = head,
                                color = arrowColor,
                                style = androidx.compose.ui.graphics.drawscope.Stroke(
                                    width = strokeW,
                                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                                    join = androidx.compose.ui.graphics.StrokeJoin.Round,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageTimestampMeta(
    timeStr: String,
    isUnreadByMe: Boolean,
    isUnseenBySender: Boolean,
    palette: RelayPalette,
    modifier: Modifier = Modifier,
    editCount: Int = 0,
    isEditExpanded: Boolean = false,
    onToggleEdit: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (editCount > 0) {
            val editLabel = if (editCount > 1) "edited · $editCount" else "edited"
            Text(
                text = editLabel,
                fontFamily = OrbMonoFontFamily,
                fontSize = 9.5.sp,
                color = if (isEditExpanded) palette.blue else palette.fgMuted,
                modifier = if (onToggleEdit != null) {
                    Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable(onClick = onToggleEdit)
                        .padding(horizontal = 3.dp, vertical = 1.dp)
                } else {
                    Modifier
                },
            )
        }
        if (isUnreadByMe) {
            Box(
                modifier = Modifier
                    .size(4.5.dp)
                    .clip(CircleShape)
                    .background(palette.blue),
            )
        } else if (isUnseenBySender) {
            Box(
                modifier = Modifier
                    .size(4.5.dp)
                    .clip(CircleShape)
                    .background(palette.unseenSenderDot),
            )
        }
        Text(
            text = timeStr,
            fontFamily = OrbMonoFontFamily,
            fontSize = 9.5.sp,
            color = palette.fgSubtle,
        )
    }
}

@Composable
private fun EditedHistoryBlock(
    versions: List<RelayEditVersion>,
    timeFmt: SimpleDateFormat,
    palette: RelayPalette,
) {
    val bgTint = if (palette.isDark) Color.Black.copy(alpha = 0.24f) else Color.Black.copy(alpha = 0.04f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(bgTint)
            .border(0.5.dp, palette.border.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = if (versions.size > 1) "PREVIOUS VERSIONS" else "PREVIOUS VERSION",
            fontFamily = OrbMonoFontFamily,
            fontSize = 8.5.sp,
            letterSpacing = 0.9.sp,
            color = palette.fgSubtle,
        )
        versions.asReversed().forEachIndexed { idx, v ->
            if (idx > 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(0.5.dp)
                        .background(palette.divider),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                if (v.timestamp > 0L) {
                    Text(
                        text = timeFmt.format(Date(v.timestamp)),
                        fontFamily = OrbMonoFontFamily,
                        fontSize = 9.sp,
                        color = palette.fgSubtle,
                    )
                }
                Text(
                    text = v.body,
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 12.5.sp,
                    lineHeight = 17.5.sp,
                    color = palette.fgMuted,
                )
            }
        }
    }
}

@Composable
private fun RelayMessageBubbleContent(
    message: RelayMessage,
    palette: RelayPalette,
) {
    val mediaFile = message.mediaPath
        ?.takeIf { it.isNotBlank() }
        ?.let { File(it) }
        ?.takeIf { it.isFile && it.length() > 0L }

    val isAvailable = mediaFile != null &&
        message.state != RelayAttachments.State.PLACEHOLDER &&
        message.state != RelayAttachments.State.PURGED

    when {
        isAvailable && mediaFile != null && (message.kind == RelayAttachments.Kind.IMAGE || message.kind == RelayAttachments.Kind.VIDEO) -> {
            val context = LocalContext.current
            val isVideo = message.kind == RelayAttachments.Kind.VIDEO
            val sticker = !isVideo && RelayAttachments.isSticker(message.body)
            val imageRequest = remember(mediaFile.absolutePath) {
                ImageRequest.Builder(context)
                    .data(mediaFile)
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .build()
            }
            Box(
                modifier = (if (sticker) Modifier.size(136.dp) else Modifier
                    .width(224.dp)
                    .heightIn(min = 132.dp, max = 224.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceHover))
                    .clickable {
                        context.startActivity(
                            Intent(context, SecureImageActivity::class.java)
                                .putExtra(SecureImageActivity.EXTRA_ROW_ID, message.id),
                        )
                    },
            ) {
                if (sticker && android.os.Build.VERSION.SDK_INT >= 28) {
                    RelaySticker(mediaFile)
                } else {
                    AsyncImage(
                        model = imageRequest,
                        contentDescription = if (sticker) "Sticker" else if (isVideo) "Video preview" else "Attachment",
                        contentScale = if (sticker) ContentScale.Fit else ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 132.dp, max = 224.dp),
                    )
                }
                if (isVideo) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.56f))
                            .border(1.dp, Color.White.copy(alpha = 0.28f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "▶",
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 15.sp,
                            color = Color(0xFFF4F4F5),
                            modifier = Modifier.offset(x = 1.dp),
                        )
                    }
                    Text(
                        text = "VIDEO",
                        fontFamily = OrbMonoFontFamily,
                        fontSize = 9.sp,
                        letterSpacing = 0.8.sp,
                        color = Color(0xFFF4F4F5),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.54f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                if (message.ephemeral == RelayAttachments.Ephemeral.VIEW_ONCE) {
                    Text(
                        text = "①",
                        fontFamily = OrbMonoFontFamily,
                        fontSize = 10.sp,
                        color = Color(0xFFF4F4F5),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.Black.copy(alpha = 0.58f))
                            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            val cleanedCaption = cleanMediaCaption(message.body)
            if (!sticker && cleanedCaption.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                LinkifiedMessageText(text = cleanedCaption, palette = palette)
            }
        }

        isAvailable && mediaFile != null && message.kind == RelayAttachments.Kind.AUDIO -> {
            RelayAudioPlayerBubble(
                audioFile = mediaFile,
                palette = palette,
            )
            val cleanedCaption = cleanMediaCaption(message.body)
            if (cleanedCaption.isNotEmpty()) {
                Spacer(modifier = Modifier.height(5.dp))
                LinkifiedMessageText(text = cleanedCaption, palette = palette)
            }
        }

        message.kind == RelayAttachments.Kind.DOCUMENT && message.state != RelayAttachments.State.PURGED -> {
            DocumentChipBubble(
                body = message.body,
                mediaFile = mediaFile,
                palette = palette,
            )
        }

        message.state == RelayAttachments.State.PURGED -> {
            Text(
                text = "${attachmentKindLabel(message.kind)} · local copy removed",
                fontFamily = OrbMonoFontFamily,
                fontSize = 11.sp,
                color = palette.fgSubtle,
            )
        }

        message.state == RelayAttachments.State.PLACEHOLDER -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (message.ephemeral == RelayAttachments.Ephemeral.VIEW_ONCE) {
                    Text(
                        text = "①",
                        fontFamily = OrbMonoFontFamily,
                        fontSize = 11.sp,
                        color = palette.fgMuted,
                    )
                }
                val caption = cleanMediaCaption(message.body)
                if (caption.isNotEmpty() && URL_REGEX.containsMatchIn(caption)) {
                    LinkifiedMessageText(
                        text = "${attachmentKindLabel(message.kind)} · $caption",
                        palette = palette,
                    )
                } else {
                    Text(
                        text = if (caption.isNotEmpty()) "${attachmentKindLabel(message.kind)} · $caption" else attachmentKindLabel(message.kind),
                        fontFamily = OrbBodyFontFamily,
                        fontSize = 13.5.sp,
                        color = palette.fgMuted,
                    )
                }
            }
        }

        else -> {
            LinkifiedMessageText(text = message.body, palette = palette)
        }
    }
}

@Composable
private fun RelayAudioPlayerBubble(
    audioFile: File,
    palette: RelayPalette,
) {
    val playingPath by RelayAudioPlayer.playingPath.collectAsState()
    val isPlaying = playingPath == audioFile.absolutePath
    var progress by remember(audioFile.absolutePath) { mutableFloatStateOf(0f) }
    var elapsedMs by remember(audioFile.absolutePath) { mutableIntStateOf(0) }
    var totalMs by remember(audioFile.absolutePath) { mutableIntStateOf(0) }

    LaunchedEffect(isPlaying, audioFile.absolutePath) {
        while (isPlaying) {
            RelayAudioPlayer.progressFor(audioFile.absolutePath)?.let { (cur, dur) ->
                elapsedMs = cur
                totalMs = dur
                progress = (cur.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
            }
            delay(150L)
        }
    }

    Row(
        modifier = Modifier
            .widthIn(min = 188.dp, max = 236.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (palette.isDark) Color.Black.copy(alpha = 0.24f) else Color.Black.copy(alpha = 0.045f))
            .clickable { RelayAudioPlayer.toggle(audioFile.absolutePath) }
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(palette.fgStrong),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (isPlaying) "⏸" else "▶",
                fontFamily = OrbBodyFontFamily,
                fontSize = 11.sp,
                color = palette.bg,
                modifier = if (isPlaying) Modifier else Modifier.offset(x = 1.dp),
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(palette.border),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress.coerceAtLeast(if (isPlaying) 0.04f else 0f))
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(palette.blue),
                )
            }
            Text(
                text = if (totalMs > 0) {
                    "${formatDurationMs(elapsedMs)} / ${formatDurationMs(totalMs)}"
                } else {
                    "Voice · ${formatBytes(audioFile.length())}"
                },
                fontFamily = OrbMonoFontFamily,
                fontSize = 9.5.sp,
                color = palette.fgMuted,
            )
        }
    }
}

@Composable
private fun DocumentChipBubble(
    body: String,
    mediaFile: File?,
    palette: RelayPalette,
) {
    val context = LocalContext.current
    val label = cleanMediaCaption(body).ifBlank { "Document" }
    val ext = label.substringAfterLast('.', "").uppercase().take(5).ifBlank { "FILE" }
    val ready = mediaFile != null && mediaFile.isFile && mediaFile.length() > 0L
    val sizeStr = if (ready) formatBytes(mediaFile!!.length()) else null
    Row(
        modifier = Modifier
            .widthIn(min = 196.dp, max = 264.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (palette.isDark) Color.Black.copy(alpha = 0.24f) else Color.Black.copy(alpha = 0.045f))
            .border(0.5.dp, palette.border, RoundedCornerShape(10.dp))
            .clickable {
                if (ready && mediaFile != null) {
                    runCatching {
                        val extLower = label.substringAfterLast('.', "").lowercase()
                        val mime = android.webkit.MimeTypeMap.getSingleton()
                            .getMimeTypeFromExtension(extLower)
                            ?: "application/octet-stream"
                        val authority = "${context.packageName}.fileprovider"
                        val uri = runCatching {
                            androidx.core.content.FileProvider.getUriForFile(context, authority, mediaFile)
                        }.getOrElse {
                            val shareDir = File(context.cacheDir, "relay_share").apply { mkdirs() }
                            val safeName = label.replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { mediaFile.name }
                            val copy = File(shareDir, safeName)
                            if (!copy.isFile || copy.length() != mediaFile.length()) {
                                mediaFile.copyTo(copy, overwrite = true)
                            }
                            androidx.core.content.FileProvider.getUriForFile(context, authority, copy)
                        }
                        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, mime)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(Intent.createChooser(viewIntent, label))
                    }.onFailure {
                        Toast.makeText(context, "No app available to open .$ext", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    RelayMediaClient.syncPendingAsync(context)
                    Toast.makeText(context, "Downloading document…", Toast.LENGTH_SHORT).show()
                }
            }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(if (ready) palette.blue.copy(alpha = 0.16f) else palette.surfaceHover)
                .border(0.5.dp, if (ready) palette.blue.copy(alpha = 0.35f) else palette.border, RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 4.dp),
        ) {
            Text(
                text = ext,
                fontFamily = OrbMonoFontFamily,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (ready) palette.blue else palette.fgMuted,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                fontFamily = OrbBodyFontFamily,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = palette.fgStrong,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (ready) "${sizeStr ?: "File"} · Tap to open" else "Tap to download",
                fontFamily = OrbMonoFontFamily,
                fontSize = 9.5.sp,
                color = palette.fgSubtle,
            )
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("Relay", text))
    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
}

private fun formatDurationMs(ms: Int): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_048_576L -> "%.1f MB".format(Locale.US, bytes / 1_048_576.0)
    bytes >= 1024L -> "${bytes / 1024L} KB"
    else -> "$bytes B"
}

@Composable
private fun LinkifiedMessageText(
    text: String,
    palette: RelayPalette,
) {
    val context = LocalContext.current
    val linkColor = palette.blue
    val annotated = remember(text, linkColor, context) {
        val matches = URL_REGEX.findAll(text).toList()
        if (matches.isEmpty()) {
            null
        } else {
            buildAnnotatedString {
                append(text)
                for (m in matches) {
                    val trimmed = m.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}')
                    if (trimmed.isEmpty()) continue
                    val targetUrl = if (trimmed.startsWith("http://", ignoreCase = true) ||
                        trimmed.startsWith("https://", ignoreCase = true)
                    ) trimmed else "https://$trimmed"
                    addLink(
                        LinkAnnotation.Url(
                            url = targetUrl,
                            styles = TextLinkStyles(
                                style = SpanStyle(
                                    color = linkColor,
                                    textDecoration = TextDecoration.Underline,
                                ),
                            ),
                            linkInteractionListener = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }.onFailure {
                                    Toast.makeText(context, "Unable to open link", Toast.LENGTH_SHORT).show()
                                }
                            },
                        ),
                        start = m.range.first,
                        end = m.range.first + trimmed.length,
                    )
                }
            }
        }
    }
    if (annotated != null) {
        Text(
            text = annotated,
            fontFamily = OrbBodyFontFamily,
            color = palette.fgStrong,
            fontSize = 15.sp,
            lineHeight = 21.5.sp,
        )
    } else {
        Text(
            text = text,
            fontFamily = OrbBodyFontFamily,
            color = palette.fgStrong,
            fontSize = 15.sp,
            lineHeight = 21.5.sp,
        )
    }
}

@Composable
private fun QuotedReplyBlock(
    sender: String,
    text: String,
    accentColor: Color,
    palette: RelayPalette,
    onClick: () -> Unit,
) {
    val bgTint = if (palette.isDark) Color.Black.copy(alpha = 0.28f) else Color.Black.copy(alpha = 0.045f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(bgTint)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(2.dp)
                .height(if (sender.isNotBlank()) 28.dp else 16.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(accentColor),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            if (sender.isNotBlank()) {
                Text(
                    text = sender,
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.fgStrong.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = text.replace('\n', ' '),
                fontFamily = OrbBodyFontFamily,
                fontSize = 12.sp,
                color = palette.fgMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun cleanMediaCaption(raw: String): String {
    var trimmed = raw.trim()
        .removePrefix("①")
        .removePrefix("🖼")
        .removePrefix("🖼️")
        .removePrefix("📷")
        .removePrefix("🎥")
        .removePrefix("📹")
        .removePrefix("🎬")
        .removePrefix("🎤")
        .removePrefix("🎙")
        .removePrefix("🎙️")
        .removePrefix("🎵")
        .removePrefix("📄")
        .removePrefix("📎")
        .removePrefix("💟")
        .trim()
    for (tag in listOf("[Image]", "[Photo]", "[Video]", "[Audio]", "[Voice]", "[Document]", "[Sticker]")) {
        if (trimmed.startsWith(tag, ignoreCase = true)) {
            trimmed = trimmed.substring(tag.length).trim()
        }
    }
    return if (trimmed.equals("photo", ignoreCase = true) ||
        trimmed.equals("image", ignoreCase = true) ||
        trimmed.equals("video", ignoreCase = true) ||
        trimmed.equals("audio", ignoreCase = true) ||
        trimmed.equals("voice message", ignoreCase = true) ||
        trimmed.equals("sticker", ignoreCase = true) ||
        trimmed.equals("document", ignoreCase = true) ||
        trimmed.equals("sent a photo", ignoreCase = true) ||
        trimmed.equals("sent a video", ignoreCase = true) ||
        trimmed.equals("sent a voice message", ignoreCase = true)
    ) {
        ""
    } else {
        trimmed
    }
}

private fun attachmentKindLabel(kind: RelayAttachments.Kind): String = when (kind) {
    RelayAttachments.Kind.IMAGE -> "Photo"
    RelayAttachments.Kind.VIDEO -> "Video"
    RelayAttachments.Kind.AUDIO -> "Audio"
    RelayAttachments.Kind.DOCUMENT -> "Document"
    RelayAttachments.Kind.CALL -> "Call"
    RelayAttachments.Kind.TEXT -> "Media"
}

private fun isSameDay(ts1: Long, ts2: Long): Boolean {
    val c1 = Calendar.getInstance().apply { timeInMillis = ts1 }
    val c2 = Calendar.getInstance().apply { timeInMillis = ts2 }
    return c1.get(Calendar.YEAR) == c2.get(Calendar.YEAR) &&
        c1.get(Calendar.DAY_OF_YEAR) == c2.get(Calendar.DAY_OF_YEAR)
}

private fun formatDateDivider(ts: Long): String {
    val now = System.currentTimeMillis()
    if (isSameDay(ts, now)) return "Today"
    if (isSameDay(ts, now - 24L * 60L * 60L * 1000L)) return "Yesterday"
    return SimpleDateFormat("MMM d", Locale.US).format(Date(ts))
}

@Composable
private fun RelayChannelBadgeDot(
    channel: RelayChannel,
    ringColor: Color,
    modifier: Modifier = Modifier,
) {
    val (iconRes, badgeBg) = when (channel) {
        RelayChannel.TELEGRAM -> R.drawable.ic_relay_notif_telegram to Color(0xFF229ED9)
        RelayChannel.WHATSAPP -> R.drawable.ic_relay_notif_whatsapp to Color(0xFF25D366)
        RelayChannel.SIGNAL -> R.drawable.ic_relay_notif_signal to Color(0xFF3A76F0)
        RelayChannel.SMS -> R.drawable.ic_relay_notif_sms to Color(0xFFE5A93B)
    }
    Box(
        modifier = modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(ringColor)
            .padding(1.5.dp)
            .clip(CircleShape)
            .background(badgeBg),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(id = iconRes),
            contentDescription = channel.label,
            colorFilter = ColorFilter.tint(Color.White),
            modifier = Modifier.size(9.5.dp),
        )
    }
}

@Composable
private fun RelayContactAvatar(
    contact: RelayContact,
    size: Dp,
    fontSize: TextUnit,
    palette: RelayPalette,
) {
    val context = LocalContext.current
    val localAvatarFile = remember(contact.avatarPath, contact.id) {
        contact.avatarPath
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it) }
            ?.takeIf { it.isFile && it.length() > 0L }
    }
    val fileMtime = localAvatarFile?.lastModified() ?: 0L
    var photoUri by remember(contact.id, contact.identities, localAvatarFile) {
        mutableStateOf<Uri?>(
            if (localAvatarFile != null) null else RelayAvatars.peekCachedForContact(contact),
        )
    }
    LaunchedEffect(contact.id, contact.identities, localAvatarFile) {
        if (localAvatarFile == null && photoUri == null) {
            photoUri = withContext(Dispatchers.IO) {
                RelayAvatars.resolveForContact(context, contact)
            }
        }
    }
    val imageModel: Any? = remember(localAvatarFile, fileMtime, photoUri) {
        if (localAvatarFile != null) {
            ImageRequest.Builder(context)
                .data(localAvatarFile)
                .memoryCacheKey("${localAvatarFile.absolutePath}:$fileMtime")
                .diskCachePolicy(CachePolicy.DISABLED)
                .build()
        } else {
            photoUri
        }
    }
    var loadFailed by remember(imageModel) { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(palette.surfaceHover)
            .border(0.5.dp, palette.border, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = contact.displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?",
            fontFamily = OrbBodyFontFamily,
            fontSize = fontSize,
            fontWeight = FontWeight.Medium,
            color = palette.fgMuted,
        )
        if (imageModel != null && !loadFailed) {
            AsyncImage(
                model = imageModel,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onError = { loadFailed = true },
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape),
            )
        }
    }
}

@Composable
private fun RelaySenderAvatar(
    senderName: String,
    channel: RelayChannel,
    allContacts: List<RelayContact>,
    size: Dp,
    palette: RelayPalette,
) {
    val context = LocalContext.current
    var resolvedModel by remember(senderName, allContacts) {
        mutableStateOf<Any?>(RelayAvatars.peekSenderAvatarFile(context, senderName, allContacts))
    }
    LaunchedEffect(senderName, channel) {
        if (resolvedModel == null) {
            resolvedModel = withContext(Dispatchers.IO) {
                RelayAvatars.resolveSenderAvatar(context, senderName, channel, allContacts)
            }
        }
    }
    var loadFailed by remember(resolvedModel) { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(palette.surfaceHover)
            .border(0.5.dp, palette.border, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = senderName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?",
            fontFamily = OrbBodyFontFamily,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            color = palette.fgMuted,
        )
        if (resolvedModel != null && !loadFailed) {
            AsyncImage(
                model = resolvedModel,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onError = { loadFailed = true },
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape),
            )
        }
    }
}

@Composable
private fun RelayBridgesDialog(
    bridges: List<RelayBridgeStatus>,
    initialReconnectChannel: String?,
    palette: RelayPalette,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busyChannel by remember { mutableStateOf<String?>(null) }
    var activePairing by remember { mutableStateOf<RelayBridgePairing?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var notifEnabled by remember { mutableStateOf(RelayNotificationPoster.isEnabled(context)) }
    var suppressSource by remember { mutableStateOf(RelayNotificationPoster.isSuppressSourceEnabled(context)) }

    fun startReconnect(channel: String, forceRelink: Boolean = false) {
        if (busyChannel != null) return
        busyChannel = channel
        errorMessage = null
        statusNotice = null
        scope.launch {
            if (channel.equals("SMS", ignoreCase = true)) {
                val fresh = withContext(Dispatchers.IO) {
                    runCatching { RelayMobilePeerServer.refreshMeshListener() }
                    runCatching { RelaySmsSync.syncBlocking(context, pushGateway = true) }
                    RelayBridgeClient.fetchStatusBlocking(context).orEmpty()
                }
                busyChannel = null
                val sms = fresh.firstOrNull { it.channel.equals("SMS", ignoreCase = true) }
                if (sms != null && sms.connected) {
                    statusNotice = "Mobile SMS connected"
                } else {
                    statusNotice = "Mobile SMS sync triggered"
                }
                return@launch
            }
            val res = withContext(Dispatchers.IO) {
                RelayBridgeClient.triggerReconnectBlocking(
                    context = context,
                    channelCode = channel,
                    forceRelink = forceRelink,
                )
            }
            busyChannel = null
            if (!res.ok) {
                errorMessage = res.error.ifBlank { "Unable to reconnect $channel" }
            } else if (res.pairing != null) {
                activePairing = res.pairing
            } else if (res.status == "connected" || res.mode == "restarted") {
                activePairing = null
                statusNotice = "$channel reconnected"
            }
        }
    }

    // Refresh immediately on open and auto-start if triggered from the warning banner
    LaunchedEffect(Unit) {
        val fresh = withContext(Dispatchers.IO) { RelayBridgeClient.fetchStatusBlocking(context) }.orEmpty()
        val existingPairing = fresh.firstNotNullOfOrNull { it.pairing }
        if (existingPairing != null) {
            activePairing = existingPairing
        } else if (!initialReconnectChannel.isNullOrBlank()) {
            val target = fresh.firstOrNull { it.channel.equals(initialReconnectChannel, ignoreCase = true) }
            if (target == null || !target.connected) {
                startReconnect(initialReconnectChannel, forceRelink = target?.status == "needs_link")
            }
        }
    }

    // Live-poll bridge status every 2.5s while a pairing session is open
    LaunchedEffect(activePairing?.channel, activePairing?.state) {
        val current = activePairing ?: return@LaunchedEffect
        while (activePairing?.channel == current.channel) {
            delay(2_500L)
            val fresh = withContext(Dispatchers.IO) { RelayBridgeClient.fetchStatusBlocking(context) }.orEmpty()
            val target = fresh.firstOrNull { it.channel == current.channel }
            if (target != null && target.connected) {
                activePairing = null
                statusNotice = "${target.label} connected"
                RelayTextSync.syncNowAsync(context)
                break
            }
            if (target?.pairing != null) {
                activePairing = target.pairing
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surface,
        titleContentColor = palette.fgStrong,
        textContentColor = palette.fgMuted,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Sync Bridges",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "⟳",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 15.sp,
                    color = palette.fgMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { RelayBridgeClient.refreshStatusAsync(context) }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.bg)
                        .border(0.75.dp, palette.border, RoundedCornerShape(10.dp))
                        .clickable {
                            notifEnabled = !notifEnabled
                            RelayNotificationPoster.setEnabled(context, notifEnabled)
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Relay notifications",
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.fgStrong,
                        )
                        Text(
                            text = "Unified alerts with Reply & VU ✓",
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 11.5.sp,
                            color = palette.fgMuted,
                        )
                    }
                    Text(
                        text = if (notifEnabled) "ON" else "OFF",
                        fontFamily = OrbMonoFontFamily,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (notifEnabled) Color(0xFF4ADE80) else palette.fgSubtle,
                    )
                }
                if (notifEnabled) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.bg)
                            .border(0.75.dp, palette.border, RoundedCornerShape(10.dp))
                            .clickable {
                                suppressSource = !suppressSource
                                RelayNotificationPoster.setSuppressSourceEnabled(context, suppressSource)
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Hide source app alerts",
                                fontFamily = OrbBodyFontFamily,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.fgStrong,
                            )
                            Text(
                                text = "Dismiss WA/SG/TG notifs without read receipt",
                                fontFamily = OrbBodyFontFamily,
                                fontSize = 11.sp,
                                color = palette.fgMuted,
                            )
                        }
                        Text(
                            text = if (suppressSource) "ON" else "OFF",
                            fontFamily = OrbMonoFontFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (suppressSource) Color(0xFF60A5FA) else palette.fgSubtle,
                        )
                    }
                }
                val list = bridges.ifEmpty {
                    listOf(
                        RelayBridgeStatus("SG", "Signal", "offline", false, "Checking…", "", false, true),
                        RelayBridgeStatus("WA", "WhatsApp", "offline", false, "Checking…", "", false, true),
                        RelayBridgeStatus("TG", "Telegram", "offline", false, "Checking…", "", false, true),
                    )
                }

                for (bridge in list) {
                    val dotColor = when {
                        bridge.connected -> palette.green
                        bridge.status == "reconnecting" -> palette.blue
                        bridge.status == "needs_link" -> palette.amber
                        else -> palette.red
                    }
                    val isBusy = busyChannel == bridge.channel
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.surfaceHover)
                            .border(0.75.dp, palette.border, RoundedCornerShape(10.dp))
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = bridge.label,
                                fontFamily = OrbBodyFontFamily,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.fgStrong,
                            )
                            Text(
                                text = if (isBusy) "Starting reconnect…" else bridge.detail.ifBlank { bridge.status },
                                fontFamily = OrbBodyFontFamily,
                                fontSize = 11.5.sp,
                                color = palette.fgMuted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val isSmsBridge = bridge.channel.equals("SMS", ignoreCase = true)
                        if (isSmsBridge || bridge.canReconnect) {
                            Text(
                                text = when {
                                    isBusy -> "…"
                                    isSmsBridge && bridge.connected -> "Sync"
                                    bridge.connected -> "Relink"
                                    else -> "Reconnect"
                                },
                                fontFamily = OrbBodyFontFamily,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (bridge.connected) palette.fgMuted else palette.bg,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (bridge.connected) palette.surface else palette.fgStrong)
                                    .border(0.75.dp, if (bridge.connected) palette.border else palette.fgStrong, RoundedCornerShape(999.dp))
                                    .clickable(enabled = busyChannel == null) {
                                        startReconnect(bridge.channel, forceRelink = !isSmsBridge && (bridge.connected || bridge.status == "needs_link"))
                                    }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }

                if (!statusNotice.isNullOrBlank()) {
                    Text(
                        text = statusNotice.orEmpty(),
                        fontFamily = OrbBodyFontFamily,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.green,
                    )
                }

                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage.orEmpty(),
                        fontFamily = OrbBodyFontFamily,
                        fontSize = 12.sp,
                        color = palette.red,
                    )
                }

                val pairing = activePairing
                if (pairing != null) {
                    val qrBitmap = remember(pairing.qrPngB64) {
                        if (pairing.qrPngB64.isBlank()) {
                            null
                        } else {
                            runCatching {
                                val bytes = Base64.decode(pairing.qrPngB64, Base64.DEFAULT)
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            }.getOrNull()
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.bg)
                            .border(0.75.dp, palette.border, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "PAIRING · ${pairing.channel} · WAITING",
                            fontFamily = OrbMonoFontFamily,
                            fontSize = 9.5.sp,
                            letterSpacing = 1.sp,
                            color = palette.blue,
                        )

                        if (pairing.instructions.isNotBlank()) {
                            Text(
                                text = pairing.instructions,
                                fontFamily = OrbBodyFontFamily,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = palette.fgMuted,
                            )
                        }

                        if (pairing.pairCode.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.surface)
                                    .border(0.75.dp, palette.border, RoundedCornerShape(10.dp))
                                    .clickable { copyToClipboard(context, pairing.pairCode) }
                                    .padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = pairing.pairCode,
                                    fontFamily = OrbMonoFontFamily,
                                    fontSize = 22.sp,
                                    letterSpacing = 2.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.fgStrong,
                                )
                            }
                        }

                        // Primary same-phone action buttons
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (pairing.deepLink.isNotBlank()) {
                                val appLabel = when (pairing.channel) {
                                    "SG" -> "Open in Signal"
                                    "TG" -> "Open in Telegram"
                                    else -> "Open app"
                                }
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(palette.fgStrong)
                                        .clickable {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Intent.ACTION_VIEW, Uri.parse(pairing.deepLink))
                                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                                )
                                            }.onFailure {
                                                copyToClipboard(context, pairing.deepLink)
                                            }
                                        }
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = appLabel,
                                        fontFamily = OrbBodyFontFamily,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.bg,
                                    )
                                }
                            } else if (pairing.pairCode.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(palette.fgStrong)
                                        .clickable {
                                            copyToClipboard(context, pairing.pairCode)
                                            runCatching {
                                                context.packageManager.getLaunchIntentForPackage(RelayChannel.WHATSAPP.packageName)
                                                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    ?.let { context.startActivity(it) }
                                            }
                                        }
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "Copy & Open WhatsApp",
                                        fontFamily = OrbBodyFontFamily,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.bg,
                                    )
                                }
                            }

                            val copyVal = pairing.deepLink.ifBlank { pairing.pairCode.ifBlank { pairing.qrPayload } }
                            if (copyVal.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(palette.surface)
                                        .border(0.75.dp, palette.border, RoundedCornerShape(999.dp))
                                        .clickable { copyToClipboard(context, copyVal) }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "Copy",
                                        fontFamily = OrbBodyFontFamily,
                                        fontSize = 12.5.sp,
                                        color = palette.fgStrong,
                                    )
                                }
                            }
                        }

                        if (qrBitmap != null) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White)
                                    .padding(10.dp),
                            ) {
                                Image(
                                    bitmap = qrBitmap.asImageBitmap(),
                                    contentDescription = "Pairing QR code",
                                    modifier = Modifier.size(184.dp),
                                )
                            }
                        }

                        Text(
                            text = "Cancel pairing",
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 12.sp,
                            color = palette.fgMuted,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    val ch = pairing.channel
                                    activePairing = null
                                    scope.launch(Dispatchers.IO) {
                                        RelayBridgeClient.cancelReconnectBlocking(context, ch)
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done", fontFamily = OrbBodyFontFamily, color = palette.fgStrong)
            }
        },
    )
}
