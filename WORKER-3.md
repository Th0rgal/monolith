# WORKER.md — Task RELAY-ATT-3 (Kotlin schema + classifier)

You are a focused Android/Kotlin engineer. Execute this task exactly, then report. Do not ask questions; decide and document assumptions in your final report. **Do not read or modify any file outside your ownership list. Do not push. Do not modify WORKER.md.**

## Mission (outcome)

The Relay inbox (`app/ui/.../starship/relay/`, an Android launcher module that mirrors messaging-app notifications into a local SQLite inbox) currently stores media placeholders like "Sent a photo" as plain text rows. Give it a **structured attachment model**:

1. DB migration `relay_inbox.db` v1 → v2 adding attachment metadata columns to `messages`.
2. A pure classifier that maps an incoming notification (channel, conversation title, message text) to a structured `RelayAttachment` (kind / ephemeral category / state).
3. Classify existing ingest paths: rows whose text matches a media placeholder get `kind=image|video|audio|document` + `state=placeholder` instead of plain text.

## Ownership (allowed files)

- CREATE: `app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/RelayAttachments.kt`
- EDIT: `app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/RelayStore.kt` (schema + ingest classification + query/select updates)
- FORBIDDEN: `RelayInboxActivity.kt` (next task owns it), `RelayNotificationIngestor.kt` (only allowed if a call-site signature change forces a one-line update — keep it to the minimum), `build.gradle.kts` (do NOT touch), manifests, any other module.

## Technical facts (verified in-repo)

- `RelayStore.kt`: `RelayDbHelper(context, "relay_inbox.db", null, 1)` — bump to version 2 with a real `onUpgrade(db, oldVersion, newVersion)` implementing `ALTER TABLE messages ADD COLUMN ...` for each missing column (SQLite has no multi-column ADD; iterate). Existing installs keep all rows.
- New columns on `messages`:
  - `kind TEXT NOT NULL DEFAULT 'text'` — one of `text|image|video|audio|document`
  - `ephemeral TEXT NOT NULL DEFAULT 'none'` — one of `none|view_once|disappearing`
  - `state TEXT NOT NULL DEFAULT 'final'` — one of `placeholder|available|opened|purged|final`
  - `media_sha256 TEXT` (nullable), `media_path TEXT` (nullable)
  - plus index `idx_msg_state ON messages(contact_id, state)`.
- Extend the data class(es) (`RelayMessage`) and every SELECT (`getMessagesForContact`, last-message lookups in `refreshContacts`) to carry the new fields — thread them through carefully; there are two SELECTs in `refreshContacts` + one in `getMessagesForContact`.
- Classifier (pure, testable, in `RelayAttachments.kt`):
  ```kotlin
  object RelayAttachments {
    enum class Kind { TEXT, IMAGE, VIDEO, AUDIO, DOCUMENT }
    enum class Ephemeral { NONE, VIEW_ONCE, DISAPPEARING }
    enum class State { PLACEHOLDER, AVAILABLE, OPENED, PURGED, FINAL }
    data class Attachment(val kind: Kind, val ephemeral: Ephemeral, val state: State)
    fun classify(channel: RelayChannel, text: String, hasNotificationImage: Boolean = false): Attachment
  }
  ```
  Matching rules (case-insensitive; the phone runs French or English):
  - WhatsApp placeholders: `sent a photo|video|audio message|document|sticker`, `a envoyé une photo|une vidéo|un message audio|un document|un autocollant`, optionally prefixed by the glyph `①`, and "view once"/"photo éphémère"/"vue unique" wording → the matching `Kind`, `ephemeral=VIEW_ONCE`, `state=PLACEHOLDER`.
  - If `hasNotificationImage == true` → `IMAGE/…, state=AVAILABLE` (future use; notification attachments arrive in a later task).
  - Everything else → `TEXT/NONE/FINAL`.
  Keep the regex list in one place with named patterns + a KDoc table; trim the text first; treat null/blank as TEXT.
- In `RelayStore.ingestIncomingMessage`, run the classifier on `body` (WA channel only for now; other channels keep TEXT unless `hasNotificationImage`) and store the resulting columns. Keep the dedup query semantics (contact+channel+body+3s window).

## Constraints

- **No build system changes** (this machine has no Android SDK — compilation is verified later by the coordinator on the build host). Therefore: use only APIs already imported in the file (or `android.*`/`java.*` core), no new dependencies, no `kotlinx.serialization`.
- Keep the Obsidian/Alabaster code style of the package (private val, data class, no frameworks).
- Optional verification: `nix-shell -p kotlin --run "kotlinc <classifier-file> -include-runtime -d /tmp/att.jar"` — the classifier file references `RelayChannel` (another file), so either compile the two together or verify the pure regex logic in a standalone scratch copy under `/tmp`. Document what you actually verified.

## Acceptance criteria (mechanical — coordinator will run these)

- `grep -n "version = 2" app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/RelayStore.kt` matches.
- Classifier covers: EN placeholders (photo/video/audio/document), FR placeholders, `①` prefix, "view once" wording, case-insensitivity, blank → TEXT. A self-test (scratch main or kotlinc run) prints a pass table — include its output in your report.
- `RelayMessage` carries the 5 new fields; all 3 SELECTs updated consistently; `onUpgrade` handles v1→v2 (and is a no-op for v2).
- One conventional commit: `feat(relay): structured attachment model for media placeholders`.

## Report format (final message)

`DONE` / `BLOCKED` / `NOT_FEASIBLE` + files, commands + exit codes, self-test output table, assumptions (e.g. unmatched placeholder strings), limitations, commit SHA. Under 60 lines.
