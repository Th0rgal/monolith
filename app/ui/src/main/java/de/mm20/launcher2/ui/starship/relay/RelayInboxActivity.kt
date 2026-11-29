package de.mm20.launcher2.ui.starship.relay

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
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
        bg = Color(0xFF131315),
        surface = Color(0xFF1A1A1D),
        surfaceHover = Color(0xFF222226),
        border = Color(0xFF29292E),
        divider = Color(0xFF212125),
        fgStrong = Color(0xFFF4F4F5),
        fgMuted = Color(0xFF94949B),
        fgSubtle = Color(0xFF66666D),
        blue = Color(0xFF86AEE4),
        red = Color(0xFFE05D5D),
        // Soft slate blue (borderless) for messages unread by Thomas
        unreadMeBubble = Color(0xFF192B44),
        // Soft lighter gray (borderless) for messages read by Thomas, unseen by sender
        unseenSenderBubble = Color(0xFF2C2C32),
        unseenSenderDot = Color(0xFFA1A1AA),
        // Calm dark surface for fully seen incoming messages
        readIncomingBubble = Color(0xFF1C1C20),
        // Distinct dark charcoal + crisp hairline border for Thomas's outgoing messages
        outgoingBubble = Color(0xFF151518),
        outgoingBorder = Color(0xFF33333A),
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
        // Soft sky blue (borderless) for messages unread by Thomas
        unreadMeBubble = Color(0xFFE0ECFD),
        // Soft light gray (borderless) for messages read by Thomas, unseen by sender
        unseenSenderBubble = Color(0xFFE4E6EC),
        unseenSenderDot = Color(0xFF949CAE),
        // Clean white for fully seen incoming messages
        readIncomingBubble = Color(0xFFFFFFFF),
        // Distinct clean alabaster with hairline border for outgoing messages
        outgoingBubble = Color(0xFFF0F1F5),
        outgoingBorder = Color(0xFFD2D6E0),
    )
}

private val URL_REGEX = Regex("https?://[^\\s<>\"'\\)]+", RegexOption.IGNORE_CASE)
private val TG_REACTION_REGEX = Regex("^(\\S+)\\s+to\\s+(?:your\\s+)?\"(.+)\"$", RegexOption.DOT_MATCHES_ALL)
private val WA_REACTION_REGEX = Regex("^Reacted\\s+(\\S+)\\s+to\\s+\"(.+)\"$", RegexOption.DOT_MATCHES_ALL)
private val PHOTO_REACTION_REGEX = Regex("^(?:Reacted\\s+)?(\\S+)\\s+to\\s+(?:your\\s+|a\\s+)?(?:photo|image|video|message)\\.?$", RegexOption.IGNORE_CASE)

private data class ParsedReaction(
    val emoji: String,
    val snippet: String,
    val targetsOutgoing: Boolean,
    val targetsMedia: Boolean = false,
)

private data class ProcessedThread(
    val displayMessages: List<RelayMessage>,
    val reactionsByMessageId: Map<Long, List<Pair<String, Int>>>,
)

private fun processThreadReactions(messages: List<RelayMessage>): ProcessedThread {
    val hiddenIds = HashSet<Long>()
    // targetMsgId -> list of (senderLower, emoji) to deduplicate per sender
    val rawReactions = LinkedHashMap<Long, MutableList<Pair<String, String>>>()

    for ((idx, m) in messages.withIndex()) {
        if (m.isOutgoing || m.kind != RelayAttachments.Kind.TEXT) continue
        val parsed = parseReaction(m.body) ?: continue

        val target = findReactionTarget(messages, idx, parsed)
        if (target != null) {
            hiddenIds.add(m.id)
            val list = rawReactions.getOrPut(target.id) { mutableListOf() }
            val senderKey = m.sender.trim().lowercase()
            // Deduplicate identical (sender, emoji)
            if (list.none { it.first == senderKey && it.second == parsed.emoji }) {
                list.add(senderKey to parsed.emoji)
            }
        }
    }

    val grouped = HashMap<Long, List<Pair<String, Int>>>(rawReactions.size)
    for ((targetId, pairs) in rawReactions) {
        val counts = LinkedHashMap<String, Int>()
        for ((_, emoji) in pairs) {
            counts[emoji] = (counts[emoji] ?: 0) + 1
        }
        grouped[targetId] = counts.entries.map { it.key to it.value }
    }

    val display = if (hiddenIds.isEmpty()) messages else messages.filter { it.id !in hiddenIds }
    return ProcessedThread(displayMessages = display, reactionsByMessageId = grouped)
}

private fun findReactionTarget(
    messages: List<RelayMessage>,
    reactionIdx: Int,
    reaction: ParsedReaction,
): RelayMessage? {
    val normSnippet = reaction.snippet.trim().replace(Regex("\\s+"), " ").lowercase()
    var bestFallback: RelayMessage? = null

    for (i in (reactionIdx - 1) downTo 0) {
        val cand = messages[i]
        if (parseReaction(cand.body) != null) continue
        if (reaction.targetsOutgoing && !cand.isOutgoing) continue

        if (reaction.targetsMedia) {
            if (cand.kind != RelayAttachments.Kind.TEXT || !cand.mediaPath.isNullOrBlank()) {
                return cand
            }
            continue
        }

        val candNorm = cand.body.trim().replace(Regex("\\s+"), " ").lowercase()
        if (candNorm.isEmpty() || normSnippet.isEmpty()) continue

        if (candNorm == normSnippet) return cand
        val prefixLen = minOf(24, normSnippet.length, candNorm.length)
        if (prefixLen >= 6 && (candNorm.contains(normSnippet) || normSnippet.contains(candNorm) || candNorm.startsWith(normSnippet.take(prefixLen)))) {
            if (bestFallback == null) bestFallback = cand
        }
    }
    return bestFallback
}

/**
 * Unified messaging inbox for WhatsApp, Signal, Telegram, and SMS.
 */
class RelayInboxActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        enableEdgeToEdge(
            statusBarStyle = if (isDark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = if (isDark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        RelayStore.init(this)
        RelayStore.purgeSystemNoiseContacts(this)
        RelayAvatars.backfillShortcutAvatarsAsync(this)
        setContent {
            RelayInboxRoot(palette = relayPalette(isDark))
        }
    }

    override fun onResume() {
        super.onResume()
        RelayTextSync.syncAsync(this)
        RelaySmsSync.syncAsync(this)
        RelayMediaClient.syncPendingAsync(this)
        RelayAvatars.backfillShortcutAvatarsAsync(this)
    }
}

@Composable
private fun RelayInboxRoot(palette: RelayPalette) {
    val context = LocalContext.current
    val contacts by RelayStore.contacts.collectAsState()
    val msgVersion by RelayStore.messagesVersion.collectAsState()
    var selectedContactId by remember { mutableStateOf<Long?>(null) }
    var unreadOnEntryIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var showMergeDialogFor by remember { mutableStateOf<RelayContact?>(null) }
    var showDeleteDialogFor by remember { mutableStateOf<RelayContact?>(null) }

    val selectedContact = contacts.firstOrNull { it.id == selectedContactId }

    BackHandler(enabled = selectedContact != null) {
        selectedContactId = null
        unreadOnEntryIds = emptySet()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        if (selectedContact == null) {
            RelayConversationList(
                contacts = contacts,
                palette = palette,
                onSelect = { c ->
                    unreadOnEntryIds = RelayStore.getUnreadLocalMessageIds(context, c.id)
                    RelayStore.markReadLocally(context, c.id)
                    selectedContactId = c.id
                },
                onRefresh = {
                    RelayTextSync.syncNowAsync(context)
                    RelaySmsSync.syncNowAsync(context)
                    RelayMediaClient.syncPendingAsync(context)
                    RelayAvatars.backfillShortcutAvatarsAsync(context, forceGatewayRefresh = true)
                },
            )
        } else {
            LaunchedEffect(selectedContact.id) {
                RelayMediaClient.syncContactAsync(context, selectedContact.id)
                RelayTextSync.syncAsync(context)
                RelaySmsSync.syncAsync(context)
            }
            val messages = remember(selectedContact.id, msgVersion) {
                RelayStore.getMessagesForContact(context, selectedContact.id)
            }
            RelayThreadView(
                contact = selectedContact,
                allContacts = contacts,
                messages = messages,
                unreadOnEntryIds = unreadOnEntryIds,
                palette = palette,
                onBack = {
                    selectedContactId = null
                    unreadOnEntryIds = emptySet()
                },
                onMarkSeenRemote = {
                    RelayNotificationIngestor.sendMarkAsRead(context, selectedContact)
                    unreadOnEntryIds = emptySet()
                },
                onRequestMerge = { showMergeDialogFor = selectedContact },
                onRequestDelete = { showDeleteDialogFor = selectedContact },
                onSend = { identity, text ->
                    val ok = RelayNotificationIngestor.sendReply(context, selectedContact.id, identity, text)
                    if (ok) unreadOnEntryIds = emptySet()
                    ok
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
}

@Composable
private fun RelayConversationList(
    contacts: List<RelayContact>,
    palette: RelayPalette,
    onSelect: (RelayContact) -> Unit,
    onRefresh: () -> Unit,
) {
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.US) }
    val shortDateFmt = remember { SimpleDateFormat("MMM d", Locale.US) }
    var activeFilter by remember { mutableStateOf<RelayChannel?>(null) }
    var searchQuery by remember { mutableStateOf("") }

    val filtered = remember(contacts, activeFilter, searchQuery) {
        contacts.filter { c ->
            val matchesChannel = activeFilter == null || c.identities.any { it.channel == activeFilter }
            val q = searchQuery.trim()
            val matchesQuery = q.isEmpty() ||
                c.displayName.contains(q, ignoreCase = true) ||
                c.lastMessage?.body?.contains(q, ignoreCase = true) == true
            matchesChannel && matchesQuery
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 12.dp),
    ) {
        // Header
        val totalUnread = contacts.sumOf { it.unreadLocalCount }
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
                        text = "Search contacts or messages…",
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
                    modifier = Modifier.fillMaxWidth(),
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

        // Quiet Monochrome Channel Filter Pills
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterPill(
                label = "All",
                selected = activeFilter == null,
                palette = palette,
                onClick = { activeFilter = null },
            )
            RelayChannel.entries.forEach { ch ->
                FilterPill(
                    label = ch.label,
                    selected = activeFilter == ch,
                    palette = palette,
                    onClick = { activeFilter = if (activeFilter == ch) null else ch },
                )
            }
        }

        Box(modifier = Modifier.fillMaxWidth().height(0.5.dp).background(palette.divider))

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (contacts.isEmpty()) {
                        "Waiting for WhatsApp, Signal, Telegram, or SMS messages.\nReading here never sends read receipts."
                    } else {
                        "No conversations match this filter."
                    },
                    fontFamily = OrbBodyFontFamily,
                    color = palette.fgMuted,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                )
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                itemsIndexed(filtered, key = { _, c -> c.id }) { idx, contact ->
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

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(contact) },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RelayContactAvatar(
                                contact = contact,
                                size = 40.dp,
                                fontSize = 15.sp,
                                palette = palette,
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = contact.displayName,
                                        fontFamily = OrbBodyFontFamily,
                                        color = palette.fgStrong,
                                        fontSize = 15.sp,
                                        fontWeight = if (contact.unreadLocalCount > 0) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    if (channelsText.isNotEmpty()) {
                                        Text(
                                            text = channelsText,
                                            fontFamily = OrbMonoFontFamily,
                                            fontSize = 9.5.sp,
                                            color = palette.fgSubtle,
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                    }
                                    if (timeLabel.isNotEmpty()) {
                                        Text(
                                            text = timeLabel,
                                            fontFamily = OrbMonoFontFamily,
                                            fontSize = 10.sp,
                                            color = palette.fgSubtle,
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = previewText,
                                        fontFamily = OrbBodyFontFamily,
                                        color = if (contact.unreadLocalCount > 0) palette.fgStrong.copy(alpha = 0.85f) else palette.fgMuted,
                                        fontSize = 13.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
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
                                                    fontSize = 9.5.sp,
                                                    color = palette.bg,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                            }
                                        }
                                        contact.unreadLocalCount == 1 -> {
                                            Box(
                                                modifier = Modifier
                                                    .size(7.dp)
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
                        if (idx < filtered.lastIndex) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 70.dp, end = 18.dp)
                                    .height(0.5.dp)
                                    .background(palette.divider),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterPill(
    label: String,
    selected: Boolean,
    palette: RelayPalette,
    onClick: () -> Unit,
) {
    Text(
        text = label,
        fontFamily = OrbBodyFontFamily,
        fontSize = 12.sp,
        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        color = if (selected) palette.bg else palette.fgMuted,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) palette.fgStrong else palette.surface)
            .border(0.75.dp, if (selected) palette.fgStrong else palette.border, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 4.dp),
    )
}

@Composable
private fun RelayThreadView(
    contact: RelayContact,
    allContacts: List<RelayContact>,
    messages: List<RelayMessage>,
    unreadOnEntryIds: Set<Long>,
    palette: RelayPalette,
    onBack: () -> Unit,
    onMarkSeenRemote: () -> Unit,
    onRequestMerge: () -> Unit,
    onRequestDelete: () -> Unit,
    onSend: (RelayIdentity, String) -> Boolean,
) {
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.US) }
    var draft by remember { mutableStateOf("") }
    var showOverflowMenu by remember { mutableStateOf(false) }

    val processed = remember(messages) { processThreadReactions(messages) }
    val displayMessages = processed.displayMessages
    val reactionsByMessageId = processed.reactionsByMessageId
    var selectedIdentity by remember(contact.id) {
        mutableStateOf(
            contact.lastMessage?.let { lm ->
                contact.identities.firstOrNull { it.channel == lm.channel && it.conversationKey == lm.conversationKey }
            } ?: contact.identities.firstOrNull(),
        )
    }

    val distinctChannels = remember(contact.identities) {
        contact.identities.map { it.channel }.distinct()
    }
    val isMultiChannel = distinctChannels.size > 1
    val headerSubtitle = remember(distinctChannels) {
        distinctChannels.joinToString(" · ") { it.label }
    }

    // Detect group thread (any incoming message whose sender differs from the thread display name, or @g.us identity)
    val isGroupThread = remember(contact.id, contact.displayName, contact.identities, messages) {
        contact.identities.any { it.externalKey.endsWith("@g.us", ignoreCase = true) } ||
            messages.any { m ->
                !m.isOutgoing &&
                    m.sender.isNotBlank() &&
                    !m.sender.equals(contact.displayName, ignoreCase = true)
            }
    }

    LaunchedEffect(displayMessages.size) {
        if (displayMessages.isNotEmpty()) listState.scrollToItem(displayMessages.size - 1)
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

        // Message Stream
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 14.dp),
        ) {
            item(key = "top_pad") { Spacer(modifier = Modifier.height(12.dp)) }

            itemsIndexed(displayMessages, key = { _, m -> m.id }) { idx, m ->
                val prev = if (idx > 0) displayMessages[idx - 1] else null
                val next = if (idx < displayMessages.lastIndex) displayMessages[idx + 1] else null

                val showDateDivider = prev == null || !isSameDay(prev.timestamp, m.timestamp)
                val showChannelSwitch = isMultiChannel && prev != null && prev.channel != m.channel

                val reactionParsed = remember(m.id, m.body, m.kind) {
                    if (m.kind == RelayAttachments.Kind.TEXT && !m.isOutgoing) parseReaction(m.body) else null
                }
                val prevIsReaction = prev != null && !prev.isOutgoing && prev.kind == RelayAttachments.Kind.TEXT && parseReaction(prev.body) != null
                val nextIsReaction = next != null && !next.isOutgoing && next.kind == RelayAttachments.Kind.TEXT && parseReaction(next.body) != null

                val groupedWithPrev = prev != null &&
                    !showDateDivider &&
                    !showChannelSwitch &&
                    reactionParsed == null &&
                    !prevIsReaction &&
                    prev.isOutgoing == m.isOutgoing &&
                    prev.sender.equals(m.sender, ignoreCase = true) &&
                    (m.timestamp - prev.timestamp) in 0L..180_000L

                val groupedWithNext = next != null &&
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
                    showDateDivider || showChannelSwitch -> 0.dp
                    reactionParsed != null -> 6.dp
                    groupedWithPrev -> 4.dp
                    else -> 14.dp
                }

                val isUnreadByMe = !m.isOutgoing && (!m.isReadLocally || m.id in unreadOnEntryIds)
                val isUnseenBySender = !m.isOutgoing && !isUnreadByMe && !m.isReadReceiptSent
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

                val bubbleBg = when {
                    m.isOutgoing -> palette.outgoingBubble
                    isUnreadByMe -> palette.unreadMeBubble
                    isUnseenBySender -> palette.unseenSenderBubble
                    else -> palette.readIncomingBubble
                }
                val bubbleBorder: Color? = when {
                    m.isOutgoing -> palette.outgoingBorder
                    !palette.isDark && !isUnreadByMe && !isUnseenBySender -> palette.border
                    else -> null
                }

                val bubbleShape = if (m.isOutgoing) {
                    RoundedCornerShape(
                        topStart = 18.dp,
                        topEnd = if (groupedWithPrev) 6.dp else 18.dp,
                        bottomStart = 18.dp,
                        bottomEnd = if (groupedWithNext) 6.dp else 5.dp,
                    )
                } else {
                    RoundedCornerShape(
                        topStart = if (groupedWithPrev) 6.dp else 18.dp,
                        topEnd = 18.dp,
                        bottomStart = if (groupedWithNext) 6.dp else 5.dp,
                        bottomEnd = 18.dp,
                    )
                }

                val showSenderName = isGroupThread &&
                    !m.isOutgoing &&
                    !groupedWithPrev &&
                    m.sender.isNotBlank() &&
                    !m.sender.equals(contact.displayName, ignoreCase = true)

                val showMemberAvatar = isGroupThread && !m.isOutgoing && !groupedWithNext
                val reactions = reactionsByMessageId[m.id].orEmpty()
                val hasReplyQuote = !m.replyToText.isNullOrBlank()

                val bubbleMaxWidth = if (isGroupThread && !m.isOutgoing) 268.dp else 296.dp
                val isShortSingleLineText = !hasReplyQuote &&
                    m.kind == RelayAttachments.Kind.TEXT &&
                    m.state == RelayAttachments.State.FINAL &&
                    !m.body.contains('\n') &&
                    m.body.length <= 24 &&
                    !URL_REGEX.containsMatchIn(m.body)

                val bubbleModifier = Modifier
                    .widthIn(max = bubbleMaxWidth)
                    .clip(bubbleShape)
                    .background(bubbleBg)
                    .let { base ->
                        if (bubbleBorder != null) base.border(0.75.dp, bubbleBorder, bubbleShape) else base
                    }
                    .padding(horizontal = 13.dp, vertical = 8.dp)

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
                                        fontSize = 14.5.sp,
                                        lineHeight = 20.sp,
                                    )
                                    MessageTimestampMeta(
                                        timeStr = timeStr,
                                        isUnreadByMe = isUnreadByMe,
                                        isUnseenBySender = isUnseenBySender,
                                        palette = palette,
                                        modifier = Modifier.padding(bottom = 1.dp),
                                    )
                                }
                            } else {
                                Column(modifier = bubbleModifier) {
                                    if (hasReplyQuote) {
                                        val quoteText = m.replyToText.orEmpty()
                                        val quoteSender = m.replyToSender.orEmpty()
                                        QuotedReplyBlock(
                                            sender = quoteSender,
                                            text = quoteText,
                                            accentColor = if (isUnreadByMe) palette.blue else palette.fgMuted,
                                            palette = palette,
                                            onClick = {
                                                val normQ = quoteText.trim().lowercase()
                                                val targetIdx = displayMessages.indexOfLast { cand ->
                                                    cand.id != m.id &&
                                                        cand.timestamp < m.timestamp &&
                                                        cand.body.trim().lowercase().let { b ->
                                                            b == normQ || (normQ.length >= 6 && (b.contains(normQ) || normQ.contains(b)))
                                                        }
                                                }
                                                if (targetIdx >= 0) {
                                                    coroutineScope.launch {
                                                        listState.animateScrollToItem(targetIdx + 1)
                                                    }
                                                }
                                            },
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                    }
                                    RelayMessageBubbleContent(message = m, palette = palette)
                                    Spacer(modifier = Modifier.height(3.dp))
                                    MessageTimestampMeta(
                                        timeStr = timeStr,
                                        isUnreadByMe = isUnreadByMe,
                                        isUnseenBySender = isUnseenBySender,
                                        palette = palette,
                                        modifier = Modifier.align(Alignment.End),
                                    )
                                }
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

        // Sleek Pill Composer
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (contact.identities.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    contact.identities.forEach { id ->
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
                                .clickable { selectedIdentity = id }
                                .padding(horizontal = 10.dp, vertical = 3.dp),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(palette.surface)
                    .border(0.75.dp, palette.border, RoundedCornerShape(22.dp))
                    .padding(start = 16.dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    if (draft.isEmpty()) {
                        Text(
                            text = "Message via ${selectedIdentity?.channel?.label ?: "Relay"}…",
                            fontFamily = OrbBodyFontFamily,
                            color = palette.fgSubtle,
                            fontSize = 14.sp,
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        textStyle = TextStyle(
                            fontFamily = OrbBodyFontFamily,
                            color = palette.fgStrong,
                            fontSize = 14.sp,
                            lineHeight = 19.sp,
                        ),
                        maxLines = 4,
                        cursorBrush = SolidColor(palette.fgStrong),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Send",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (draft.isNotBlank()) palette.fgStrong else palette.fgSubtle,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(enabled = draft.isNotBlank() && selectedIdentity != null) {
                            val target = selectedIdentity ?: return@clickable
                            if (onSend(target, draft)) {
                                draft = ""
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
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
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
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
private fun RelayMessageBubbleContent(
    message: RelayMessage,
    palette: RelayPalette,
) {
    val mediaFile = message.mediaPath
        ?.takeIf { it.isNotBlank() }
        ?.let { File(it) }
        ?.takeIf { it.isFile && it.length() > 0L }

    val hasAvailableImage = mediaFile != null &&
        message.kind == RelayAttachments.Kind.IMAGE &&
        message.state != RelayAttachments.State.PLACEHOLDER &&
        message.state != RelayAttachments.State.PURGED

    when {
        hasAvailableImage && mediaFile != null -> {
            val context = LocalContext.current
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
                    .heightIn(min = 132.dp, max = 224.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceHover)
                    .clickable {
                        context.startActivity(
                            Intent(context, SecureImageActivity::class.java)
                                .putExtra(SecureImageActivity.EXTRA_ROW_ID, message.id),
                        )
                    },
            ) {
                AsyncImage(
                    model = imageRequest,
                    contentDescription = "Attachment",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 132.dp, max = 224.dp),
                )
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
            val cleanedCaption = cleanImageCaption(message.body)
            if (cleanedCaption.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                LinkifiedMessageText(text = cleanedCaption, palette = palette)
            }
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
                val caption = cleanImageCaption(message.body)
                Text(
                    text = if (caption.isNotEmpty()) "${attachmentKindLabel(message.kind)} · $caption" else attachmentKindLabel(message.kind),
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 13.5.sp,
                    color = palette.fgMuted,
                )
            }
        }

        else -> {
            LinkifiedMessageText(text = message.body, palette = palette)
        }
    }
}

@Composable
private fun LinkifiedMessageText(
    text: String,
    palette: RelayPalette,
) {
    val linkColor = palette.blue
    val annotated = remember(text, linkColor) {
        val matches = URL_REGEX.findAll(text).toList()
        if (matches.isEmpty()) {
            null
        } else {
            buildAnnotatedString {
                append(text)
                for (m in matches) {
                    addLink(
                        LinkAnnotation.Url(
                            url = m.value,
                            styles = TextLinkStyles(
                                style = SpanStyle(
                                    color = linkColor,
                                    textDecoration = TextDecoration.Underline,
                                ),
                            ),
                        ),
                        start = m.range.first,
                        end = m.range.last + 1,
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
            fontSize = 14.5.sp,
            lineHeight = 20.5.sp,
        )
    } else {
        Text(
            text = text,
            fontFamily = OrbBodyFontFamily,
            color = palette.fgStrong,
            fontSize = 14.5.sp,
            lineHeight = 20.5.sp,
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

private fun parseReaction(raw: String): ParsedReaction? {
    val trimmed = raw.trim()
    TG_REACTION_REGEX.matchEntire(trimmed)?.let { m ->
        return ParsedReaction(
            emoji = m.groupValues[1].trim(),
            snippet = m.groupValues[2].trim(),
            targetsOutgoing = trimmed.contains(" to your ", ignoreCase = true),
        )
    }
    WA_REACTION_REGEX.matchEntire(trimmed)?.let { m ->
        return ParsedReaction(
            emoji = m.groupValues[1].trim(),
            snippet = m.groupValues[2].trim(),
            targetsOutgoing = false,
        )
    }
    PHOTO_REACTION_REGEX.matchEntire(trimmed)?.let { m ->
        return ParsedReaction(
            emoji = m.groupValues[1].trim(),
            snippet = "",
            targetsOutgoing = trimmed.contains(" your ", ignoreCase = true),
            targetsMedia = true,
        )
    }
    return null
}

private fun cleanImageCaption(raw: String): String {
    val trimmed = raw.trim().removePrefix("🖼").removePrefix("📷").trim()
    return if (trimmed.equals("photo", ignoreCase = true) ||
        trimmed.equals("image", ignoreCase = true) ||
        trimmed.equals("sent a photo", ignoreCase = true)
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
