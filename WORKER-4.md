# WORKER.md — Task RELAY-ATT-4 (Kotlin media sync client)

You are a focused Android/Kotlin engineer. Execute this task exactly, then report. **Do not read or modify any file outside your ownership list. Do not push. Do not modify WORKER.md.**

## Mission (outcome)

Relay rows can now represent media placeholders (`kind`, `ephemeral`, `state`, `media_sha256`, `media_path` — schema v2, already on this branch). A companion **media recovery archive** is served by Thomas's authenticated gateway. Build the sync client that fills `state=placeholder` rows with the archived bytes:

1. `RelayMediaClient.kt`: pure + Android glue to (a) list archive items from the gateway, (b) correlate them with local placeholder rows, (c) download bytes into the app's private no-backup dir, (d) update the row to `state=available` (+ sha256 + path).
2. Trigger points: right after a WhatsApp placeholder row is ingested, and when a thread is opened for a contact that has placeholder rows. Fire-and-forget on `Dispatchers.IO`; never block the UI; never post notifications; **never interact with other apps (no intents, no broadcasts to other packages)**.

## Ownership (allowed files)

- CREATE: `app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/RelayMediaClient.kt`
- EDIT (minimal): `RelayStore.kt` (expose an upsert hook: `fun updateMediaState(context, msgId, state, sha256, path)` + a query `placeholderMessages(context, contactId)` / `latestPlaceholderTimestampMs(context)`), `RelayInboxActivity.kt` (one trigger line in the thread-open path), `RelayNotificationIngestor.kt` (one trigger line after `ingestIncomingMessage` when classified as placeholder).
- FORBIDDEN: build files, manifest, other modules, WORKER-3.md.

## Contract with the gateway (fixed)

- Base URL + bearer token: reuse `de.mm20.launcher2.ui.starship.paloma.PalomaConfig.load(context)` — `hindsightUrl` (default `https://memory.thomas.md`) and `hindsightApiKey.ifBlank { orbrouterApiKey }`. Endpoint paths: `GET {base}/api/media-archive/items?since=<unixSeconds>&limit=200`, `GET {base}/api/media-archive/items/{msg_id}/bytes`. Header `Authorization: Bearer <token>`. Read `PalomaMcpClients.kt` first and mirror its HTTP style and error handling (it uses plain HttpURLConnection-style code — follow whatever it uses).
- `items` item shape: `{"msg_id","chat_jid","sender_jid","ts_unix","mime","size","sha256","state","updated_unix"}`; only rows with `state=="available"` are fetchable; `bytes` returns the raw file.

## Correlation rule (pure function, testable)

```kotlin
fun match(chatOrSender: String, tsUnix: Long, items: List<Item>): Item?
```
- Local side: a placeholder row knows `conversation_key` (the WhatsApp notification tag, typically a JID — phone number prefix) and `timestamp` (ms). Compare the **user part** of chat_jid/sender_jid (strip everything from `@`, keep digits) against the digits extracted from `conversation_key` or the row's sender; accept a match if digits match (last 8+) AND `|itemTs*1000 - rowTs| <= 60_000`. Choose the closest item. No match → return null (caller leaves the row as placeholder; do not mark missed permanently — attempts stay in-memory per msg_id, max 3 tries, then give up until process restart).
- Keep it deterministic: inject a `now()` lambda for tests.

## Storage rules

- Download to `context.getNoBackupFilesDir()` as `<sha256>` (no extension needed for our use) via atomic write (tmp name + rename). Verify sha256 after download when the item provides it; mismatch → delete file, do NOT update the row, count as a failed attempt.
- Update the row only after the file is fully written: `state='available'`, `media_sha256`, `media_path`.
- Cap: max 1 in-flight download per msg_id (in-memory set); overall staleness: skip items older than 7 days.

## Constraints

- No new dependencies (stdlib `java.net.HttpURLConnection`, `org.json` from Android platform only). No WorkManager/Services.
- Timeouts: connect 5 s, read 15 s. Single retry policy as above; jitter 250–750 ms before the list call.
- Never log tokens or bytes; log msg_id + sha prefix at most (use `Log.d("RelayMedia", ...)`).

## Verification on this machine (no Android SDK)

- Extract `match()` + the sha verification into pure Kotlin and run a standalone check: `nix-shell -p kotlin --run "kotlinc /tmp/RelaySelfTest.kt -include-runtime -d /tmp/st.jar && java -jar /tmp/st.jar"` with synthetic items (near match, out-of-window, wrong digits, closest-of-two). Paste the output table in your report. Document anything you could not compile-verify (Android glue).

## Acceptance criteria (mechanical)

- `grep -n "HttpURLConnection" app/ui/src/main/java/de/mm20/launcher2/ui/starship/relay/RelayMediaClient.kt` matches; no new dependency lines in any `build.gradle.kts`.
- Trigger lines present in ingest + thread-open paths; UI otherwise untouched (no visual changes in this task).
- Self-test table shows: match, no-match, closest-of-two, sha-mismatch-rejection all correct.
- One conventional commit: `feat(relay): sync media placeholders from recovery archive`.

## Report format

`DONE` / `BLOCKED` / `NOT_FEASIBLE` + files, commands + exit codes, self-test output, assumptions, limitations, commit SHA. Under 60 lines.
