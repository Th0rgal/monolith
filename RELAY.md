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

## Key Capabilities Across Mobile & Desktop

1. **4 Unified Channels (`WA`, `SG`, `TG`, `SMS`)**:
   - **WhatsApp (`WA`)**, **Signal (`SG`)**, and **Telegram (`TG`)** sync bidirectionally in real time via Spark Gateway (`/api/relay/messages`, `/api/relay/send`, `/api/relay/react`, `/api/relay/media`).
   - **Mobile SMS (`SMS`)** syncs **both incoming (`MESSAGE_TYPE_INBOX`) and mobile-sent (`MESSAGE_TYPE_SENT`, badged `Sent on Razr`)** cellular SMS from the Razr 60 Ultra to Desktop whenever connected, and supports sending SMS from Desktop via a 3-tier transport hierarchy:
     1. **Direct Peer (`RelayMobilePeerServer` on `127.0.0.1:8766` / `razr.mesh:8766`)**: constant-time `Bearer` auth, triggers immediate `Telephony.Sms` sync, and dispatches multipart SMS via Android `SmsManager` with a 256-entry `client_msg_id` deduplication ring.
     2. **KDE Connect (`kdeconnect-cli --send-sms`)**: LAN fallback when paired on local Wi-Fi.
     3. **Spark Gateway Store-and-Forward (`/api/relay/sms/outbox`) + Local `sms_outbox` Queue**: when the mobile is asleep or offline, Desktop queues outgoing SMS (`Queued · Razr`) and transmits them **automatically as soon as the mobile connects** (`ConnectivityManager.NetworkCallback.onAvailable` on Android + background sync loop on Desktop) without ever double-sending.

2. **Stealth Reading (Ghost Mode — Zero Unsolicited Read Receipts)**:
   - Local SQLite separates `is_read_locally` from `is_read_receipt_sent` (`has_unacked_remote`).
   - Opening or reading a conversation on Desktop or Mobile clears the local unread count while strictly preserving remote unacknowledged state (formally proved in [`Spec.lean`](desktop/lean/RelayDesktop/Spec.lean): `stealthRead_clears_local_unread_only` & `stealthRead_never_sends_remote_receipt`).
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

## Calls and stickers in the timeline

Relay records incoming and missed call notifications from WhatsApp, Telegram and Signal on
Android. Keep notification access enabled and allow the source apps to post call notifications.
A ringing notification is an incoming attempt. A later missed notification can update it for
up to two minutes without changing its original timestamp. Ending or dismissing a notification
does not establish an answer, a decline or a duration. Ordinary chats that mention a call
remain text. No phone log permission is needed and the OS call log is not imported.

Desktop requests the call stream over the existing authenticated mobile peer endpoint with
`channel=CALLS`. Its independent cursor overlaps the previous three minutes. The phone row ID
and start time identify a call across retries, including rapid successive attempts. The desktop
receives these events when the phone is reachable. The gateway does not archive them.

The clients recognize whole sticker labels on image attachments. Android uses the platform
image decoder for animated artwork on Android 9 and later. Desktop displays a still preview.
Both depend on the provider supplying artwork. A Telegram animated or video sticker may arrive
as a thumbnail. The ordinary attachment viewer opens on selection.
