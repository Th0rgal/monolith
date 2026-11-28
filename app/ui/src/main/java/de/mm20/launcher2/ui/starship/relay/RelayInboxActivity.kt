package de.mm20.launcher2.ui.starship.relay

import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.mm20.launcher2.ui.theme.typography.fontfamily.OrbMonoFontFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Relay — Unified stealth-read messaging inbox (WhatsApp, Signal, Telegram, SMS).
 * Exposed as its own launcher app while sharing Monolith's NotificationListener & AccessibilityService.
 */
class RelayInboxActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RelayStore.init(this)
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        setContent {
            RelayInboxRoot(isDark = isDark)
        }
    }
}

@Composable
private fun RelayInboxRoot(isDark: Boolean) {
    val context = LocalContext.current
    val contacts by RelayStore.contacts.collectAsState()
    val msgVersion by RelayStore.messagesVersion.collectAsState()
    var selectedContactId by remember { mutableStateOf<Long?>(null) }
    var showMergeDialogFor by remember { mutableStateOf<RelayContact?>(null) }

    val bg = if (isDark) Color(0xFF09090B) else Color(0xFFF8F7F4)
    val surface = if (isDark) Color(0xFF141418) else Color(0xFFFFFFFF)
    val ink = if (isDark) Color(0xFFF4F4F5) else Color(0xFF18181B)
    val meta = if (isDark) Color(0xFFA1A1AA) else Color(0xFF71717A)
    val border = if (isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.08f)

    val selectedContact = contacts.firstOrNull { it.id == selectedContactId }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        if (selectedContact == null) {
            RelayConversationList(
                contacts = contacts,
                surface = surface,
                ink = ink,
                meta = meta,
                border = border,
                onSelect = { c ->
                    RelayStore.markReadLocally(context, c.id)
                    selectedContactId = c.id
                },
            )
        } else {
            val messages = remember(selectedContact.id, msgVersion) {
                RelayStore.getMessagesForContact(context, selectedContact.id)
            }
            RelayThreadView(
                contact = selectedContact,
                messages = messages,
                surface = surface,
                ink = ink,
                meta = meta,
                border = border,
                onBack = { selectedContactId = null },
                onMarkSeenRemote = { RelayNotificationIngestor.sendMarkAsRead(context, selectedContact) },
                onRequestMerge = { showMergeDialogFor = selectedContact },
                onSend = { identity, text ->
                    RelayNotificationIngestor.sendReply(context, selectedContact.id, identity, text)
                },
            )
        }
    }

    val mergeSource = showMergeDialogFor
    if (mergeSource != null) {
        val candidates = contacts.filter { it.id != mergeSource.id }
        AlertDialog(
            onDismissRequest = { showMergeDialogFor = null },
            containerColor = surface,
            titleContentColor = ink,
            textContentColor = meta,
            title = { Text("Fusionner « ${mergeSource.displayName} » avec…", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                if (candidates.isEmpty()) {
                    Text("Aucun autre contact disponible à fusionner.")
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(candidates) { target ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .border(1.dp, border, RoundedCornerShape(12.dp))
                                    .clickable {
                                        RelayStore.mergeContacts(context, mergeSource.id, target.id)
                                        selectedContactId = target.id
                                        showMergeDialogFor = null
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(target.displayName, color = ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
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
                    Text("Annuler", color = meta)
                }
            },
        )
    }
}

@Composable
private fun RelayConversationList(
    contacts: List<RelayContact>,
    surface: Color,
    ink: Color,
    meta: Color,
    border: Color,
    onSelect: (RelayContact) -> Unit,
) {
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("RELAY", fontFamily = OrbMonoFontFamily, fontSize = 11.sp, letterSpacing = 1.6.sp, color = meta)
                Text("Messages unifiés", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = ink)
            }
            Text(
                text = "MODE FANTÔME",
                fontFamily = OrbMonoFontFamily,
                fontSize = 10.sp,
                letterSpacing = 1.sp,
                color = Color(0xFF4ADE80),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xFF4ADE80).copy(alpha = 0.12f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }

        if (contacts.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "En attente de messages WhatsApp, Signal, Telegram ou SMS.\nTes lectures ici n'envoient jamais de « Vu ».",
                    color = meta,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(contacts, key = { it.id }) { contact ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(surface)
                            .border(1.dp, border, RoundedCornerShape(16.dp))
                            .clickable { onSelect(contact) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = contact.displayName,
                                    color = ink,
                                    fontSize = 15.5.sp,
                                    fontWeight = if (contact.unreadLocalCount > 0) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                contact.identities.map { it.channel }.distinct().forEach { ch ->
                                    ChannelChip(ch)
                                }
                            }
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = contact.lastMessage?.body.orEmpty(),
                                color = if (contact.unreadLocalCount > 0) ink.copy(alpha = 0.88f) else meta,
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
                                    fontSize = 10.5.sp,
                                    color = meta,
                                )
                            }
                            if (contact.unreadLocalCount > 0) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Color(0xFF86AEE4))
                                        .padding(horizontal = 6.dp, vertical = 1.dp),
                                ) {
                                    Text(
                                        text = contact.unreadLocalCount.toString(),
                                        fontFamily = OrbMonoFontFamily,
                                        fontSize = 10.sp,
                                        color = Color(0xFF09090B),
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
private fun RelayThreadView(
    contact: RelayContact,
    messages: List<RelayMessage>,
    surface: Color,
    ink: Color,
    meta: Color,
    border: Color,
    onBack: () -> Unit,
    onMarkSeenRemote: () -> Unit,
    onRequestMerge: () -> Unit,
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
                    color = ink,
                    fontSize = 20.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onBack)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Column {
                    Text(contact.displayName, color = ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = if (contact.hasUnacknowledgedRemote) "Non vu par le contact" else "Synchronisé",
                        fontFamily = OrbMonoFontFamily,
                        fontSize = 10.sp,
                        color = if (contact.hasUnacknowledgedRemote) Color(0xFF4ADE80) else meta,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (contact.hasUnacknowledgedRemote) {
                    Text(
                        text = "VU ✓",
                        fontFamily = OrbMonoFontFamily,
                        fontSize = 10.5.sp,
                        color = ink,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(surface)
                            .border(1.dp, border, RoundedCornerShape(999.dp))
                            .clickable(onClick = onMarkSeenRemote)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
                Text(
                    text = "LIER",
                    fontFamily = OrbMonoFontFamily,
                    fontSize = 10.5.sp,
                    color = meta,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(surface)
                        .border(1.dp, border, RoundedCornerShape(999.dp))
                        .clickable(onClick = onRequestMerge)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }

        // Messages
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(messages, key = { it.id }) { m ->
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = if (m.isOutgoing) Alignment.End else Alignment.Start,
                ) {
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (m.isOutgoing) Color(0xFF25354D) else surface)
                            .border(1.dp, border, RoundedCornerShape(16.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ChannelChip(m.channel)
                            Text(
                                text = timeFmt.format(Date(m.timestamp)),
                                fontFamily = OrbMonoFontFamily,
                                fontSize = 9.5.sp,
                                color = meta,
                            )
                        }
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = m.body,
                            color = ink,
                            fontSize = 15.sp,
                            lineHeight = 21.sp,
                        )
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
                            text = id.channel.label,
                            fontFamily = OrbMonoFontFamily,
                            fontSize = 10.5.sp,
                            color = if (active) Color(0xFF09090B) else meta,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (active) Color(id.channel.accentHex) else surface)
                                .border(1.dp, border, RoundedCornerShape(999.dp))
                                .clickable { selectedIdentity = id }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(surface)
                    .border(1.dp, border, RoundedCornerShape(22.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    if (draft.isEmpty()) {
                        Text(
                            text = "Répondre via ${selectedIdentity?.channel?.label ?: "Relay"}…",
                            color = meta,
                            fontSize = 14.5.sp,
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        textStyle = TextStyle(color = ink, fontSize = 14.5.sp),
                        cursorBrush = SolidColor(ink),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "ENVOYER",
                    fontFamily = OrbMonoFontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (draft.isNotBlank()) Color(0xFF86AEE4) else meta,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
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
private fun ChannelChip(channel: RelayChannel) {
    val accent = Color(channel.accentHex)
    Text(
        text = channel.code,
        fontFamily = OrbMonoFontFamily,
        fontSize = 9.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = accent,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(accent.copy(alpha = 0.14f))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}
