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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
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
import kotlinx.coroutines.withContext

private data class RelayPalette(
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
    val unreadMeBorder: Color,
    val unseenSenderBubble: Color,
    val unseenSenderBorder: Color,
    val unseenSenderDot: Color,
    val outgoingBubble: Color,
    val outgoingBorder: Color,
)

private fun relayPalette(isDark: Boolean): RelayPalette = if (isDark) {
    RelayPalette(
        bg = Color(0xFF141414),
        surface = Color(0xFF181818),
        surfaceHover = Color(0xFF1F1F22),
        border = Color(0xFF262626),
        divider = Color(0xFF212124),
        fgStrong = Color(0xFFF4F4F5),
        fgMuted = Color(0xFF8E8E93),
        fgSubtle = Color(0xFF636366),
        blue = Color(0xFF86AEE4),
        red = Color(0xFFE05D5D),
        // Subtle blue for messages unread by Thomas
        unreadMeBubble = Color(0xFF192638),
        unreadMeBorder = Color(0xFF2B4366),
        // Lighter gray for messages read locally, not yet marked read for the sender
        unseenSenderBubble = Color(0xFF27272B),
        unseenSenderBorder = Color(0xFF36363C),
        unseenSenderDot = Color(0xFFA1A1AA),
        // Quiet monochrome for outgoing messages
        outgoingBubble = Color(0xFF1E1E21),
        outgoingBorder = Color(0xFF2C2C30),
    )
} else {
    RelayPalette(
        bg = Color(0xFFF5F6F8),
        surface = Color(0xFFFFFFFF),
        surfaceHover = Color(0xFFECEEF2),
        border = Color(0xFFDCE0E6),
        divider = Color(0xFFE5E8EE),
        fgStrong = Color(0xFF111318),
        fgMuted = Color(0xFF5A6070),
        fgSubtle = Color(0xFF8890A0),
        blue = Color(0xFF2D6FD1),
        red = Color(0xFFCC3B3B),
        // Subtle blue for messages unread by Thomas
        unreadMeBubble = Color(0xFFE4EEFC),
        unreadMeBorder = Color(0xFFC1D8F7),
        // Light gray for messages read locally, not yet marked read for the sender
        unseenSenderBubble = Color(0xFFE5E7EC),
        unseenSenderBorder = Color(0xFFD2D6DF),
        unseenSenderDot = Color(0xFF98A0B0),
        // Quiet monochrome for outgoing messages
        outgoingBubble = Color(0xFFEEF0F4),
        outgoingBorder = Color(0xFFDCDFE6),
    )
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
                    RelayAvatars.backfillShortcutAvatarsAsync(context)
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
                .clip(RoundedCornerShape(11.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(11.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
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
            .border(1.dp, if (selected) palette.fgStrong else palette.border, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 4.dp),
    )
}

@Composable
private fun RelayThreadView(
    contact: RelayContact,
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
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.US) }
    var draft by remember { mutableStateOf("") }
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

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.scrollToItem(messages.size - 1)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Minimal, refined Thread Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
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
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                RelayContactAvatar(
                    contact = contact,
                    size = 34.dp,
                    fontSize = 13.5.sp,
                    palette = palette,
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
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
                horizontalArrangement = Arrangement.spacedBy(5.dp),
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
                            .border(1.dp, palette.border, RoundedCornerShape(999.dp))
                            .clickable(onClick = onMarkSeenRemote)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                Text(
                    text = "Link",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 11.5.sp,
                    color = palette.fgMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.surface)
                        .border(1.dp, palette.border, RoundedCornerShape(999.dp))
                        .clickable(onClick = onRequestMerge)
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                )
                Text(
                    text = "×",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 14.sp,
                    color = palette.fgSubtle,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onRequestDelete)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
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
            item(key = "top_pad") { Spacer(modifier = Modifier.height(10.dp)) }

            itemsIndexed(messages, key = { _, m -> m.id }) { idx, m ->
                val prev = if (idx > 0) messages[idx - 1] else null
                val next = if (idx < messages.lastIndex) messages[idx + 1] else null

                val showDateDivider = prev == null || !isSameDay(prev.timestamp, m.timestamp)
                val showChannelSwitch = isMultiChannel && prev != null && prev.channel != m.channel

                val groupedWithPrev = prev != null &&
                    !showDateDivider &&
                    !showChannelSwitch &&
                    prev.isOutgoing == m.isOutgoing &&
                    prev.sender.equals(m.sender, ignoreCase = true) &&
                    (m.timestamp - prev.timestamp) in 0L..180_000L

                val groupedWithNext = next != null &&
                    isSameDay(m.timestamp, next.timestamp) &&
                    (!isMultiChannel || m.channel == next.channel) &&
                    next.isOutgoing == m.isOutgoing &&
                    next.sender.equals(m.sender, ignoreCase = true) &&
                    (next.timestamp - m.timestamp) in 0L..180_000L

                if (showDateDivider) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = if (idx == 0) 2.dp else 12.dp, bottom = 8.dp),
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
                            .padding(vertical = 6.dp),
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
                    groupedWithPrev -> 2.dp
                    else -> 8.dp
                }

                // Determine subtle bubble fill & border by read state:
                // - Blue tint: unread by Thomas
                // - Light gray: read by Thomas, NOT yet marked read for sender
                // - Neutral surface: read & seen by sender
                // - Quiet monochrome: outgoing
                val isUnreadByMe = !m.isOutgoing && (!m.isReadLocally || m.id in unreadOnEntryIds)
                val isUnseenBySender = !m.isOutgoing && !isUnreadByMe && !m.isReadReceiptSent

                val bubbleBg = when {
                    m.isOutgoing -> palette.outgoingBubble
                    isUnreadByMe -> palette.unreadMeBubble
                    isUnseenBySender -> palette.unseenSenderBubble
                    else -> palette.surface
                }
                val bubbleBorder = when {
                    m.isOutgoing -> palette.outgoingBorder
                    isUnreadByMe -> palette.unreadMeBorder
                    isUnseenBySender -> palette.unseenSenderBorder
                    else -> palette.border
                }

                val bubbleShape = if (m.isOutgoing) {
                    RoundedCornerShape(
                        topStart = 16.dp,
                        topEnd = if (groupedWithPrev) 6.dp else 16.dp,
                        bottomStart = 16.dp,
                        bottomEnd = if (groupedWithNext) 6.dp else 4.dp,
                    )
                } else {
                    RoundedCornerShape(
                        topStart = if (groupedWithPrev) 6.dp else 16.dp,
                        topEnd = 16.dp,
                        bottomStart = if (groupedWithNext) 6.dp else 4.dp,
                        bottomEnd = 16.dp,
                    )
                }

                val showSenderName = !m.isOutgoing &&
                    !groupedWithPrev &&
                    m.sender.isNotBlank() &&
                    !m.sender.equals(contact.displayName, ignoreCase = true)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = topSpacing),
                    horizontalAlignment = if (m.isOutgoing) Alignment.End else Alignment.Start,
                ) {
                    if (showSenderName) {
                        Text(
                            text = m.sender,
                            fontFamily = OrbBodyFontFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.fgMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 6.dp, bottom = 2.dp),
                        )
                    }
                    Column(
                        modifier = Modifier
                            .widthIn(max = 296.dp)
                            .clip(bubbleShape)
                            .background(bubbleBg)
                            .border(0.75.dp, bubbleBorder, bubbleShape)
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                    ) {
                        RelayMessageBubbleContent(message = m, palette = palette)
                        Spacer(modifier = Modifier.height(2.dp))
                        Row(
                            modifier = Modifier.align(Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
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
                                text = timeFmt.format(Date(m.timestamp)),
                                fontFamily = OrbMonoFontFamily,
                                fontSize = 9.5.sp,
                                color = palette.fgSubtle,
                            )
                        }
                    }
                }
            }

            item(key = "bottom_pad") { Spacer(modifier = Modifier.height(10.dp)) }
        }

        // Composer
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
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
                                .border(1.dp, if (active) palette.fgStrong else palette.border, RoundedCornerShape(999.dp))
                                .clickable { selectedIdentity = id }
                                .padding(horizontal = 10.dp, vertical = 3.dp),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.surface)
                    .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                    .padding(horizontal = 13.dp, vertical = 10.dp),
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
                        ),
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
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = draft.isNotBlank() && selectedIdentity != null) {
                            val target = selectedIdentity ?: return@clickable
                            if (onSend(target, draft)) {
                                draft = ""
                            }
                        }
                        .padding(horizontal = 6.dp, vertical = 3.dp),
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
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.surfaceHover)
                    .border(0.5.dp, palette.border, RoundedCornerShape(10.dp))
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
                Spacer(modifier = Modifier.height(5.dp))
                Text(
                    text = cleanedCaption,
                    fontFamily = OrbBodyFontFamily,
                    color = palette.fgStrong,
                    fontSize = 14.5.sp,
                    lineHeight = 20.sp,
                )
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
            Text(
                text = message.body,
                fontFamily = OrbBodyFontFamily,
                color = palette.fgStrong,
                fontSize = 14.5.sp,
                lineHeight = 20.sp,
            )
        }
    }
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
    val localAvatarFile = remember(contact.avatarPath) {
        contact.avatarPath
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it) }
            ?.takeIf { it.isFile && it.length() > 0L }
    }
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
    val imageModel: Any? = localAvatarFile ?: photoUri
    var loadFailed by remember(imageModel) { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(palette.surfaceHover)
            .border(0.75.dp, palette.border, CircleShape),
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
