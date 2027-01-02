# Relay — Unified Stealth-Read Messaging Inbox (Mobile & Zero-GTK `LeanUI.Kit` Desktop)

**Relay** is Thomas's unified, stealth-read 4-channel messaging inbox spanning **Android** (`RelayInboxActivity` inside **Monolith**, `Th0rgal/monolith`, Razr 60 Ultra) and **Linux/Asahi Desktop** (`RelayDesktop` + `relay-locald`, built on `Th0rgal/lean-ui` v2 `LeanUI.Kit` with zero GTK and zero WebKit).

---

## Architecture Overview (Mobile + Spark Gateway + Desktop)

```
┌─────────────────────────────────────────┐       HTTPS + Direct Mesh (`:8766`)       ┌──────────────────────────────────────────┐
│  Razr 60 Ultra — Monolith Android       │ ◄───────────────────────────────────────► │  Relay Desktop (`m2air` / Linux Wayland) │
│  • NotificationListener (WA/SG/TG/SMS)  │                                           │  • `relay-shell` (Lean 4.36 + LeanUI.Kit)│
│  • Telephony.Sms (INBOX + SENT sync!)   │       ┌───────────────────────────┐       │  • Operational Dark/Light 3-Pane UI      │
│  • SmsManager multipart idempotent send │ ────► │  Spark Gateway            │ ◄──── │  • `relay-locald` (AF_UNIX SQLite + Sync)│
│  • `RelayMobilePeerServer` (`:8766`)    │ ◄──── │  `memory.thomas.md`       │ ────► │  • Stealth Read (`VU ✓`) + `LIER` Merge  │
│  • NetworkCallback reconnect drain      │       │  • Live WA / SG / TG      │       │  • Offline `sms_outbox` auto-drain       │
└─────────────────────────────────────────┘       │  • `/api/relay/sms/*`     │       └──────────────────────────────────────────┘
                                                  └───────────────────────────┘
```

## Conversation controls

- On the Razr, Relay favorites and Android contact stars sync both ways with Contacts access. The first sync keeps both sets of favorites. Later, pinning or unpinning in Relay changes the Android star, and starring or unstarring in Contacts changes the Relay pin. Only a unique full phone number match qualifies. Group chats, archived conversations and ambiguous matches stay separate.
- Incoming Telegram messages refresh the conversation title for a single linked chat whose name still matches its previous Telegram title. Relay keeps custom names and merged conversations intact.

- In a WhatsApp, Signal or Telegram group, type **@** in a new text message, then filter by name or handle. Tap or click a member, or use **↑ / ↓** and **Enter** on desktop. **Esc** dismisses suggestions. A selection carries the member ID through normal text edits. Editing the handle removes the tag. Lookup sends no read receipt.
- Relay uses the group's current membership when sending. Telegram can return up to 500 visible participants, including people without usernames. Hidden member lists, broadcasts and unavailable bridges can leave the picker empty. Send tagged text separately from attachments.

- Relay Desktop shows **Typing…** with the channel in the conversation list and thread header when Telegram or Signal reports incoming typing. Group activity continues while any other participant is typing. Activity expires after six seconds without a refresh and never enters history or changes unread counts. Relay does not announce you as online to obtain WhatsApp typing updates.
- Right-click your sent text on desktop or long-press it on Android and choose **Edit message**. Choose **Save** (Enter on desktop) or **Cancel** (Escape on desktop). Your unsent draft stays separate. Telegram, Signal and WhatsApp enforce their own editing limits. SMS and attachments are excluded. This needs the updated Spark gateway and provider bridges.
- The desktop reaction picker sends Telegram reactions in the background. Selecting your current reaction again removes it. If delivery fails, check the warning by the composer before retrying.

- Right-click a pinned conversation on desktop or long-press it on Android and choose **Change Favorite Icon**. Pick a heart or symbol, or use **More emoji…** to search on desktop or enter an emoji on Android. Choose ❤️ to reset. Each device remembers its own icons across restarts and re-pinning. Changing an icon never sends a reaction or changes the Favorites filter.
- Right-click a conversation on desktop or long-press it on Android and choose **Hide**. Hidden rows stay visible at reduced opacity below other conversations, including favorites. **Unhide** restores normal ordering. Neither action changes notifications, favorites, or read receipts. Both clients keep edits locally and exchange them over the authenticated phone peer connection when reachable. The latest edit time wins.
- In Relay Desktop, drag across text within a message or the composer. Double-click selects a word and triple-click selects a logical line. Use **Ctrl+C** or **Cmd+C** to copy. Right-click a message selection for **Copy selection**. Dragging over a link selects its text, while a click opens it.
- On desktop, flick the conversation list or thread to coast. The list scrollbar appears on hover or while scrolling.
- **All** includes service messages. Fresh unread SMS appear above favorites for up to 15 minutes. Select **SMS** to see all unarchived SMS conversations or **OTP** to find codes and service alerts. The OTP count shows unread alert messages.
- Desktop text and attachments appear immediately with **Sending…**. If delivery fails, **Restore draft** brings the text or attachment back to an empty composer. Check the conversation before retrying an unconfirmed send.
- Click a photo or video to view it inside Relay Desktop. Move the pointer to show the video controls. Hover over the timeline to preview a timestamp, then click or drag and release to seek. **Space** pauses or resumes video, **← / →** seek five seconds, and **Esc** returns to the conversation. Older photos may have only a thumbnail cached. Telegram and ordinary WhatsApp videos up to 64 MiB can play when the original is available. The WhatsApp bridge retries a failed download once, then keeps a still preview if supplied. Preview-only attachments open as still images.
- On Android, open a video and tap to show or hide controls. Drag the timeline to seek, double-tap the left or right side to jump ten seconds, or tap the center playback button. If a WhatsApp video says **Video preview**, Relay only has a still image. Tap it to check for the original, choose **Retry** to check again, or **Open WhatsApp** to check the source chat. Opening WhatsApp may mark messages read.
- A WhatsApp view-once receipt can arrive without playable media. Relay checks the exact message ID again for late uploads. A retry cannot reconstruct an original that WhatsApp never delivered.
- With the desktop composer focused, use **Cmd+V** or **Ctrl+V** to paste text, a clipboard image, or local files copied in a file manager. Copied browser images take priority over their links. Inline images in copied HTML can also be attached. Review attachments before sending. A draft can contain up to three files of up to 15 MB each.
- To send a voice note on desktop, select Telegram, WhatsApp or Signal and click the microphone beside the send arrow. While recording, the input shows a live waveform and timer. Click the square to stop and review, or use × or Escape to discard. Your typed caption returns when recording ends. The waveform stays local. Recording stops at ten minutes or when you switch conversations. **Include transcript** sends the recording to Orb for transcription and appends editable text to the composer. Only **Send** delivers it to the conversation. Telegram includes the text as a caption when it fits. Signal includes it with the audio attachment. WhatsApp and longer Telegram captions send the audio first, then the text. If the second send fails, check delivery before resending the remaining text.
- Once a voice note downloads, use **Play** or **Pause** to listen and resume. Click or drag across the waveform to choose a time. Seeking before playback leaves the note paused. Relay computes the waveform locally. **Transcribe** sends the selected audio to the saved Orb connection using its automatic provider selection, which prefers ElevenLabs. Relay requests no training archive and keeps transcripts in daemon memory. Use **Hide text** and **Show text** to collapse and reopen them. The default language is French. Set `RELAY_VOICE_LANGUAGE` in the daemon environment to another Orb language code such as `en` or `pt`. Notes over ten minutes can play but cannot be transcribed.

## Key Capabilities Across Mobile & Desktop

1. **4 Unified Channels (`WA`, `SG`, `TG`, `SMS`)**:
   - **WhatsApp (`WA`)**, **Signal (`SG`)**, and **Telegram (`TG`)** sync bidirectionally in real time via Spark Gateway (`/api/relay/messages`, `/api/relay/send`, `/api/relay/edit`, `/api/relay/react`, `/api/relay/media`).
   - **Mobile SMS (`SMS`)** syncs **both incoming (`MESSAGE_TYPE_INBOX`) and mobile-sent (`MESSAGE_TYPE_SENT`, badged `Sent on Razr`)** cellular SMS from the Razr 60 Ultra to Desktop whenever connected, and supports sending SMS from Desktop via a 3-tier transport hierarchy:
     1. **Direct Peer (`RelayMobilePeerServer` on `127.0.0.1:8766` / `razr.mesh:8766`)**: constant-time `Bearer` auth, triggers immediate `Telephony.Sms` sync, and dispatches multipart SMS via Android `SmsManager` with a 256-entry `client_msg_id` deduplication ring.
     2. **KDE Connect (`kdeconnect-cli --send-sms`)**: LAN fallback when paired on local Wi-Fi.
     3. **Spark Gateway Store-and-Forward (`/api/relay/sms/outbox`) + Local `sms_outbox` Queue**: when the mobile is asleep or offline, Desktop queues outgoing SMS (`Queued · Razr`) and transmits them **automatically as soon as the mobile connects** (`ConnectivityManager.NetworkCallback.onAvailable` on Android + background sync loop on Desktop) without ever double-sending.

2. **Stealth Reading (Ghost Mode — Zero Unsolicited Read Receipts)**:
   - Local SQLite separates `is_read_locally` from `is_read_receipt_sent` (`has_unacked_remote`).
   - Opening or reading a conversation on Desktop or Mobile clears the local unread count while strictly preserving remote unacknowledged state (formally proved in [`Spec.lean`](desktop/lean/RelayDesktop/Spec.lean): `stealthRead_clears_local_unread_only` & `stealthRead_never_sends_remote_receipt`).
   - Desktop and Android exchange read message IDs through the authenticated Spark endpoint `POST /api/relay/reads`. Offline reads retry on reconnect. Both clients need the same gateway message ID. Historical defaults do not clear unread badges on another device.
   - Telegram inbox updates and WhatsApp linked-device reads also clear Relay badges. Relay only observes these updates. The app does not open the native chat or send a receipt when syncing.
   - Remote acknowledgement only happens when explicitly clicking **`VU ✓`** (`Cmd+U`) or sending a reply.

3. **Multi-Identity Contact Merging (`LIER`) & Multi-Selection**:
   - Automatically merges contacts across `WA`, `SG`, `TG`, and `SMS` by normalized E.164 phone suffix (`last 9 digits`) and unique sanitized display name.
   - Native `LeanUI.Kit.SelectionState` supports Shift-click contiguous range selection and Cmd/Ctrl-click multi-selection in the Desktop roster for batch `Read`, `Pin`, `Arch`, and 2-contact **`LIER`** merging.

4. **Zero-GTK Native `LeanUI.Kit` Desktop Interface**:
   - Built on `Th0rgal/lean-ui` v2 (`LeanUI.Kit.AppShell`, `SidebarTree`, `Selection`, `ContextMenu`, `CommandPalette`), matching **Orb Desktop**, **Scribe Desktop**, **Folio Photos**, **Fuji Bridge v2**, and **Murmure Settings**:
     - Operational Dark (`#141414` canvas + `78%` `#121313` frosted resizable `220px` sidebar) and Light (`#FFFFFF` canvas + `86%` `#F6F6F4` frosted sidebar).
     - `IBM Plex Sans` + `Michelangelus` + `Lilex` (`tnum`/`calt`) font triad, `35px` aligned headers, adaptive Dark/Light cascading `ContextMenu`, and `560px` `Cmd+K` `CommandPalette`.
     - Zero GTK, zero WebKit, zero Electron.

---

## Source Layout

### Mobile (Android / Monolith)
- `app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/RelayStore.kt` — SQLite `relay_inbox.db`, contact merging, stealth-read flags, and `exportMessagesForSync` for Desktop peer sync.
- `app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/RelayMobilePeerServer.kt` — Authenticated WireGuard/ADB HTTP peer bridge (`:8766`) for instant SMS send & `INBOX`+`SENT` export.
- `app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/RelaySmsSync.kt` — `Telephony.Sms` (`INBOX` + `SENT`) ingestion, Spark `/api/relay/messages/ingest` push, `/api/relay/sms/heartbeat` + outbox drain, and `SmsManager` idempotent cellular send.
- `app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/RelayNotificationIngestor.kt` — `MessagingStyle` extraction, `RemoteInput` / `MarkAsRead` cache, and immediate post-SMS sync trigger.
- `app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/RelayInboxActivity.kt` — Razr inner & external cover-screen Compose UI.

### Desktop (`LeanUI.Kit` + `relay-locald`)
- `desktop/lean/RelayDesktop/State.lean` — Pure 4-channel state & reducer (`0` FFI).
- `desktop/lean/RelayDesktop/Spec.lean` — 11 zero-`sorry` Lean 4 formal proofs (`11/11` `tight_specs` in `turbo-lean audit-spec`).
- `desktop/lean/RelayDesktop/Ui.lean` — Operational 3-pane `LeanUI.Kit.AppShell` scene composer (`0` FFI).
- `desktop/lean/RelayDesktop/Main.lean` — `AF_UNIX` JSON-RPC client, `Runtime.runWindow` Wayland/Vulkan loop, `--self-test`, `--headless-golden-suite`, and `--live-verify`.
- `desktop/c/relay_ipc.c` — Minimal C11 POSIX `AF_UNIX` request client (`102` LOC).
- `desktop/daemon/relay_daemon/{store.py,sync.py,server.py}` — `relay-locald` multi-channel SQLite store, Spark + Mobile Peer + KDE Connect sync/send engine, and `AF_UNIX` server.
- `flake.nix`, `nix/package.nix`, `nix/hm-module.nix` — Reproducible zero-GTK Nix package & Home Manager module (`programs.relay`).

## Building & Verifying Desktop

```bash
nix build .#relay-desktop
./result/bin/relay-locald --self-test
./result/bin/relay-shell --self-test
./result/bin/relay-shell --headless-golden-suite /tmp/relay-goldens
```
