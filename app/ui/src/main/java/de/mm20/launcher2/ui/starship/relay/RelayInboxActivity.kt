package de.mm20.launcher2.ui.starship.relay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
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
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.runtime.produceState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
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

internal data class RelayPalette(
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

internal fun relayPalette(isDark: Boolean): RelayPalette = if (isDark) {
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

private const val RELAY_HEART = "❤️"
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
internal object RelayAudioPlayer {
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
        RelaySmsSync.startPeriodicBridgeLoop(this)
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
    var inboxChannel by remember { mutableStateOf<RelayChannel?>(null) }
    var initialChannel by remember { mutableStateOf<RelayChannel?>(null) }
    val mergeScope = rememberCoroutineScope()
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
        initialChannel = null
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
    val drafts = remember { mutableMapOf<Long,ThreadDraft>() }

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
            val cid = selectedContact.id
            val updates by androidx.compose.runtime.key(cid) { RelayOutbox.changes(cid).collectAsState() }
            val history by androidx.compose.runtime.key(cid) {
                produceState<Pair<List<RelayMessage>,Map<Long,List<RelayReactionEntry>>>>(
                    emptyList<RelayMessage>() to emptyMap(), cid, msgVersion
                ) {
                    value = withContext(Dispatchers.IO) {
                        RelayStore.getMessagesForContact(context, cid) to RelayStore.getReactionsForContact(context, cid)
                    }
                }
            }
            val messages = remember(history.first, updates) { mergeSends(history.first, updates) }
            val dbReactions = history.second
            RelayThreadView(
                saved = drafts.getOrPut(cid) { ThreadDraft() },
                contact = selectedContact,
                allContacts = contacts,
                messages = messages,
                dbReactions = dbReactions,
                unreadOnEntryIds = unreadOnEntryIds,
                initialHighlightMessageId = targetMessageId,
                initialChannel = initialChannel,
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
                onQueued = { unreadOnEntryIds = emptySet() },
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
                channel = inboxChannel,
                onChannel = { inboxChannel = it },
                onMerge = { showMergeDialogFor = it },
                onSelect = { c, jumpToMsgId ->
                    initialChannel = inboxChannel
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
        var query by remember(mergeSource.id) { mutableStateOf("") }
        var chosenId by remember(mergeSource.id) { mutableStateOf<Long?>(null) }
        var merging by remember { mutableStateOf(false) }
        val candidates = remember(contacts, query, mergeSource.id) {
            contacts.filter { it.id != mergeSource.id && it.matchesContactQuery(query) }
                .sortedBy { it.displayName.lowercase() }
        }
        val chosen = candidates.firstOrNull { it.id == chosenId }
        AlertDialog(
            onDismissRequest = { if (!merging) showMergeDialogFor = null },
            containerColor = palette.surface,
            titleContentColor = palette.fgStrong,
            textContentColor = palette.fgMuted,
            title = { Text("Merge conversations", fontFamily = OrbBodyFontFamily, fontSize = 18.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Keep “${mergeSource.displayName}” and add another conversation. You can unlink a channel later.",
                        fontSize = 13.sp)
                    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                        .background(palette.bg).padding(12.dp)) {
                        if (query.isEmpty()) Text("Search name or number", color = palette.fgSubtle, fontSize = 14.sp)
                        BasicTextField(
                            value = query, onValueChange = { query = it; chosenId = null },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                            textStyle = TextStyle(color = palette.fgStrong, fontSize = 14.sp),
                            cursorBrush = SolidColor(palette.blue),
                        )
                    }
                    if (candidates.isEmpty()) Text("No matching conversations", fontSize = 13.sp)
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(candidates, key = { it.id }) { candidate ->
                            val selected = chosenId == candidate.id
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) palette.blue.copy(alpha = 0.13f) else Color.Transparent)
                                    .clickable(enabled = !merging) { chosenId = candidate.id }.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                RelayContactAvatar(contact = candidate, size = 34.dp, fontSize = 13.sp, palette = palette)
                                Column(Modifier.weight(1f)) {
                                    Text(candidate.displayName, color = palette.fgStrong, fontSize = 14.sp,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val labels = candidate.identities.map { it.channel.label }.distinct()
                                    val address = candidate.identities.firstOrNull { it.phoneOrHandle.isNotBlank() }?.phoneOrHandle
                                    Text((labels + listOfNotNull(address)).joinToString(" · "), fontSize = 11.sp,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                if (selected) Text("✓", color = palette.blue)
                            }
                        }
                    }
                }
            },
            dismissButton = { TextButton(enabled = !merging, onClick = { showMergeDialogFor = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton(enabled = chosen != null && !merging, onClick = {
                    val other = chosen ?: return@TextButton
                    merging = true
                    mergeScope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            RelayStore.mergeContacts(context, other.id, mergeSource.id)
                        }
                        showMergeDialogFor = null
                        if (ok) {
                            RelayNotificationPoster.cancelForContact(context, other.id)
                            searchRequest = 0
                            if (selectedContactId != mergeSource.id) {
                                targetMessageId = null
                                initialChannel = inboxChannel
                                unreadOnEntryIds = RelayStore.getUnreadLocalMessageIds(context, mergeSource.id)
                                selectedContactId = mergeSource.id
                            }
                            RelayStore.markReadLocally(context, mergeSource.id)
                        } else Toast.makeText(context, "Conversation no longer available", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Merge") }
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
    channel: RelayChannel?,
    onChannel: (RelayChannel?) -> Unit,
    onMerge: (RelayContact) -> Unit,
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

    val version by RelayStore.messagesVersion.collectAsState()
    var previews by remember(channel) { mutableStateOf<Map<Long, RelayMessage>?>(null) }
    var loadingSms by remember { mutableStateOf(false) }
    var smsError by remember { mutableStateOf<String?>(null) }
    val smsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onChannel(RelayChannel.SMS)
        else Toast.makeText(context, "Allow SMS access to see your texts", Toast.LENGTH_SHORT).show()
    }
    LaunchedEffect(channel) {
        loadingSms = channel == RelayChannel.SMS
        smsError = null
        if (loadingSms) {
            try {
                withContext(Dispatchers.IO) { RelaySmsSync.loadHistory(context) }
            } catch (e: android.database.SQLException) {
                smsError = "Could not load SMS history"
            } catch (e: SecurityException) {
                smsError = "Allow SMS access in Android settings"
            } finally {
                loadingSms = false
            }
        }
    }
    LaunchedEffect(channel, version) {
        if (channel != null) previews = withContext(Dispatchers.IO) { RelayStore.channelPreviews(context, channel) }
    }
    val roster = remember(contacts, channel, previews) {
        if (channel == null) contacts else contacts.mapNotNull { c ->
            val last = previews?.get(c.id) ?: return@mapNotNull null
            c.copy(lastMessage = last)
        }.sortedWith(compareBy<RelayContact> { it.isHidden }.thenByDescending { it.isPinned }.thenByDescending { it.lastMessage?.timestamp })
    }
    val contactsById = remember(contacts) { contacts.associateBy { it.id } }
    val transactionalIds = remember(contacts) {
        contacts.filter { c ->
            isTransactionalSmsSender(c.displayName, c.identities, c.lastMessage?.body)
        }.map { it.id }.toSet()
    }
    val favoritesCount = remember(roster) {
        roster.count { !it.isArchived && it.isPinned }
    }
    val archivedCount = remember(roster) { roster.count { it.isArchived } }
    val alertsCount = remember(roster, transactionalIds) {
        roster.count { !it.isArchived && it.id in transactionalIds }
    }
    val unreadThreadsCount = remember(roster, transactionalIds) {
        roster.count { !it.isArchived && it.unreadLocalCount > 0 }
    }

    val trimmedQuery = searchQuery.trim()
    LaunchedEffect(trimmedQuery, contacts, channel) {
        messageHits = emptyList()
        if (trimmedQuery.length < 2) return@LaunchedEffect
        delay(180)
        // Cancelling a coroutine alone leaves a blocking SQLite LIKE scan running.
        val signal = android.os.CancellationSignal()
        val scan = async(Dispatchers.IO) {
            try {
                RelayStore.searchMessages(context, trimmedQuery, limit = 30, signal = signal, channel = channel)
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

    val filtered = remember(roster, activeFilter, trimmedQuery, transactionalIds) {
        roster.filter { c ->
            val isAlert = c.id in transactionalIds
            val matchesFilter = when (activeFilter) {
                InboxFilter.All -> !c.isArchived
                InboxFilter.Unread -> !c.isArchived && c.unreadLocalCount > 0
                InboxFilter.Favorites -> !c.isArchived && c.isPinned
                InboxFilter.Alerts -> !c.isArchived && isAlert
                InboxFilter.Archived -> c.isArchived
            }
            val matchesQuery = trimmedQuery.isEmpty() ||
                c.matchesContactQuery(trimmedQuery) ||
                c.lastMessage?.body?.contains(trimmedQuery, ignoreCase = true) == true
            matchesFilter && matchesQuery
        }.sortedByDescending { !it.isHidden && it.lastMessage?.channel == RelayChannel.SMS &&
            it.unreadLocalCount > 0 && it.lastMessage.isOutgoing.not() &&
            System.currentTimeMillis() - it.lastMessage.timestamp in 0..900_000L }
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
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Relay", fontFamily = OrbDisplaySerifFontFamily, fontSize = 30.sp,
                color = palette.fgStrong, modifier = Modifier.weight(1f))
            val syncColor = if (bridges.any { it.needsAttention }) palette.amber else palette.fgMuted
            Text("Sync", fontFamily = OrbBodyFontFamily, fontSize = 13.sp, color = syncColor,
                modifier = Modifier.clip(RoundedCornerShape(10.dp))
                    .clickable(onClickLabel = "Sync settings") { onOpenBridges(null) }
                    .padding(horizontal = 8.dp, vertical = 12.dp))
            Canvas(Modifier.size(42.dp).clip(CircleShape)
                .clickable(onClickLabel = "Refresh messages", onClick = onRefresh).padding(13.dp)) {
                val w = size.width
                val stroke = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                drawArc(syncColor, -40f, 290f, false, style = stroke)
                drawPath(Path().apply {
                    moveTo(w * 0.89f, 0f)
                    lineTo(w * 0.89f, w * 0.19f)
                    lineTo(w * 0.7f, w * 0.19f)
                }, syncColor, style = stroke)
            }
        }

        val health by RelayHealth.issues.collectAsState()
        val issues = bridges.filter { it.needsAttention }
        if (health.isNotEmpty() || issues.isNotEmpty()) {
            val issue = issues.firstOrNull()
            val summary = health.values.joinToString("\n").takeIf { it.isNotBlank() } ?: when {
                issue == null -> "Check Relay connections"
                issues.size > 1 -> "${issues.size} connections need attention"
                issue.isSms && issue.status == "permission" -> "SMS sending needs permission"
                issue.isSms && issue.queuedCount > 0 -> "${issue.queuedCount} SMS waiting to sync"
                issue.isSms -> "SMS sync paused"
                issue.status == "needs_link" -> "Relink ${issue.label} to resume sync"
                else -> "${issue.label} sync paused"
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(10.dp)).background(palette.amber.copy(alpha = 0.08f))
                    .clickable {
                        if ("inbox" in health || "alerts" in health || "send" in health) {
                            context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:${context.packageName}")))
                        } else if ("listener" in health) {
                            context.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        } else onOpenBridges(null)
                    }.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(summary, color = palette.fgStrong, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text("Review", color = palette.blue, fontWeight = FontWeight.Medium, fontSize = 13.sp)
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

        RelayChannelSelector(channel, palette) { network ->
            activeFilter = InboxFilter.All
            if (network == RelayChannel.SMS &&
                context.checkSelfPermission(android.Manifest.permission.READ_SMS) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) smsPermission.launch(android.Manifest.permission.READ_SMS)
            else onChannel(network)
        }
        if (loadingSms || smsError != null) {
            Text(smsError ?: "Loading SMS history…", color = palette.fgMuted, fontSize = 12.sp,
                modifier = Modifier.padding(start = 18.dp, bottom = 8.dp))
        }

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
                        loadingSms || (channel != null && previews == null) -> ""
                        channel != null && roster.isEmpty() -> "No ${channel.label} conversations yet."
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
                    var showIcon by remember(contact.id) { mutableStateOf(false) }
                    val marker = favoriteIcon(contact, palette, showIcon) { showIcon = false }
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
                        val prefix = when (lm.state) {
                            RelayAttachments.State.QUEUED -> "Queued · "
                            RelayAttachments.State.SENDING -> "Sending · "
                            RelayAttachments.State.FAILED -> "Failed · "
                            RelayAttachments.State.UNCONFIRMED -> "Unconfirmed · "
                            else -> if (lm.isOutgoing) "You: " else ""
                        }
                        val content = photoPreview(lm.body).ifBlank {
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
                        Column(modifier = Modifier.fillMaxWidth().alpha(if (contact.isHidden) 0.48f else 1f)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RelayContactAvatar(contact, 46.dp, 16.sp, palette)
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
                                            Text(marker, fontSize = 13.sp, lineHeight = 16.sp)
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
                            DropdownMenuItem(
                                text = { Text("Merge conversations", color = palette.fgStrong, fontSize = 14.sp) },
                                onClick = { showRowMenu = false; onMerge(contact) },
                            )
                            DropdownMenuItem(
                                text = { Text(if (contact.isHidden) "Unhide" else "Hide",
                                    fontFamily = OrbBodyFontFamily, fontSize = 14.sp, color = palette.fgStrong) },
                                onClick = {
                                    showRowMenu = false
                                    RelayStore.setHidden(context, contact.id, !contact.isHidden)
                                },
                            )
                            if (!contact.isArchived) {
                                if (contact.isPinned) {
                                    DropdownMenuItem(
                                        text = { Text("Change favorite icon", color = palette.fgStrong, fontSize = 14.sp) },
                                        onClick = { showRowMenu = false; showIcon = true },
                                    )
                                }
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
                                    text = if (!hit.message.isOutgoing &&
                                        hit.message.sender.contains(trimmedQuery, ignoreCase = true) &&
                                        !hit.contactName.equals(hit.message.sender, ignoreCase = true)
                                    ) "${hit.contactName} · ${hit.message.sender}" else hit.contactName,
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
                if (channel == null && trimmedQuery.isEmpty() && activeFilter is InboxFilter.All && (alertsCount > 0 || archivedCount > 0)) {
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
 * - Three compact pill tabs: All, Unread (with count badge), Favorites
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
                icon = { Text(RELAY_HEART, fontSize = 15.sp, lineHeight = 18.sp) },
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

private class ThreadDraft {
    val editor = mutableStateOf(TextFieldValue())
    val files = androidx.compose.runtime.mutableStateListOf<Uri>()
    val staged = mutableMapOf<Uri, kotlinx.coroutines.Deferred<RelayOutbox.Media>>()
    val reply = mutableStateOf<RelayMessage?>(null)
    val tags = mutableMapOf<String?, androidx.compose.runtime.MutableState<List<RelayTag>>>()
    var route: RelayChannel? = null
    var number: String? = null
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RelayThreadView(
    saved: ThreadDraft,
    contact: RelayContact,
    allContacts: List<RelayContact>,
    messages: List<RelayMessage>,
    dbReactions: Map<Long, List<RelayReactionEntry>> = emptyMap(),
    unreadOnEntryIds: Set<Long>,
    initialHighlightMessageId: Long?,
    initialChannel: RelayChannel?,
    palette: RelayPalette,
    onBack: () -> Unit,
    onMarkSeenRemote: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleArchive: () -> Unit,
    onRequestMerge: () -> Unit,
    onRequestUnmerge: () -> Unit,
    onRequestDelete: () -> Unit,
    onQueued: () -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val hideKeyboard: () -> Unit = {
        focusManager.clearFocus()
        keyboardController?.hide()
    }
    val listState = androidx.compose.runtime.key(contact.id) { rememberLazyListState() }
    val follow = remember(listState) { ThreadFollow() }
    val scrollInput = remember(listState) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && consumed.y != 0f) follow.pinned = false
                return Offset.Zero
            }
        }
    }
    val coroutineScope = rememberCoroutineScope()
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.US) }
    val fullDateTimeFmt = remember { SimpleDateFormat("MMM d, yyyy · HH:mm:ss", Locale.US) }
    var editor by saved.editor
    val draft = editor.text
    val pendingFiles = saved.files
    var replyTarget by saved.reply
    val composerFocusRequester = remember { FocusRequester() }
    var isSending by remember(contact.id) { mutableStateOf(false) }
    var showAttachMenu by remember(contact.id) { mutableStateOf(false) }
    var showLocationSubmenu by remember(contact.id) { mutableStateOf(false) }
    var isSharingLocation by remember { mutableStateOf(false) }
    val activeLiveShare by RelayLocationSharer.activeShare.collectAsState()
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showIcon by remember(contact.id) { mutableStateOf(false) }
    val marker = favoriteIcon(contact, palette, showIcon) { showIcon = false }
    var highlightedMessageId by remember(contact.id, initialHighlightMessageId) {
        mutableStateOf(initialHighlightMessageId)
    }
    var expandedEditIds by remember(contact.id) { mutableStateOf<Set<Long>>(emptySet()) }
    var editTarget by remember(contact.id) { mutableStateOf<RelayMessage?>(null) }
    var infoDialogMessage by remember { mutableStateOf<RelayMessage?>(null) }

    DisposableEffect(contact.id) {
        onDispose { RelayAudioPlayer.stop() }
    }

    val processed = remember(messages, dbReactions) { RelayReactions.processThreadReactions(messages, dbReactions) }
    val displayMessages = processed.displayMessages
    val reactionsByMessageId = processed.reactionsByMessageId
    val myReactionsByMessageId = processed.myReactionsByMessageId
    val reacting = remember(contact.id) { java.util.concurrent.ConcurrentHashMap.newKeySet<Long>() }

    val firstUnreadIdx = remember(displayMessages, unreadOnEntryIds) {
        if (unreadOnEntryIds.isEmpty()) {
            -1
        } else {
            val idx = displayMessages.indexOfFirst { !it.isOutgoing && it.id in unreadOnEntryIds }
            if (idx > 0) idx else -1
        }
    }

    val channelIdentities = remember(contact.identities, contact.lastMessage) {
        contact.replyIdentities()
    }

    // Keep the channel stable while composing, but always use its latest synced address.
    var selectedChannel by remember(contact.id) {
        mutableStateOf(saved.route ?: initialChannel ?: messages.lastOrNull { !it.isOutgoing }?.channel ?: contact.lastMessage?.channel)
    }
    var smsKey by remember(contact.id) { mutableStateOf(saved.number) }
    DisposableEffect(saved) {
        onDispose {
            val keep = editor.text.isNotEmpty() || pendingFiles.isNotEmpty() || replyTarget != null
            saved.route = selectedChannel.takeIf { keep }
            saved.number = smsKey.takeIf { keep }
        }
    }
    LaunchedEffect(contact.id, messages.isNotEmpty()) {
        if (messages.isNotEmpty() && saved.route == null && initialChannel == null &&
            editor.text.isEmpty() && pendingFiles.isEmpty() && replyTarget == null) {
            messages.lastOrNull { !it.isOutgoing }?.let { selectedChannel = it.channel }
        }
    }
    val selectedIdentity = if (selectedChannel == RelayChannel.SMS && smsKey != null) {
        // Never silently redirect a draft if a sync changes the available numbers.
        channelIdentities.firstOrNull { it.channel == RelayChannel.SMS && it.conversationKey == smsKey }
    } else {
        channelIdentities.firstOrNull { it.channel == selectedChannel } ?: channelIdentities.firstOrNull()
    }
    val multipleNumbers = channelIdentities.count { it.channel == RelayChannel.SMS } > 1
    val distinctChannels = channelIdentities.map { it.channel }.distinct()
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

    val mentionJid = selectedIdentity?.let { route ->
        val key = route.externalKey.ifBlank { route.conversationKey }
        when (route.channel) {
            RelayChannel.SIGNAL -> key.takeIf { it.startsWith("group:") }
            RelayChannel.WHATSAPP -> key.takeIf { it.endsWith("@g.us") }
            RelayChannel.TELEGRAM -> key.takeIf { it.startsWith("tg:") && (isGroupThread || it.startsWith("tg:100")) }
            else -> null
        }
    }
    var mentionTags by saved.tags.getOrPut(mentionJid) { mutableStateOf(emptyList()) }
    var completedMention by remember(contact.id, mentionJid) { mutableStateOf<TextFieldValue?>(null) }
    val token = if (mentionJid != null && pendingFiles.isEmpty() && editor.selection.collapsed && editor != completedMention)
        mentionToken(draft, editor.selection.start) else null
    var members by remember(contact.id, mentionJid) { mutableStateOf<List<RelayMember>>(emptyList()) }
    LaunchedEffect(contact.id, mentionJid, token != null) {
        if (mentionJid != null && token != null && members.isEmpty()) {
            members = withContext(Dispatchers.IO) { RelayBridgeClient.mentionMembers(context, mentionJid) }
        }
    }

    // Position once per navigation. Appends must never replay a search jump.
    LaunchedEffect(listState, initialHighlightMessageId, displayMessages.isNotEmpty()) {
        follow.ready = false
        if (displayMessages.isEmpty()) return@LaunchedEffect
        val target = displayMessages.indexOfFirst { it.id == initialHighlightMessageId }
        // The last spacer is a real item, even when the last bubble exceeds the viewport.
        listState.scrollToItem(if (target >= 0) target + 1 else displayMessages.size + 1)
        follow.pinned = target < 0 || !listState.canScrollForward
        follow.ready = true
        if (target >= 0) {
            highlightedMessageId = initialHighlightMessageId
            delay(2400L)
            if (highlightedMessageId == initialHighlightMessageId) highlightedMessageId = null
        }
    }

    // Messages arriving after navigation should only be read once displayed.
    val window = androidx.compose.ui.platform.LocalWindowInfo.current
    LaunchedEffect(listState, displayMessages, window) {
        if (displayMessages.none { !it.isOutgoing && !it.isReadLocally }) return@LaunchedEffect
        snapshotFlow {
            if (!window.isWindowFocused || listState.isScrollInProgress) emptyList()
            else listState.layoutInfo.visibleItemsInfo.mapNotNull { item ->
                displayMessages.getOrNull(item.index - 1)?.takeIf {
                    !it.isOutgoing && !it.isReadLocally && it.id == item.key
                }?.id
            }
        }.collect { ids ->
            if (ids.isNotEmpty()) withContext(Dispatchers.IO) {
                RelayStore.markVisible(context, contact.id, ids)
            }
        }
    }

    // Observe the measured edge so IME, composer and media resizes follow the same policy.
    LaunchedEffect(listState) {
        snapshotFlow {
            follow.action(listState.isScrollInProgress, listState.canScrollForward)
        }.collect { action ->
            when (action) {
                ThreadFollow.Action.Pin -> follow.pinned = true
                // A gesture may cancel the animation without cancelling this observer.
                ThreadFollow.Action.Scroll -> launch {
                    val last = listState.layoutInfo.totalItemsCount - 1
                    if (last >= 0 && follow.pinned) {
                        val layout = listState.layoutInfo
                        val tail = layout.visibleItemsInfo.lastOrNull()
                        if (tail != null && tail.index == last) {
                            val gap = tail.offset + tail.size + layout.afterContentPadding - layout.viewportEndOffset
                            if (gap > 0) listState.animateScrollBy(gap.toFloat(), androidx.compose.animation.core.tween(165))
                        } else {
                            // Scroll is clipped at the measured end, including a tall attachment.
                            listState.animateScrollBy(layout.viewportSize.height.toFloat(), androidx.compose.animation.core.tween(165))
                            if (follow.pinned && listState.canScrollForward) listState.scrollToItem(last)
                        }
                    }
                }
                ThreadFollow.Action.Wait -> Unit
            }
        }
    }

    val showScrollToBottom by remember(listState) {
        derivedStateOf { follow.ready && !follow.pinned && listState.canScrollForward }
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
                        text = if (contact.isPinned) "$marker ${contact.displayName}" else contact.displayName,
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
                        if (contact.isPinned) {
                            DropdownMenuItem(
                                text = { Text("Change favorite icon", color = palette.fgStrong, fontSize = 14.sp) },
                                onClick = { showOverflowMenu = false; showIcon = true },
                            )
                        }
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
                                    text = "Merge conversations",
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
                    .nestedScroll(scrollInput)
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = { hideKeyboard() })
                    }
                    .padding(horizontal = 14.dp),
            ) {
                item(key = "top_pad") { Spacer(modifier = Modifier.height(12.dp)) }

                itemsIndexed(displayMessages, key = { _, m -> m.clientId ?: m.id }) { idx, m ->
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

                    val groupedWithPrev = prev != null &&
                        !showDateDivider &&
                        !showUnreadDivider &&
                        !showChannelSwitch &&
                        reactionParsed == null &&
                        !prevIsReaction &&
                        prev.isOutgoing == m.isOutgoing &&
                        prev.sender.equals(m.sender, ignoreCase = true) &&
                        (m.timestamp - prev.timestamp) in 0L..180_000L

                    val groupedWithNext = next != null &&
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
                    val bubbleBg = if (m.isOutgoing) palette.outgoingBubble else Color.Transparent
                    val bubbleBorder: Color? = when {
                        isHighlighted -> palette.blue
                        m.isOutgoing -> palette.outgoingBorder
                        else -> null
                    }
                    val bubbleBorderWidth = if (isHighlighted) 1.25.dp else 0.75.dp
                    val bubbleShape = if (m.isOutgoing) {
                        RoundedCornerShape(topStart = 18.dp, topEnd = 5.dp, bottomEnd = 18.dp, bottomStart = 18.dp)
                    } else {
                        RoundedCornerShape(topStart = 5.dp, topEnd = 18.dp, bottomEnd = 18.dp, bottomStart = 18.dp)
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
                    val firstUrl = remember(m.body) { messageLinks(m.body).firstOrNull()?.url }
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
                    val showTimestamp = m.clientId != null || !groupedWithNext || hasEditHistory || isUnreadByMe
                    val isShortSingleLineText = m.clientId == null && !hasReplyQuote &&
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
                            onLongClickLabel = "Message actions",
                            onLongClick = { if (!m.state.isLocalSend) showBubbleMenu = true },
                        )
                        .padding(
                            start = if (m.isOutgoing) 12.dp else 11.dp,
                            end = if (m.isOutgoing) 12.dp else 11.dp,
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
                                                            follow.pinned = false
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
                                        RelayMessageBubbleContent(message = m, palette = palette) { if (!m.state.isLocalSend) showBubbleMenu = true }
                                        if (isEditExpanded) {
                                            Spacer(modifier = Modifier.height(7.dp))
                                            EditedHistoryBlock(
                                                versions = m.editHistory,
                                                timeFmt = timeFmt,
                                                palette = palette,
                                            )
                                        }
                                        if (m.clientId != null || m.state.isLocalSend) {
                                            Spacer(Modifier.height(4.dp))
                                            Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                                                MessageTimestampMeta(timeStr, isUnreadByMe, isUnseenBySender, palette,
                                                    editCount = m.editHistory.size, isEditExpanded = isEditExpanded,
                                                    onToggleEdit = if (hasEditHistory) toggleEditExpanded else null)
                                                DeliveryMark(m, palette) {
                                                    if (m.clientId != null && m.state == RelayAttachments.State.FAILED)
                                                        RelayOutbox.retry(context, m)
                                                    else copyToClipboard(context, m.body)
                                                }
                                            }
                                        } else if (showTimestamp) {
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
                                    ReactionPicker(
                                        palette = palette,
                                        localOnly = m.channel != RelayChannel.SIGNAL && m.channel != RelayChannel.TELEGRAM,
                                        mine = myReactionsByMessageId[m.id].orEmpty(),
                                    ) { emoji, remove ->
                                        showBubbleMenu = false
                                        val identity = contact.identities.firstOrNull {
                                            it.channel == m.channel && it.conversationKey == m.conversationKey
                                        }
                                        val chatJid = identity?.externalKey?.takeIf { it.isNotBlank() } ?: m.conversationKey
                                        coroutineScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                            if (!reacting.add(m.id)) return@launch
                                            try {
                                                if (m.channel == RelayChannel.SIGNAL || m.channel == RelayChannel.TELEGRAM) {
                                                    val result = RelayBridgeClient.sendReactionBlocking(
                                                        context, m.channel.code, chatJid, m.timestamp, emoji,
                                                        remove = remove, senderHint = m.sender, bodyHint = m.body,
                                                        targetFromMe = m.isOutgoing, targetMsgId = m.mediaMsgId.orEmpty(),
                                                        chatName = identity?.rawTitle.orEmpty(),
                                                    )
                                                    if (result.isFailure) {
                                                        withContext(Dispatchers.Main) {
                                                            val reason = result.exceptionOrNull()?.message.orEmpty().take(110)
                                                            Toast.makeText(context, "${m.channel.label} reaction failed · $reason", Toast.LENGTH_LONG).show()
                                                        }
                                                        return@launch
                                                    }
                                                }
                                                RelayStore.upsertReaction(
                                                    context, contact.id, m.channel, m.id, sender = "",
                                                    emoji = emoji, isOutgoing = true, remove = remove,
                                                )
                                            } finally {
                                                reacting.remove(m.id)
                                            }
                                        }
                                    }
                                    if (m.isOutgoing && m.channel != RelayChannel.SMS && m.body.isNotBlank() &&
                                        m.kind == RelayAttachments.Kind.TEXT && m.mediaPath.isNullOrBlank()) {
                                        DropdownMenuItem(
                                            text = { Text("Edit message", color = palette.fgStrong, fontFamily = OrbBodyFontFamily) },
                                            onClick = { showBubbleMenu = false; editTarget = m },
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
                                            val route = channelIdentities.firstOrNull {
                                                it.channel == m.channel && it.conversationKey == m.conversationKey
                                            } ?: channelIdentities.firstOrNull { it.channel == m.channel }
                                            if (route != null) {
                                                selectedChannel = route.channel
                                                smsKey = route.conversationKey.takeIf { route.channel == RelayChannel.SMS }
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
                                            val glyph = if (emoji == "❤" || emoji == "❤︎") RELAY_HEART else emoji
                                            Text(
                                                text = if (count > 1) "$glyph $count" else glyph,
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
                        .clickable { follow.pinned = true },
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

        editTarget?.let { target ->
            var replacement by remember(target.id) { mutableStateOf(target.body) }
            var saving by remember(target.id) { mutableStateOf(false) }
            var failure by remember(target.id) { mutableStateOf<String?>(null) }
            val focus = remember { FocusRequester() }
            AlertDialog(
                onDismissRequest = { if (!saving) editTarget = null },
                containerColor = palette.surface,
                title = { Text("Edit message", color = palette.fgStrong, fontFamily = OrbBodyFontFamily) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        BasicTextField(
                            value = replacement,
                            onValueChange = { replacement = it; failure = null },
                            enabled = !saving,
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                            textStyle = androidx.compose.ui.text.TextStyle(color = palette.fgStrong,
                                fontFamily = OrbBodyFontFamily, fontSize = 16.sp),
                            cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.fgStrong),
                            maxLines = 8,
                        )
                        LaunchedEffect(target.id) { focus.requestFocus() }
                        failure?.let { Text(it, color = palette.fgMuted, fontSize = 13.sp) }
                    }
                },
                dismissButton = { TextButton(enabled = !saving, onClick = { editTarget = null }) { Text("Cancel") } },
                confirmButton = {
                    TextButton(
                        enabled = !saving && replacement.isNotBlank() && replacement.trim() != target.body.trim(),
                        onClick = {
                            saving = true
                            val peer = contact.identities.firstOrNull {
                                it.channel == target.channel && it.conversationKey == target.conversationKey
                            }?.externalKey?.takeIf { it.isNotBlank() } ?: target.conversationKey
                            val text = replacement.trim()
                            coroutineScope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    RelayBridgeClient.editMessageBlocking(context, target, peer, text)
                                }
                                saving = false
                                if (result.isSuccess) editTarget = null
                                else failure = result.exceptionOrNull()?.message ?: "Edit failed"
                            }
                        },
                    ) { Text(if (saving) "Saving…" else "Save") }
                },
            )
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
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    channelIdentities.forEach { id ->
                        val active = selectedIdentity?.id == id.id
                        Text(
                            text = if (id.channel == RelayChannel.SMS && (multipleNumbers || active) && id.phoneOrHandle.isNotBlank())
                                "SMS · ${id.phoneOrHandle}" else id.channel.label,
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 11.sp,
                            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                            color = if (active) palette.bg else palette.fgMuted,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (active) palette.fgStrong else palette.surface)
                                .border(0.75.dp, if (active) palette.fgStrong else palette.border, RoundedCornerShape(999.dp))
                                .clickable(enabled = !isSending && !isSharingLocation) {
                                    selectedChannel = id.channel
                                    smsKey = id.conversationKey.takeIf { id.channel == RelayChannel.SMS }
                                }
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
                val replyPreview = photoPreview(activeReply.body).trim().ifBlank {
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
                    for (uri in uris.distinct().filterNot { it in pendingFiles }) {
                        pendingFiles.add(uri)
                        if (selectedIdentity?.channel != RelayChannel.SMS)
                            saved.staged[uri] = RelayOutbox.prepare(context, uri)
                    }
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
                                    .clickable(enabled = !isSending, onClickLabel = "Remove $name") {
                                        pendingFiles.remove(uri)
                                        RelayOutbox.discard(saved.staged.remove(uri))
                                    },
                                contentAlignment = Alignment.Center,
                            ) { Text("×", color = palette.fgMuted, fontSize = 21.sp) }
                        }
                    }
                }
            }
            if (token != null && !showAttachMenu) {
                val matches = members.filter { it.matches(token.query) }
                if (matches.isNotEmpty()) {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 144.dp)
                        .clip(RoundedCornerShape(14.dp)).background(palette.surface)) {
                        items(matches, key = { it.handle }) { member ->
                            Row(Modifier.fillMaxWidth().height(48.dp).clickable {
                                val (text, cursor) = token.complete(draft, member)
                                val retained = moveMentions(mentionTags, draft, text).filter { it.start != token.start }
                                mentionTags = if (member.recipient.isBlank()) retained else
                                    retained + RelayTag(token.start, member.handle, member.recipient)
                                editor = TextFieldValue(text, TextRange(cursor))
                                completedMention = editor
                                composerFocusRequester.requestFocus()
                            }.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(member.name, color = palette.fgStrong, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text("@${member.handle}", color = palette.fgMuted, fontSize = 13.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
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
                var voiceOpen by remember(contact.id, selectedIdentity?.id) { mutableStateOf(false) }
                if (voiceOpen && selectedIdentity != null) {
                    VoiceInput(selectedIdentity, palette) { voiceOpen = false }
                    return@Row
                }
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
                        value = editor,
                        onValueChange = {
                            mentionTags = moveMentions(mentionTags, editor.text, it.text)
                            editor = it
                            completedMention = null
                        },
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
                if (selectedIdentity != null && selectedIdentity.channel != RelayChannel.SMS &&
                    android.os.Build.VERSION.SDK_INT >= 29 && !attachBusy && !showAttachMenu &&
                    pendingFiles.isEmpty() && draft.isEmpty() && replyTarget == null) {
                    VoiceMicrophone(palette) { voiceOpen = true }
                }
                val canSend = (draft.isNotBlank() || pendingFiles.isNotEmpty()) && selectedIdentity != null && !attachBusy
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(if (canSend) palette.fgStrong else palette.surfaceHover)
                        .clickable(enabled = canSend) {
                            val target = selectedIdentity ?: return@clickable
                            val textToSend = editor.text
                            if (isSending || (textToSend.isBlank() && pendingFiles.isEmpty())) return@clickable
                            if (pendingFiles.isNotEmpty()) {
                                if (mentionTags.isNotEmpty()) {
                                    Toast.makeText(context, "Send mentions separately from attachments", Toast.LENGTH_SHORT).show()
                                    return@clickable
                                }
                                val files = pendingFiles.toList()
                                if (target.channel == RelayChannel.SMS && files.size > 1) {
                                    Toast.makeText(context, "Attach one file at a time for MMS", Toast.LENGTH_SHORT).show()
                                    return@clickable
                                }
                                follow.pinned = true
                                isSending = true
                                coroutineScope.launch {
                                    try {
                                        if (target.channel != RelayChannel.SMS) {
                                            val prepared = files.mapIndexed { index, uri ->
                                                val stage = saved.staged.getOrPut(uri) { RelayOutbox.prepare(context, uri) }
                                                try {
                                                    stage.await().copy(caption = if (index == 0) textToSend else "")
                                                } catch (e: kotlinx.coroutines.CancellationException) {
                                                    throw e
                                                } catch (e: Exception) {
                                                    saved.staged.remove(uri)
                                                    Toast.makeText(context, e.message ?: "Cannot prepare attachment", Toast.LENGTH_LONG).show()
                                                    return@launch
                                                }
                                            }
                                            // Publish the whole batch in one UI turn. The per-chat queue owns it
                                            // even if navigation cancels this composition while SQLite is busy.
                                            val writes = prepared.map { media ->
                                                RelayOutbox.enqueue(context, contact.id, target,
                                                    RelayBridgeClient.attachmentLabel(media), "", "", media = media)
                                            }
                                            files.forEach { saved.staged.remove(it) }
                                            pendingFiles.removeAll(files.toSet())
                                            if (editor.text == textToSend) editor = TextFieldValue()
                                            isSending = false
                                            for ((index, write) in writes.withIndex()) {
                                                try {
                                                    write.await()
                                                } catch (e: kotlinx.coroutines.CancellationException) {
                                                    throw e
                                                } catch (_: Exception) {
                                                    pendingFiles.add(files[index])
                                                    saved.staged[files[index]] = kotlinx.coroutines.CompletableDeferred(prepared[index])
                                                    if (index == 0 && editor.text.isEmpty()) editor = TextFieldValue(textToSend)
                                                    Toast.makeText(context, "Could not save attachment", Toast.LENGTH_LONG).show()
                                                }
                                            }
                                            return@launch
                                        }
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
                                            RelayOutbox.discard(saved.staged.remove(uri))
                                            if (index == 0 && editor.text == textToSend) editor = TextFieldValue()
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
                            val originalTags = mentionTags
                            val saved = RelayOutbox.enqueue(context, contact.id, target, textToSend, replySender, replySnippet,
                                wireMentions(textToSend, originalTags))
                            mentionTags = emptyList()
                            val original = editor
                            editor = TextFieldValue()
                            completedMention = null
                            replyTarget = null
                            follow.pinned = true
                            coroutineScope.launch {
                                try {
                                    saved.await()
                                    onQueued()
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    if (editor.text.isEmpty() && replyTarget == null) {
                                        editor = original
                                        mentionTags = originalTags
                                        replyTarget = replyingTo
                                    } else {
                                        copyToClipboard(context, textToSend)
                                    }
                                    Toast.makeText(context, "Couldn’t save message. Nothing sent.", Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    run {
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
internal fun DeliveryMark(m: RelayMessage, palette: RelayPalette, retry: () -> Unit) {
    val waiting = m.state == RelayAttachments.State.QUEUED || m.state == RelayAttachments.State.SENDING
    val visible by produceState(false, m.clientId, waiting) {
        if (waiting) delay((m.timestamp + 300L - System.currentTimeMillis()).coerceIn(0L, 300L))
        value = true
    }
    val failed = m.state == RelayAttachments.State.FAILED
    val (mark, tint) = when {
        waiting && !visible -> "" to palette.fgMuted
        failed -> "↻" to palette.red
        m.state == RelayAttachments.State.UNCONFIRMED -> "?" to palette.amber
        m.state == RelayAttachments.State.QUEUED -> "◷" to palette.amber
        waiting -> "◷" to palette.fgMuted
        else -> "✓" to palette.fgMuted
    }
    Box(Modifier.size(18.dp).clickable(enabled = failed, onClickLabel = "Retry", onClick = retry),
        contentAlignment = Alignment.Center) {
        Text(mark, color = tint, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
internal fun MessageTimestampMeta(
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

private val favoriteChoices = listOf(RELAY_HEART, "🧡", "💛", "💚", "💙", "💜", "⭐", "🌙", "🏠", "💼", "🌻", "🐾")

private fun isFavoriteEmoji(value: String): Boolean {
    if (value.isEmpty() || value.length > 64) return false
    val first = value.codePointAt(0)
    if (!android.icu.lang.UCharacter.hasBinaryProperty(first, android.icu.lang.UProperty.EMOJI)) return false
    if (first < 128 && !value.endsWith('\u20e3')) return false
    val boundary = android.icu.text.BreakIterator.getCharacterInstance()
    boundary.setText(value)
    return boundary.next() == value.length
}

@Composable
private fun favoriteIcon(contact: RelayContact, palette: RelayPalette, show: Boolean, dismiss: () -> Unit): String {
    if (!contact.isPinned) return RELAY_HEART
    val prefs = LocalContext.current.getSharedPreferences("relay_favorite_icons", Context.MODE_PRIVATE)
    val key = contact.id.toString()
    var current by remember(key) { mutableStateOf(prefs.getString(key, null) ?: RELAY_HEART) }
    // Search can cover a still-composed thread for the same contact.
    DisposableEffect(prefs, key) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { store, changed ->
            if (changed == key) current = store.getString(key, null) ?: RELAY_HEART
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    if (show) {
        var custom by remember(key) { mutableStateOf<String?>(null) }
        fun pick(icon: String) {
            prefs.edit().putString(key, icon).apply()
            current = icon
            dismiss()
        }
        AlertDialog(
            onDismissRequest = dismiss,
            containerColor = palette.surface,
            titleContentColor = palette.fgStrong,
            title = { Text("Change favorite icon", fontSize = 17.sp) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    for (row in favoriteChoices.chunked(4)) {
                        Row {
                            for (icon in row) {
                                Box(Modifier.size(48.dp).clip(CircleShape)
                                    .background(if (current == icon) palette.blue.copy(alpha = 0.25f) else Color.Transparent)
                                    .selectable(selected = current == icon) { pick(icon) },
                                    contentAlignment = Alignment.Center) {
                                    Text(icon, fontSize = 23.sp)
                                }
                            }
                        }
                    }
                    if (custom == null) {
                        TextButton(onClick = { custom = current.takeUnless { it in favoriteChoices }.orEmpty() }) {
                            Text("More emoji…", color = palette.blue)
                        }
                    } else {
                        androidx.compose.material3.OutlinedTextField(
                            value = custom.orEmpty(), onValueChange = { custom = it.trim() },
                            label = { Text("Enter one emoji") }, singleLine = true,
                            isError = !custom.isNullOrEmpty() && !isFavoriteEmoji(custom.orEmpty()),
                        )
                    }
                }
            },
            confirmButton = {
                if (custom != null) {
                    TextButton(enabled = isFavoriteEmoji(custom.orEmpty()), onClick = { pick(custom.orEmpty()) }) {
                        Text("Use emoji")
                    }
                }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text("Cancel", color = palette.fgMuted) } },
        )
    }
    return current
}

private val reactionChoices = listOf(
    RELAY_HEART, "👍", "👎", "😂", "😮", "😢",
    "🔥", "🙏", "🎉", "🤣", "🥰", "😍",
    "😁", "👏", "🤔", "🤯", "😭", "😡",
    "💯", "🤝", "👌", "🫡", "😎", "💔",
)

@Composable
private fun ReactionPicker(
    palette: RelayPalette,
    localOnly: Boolean,
    mine: Set<String>,
    onPick: (String, Boolean) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
        if (localOnly) {
            Text("React on this device only", color = palette.fgMuted, fontSize = 12.sp,
                modifier = Modifier.padding(start = 8.dp, bottom = 4.dp))
        }
        val choices = if (expanded) reactionChoices else reactionChoices.take(5)
        for (row in choices.chunked(6)) {
            Row {
                for (emoji in row) {
                    val current = mine.firstOrNull { it.trimEnd('️', '︎') == emoji.trimEnd('️', '︎') }
                    Box(
                        Modifier.size(42.dp).clip(CircleShape)
                            .background(if (current != null) palette.blue.copy(alpha = 0.25f) else Color.Transparent)
                            .clickable(onClickLabel = if (current != null) "Remove reaction" else "React") {
                                onPick(current ?: emoji, current != null)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(emoji, fontSize = 22.sp)
                    }
                }
                if (!expanded) {
                    Box(Modifier.size(42.dp).clip(CircleShape)
                        .clickable(onClickLabel = "More reactions") { expanded = true },
                        contentAlignment = Alignment.Center) {
                        Text("+", fontSize = 24.sp, color = palette.fgMuted)
                    }
                }
            }
        }
    }
    Box(Modifier.fillMaxWidth().height(0.75.dp).background(palette.border))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RelayMessageBubbleContent(
    message: RelayMessage,
    palette: RelayPalette,
    onLongClick: () -> Unit,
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
            val poster by produceState(false, mediaFile, isVideo) {
                value = isVideo && withContext(Dispatchers.IO) { mediaFile.isVideoPoster() }
                if (value) RelayArchiveRetry.fetch(context, message)
            }
            val imageRequest = remember(mediaFile.absolutePath) {
                ImageRequest.Builder(context)
                    .data(mediaFile)
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .build()
            }
            Box(
                modifier = Modifier
                    .width(224.dp)
                    .height(180.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceHover)
                    .combinedClickable(onLongClick = onLongClick) {
                        context.startActivity(
                            Intent(context, SecureImageActivity::class.java)
                                .putExtra(SecureImageActivity.EXTRA_ROW_ID, message.id),
                        )
                    },
            ) {
                AsyncImage(
                    model = imageRequest,
                    contentDescription = if (isVideo) "Video preview" else "Attachment",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp),
                )
                if (isVideo) {
                    if (!poster) Box(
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
                        text = if (poster) "VIDEO PREVIEW" else "VIDEO",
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
                        text = "View once",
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
            if (cleanedCaption.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                LinkifiedMessageText(
                    text = cleanedCaption,
                    palette = palette,
                    modifier = Modifier.widthIn(max = 224.dp),
                )
            }
        }

        isAvailable && mediaFile != null && message.kind == RelayAttachments.Kind.AUDIO -> {
            RelayAudioPlayerBubble(
                audioFile = mediaFile,
                palette = palette,
                onLongClick = onLongClick,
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
                onLongClick = onLongClick,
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

        message.channel == RelayChannel.WHATSAPP &&
            (message.kind == RelayAttachments.Kind.VIDEO || message.ephemeral == RelayAttachments.Ephemeral.VIEW_ONCE) -> {
            val context = LocalContext.current
            var attempt by remember(message.id) { mutableIntStateOf(0) }
            var loading by remember(message.id) { mutableStateOf(true) }
            LaunchedEffect(message.id, attempt) {
                loading = true
                try { RelayArchiveRetry.fetch(context, message, manual = attempt > 0) }
                finally { loading = false }
            }
            Column {
                Text(if (message.ephemeral == RelayAttachments.Ephemeral.VIEW_ONCE) "View-once media" else "Video",
                    fontFamily = OrbBodyFontFamily, color = palette.fgMuted)
                if (loading) Text("Checking availability…", color = palette.fgSubtle)
                else Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (RelayArchiveRetry.eligible(message)) Text("Retry",
                        Modifier.clickable { attempt++ }.padding(vertical = 8.dp), color = palette.fgMuted)
                    Text("Open WhatsApp", Modifier.clickable { openWhatsAppChat(context, message.contactId) }
                        .padding(vertical = 8.dp), color = palette.fgMuted)
                }
                cleanMediaCaption(message.body).takeIf { it.isNotBlank() }?.let {
                    LinkifiedMessageText(text = it, palette = palette)
                }
            }
        }

        message.state == RelayAttachments.State.PLACEHOLDER -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (message.ephemeral == RelayAttachments.Ephemeral.VIEW_ONCE) {
                    Text("View-once media", fontFamily = OrbBodyFontFamily,
                        fontSize = 13.5.sp, color = palette.fgMuted)
                    if (cleanMediaCaption(message.body).isEmpty()) return@Row
                }
                val caption = cleanMediaCaption(message.body)
                if (caption.isNotEmpty() && messageLinks(caption).any()) {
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RelayAudioPlayerBubble(
    audioFile: File,
    palette: RelayPalette,
    onLongClick: () -> Unit,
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
            .combinedClickable(onLongClick = onLongClick) { RelayAudioPlayer.toggle(audioFile.absolutePath) }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DocumentChipBubble(
    body: String,
    mediaFile: File?,
    palette: RelayPalette,
    onLongClick: () -> Unit,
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
            .combinedClickable(onLongClick = onLongClick) {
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

internal fun formatDurationMs(ms: Int): String {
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
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val linkColor = palette.blue
    val annotated = remember(text, linkColor, context) {
        val matches = messageLinks(text).toList()
        if (matches.isEmpty()) {
            null
        } else {
            buildAnnotatedString {
                append(text)
                for (m in matches) {
                    val targetUrl = m.url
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
                        start = m.start,
                        end = m.end,
                    )
                }
            }
        }
    }
    Text(
        modifier = modifier,
        softWrap = true,
        text = annotated ?: AnnotatedString(text),
        fontFamily = OrbBodyFontFamily,
        color = palette.fgStrong,
        fontSize = 15.sp,
        lineHeight = 21.5.sp,
    )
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

private fun attachmentKindLabel(kind: RelayAttachments.Kind): String = when (kind) {
    RelayAttachments.Kind.IMAGE -> "Photo"
    RelayAttachments.Kind.VIDEO -> "Video"
    RelayAttachments.Kind.AUDIO -> "Audio"
    RelayAttachments.Kind.DOCUMENT -> "Document"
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
private fun RelayChannelSelector(
    selected: RelayChannel?,
    palette: RelayPalette,
    onSelect: (RelayChannel?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.padding(start = 10.dp)) {
        Row(
            Modifier.clip(RoundedCornerShape(10.dp))
                .clickable(onClickLabel = "Choose message source") { expanded = true }
                .padding(horizontal = 8.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Text(selected?.label ?: "All Messages", fontFamily = OrbBodyFontFamily,
                fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.fgStrong)
            Canvas(Modifier.size(10.dp)) {
                val w = size.width
                drawPath(Path().apply {
                    moveTo(0f, w * 0.3f)
                    lineTo(w / 2f, w * 0.78f)
                    lineTo(w, w * 0.3f)
                }, palette.fgMuted, style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        DropdownMenu(
            expanded = expanded, onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(16.dp), containerColor = palette.surface,
            modifier = Modifier.width(224.dp),
        ) {
            for (network in listOf(null) + RelayChannel.entries) {
                val active = network == selected
                DropdownMenuItem(
                    text = {
                        Text(network?.label ?: "All Messages", color = palette.fgStrong,
                            fontSize = 14.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                    },
                    leadingIcon = {
                        if (network == null) RelayAllChatIcon(palette.fgMuted, Modifier.size(18.dp))
                        else RelayChannelBadgeDot(network, palette.surface)
                    },
                    trailingIcon = { if (active) Text("✓", color = palette.blue, fontSize = 16.sp) },
                    onClick = {
                        expanded = false
                        if (!active) onSelect(network)
                    },
                )
            }
        }
    }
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
                    statusNotice = "SMS synced"
                } else {
                    statusNotice = "Waiting for SMS sync"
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
                        bridge.isIdle -> palette.fgSubtle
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
                                text = when {
                                    isBusy -> "Syncing…"
                                    bridge.isIdle -> "Standby · resumes automatically"
                                    bridge.isSms && bridge.connected -> "Connected"
                                    bridge.isSms && bridge.queuedCount > 0 -> "${bridge.queuedCount} SMS waiting to sync"
                                    else -> bridge.detail.ifBlank { bridge.status }
                                },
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
                                    isSmsBridge -> "Sync"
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

internal class ThreadFollow {
    enum class Action { Wait, Pin, Scroll }

    var ready by mutableStateOf(false)
    var pinned by mutableStateOf(true)

    fun action(moving: Boolean, canScrollForward: Boolean): Action = when {
        !ready || moving -> Action.Wait
        !canScrollForward && !pinned -> Action.Pin
        canScrollForward && pinned -> Action.Scroll
        else -> Action.Wait
    }
}
