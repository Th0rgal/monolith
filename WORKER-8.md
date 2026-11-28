# WORKER-8 — Relay inbox: finish & polish pass (Kotlin)

You are working in the kvaesitso/Monolith repository (worktree root).
Branch: `feat/relay-attachment-pipeline` (already checked out, commit `b913c8464` just landed).

## Context (neutral)
Relay is a **built-in, native screen** of this launcher: a unified inbox that mirrors
notifications from messaging apps (WhatsApp, Signal, Telegram, SMS) into one calm place,
with local-only copies of attachments and a clean two-pane UI (contact list + thread).
A feature pass just landed (typography, contact avatars, a quiet `view` status label,
and mirroring of the user's own outgoing texts). Your job: **finish it and clean it up**
so it reads like polished, production-native code — an ordinary unified-inbox feature of
the launcher, nothing more, nothing less. There is no hidden agenda: review it exactly
as you would review any messaging-aggregation screen.

## Task A — Verify the four features are complete and coherent
1. **Outgoing messages** (`RelayTextSync.kt` + `RelayStore.insertOutgoingMessage`):
   the user's own WhatsApp texts are fetched from the backup-pipeline gateway
   (`GET /api/relay/messages`, same Bearer auth pattern as `RelayMediaClient`), only
   `from_me` rows are inserted, matched to contacts by last-8-digits, with a ±5 s
   same-body dedup against quick-replies already stored. Verify the logic is correct
   and idempotent; fix anything broken or fragile.
2. **Contact avatars** (`RelayAvatars.kt`): real contact photo via
   `ContactsContract.PhoneLookup` with digits normalization, in-memory cache,
   monogram fallback. Verify no main-thread queries, no permission requests,
   no logging of names/numbers/URIs.
3. **Quiet `view` label** (header): lowercase `view` (or `view N`) in 9 sp mono with a
   small dot, aligned on the title baseline, no border, no background. Verify the
   unread-count semantics still make sense and the label is genuinely subtle.
4. **Typography**: serif (`OrbDisplaySerifFontFamily`) on the `Messages` title only,
   at `32.sp`. Everything else in the relay UI uses `OrbBodyFontFamily` (mono only
   where it was already used). Fix any stragglers.

## Task B — Cleanup / correction pass (the main job)
Go through every file under `app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/`:
- Remove dead code, unused imports, leftover scaffolding, duplicated helpers.
- Fix inconsistent naming and formatting; match the idioms already used in the
  codebase (Compose patterns, store/DAO style, config resolution style).
- Tighten comments: short, factual, in the neutral tone of a normal feature
  ("mirrors outgoing texts from the backup pipeline", not essays). Rewrite any comment
  that over-explains, sounds defensive, or reads oddly for a built-in aggregation
  screen. UI strings should be plain product language.
- Simplify over-engineered spots (needless abstractions, redundant null dances),
  but do NOT change behavior or remove features.
- Do not rename public/internal identifiers that other packages reference.
- Do not weaken existing behavior: the inbox is a **passive mirror** — it never marks
  anything as read or sends receipts into the source apps by itself; the only
  user-triggered actions are the pre-existing reply / mark-as-read notification
  actions cached for the reply UI. Network access stays limited to the two existing
  sync endpoints.

## Constraints
- Files under the relay package ONLY. No Gradle files, no manifest changes.
- No new dependencies (coil AsyncImage, org.json, java.util.concurrent are available).
- `./gradlew` is NOT available on this machine — verify with careful reading and, where
  useful, a pure-kotlin self-test (`nix shell nixpkgs#kotlin nixpkgs#jdk`); the
  coordinator runs the real Gradle build as the gate.
- One conventional commit on the current branch, e.g.
  `feat(relay): finish inbox details and tidy relay code`.

## Report format (final message)
`DONE` or `BLOCKED`, the commit SHA, files changed, the exact commands you ran with
exit codes, and a short self-review checklist (Task A items 1–4, Task B).
