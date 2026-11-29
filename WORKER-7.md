# WORKER-7 — Relay UI polish + outgoing text mirror (Kotlin)

You are working in the kvaesitso/Monolith repository (worktree root).
Branch: `feat/relay-attachment-pipeline` (already checked out).

File scope: ONLY files under
`app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/`.
No Gradle files, no manifest changes, no files outside that directory.

## Task A — Typography
In `RelayInboxActivity.kt`:
1. The screen title `Text("Messages", fontFamily = OrbDisplaySerifFontFamily, fontSize = 26.sp …)`
   stays serif but becomes `fontSize = 32.sp`.
2. Replace EVERY other `OrbDisplaySerifFontFamily` usage in this file with
   `OrbBodyFontFamily` (there are exactly two more: the contact-list row name and the
   thread header name). After your change, `grep -n "OrbDisplaySerifFontFamily"
   RelayInboxActivity.kt` must return exactly the import line + the title line.

## Task B — Header status pill
The header currently shows a bordered pill `Text("STEALTH · 0 VU", …)` with a green dot.
Remove the pill entirely (the bordered rounded container). Replace it with a single,
very quiet inline element aligned on the title baseline (end of the title row):
a 5.dp circle in `palette.green` + the lowercase word `view` in
`OrbMonoFontFamily, fontSize = 9.sp, color = palette.fgSubtle`, no border, no background,
no uppercase, no letter-spacing tricks. The word "stealth" must not appear anywhere in
the UI (`grep -rn "STEALTH\\|Stealth" app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/`
must return only code comments, no UI strings). If a count of unread-by-others items is
easy to wire (existing `RelayStore` unread query), keep the existing number semantics
but render it as `view N` in the same quiet style; otherwise plain `view`.

## Task C — Contact avatars
Replace the "Minimalist monogram avatar" fallback path with: real contact photo when
available, monogram otherwise.
1. Add a small helper (in the relay package, e.g. `RelayAvatars.kt`):
   - Input: a phone/handle string (from `RelayStore` identities, `phoneOrHandle`).
   - Look up the contact via `ContactsContract.PhoneLookup.CONTENT_FILTER_URI`
     (filter = digits-normalized number), read `PHOTO_THUMBNAIL_URI`.
   - Return `android.net.Uri?` (null → caller keeps the monogram).
   - Digits-normalize both sides (strip everything non-digit, compare on last ≥ 8 digits)
     so `+336…` and `336…` match.
2. Cache lookups in-memory (simple ConcurrentHashMap, no disk cache, no ContentObserver).
3. Use it in the contact list rows and the thread header: when a photo URI exists render
   it (circular clip, e.g. `Clip(CircleShape)`, `AsyncImage` or `painterResource`-free
   coil model = Uri), otherwise the existing monogram. Never block the UI thread for the
   lookup — resolve inside the existing composable scope (remember + LaunchedEffect or
   produceState). READ_CONTACTS is already granted to the app — do NOT request permissions.
4. Privacy: never log names, numbers or photo URIs.

## Task D — Outgoing text mirror ("my messages")
Mirror the user's OWN outgoing WhatsApp texts (sent from the WhatsApp app) into the
relay inbox, from the backup-pipeline gateway.
1. New `RelayTextSync.kt` in the relay package, modeled on `RelayMediaClient.kt`
   (same `PalomaConfig` token/baseUrl resolution, same HttpURLConnection style,
   same jitter/backoff discipline, fire-and-forget coroutine scope):
   - `GET {base}/api/relay/messages?since=<unixSeconds>&limit=200` with the same
     `Authorization: Bearer` header as RelayMediaClient.
   - Response = top-level JSON array of
     `{msg_id, chat_jid, sender, text, ts_unix, from_me}` (parse with `org.json`,
     tolerate missing fields, never crash on malformed input).
   - Only rows with `from_me == true` are inserted. Track `since` as
     (max ts_unix seen) − 5 s, persisted in SharedPreferences
     (`RelayTextSync.since`), default 0.
2. Upsert into `RelayStore` (add the minimal functions you need there, e.g.
   `insertOutgoingMessage`):
   - Match an existing contact/identity by digits of `chat_jid` against the identity
     `phoneOrHandle` (same last-8-digits rule as RelayMediaClient); if no identity
     matches, create contact + identity (channel WHATSAPP, display name = `sender`
     when it is not a bare number, else the number).
   - Dedup: before inserting, check for an existing message with same channel,
     matching conversation, `|timestamp − ts_unix*1000| ≤ 5000` and equal body —
     this avoids duplicating quick-replies the user already sent from Relay.
   - Insert with `isOutgoing = true`, `kind = TEXT`, `state = FINAL`.
3. Triggers: call `RelayTextSync.syncAsync(context)` wherever
   `RelayMediaClient.syncPendingAsync(context)` is triggered today (notification ingest)
   and on inbox/thread open, mirroring the existing call sites. Do not change
   RelayMediaClient behavior.

## Constraints
- Kotlin only, files under the relay package (RelayStore.kt edits allowed).
- No new dependencies; use what the file/module already imports
  (coil AsyncImage exists, org.json exists).
- `./gradlew` is NOT available on this machine — verify your Kotlin compiles by a
  pure-kotlin self-test where possible (`nix shell nixpkgs#kotlin nixpkgs#jdk`), and
  rely on careful imports; the coordinator runs the real Gradle build as a gate.
- Zero read receipts, zero mark-as-read, zero presence calls (this is a read-only mirror).
- Commit on the current branch with a conventional commit message.

## Report format (final message)
`DONE` or `BLOCKED`, the commit SHA, files created/changed, the exact commands you ran
with exit codes, and a self-review checklist (each task A–D).
