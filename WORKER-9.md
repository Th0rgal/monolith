# WORKER-9 — Relay inbox: time-window fallback for attachment matching (Kotlin)

You are working in the kvaesitso/Monolith repository (worktree root).
Branch: `feat/relay-attachment-pipeline` (already checked out, latest commit `47cdb649a`).

## Context (neutral)
Relay is the launcher's built-in unified inbox. Attachments arrive in two stages:
a placeholder row is created from the incoming notification, then a sync client
(`RelayMediaClient`) matches each placeholder against items listed by the backup
pipeline's gateway (`/api/media-archive/items`) and downloads the media bytes.

Today, matching (`fun match(...)` in `RelayMediaClient.kt`) requires digit
agreement on the last ≥ 8 phone digits between the row (`conversationKey`, then
`sender`) and the item (`chat_jid` / `sender_jid`). For some channels the
notification-provided conversation key is an opaque handle (encrypted, no digits),
so digit matching can never succeed and those placeholders stay unfilled forever,
even though the archive has exactly one matching media item at the same moment.

## Task
In `RelayMediaClient.kt` (and only there, plus at most a helper in
`RelaySyncCommon.kt` if it fits better):

1. Keep the existing digit-based matching exactly as is (preferred path, unchanged
   behavior and precedence).
2. Add a conservative **time-window fallback** used only when BOTH digit lookups
   (conversationKey and sender) fail to produce a match:
   - Consider only candidate items already in the pool (state `available`, not
     already used, attempts below `MAX_ATTEMPTS` — the pool is pre-filtered).
   - Keep only items within the same `MATCH_WINDOW_MS` of the row timestamp
     (reuse `normalizeToEpochMs` discipline for both sides).
   - If **exactly one** candidate remains, match it. If zero or several, match
     nothing (never guess between ambiguous candidates).
3. Wire the fallback into the existing call site:
   `match(row.conversationKey, row.timestamp, pool) ?: match(row.sender, row.timestamp, pool)
    ?: matchByTime(row.timestamp, pool)`.
4. Update the doc comment on `match` to describe both paths in neutral product
   language (unified inbox attachment matching).

## Constraints
- Files: `RelayMediaClient.kt` (+ optionally `RelaySyncCommon.kt`). Nothing else.
  No Gradle files, no manifest, no schema changes, no behavior change for rows
  that match by digits today.
- No new dependencies. `./gradlew` is NOT available — verify by careful reading
  and, if useful, a pure-kotlin self-test (`nix shell nixpkgs#kotlin nixpkgs#jdk`);
  the coordinator runs the real Gradle build as the gate.
- The inbox stays a passive mirror: no receipts, no acknowledgements, no new
  network endpoints.
- One conventional commit, e.g.
  `feat(relay): time-window fallback for attachment matching`.

## Report format (final message)
`DONE` or `BLOCKED`, the commit SHA, files changed, exact commands with exit
codes, and a short self-review checklist.
