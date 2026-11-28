# WORKER.md — Task RELAY-ATT-5 (Compose secure viewer)

You are a focused Android/Compose engineer. Execute this task exactly, then report. **Do not read or modify any file outside your ownership list. Do not push. Do not modify WORKER.md.**

## Mission (outcome)

Relay threads can now contain rows with `kind=image` and `media_path` pointing at a private local file (schema v2 + sync client are already on this branch). Build the visual layer:

1. Thread bubbles render a thumbnail for `kind=image` rows that have a `media_path` (and a distinct "placeholder" look when `state=placeholder`).
2. Tapping an available image opens a **secure full-screen viewer Activity** (`FLAG_SECURE` — screenshots/recents-blur blocked) with a purge action.
3. Nothing about media placeholders leaks outside the app: no previews in notifications, no share targets, no FileProvider.

## Ownership (allowed files)

- CREATE: `app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/SecureImageActivity.kt`
- EDIT: `app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/RelayInboxActivity.kt` (thread bubble rendering only), `app/ui/src/main/AndroidManifest.xml` (register the new activity, `android:excludeFromRecents` not needed — FLAG_SECURE blurs recents; set `android:exported="false"`, theme consistent with `RelayInboxActivity`), `RelayStore.kt` (only if you need a tiny `markPurged(context, msgId)` helper — prefer adding it if not already present from task 4).
- FORBIDDEN: build files, other modules, WORKER-3.md / WORKER-4.md, `RelayNotificationIngestor.kt`.

## Design language (match the file's existing style)

- Reuse the existing `RelayPalette` (Obsidian/Alabaster) and typography (`OrbBodyFontFamily`, `OrbMonoFontFamily`); 12–16 dp rounded corners, 1 dp border like other bubbles.
- Thumbnail: 96–120 dp, `RoundedCornerShape(12.dp)`, loaded off the main thread (Coil is available in this module: `libs.coil.compose` — use `coil.compose.AsyncImage` with a `File` model, or BitmapFactory on `Dispatchers.IO` if you prefer zero new imports; Coil is already a dependency of this module, prefer it). Placeholder rows (no `media_path`): a quiet surface box with the text `①` and the kind label (e.g. "photo") in `fgMuted`.
- Badge: a small `①` chip overlay on available view-once images (`ephemeral == VIEW_ONCE`), 10–11 sp mono, translucent surface.
- `SecureImageActivity`:
  - `onCreate`: `window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)` BEFORE `setContentView`; black background; image fit-center ( pinch-zoom optional — skip if it adds complexity); tap anywhere → finish().
  - Top bar: filename-less caption "pièce jointe" + purge button (trash icon or text). Purge: delete the file, `RelayStore` row → `state='purged'` (via helper), toast `Copie locale supprimée`, finish().
  - `android:exported="false"`; launched via `Intent(context, SecureImageActivity::class.java).putExtra("row_id", id)`; guard against missing file (finish gracefully).
- Do NOT change the conversation-list screen; do NOT add long-press menus beyond what exists.

## Verification on this machine (no Android SDK)

- No compile check possible. Requirements for self-review: list every import you add and confirm it exists in the module (grep the module's existing code or `libs.versions.toml` for coil/manifest references); re-read your diff top to bottom; check every `remember`/`collectAsState` usage against the existing file's patterns. Document any API you are <100% sure about in `limitations` (coordinator will review on the build host).

## Acceptance criteria (mechanical)

- `grep -n "FLAG_SECURE" app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/SecureImageActivity.kt` matches (and the flag is set before content view).
- Manifest has the new activity with `exported="false"`.
- `grep -rn "AsyncImage\|BitmapFactory" app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/` shows the loader path used.
- No notification/posting code added; no FileProvider; no share intents.
- One conventional commit: `feat(relay): secure viewer for mirrored attachments`.

## Report format

`DONE` / `BLOCKED` / `NOT_FEASIBLE` + files, self-review checklist results, uncertain APIs, limitations, commit SHA. Under 60 lines.
