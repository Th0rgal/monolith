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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class RelayPalette(
    val bg: Color,
    val surface: Color,
    val surfaceHover: Color,
    val border: Color,
    val fgStrong: Color,
    val fgMuted: Color,
    val fgSubtle: Color,
    val green: Color,
    val blue: Color,
    val outgoingBubble: Color,
)

private fun relayPalette(isDark: Boolean): RelayPalette = if (isDark) {
    RelayPalette(
        bg = Color(0xFF141414),
        surface = Color(0xFF181818),
        surfaceHover = Color(0xFF1E1E1E),
        border = Color(0xFF262626),
        fgStrong = Color(0xFFF4F4F5),
        fgMuted = Color(0xFF8E8E93),
        fgSubtle = Color(0xFF636366),
        green = Color(0xFF199E70),
        blue = Color(0xFF86AEE4),
        outgoingBubble = Color(0xFF1F2A38),
    )
} else {
    RelayPalette(
        bg = Color(0xFFF5F6F8),
        surface = Color(0xFFFFFFFF),
        surfaceHover = Color(0xFFECEEF2),
        border = Color(0xFFDCE0E6),
        fgStrong = Color(0xFF111318),
        fgMuted = Color(0xFF5A6070),
        fgSubtle = Color(0xFF8890A0),
        green = Color(0xFF10855B),
        blue = Color(0xFF2D6FD1),
        outgoingBubble = Color(0xFFE8EFFA),
    )
}

/**
 * Unified messaging inbox for WhatsApp, Signal, Telegram, and SMS notifications.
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
        setContent {
            RelayInboxRoot(palette = relayPalette(isDark))
        }
    }

    override fun onResume() {
        super.onResume()
        RelayTextSync.syncAsync(this)
        RelaySmsSync.syncAsync(this)
    }
}

@Composable
private fun RelayInboxRoot(palette: RelayPalette) {
    val context = LocalContext.current
    val contacts by RelayStore.contacts.collectAsState()
    val msgVersion by RelayStore.messagesVersion.collectAsState()
    var selectedContactId by remember { mutableStateOf<Long?>(null) }
    var showMergeDialogFor by remember { mutableStateOf<RelayContact?>(null) }
    var showDeleteDialogFor by remember { mutableStateOf<RelayContact?>(null) }

    val selectedContact = contacts.firstOrNull { it.id == selectedContactId }

    BackHandler(enabled = selectedContact != null) {
        selectedContactId = null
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
                    RelayStore.markReadLocally(context, c.id)
                    selectedContactId = c.id
                },
                onRefresh = {
                    RelayTextSync.syncNowAsync(context)
                    RelaySmsSync.syncNowAsync(context)
                    RelayMediaClient.syncPendingAsync(context)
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
                palette = palette,
                onBack = { selectedContactId = null },
                onMarkSeenRemote = { RelayNotificationIngestor.sendMarkAsRead(context, selectedContact) },
                onRequestMerge = { showMergeDialogFor = selectedContact },
                onRequestDelete = { showDeleteDialogFor = selectedContact },
                onSend = { identity, text ->
                    RelayNotificationIngestor.sendReply(context, selectedContact.id, identity, text)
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
                    text = "Supprimer « ${deleteTarget.displayName} » ?",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Text(
                    text = "Supprime uniquement la copie locale dans Relay (aucun impact sur WhatsApp, Telegram, Signal ou SMS).",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 14.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        RelayStore.deleteContact(context, deleteTarget.id)
                        if (selectedContactId == deleteTarget.id) selectedContactId = null
                        showDeleteDialogFor = null
                    },
                ) {
                    Text("Supprimer", fontFamily = OrbBodyFontFamily, color = Color(0xFFF87171))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialogFor = null }) {
                    Text("Annuler", fontFamily = OrbBodyFontFamily, color = palette.fgMuted)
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
                    text = "Lier « ${mergeSource.displayName} » avec…",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                if (candidates.isEmpty()) {
                    Text("Aucun autre contact disponible.", fontFamily = OrbBodyFontFamily, fontSize = 14.sp)
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(candidates) { target ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(palette.surfaceHover)
                                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                                    .clickable {
                                        RelayStore.mergeContacts(context, mergeSource.id, target.id)
                                        selectedContactId = target.id
                                        showMergeDialogFor = null
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = target.displayName,
                                    fontFamily = OrbBodyFontFamily,
                                    color = palette.fgStrong,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    target.identities.map { it.channel }.distinct().forEach { ch ->
                                        ChannelChip(ch)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showMergeDialogFor = null }) {
                    Text("Annuler", fontFamily = OrbBodyFontFamily, color = palette.fgMuted)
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
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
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
            .padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        // Header
        val unackCount = contacts.count { it.hasUnacknowledgedRemote }
        val viewLabel = if (unackCount > 0) "view $unackCount" else "view"
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 14.dp),
        ) {
            Text(
                text = "RELAY",
                fontFamily = OrbMonoFontFamily,
                fontSize = 10.5.sp,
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
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Normal,
                    color = palette.fgStrong,
                    modifier = Modifier.alignByBaseline(),
                )
                Spacer(modifier = Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .alignBy { it.measuredHeight }
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(palette.green),
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = viewLabel,
                    fontFamily = OrbMonoFontFamily,
                    fontSize = 9.sp,
                    color = palette.fgSubtle,
                    modifier = Modifier.alignByBaseline(),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "⟳",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 15.sp,
                    color = palette.fgMuted,
                    modifier = Modifier
                        .alignByBaseline()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onRefresh)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }

        // Search input
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f)) {
                if (searchQuery.isEmpty()) {
                    Text(
                        text = "Rechercher un contact ou message…",
                        fontFamily = OrbBodyFontFamily,
                        color = palette.fgSubtle,
                        fontSize = 14.sp,
                    )
                }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    textStyle = TextStyle(
                        fontFamily = OrbBodyFontFamily,
                        color = palette.fgStrong,
                        fontSize = 14.sp,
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
                    fontSize = 16.sp,
                    modifier = Modifier.clickable { searchQuery = "" }.padding(start = 8.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Channel filter chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterPill(
                label = "TOUS",
                selected = activeFilter == null,
                palette = palette,
                onClick = { activeFilter = null },
            )
            RelayChannel.entries.forEach { ch ->
                FilterPill(
                    label = ch.label.uppercase(Locale.US),
                    selected = activeFilter == ch,
                    palette = palette,
                    onClick = { activeFilter = if (activeFilter == ch) null else ch },
                )
            }
        }

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = if (contacts.isEmpty()) {
                        "En attente de messages WhatsApp, Signal, Telegram ou SMS.\nLa lecture ici n'envoie pas d'accusé de lecture."
                    } else {
                        "Aucune conversation ne correspond à ce filtre."
                    },
                    fontFamily = OrbBodyFontFamily,
                    color = palette.fgMuted,
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filtered, key = { it.id }) { contact ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.surface)
                            .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                            .clickable { onSelect(contact) }
                            .padding(horizontal = 13.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RelayContactAvatar(
                            contact = contact,
                            size = 38.dp,
                            fontSize = 15.sp,
                            palette = palette,
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = contact.displayName,
                                    fontFamily = OrbBodyFontFamily,
                                    color = palette.fgStrong,
                                    fontSize = 15.sp,
                                    fontWeight = if (contact.unreadLocalCount > 0) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                contact.identities.map { it.channel }.distinct().forEach { ch ->
                                    ChannelChip(ch)
                                }
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = contact.lastMessage?.body.orEmpty(),
                                fontFamily = OrbBodyFontFamily,
                                color = if (contact.unreadLocalCount > 0) palette.fgStrong.copy(alpha = 0.85f) else palette.fgMuted,
                                fontSize = 13.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(horizontalAlignment = Alignment.End) {
                            contact.lastMessage?.let { m ->
                                Text(
                                    text = timeFmt.format(Date(m.timestamp)),
                                    fontFamily = OrbMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = palette.fgSubtle,
                                )
                            }
                            if (contact.unreadLocalCount > 0) {
                                Spacer(modifier = Modifier.height(5.dp))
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
                                        color = Color(0xFF141414),
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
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
        fontFamily = OrbMonoFontFamily,
        fontSize = 10.sp,
        letterSpacing = 0.8.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = if (selected) palette.bg else palette.fgMuted,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) palette.fgStrong else palette.surface)
            .border(1.dp, if (selected) palette.fgStrong else palette.border, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.dp),
    )
}

@Composable
private fun RelayThreadView(
    contact: RelayContact,
    messages: List<RelayMessage>,
    palette: RelayPalette,
    onBack: () -> Unit,
    onMarkSeenRemote: () -> Unit,
    onRequestMerge: () -> Unit,
    onRequestDelete: () -> Unit,
    onSend: (RelayIdentity, String) -> Boolean,
) {
    val listState = rememberLazyListState()
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    var draft by remember { mutableStateOf("") }
    var selectedIdentity by remember(contact.id) {
        mutableStateOf(
            contact.lastMessage?.let { lm ->
                contact.identities.firstOrNull { it.channel == lm.channel && it.conversationKey == lm.conversationKey }
            } ?: contact.identities.firstOrNull()
        )
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.scrollToItem(messages.size - 1)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Text(
                    text = "←",
                    fontFamily = OrbBodyFontFamily,
                    color = palette.fgStrong,
                    fontSize = 20.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onBack)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                RelayContactAvatar(
                    contact = contact,
                    size = 34.dp,
                    fontSize = 14.sp,
                    palette = palette,
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = contact.displayName,
                        fontFamily = OrbBodyFontFamily,
                        fontWeight = FontWeight.Medium,
                        color = palette.fgStrong,
                        fontSize = 18.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (contact.hasUnacknowledgedRemote) "NON MARQUÉ LU" else "SYNCHRONISÉ",
                        fontFamily = OrbMonoFontFamily,
                        fontSize = 9.5.sp,
                        letterSpacing = 0.8.sp,
                        color = if (contact.hasUnacknowledgedRemote) palette.green else palette.fgSubtle,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (contact.hasUnacknowledgedRemote) {
                    Text(
                        text = "VU ✓",
                        fontFamily = OrbMonoFontFamily,
                        fontSize = 10.sp,
                        color = palette.fgStrong,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.surface)
                            .border(1.dp, palette.border, RoundedCornerShape(999.dp))
                            .clickable(onClick = onMarkSeenRemote)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
                Text(
                    text = "LIER",
                    fontFamily = OrbMonoFontFamily,
                    fontSize = 10.sp,
                    color = palette.fgMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.surface)
                        .border(1.dp, palette.border, RoundedCornerShape(999.dp))
                        .clickable(onClick = onRequestMerge)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
                Text(
                    text = "×",
                    fontFamily = OrbBodyFontFamily,
                    fontSize = 13.sp,
                    color = palette.fgSubtle,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.surface)
                        .border(1.dp, palette.border, RoundedCornerShape(999.dp))
                        .clickable(onClick = onRequestDelete)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }

        // Divider
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(palette.border))

        // Messages
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(messages, key = { it.id }) { m ->
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = if (m.isOutgoing) Alignment.End else Alignment.Start,
                ) {
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (m.isOutgoing) palette.outgoingBubble else palette.surface)
                            .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ChannelChip(m.channel)
                            if (!m.isOutgoing &&
                                m.sender.isNotBlank() &&
                                !m.sender.equals(contact.displayName, ignoreCase = true)
                            ) {
                                Text(
                                    text = m.sender,
                                    fontFamily = OrbBodyFontFamily,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.fgMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = timeFmt.format(Date(m.timestamp)),
                                fontFamily = OrbMonoFontFamily,
                                fontSize = 9.5.sp,
                                color = palette.fgSubtle,
                            )
                        }
                        Spacer(modifier = Modifier.height(3.dp))
                        RelayMessageBubbleContent(message = m, palette = palette)
                    }
                }
            }
        }

        // Channel selector + Composer
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (contact.identities.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    contact.identities.forEach { id ->
                        val active = selectedIdentity?.id == id.id
                        Text(
                            text = id.channel.label.uppercase(Locale.US),
                            fontFamily = OrbMonoFontFamily,
                            fontSize = 10.sp,
                            letterSpacing = 0.6.sp,
                            color = if (active) palette.bg else palette.fgMuted,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (active) palette.fgStrong else palette.surface)
                                .border(1.dp, if (active) palette.fgStrong else palette.border, RoundedCornerShape(999.dp))
                                .clickable { selectedIdentity = id }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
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
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    if (draft.isEmpty()) {
                        Text(
                            text = "Répondre via ${selectedIdentity?.channel?.label ?: "Relay"}…",
                            fontFamily = OrbBodyFontFamily,
                            color = palette.fgSubtle,
                            fontSize = 14.5.sp,
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        textStyle = TextStyle(
                            fontFamily = OrbBodyFontFamily,
                            color = palette.fgStrong,
                            fontSize = 14.5.sp,
                        ),
                        cursorBrush = SolidColor(palette.fgStrong),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "ENVOYER",
                    fontFamily = OrbMonoFontFamily,
                    fontSize = 10.5.sp,
                    letterSpacing = 0.8.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (draft.isNotBlank()) palette.blue else palette.fgSubtle,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = draft.isNotBlank() && selectedIdentity != null) {
                            val target = selectedIdentity ?: return@clickable
                            if (onSend(target, draft)) {
                                draft = ""
                            }
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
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
    val mediaPath = message.mediaPath?.takeIf { it.isNotBlank() }
    val availableImagePath = if (
        message.kind == RelayAttachments.Kind.IMAGE &&
        message.state != RelayAttachments.State.PLACEHOLDER &&
        message.state != RelayAttachments.State.PURGED
    ) {
        mediaPath
    } else {
        null
    }

    when {
        availableImagePath != null -> {
            val context = LocalContext.current
            val imageRequest = remember(availableImagePath) {
                ImageRequest.Builder(context)
                    .data(File(availableImagePath))
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .build()
            }
            Box(
                modifier = Modifier
                    .size(112.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceHover)
                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .clickable {
                        context.startActivity(
                            Intent(context, SecureImageActivity::class.java)
                                .putExtra(SecureImageActivity.EXTRA_ROW_ID, message.id),
                        )
                    },
            ) {
                AsyncImage(
                    model = imageRequest,
                    contentDescription = "pièce jointe",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (message.ephemeral == RelayAttachments.Ephemeral.VIEW_ONCE) {
                    Text(
                        text = "①",
                        fontFamily = OrbMonoFontFamily,
                        fontSize = 10.5.sp,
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
            if (message.body.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = message.body,
                    fontFamily = OrbBodyFontFamily,
                    color = palette.fgStrong,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                )
            }
        }

        message.state == RelayAttachments.State.PURGED -> {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceHover)
                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "${attachmentKindLabel(message.kind)} · copie locale supprimée",
                    fontFamily = OrbMonoFontFamily,
                    fontSize = 10.5.sp,
                    color = palette.fgSubtle,
                )
            }
        }

        message.state == RelayAttachments.State.PLACEHOLDER -> {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.surfaceHover)
                    .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "①",
                    fontFamily = OrbMonoFontFamily,
                    fontSize = 11.sp,
                    color = palette.fgMuted,
                )
                Text(
                    text = attachmentKindLabel(message.kind),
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
                fontSize = 15.sp,
                lineHeight = 22.sp,
            )
        }
    }
}

private fun attachmentKindLabel(kind: RelayAttachments.Kind): String = when (kind) {
    RelayAttachments.Kind.IMAGE -> "photo"
    RelayAttachments.Kind.VIDEO -> "vidéo"
    RelayAttachments.Kind.AUDIO -> "audio"
    RelayAttachments.Kind.DOCUMENT -> "document"
    RelayAttachments.Kind.TEXT -> "média"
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
            .border(1.dp, palette.border, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = contact.displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?",
            fontFamily = OrbBodyFontFamily,
            fontSize = fontSize,
            fontWeight = FontWeight.Medium,
            color = palette.fgStrong,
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
private fun ChannelChip(channel: RelayChannel) {
    val accent = Color(channel.accentHex)
    Text(
        text = channel.code,
        fontFamily = OrbMonoFontFamily,
        fontSize = 9.sp,
        fontWeight = FontWeight.SemiBold,
        color = accent,
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(accent.copy(alpha = 0.14f))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}
