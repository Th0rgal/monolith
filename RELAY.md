# Relay — Unified Stealth-Read Messaging Inbox (Monolith)

**Relay** is a standalone launcher activity (`RelayInboxActivity`, label `Relay`, `taskAffinity="de.mm20.launcher2.relay"`) built inside **Monolith** (`Th0rgal/monolith`, branch `orb-glass`, package `de.mm20.launcher2.debug`). Because it lives inside Monolith's APK, it shares Monolith's already-granted `NotificationListenerService`, `MonolithCoverRedirectService` (`AccessibilityService`), `READ_CONTACTS`, and `spark-memory` credentials with zero companion app overhead.

## Key Capabilities
1. **4 Channels Aggregated**:
   - **WhatsApp** (`com.whatsapp`, badge `WA`)
   - **Signal** (`org.thoughtcrime.securesms`, badge `SG`)
   - **Telegram** (`org.telegram.messenger`, badge `TG`)
   - **SMS** (`com.google.android.apps.messaging`, badge `SMS`)
2. **Stealth Reading (Zero Read Receipts)**:
   - `NotificationService` hooks `onRawNotificationPosted` to `RelayNotificationIngestor.onNotificationPosted`.
   - Extracts full `NotificationCompat.MessagingStyle` history and persists messages into local SQLite (`relay_inbox.db`) without opening the source app or triggering `Mark as read`.
   - Caches `RemoteInput` (`Reply`) and `PendingIntent` (`Mark as read`) in memory (`RelayNotificationIngestor.actionCache`).
   - Read receipts are only sent when Thomas explicitly taps **« VU ✓ »** or replies.
3. **Multi-Identity Contact Merging**:
   - Auto-merges contacts by normalized display name across channels.
   - Manual 2-tap **« LIER »** action merges any two contacts into a single chronological thread, with a per-message channel chip and an inline channel selector in the composer.
4. **Cold-Send Fallbacks**:
   - When a cached `RemoteInput` is available: replies instantaneously without leaving Relay.
   - Otherwise: sends SMS natively via `SmsManager`, or opens deep-links (`wa.me`, `tg://`, Signal).
5. **Background `spark-memory` Sync**:
   - Incoming **WhatsApp** and **SMS** messages are automatically retained to Hindsight (`bank: thomas`) in the background, complementing `spark-memory-signal-live.service`, `spark-memory-telegram-live.service`, and `spark-memory-whatsapp-live.service` (`wa-memory`) on `dgx-spark`.

## Source Files
- `app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/RelayStore.kt` — Models, SQLite `relay_inbox.db` (`contacts`, `identities`, `messages`), deduplication, merge/unmerge, and Hindsight sync.
- `app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/RelayNotificationIngestor.kt` — `MessagingStyle` extraction, `RemoteInput` / `MarkAsRead` cache, and cold-send fallbacks.
- `app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/RelayInboxActivity.kt` — Obsidian/Alabaster Compose UI (`OrbDisplaySerif`, `OrbBody`, `OrbMono`), search bar, channel filter pills, thread view, and merge dialog.
- `data/notifications/src/main/java/de/mm20/launcher2/notifications/NotificationService.kt` — `onRawNotificationPosted` hook wired in `StarshipShellService.onCreate()`.
