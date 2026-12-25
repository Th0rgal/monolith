import LeanUI
import LeanUI.Runtime
import LeanUI.Json
import LeanUI.Kit
import LeanUI.Kit.Shaper
import RelayDesktop.State
import RelayDesktop.Ui
/-!
# RelayDesktop.Main — Zero-GTK Native `LeanUI.Kit.AppShell` Entry Point for Relay Desktop

Connects the pure `RelayDesktop.State` + `RelayDesktop.Ui` Operational 3-pane messaging shell to
`relay-locald` over POSIX `AF_UNIX` (`relay_locald_request` in `desktop/c/relay_ipc.c`):
- **4 Unified Channels**: WhatsApp (`WA`), Signal (`SG`), Telegram (`TG`), and Mobile SMS (`SMS`).
- **Stealth Reading (Ghost Mode)**: opening/reading threads clears local unread badges without
  leaking remote read receipts; explicit `VU ✓` (`Cmd+U`) or replying acknowledges remotely.
- **Mobile SMS Connected & Standby Reconnect**: sends immediately via Razr 60 Ultra when connected,
  or queues durably in `sms_outbox` (`Queued · Razr`) and auto-transmits + syncs mobile-sent SMS
  (`Sent on Razr`) the instant the mobile connects.
-/
namespace RelayDesktop

open LeanUI
open LeanUI.Kit
open LeanUI.Kit.Theme
open LeanUI.Kit.SidebarTree
open LeanUI.Kit.ContextMenu
open LeanUI.Kit.CommandPalette
open LeanUI.Kit.AppShell
open LeanUI.Kit.Shaper

@[extern "relay_locald_request"]
opaque localdRequestRaw (sockPath : @& String) (reqLine : @& String) (timeoutMs : UInt32) : IO String

/-- Resolve the `relay-locald` Unix domain socket path. -/
def resolveRelaySocketPath : IO String := do
  if let some p ← IO.getEnv "RELAY_SOCKET_PATH" then
    if !p.trimAscii.isEmpty then return p.trimAscii.toString
  if let some dataHome ← IO.getEnv "XDG_DATA_HOME" then
    if !dataHome.trimAscii.isEmpty then
      return s!"{dataHome.trimAscii.toString}/relay/relay.sock"
  let home := (← IO.getEnv "HOME").getD "/tmp"
  return s!"{home}/.local/share/relay/relay.sock"

/-- Detect initial system Dark / Light preference via `RELAY_THEME` or XDG Portal. -/
def detectInitialIsDark : IO Bool := do
  if let some env ← IO.getEnv "RELAY_THEME" then
    let v := env.trimAscii.toString.toLower
    if v == "light" then return false
    if v == "dark" then return true
  try
    let out ← IO.Process.output {
      cmd := "gdbus"
      args := #[
        "call", "--session",
        "--dest", "org.freedesktop.portal.Desktop",
        "--object-path", "/org/freedesktop/portal/desktop",
        "--method", "org.freedesktop.portal.Settings.Read",
        "org.freedesktop.appearance", "color-scheme"
      ]
    }
    if out.exitCode == 0 then
      if (out.stdout.splitOn "uint32 2").length > 1 then
        return false
  catch _ =>
    pure ()
  return true

-- =============================================================================
-- 1. Pure Timestamp Formatter & `LeanUI.Json` Snapshot Decoder
-- =============================================================================

private def pad2 (n : Nat) : String :=
  if n < 10 then s!"0{n}" else toString n

/-- Civil Howard Hinnant UTC/local-approx `HH:MM` or `DD/MM` label from Unix epoch milliseconds. -/
def formatTimestampLabel (tsMs : Nat) (nowMs : Nat := 0) : String :=
  if tsMs == 0 then ""
  else
    let totalSec := tsMs / 1000
    let daySec := totalSec % 86400
    let hh := daySec / 3600
    let mm := (daySec % 3600) / 60
    if nowMs > tsMs && nowMs - tsMs >= 86400 * 1000 * 2 then
      let z : Int := Int.ofNat (totalSec / 86400) + 719468
      let era : Int := (if z >= 0 then z else z - 146096) / 146097
      let doe : Nat := (z - era * 146097).toNat
      let yoe : Nat := (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
      let doy : Nat := doe - (365 * yoe + yoe / 4 - yoe / 100)
      let mp : Nat := (5 * doy + 2) / 153
      let d : Nat := doy - (153 * mp + 2) / 5 + 1
      let m : Nat := if mp < 10 then mp + 3 else mp - 9
      s!"{pad2 d}/{pad2 m}"
    else if nowMs > tsMs && nowMs - tsMs >= 86400 * 1000 then
      "Yest"
    else
      s!"{pad2 hh}:{pad2 mm}"

private def jStr (j : Json) (k : String) (d : String := "") : String :=
  (j.getObjValAs? String k).toOption.getD d

private def jNat (j : Json) (k : String) (d : Nat := 0) : Nat :=
  (j.getObjValAs? Nat k).toOption.getD d

private def jBool (j : Json) (k : String) (d : Bool := false) : Bool :=
  (j.getObjValAs? Bool k).toOption.getD d

private def jArr (j : Json) (k : String) : Array Json :=
  (j.getObjValAs? (Array Json) k).toOption.getD #[]

private def parseReactionChip (j : Json) : Option ReactionChip :=
  let emoji := jStr j "emoji"
  if emoji.isEmpty then none
  else some {
    emoji := emoji
    count := max 1 (jNat j "count" 1)
    mine := jBool j "mine" false
  }

private def parseBridgeInfo (j : Json) : BridgeInfo :=
  let ch := Channel.fromCode (jStr j "id" (jStr j "channel" "WA"))
  let conn := jBool j "connected" false
  let st := jStr j "status" (if conn then "connected" else "standby")
  let det := jStr j "detail" (jStr j "label" ch.label)
  { channel := ch, connected := conn, status := st, detail := det }

private def parseContactSummary (nowMs : Nat) (j : Json) : Option ContactSummary :=
  let cid := jNat j "id" 0
  if cid == 0 then none
  else
    let chArr := (jArr j "channels").toList.map fun cj =>
      Channel.fromCode ((cj.getStr?).toOption.getD "WA")
    let lastCh := Channel.fromCode (jStr j "last_channel" "WA")
    let channels := if chArr.isEmpty then [lastCh] else chArr
    let ids := jArr j "identities"
    let phone := Id.run do
      for idObj in ids do
        let p := jStr idObj "phone_or_handle"
        if !p.isEmpty then return p
      return ""
    let tsMs := jNat j "last_timestamp_ms" 0
    some {
      id := cid
      displayName := jStr j "display_name" s!"Contact #{cid}"
      isGroup := jBool j "is_group" false
      avatarPath := jStr j "avatar_path" ""
      channels := channels
      phoneOrHandle := phone
      isPinned := jBool j "is_pinned" false
      isArchived := jBool j "is_archived" false
      isAlert := jBool j "is_alert" false
      unreadLocal := jNat j "unread_local" 0
      hasUnackedRemote := jBool j "has_unacked_remote" false
      queuedCount := jNat j "queued_count" 0
      lastTimeLabel := formatTimestampLabel tsMs nowMs
      lastTimestampMs := tsMs
      lastChannel := lastCh
      lastIncoming := match jStr j "last_incoming_channel" with
        | "" => none
        | code => some (Channel.fromCode code)
      lastSender := jStr j "last_sender" ""
      lastBody := jStr j "last_body" ""
      lastOutgoing := jBool j "last_outgoing" false
    }

private def parseChatMessage (nowMs : Nat) (j : Json) : Option ChatMessage :=
  let mid := jNat j "id" 0
  if mid == 0 then none
  else
    let tsMs := jNat j "timestamp_ms" 0
    let chips := (jArr j "reactions").toList.filterMap parseReactionChip
    some {
      id := mid
      contactId := jNat j "contact_id" 0
      channel := Channel.fromCode (jStr j "channel" "WA")
      sender := jStr j "sender" ""
      body := jStr j "body" ""
      timeLabel := formatTimestampLabel tsMs nowMs
      timestampMs := tsMs
      isOutgoing := jBool j "is_outgoing" false
      isReadLocally := jBool j "is_read_locally" true
      isReadReceiptSent := jBool j "is_read_receipt_sent" true
      delivery := DeliveryState.fromString (jStr j "delivery_status" "sent")
      replyToSender := jStr j "reply_to_sender" ""
      replyToText := jStr j "reply_to_text" ""
      edited := jNat j "edited_at_ms" 0 > 0
      mediaPath := jStr j "media_path" ""
      mediaW := jNat j "media_w" 0
      mediaH := jNat j "media_h" 0
      reactions := chips
    }

/-- Consume each confirmed row once. A repeated body already in the thread is not an ack. -/
private def reconcileSends (sends : List LocalSend) (msgs : List ChatMessage) : List LocalSend := Id.run do
  let mut remaining := msgs
  let mut kept := []
  for item in sends do
    let m := item.message
    let matched := remaining.find? fun row =>
      row.isOutgoing && row.contactId == m.contactId && row.channel == m.channel &&
      (if item.rowId != 0 then row.id == item.rowId
       else m.delivery == .unconfirmed && row.id > item.afterId && row.body == m.body)
    match matched with
    | some row => remaining := remaining.filter (·.id != row.id)
    | none => kept := item :: kept
  return kept.reverse

/-- Apply a JSON response line from `relay-locald` onto `RelayState`, preserving UI focus,
    composer text, theme, and multi-selection where valid. -/
def applySnapshotJson (st : RelayState) (raw : String) (nowMs : Nat := 0) : RelayState × Bool :=
  if raw.trimAscii.isEmpty then (st, false)
  else
    match Json.parse raw with
    | .error _ => (st, false)
    | .ok j =>
      if !jBool j "ok" true || !(j.getObjVal? "contacts").isOk then
        let errTxt := jStr j "error" "daemon RPC failed"
        ({ st with syncing := false, statusBanner := errTxt }, false)
      else
        let contacts := (jArr j "contacts").toList.filterMap (parseContactSummary nowMs)
        let activeCid := jNat j "active_contact_id" st.activeContactId
        let msgs := (jArr j "messages").toList.filterMap (parseChatMessage nowMs)
        let bridgesJson := jArr j "bridges"
        let bridges :=
          if bridgesJson.isEmpty then st.bridges
          else bridgesJson.toList.map parseBridgeInfo
        let smsConnected :=
          (bridges.find? (·.channel == .sms)).map (·.connected) |>.getD st.mobileSmsConnected
        let pendingSms := jNat j "pending_sms_count" 0
        let activeChanged := activeCid != st.activeContactId
        let keepManual := !activeChanged && st.manualChannel
        let keepDraft := !activeChanged && ((st.draftFiles.any (·.contactId == activeCid)) || !st.composer.text.isEmpty || !st.composer.imePreeditText.isEmpty || st.replyDraft.isSome)
        let nextChan :=
          match contacts.find? (·.id == activeCid) with
          | some c =>
            if (keepManual || keepDraft) && c.channels.contains st.composerChannel then st.composerChannel
            else
              -- Older daemons only expose incoming direction in the visible thread.
              let incoming := msgs.reverse.find? (fun m => m.contactId == activeCid && !m.isOutgoing)
              let ch := (incoming.map (·.channel)).getD c.replyChannel
              if c.channels.contains ch then ch else c.replyChannel
          | none => st.composerChannel
        let nextSel :=
          if st.selection.selected.length > 1 then st.selection
          else if activeCid > 0 then st.selection.plainClick (toString activeCid)
          else st.selection
        ({ (st.switchDraft activeCid) with
           contacts := contacts
           activeContactId := activeCid
           messages := msgs
           bridges := bridges
           mobileSmsConnected := smsConnected
           pendingSmsCount := pendingSms
           composerChannel := nextChan
           manualChannel := keepManual
           localSends := reconcileSends st.localSends msgs
           selection := nextSel
           syncing := false
           statusBanner := jStr j "last_error" "" }, true)

-- =============================================================================
-- 2. JSON-RPC Request Builders & `relay-locald` Auto-Launcher
-- =============================================================================

private def jNum (n : Nat) : Json := .num { mantissa := Int.ofNat n }

def mkRpcPing : Json := Json.mkObj [("op", .str "ping")]

def mkRpcSnapshot (activeCid : Nat := 0) : Json :=
  Json.mkObj [("op", .str "snapshot"), ("active_contact_id", jNum activeCid)]

def mkRpcSync (activeCid : Nat := 0) (lookback24h : Bool := false) : Json :=
  Json.mkObj [
    ("op", .str "sync"),
    ("active_contact_id", jNum activeCid),
    ("lookback_24h", .bool lookback24h)
  ]

def mkRpcSelectContact (cid : Nat) : Json :=
  Json.mkObj [
    ("op", .str "select_contact"),
    ("contact_id", jNum cid),
    ("mark_read_locally", .bool true)
  ]

def mkRpcMarkReadLocally (cids : List Nat) : Json :=
  Json.mkObj [
    ("op", .str "mark_read_locally"),
    ("contact_ids", .arr (cids.map jNum).toArray)
  ]

def mkRpcSendReadReceipt (cid : Nat) : Json :=
  Json.mkObj [("op", .str "send_read_receipt"), ("contact_id", jNum cid)]

def mkRpcSetPinned (cids : List Nat) (pinned : Bool) : Json :=
  Json.mkObj [
    ("op", .str "set_pinned"),
    ("contact_ids", .arr (cids.map jNum).toArray),
    ("pinned", .bool pinned)
  ]

def mkRpcSetArchived (cids : List Nat) (archived : Bool) : Json :=
  Json.mkObj [
    ("op", .str "set_archived"),
    ("contact_ids", .arr (cids.map jNum).toArray),
    ("archived", .bool archived)
  ]

def mkRpcMergeContacts (primaryId secondaryId : Nat) : Json :=
  Json.mkObj [
    ("op", .str "merge_contacts"),
    ("primary_id", jNum primaryId),
    ("secondary_id", jNum secondaryId)
  ]

def mkRpcSendMessage (cid : Nat) (ch : Channel) (text : String)
    (replySender : String := "") (replyText : String := "") (toTarget : String := "")
    (replyMsgId : Nat := 0) : Json :=
  Json.mkObj [
    ("op", .str "send"),
    ("contact_id", jNum cid),
    ("channel", .str ch.code),
    ("to_target", .str toTarget),
    ("text", .str text),
    ("reply_to_sender", .str replySender),
    ("reply_to_text", .str replyText),
    ("reply_to_message_id", jNum replyMsgId)
  ]

def mkRpcReact (msgId : Nat) (emoji : String) (remove : Bool := false) : Json :=
  Json.mkObj [
    ("op", .str "react"),
    ("message_id", jNum msgId),
    ("emoji", .str emoji),
    ("remove", .bool remove)
  ]

def mkRpcSendMedia (cid : Nat) (ch : Channel) (filePath caption : String) : Json :=
  Json.mkObj [
    ("op", .str "send_media"),
    ("contact_id", jNum cid),
    ("channel", .str ch.code),
    ("file_path", .str filePath),
    ("caption", .str caption)
  ]

/-- Load a 4-byte LE `(w: u16, h: u16)` + premultiplied RGBA8 cache file written by `relay-locald`. -/
def loadRgbaFile (path : String) : IO (Option RasterImage) := do
  if path.isEmpty then return none
  try
    let bytes ← IO.FS.readBinFile (System.FilePath.mk path)
    if bytes.size < 8 then return none
    let w : Nat := bytes[0]!.toNat + bytes[1]!.toNat * 256
    let h : Nat := bytes[2]!.toNat + bytes[3]!.toNat * 256
    let needed := w * h * 4
    if w == 0 || h == 0 || bytes.size < 4 + needed then return none
    return some { width := w, height := h, rgba := bytes.extract 4 (4 + needed), generation := 1 }
  catch _ =>
    return none

def callLocald (sockPath : String) (req : Json) (timeoutMs : UInt32 := 8000) : IO String := do
  let line := Json.compress req ++ "\n"
  localdRequestRaw sockPath line timeoutMs

/-- Ensure `relay-locald` is listening on `sockPath`; auto-spawn if needed. -/
def ensureLocaldRunning (sockPath : String) : IO Bool := do
  let ping0 ← callLocald sockPath mkRpcPing 600
  if (ping0.splitOn "relay-locald").length > 1 then
    return true
  let daemonBin ← do
    if let some b ← IO.getEnv "RELAY_LOCALD_BIN" then
      if !b.trimAscii.isEmpty then pure b.trimAscii.toString
      else pure "relay-locald"
    else
      let appPath ← IO.appPath
      let sibling := match appPath.parent with
        | some dir => dir / "relay-locald"
        | none => System.FilePath.mk "relay-locald"
      if ← sibling.pathExists then pure sibling.toString else pure "relay-locald"
  try
    let _ ← IO.Process.spawn {
      cmd := daemonBin
      args := #["--socket", sockPath]
      stdin := .null
      stdout := .null
      stderr := .null
    }
    for _ in [:25] do
      IO.sleep 120
      let p ← callLocald sockPath mkRpcPing 500
      if (p.splitOn "relay-locald").length > 1 then
        return true
  catch _ =>
    pure ()
  return false

-- =============================================================================
-- 3. Interactive Window Wrapper State & Pure Event Reducer
-- =============================================================================

/-- Single-slot GPU texture atlas (`tex = 0`) packing all loaded avatars and inline media thumbnails.
    `LeanUI/VulkanPipeline.lean` samples `images[0]` with per-prim `src : Rect` UV coordinates; any
    other texture slot renders a solid `#C8D2E6` placeholder. Packing into one shelf-allocated atlas
    guarantees every profile picture, group photo, and inline image renders natively on Vulkan GPU. -/
structure ImageAtlas where
  width : Nat := 1024
  height : Nat := 256
  rgba : ByteArray := ByteArray.mk (Array.replicate (1024 * 256 * 4) 0)
  cursorX : Nat := 1
  cursorY : Nat := 1
  rowH : Nat := 0
  generation : Nat := 0
  entries : List (String × Rect) := []
  deriving Inhabited

def ImageAtlas.lookup (a : ImageAtlas) (path : String) : Option Rect :=
  if path.isEmpty then none
  else (a.entries.find? (fun e => e.1 == path)).map (·.2)

def ImageAtlas.insert (a : ImageAtlas) (path : String) (img : RasterImage) : ImageAtlas :=
  if path.isEmpty || img.width == 0 || img.height == 0 || img.width + 2 > a.width then a
  else if (a.lookup path).isSome then a
  else Id.run do
    let mut cx := a.cursorX
    let mut cy := a.cursorY
    let mut rh := a.rowH
    if cx + img.width + 1 > a.width then
      cx := 1
      cy := cy + rh + 1
      rh := 0
    let mut ah := a.height
    let mut buf := a.rgba
    if cy + img.height + 1 > ah then
      let newH := max (ah * 2) (cy + img.height + 16)
      let extra := (newH - ah) * a.width * 4
      buf := buf ++ ByteArray.mk (Array.replicate extra 0)
      ah := newH
    let rowBytes := img.width * 4
    for y in [:img.height] do
      let srcOff := y * rowBytes
      let dstOff := ((cy + y) * a.width + cx) * 4
      buf := img.rgba.copySlice srcOff buf dstOff rowBytes false
    let rect : Rect := ⟨(cx : Int), (cy : Int), (img.width : Int), (img.height : Int)⟩
    return {
      width := a.width
      height := ah
      rgba := buf
      cursorX := cx + img.width + 1
      cursorY := cy
      rowH := max rh img.height
      generation := a.generation + 1
      entries := (path, rect) :: a.entries
    }

def ImageAtlas.toImageStore (a : ImageAtlas) : ImageStore :=
  if a.generation == 0 then #[]
  else #[{ width := a.width, height := a.height, rgba := a.rgba, generation := a.generation }]

structure WindowApp where
  ui : RelayState
  mods : UInt32 := 0
  eventNowMs : Nat := 0
  lastDivClickMs : Nat := 0
  draftScroll : ScrollPhysics := {}
  lastSyncPollMs : Nat := 0
  initialSnapshot : Option (Task (Except IO.Error String)) := none
  pendingRpcs : List Json := []
  sending : Option (Nat × Task (Except IO.Error String)) := none
  pendingOpenUrl : Option String := none
  pendingOpenMedia : Option String := none
  pendingSaveMedia : Option String := none
  pendingAttachPick : Nat := 0
  pasteRequested : Bool := false
  picking : Option (Nat × Task (Except IO.Error String)) := none
  mediaQueue : List (DraftFile × Channel × String) := []
  upload : Option (Task (Except IO.Error String)) := none
  atlas : ImageAtlas := {}
  /-- Last logical pointer position, used to anchor the `•••` thread menu & route scroll events. -/
  pointerX : Int := 0
  pointerY : Int := 0
  deriving Inhabited

/-- Incrementally pack any newly-synced avatar or media `.rgba` files into the single GPU atlas. -/
private def syncImageCache (w : WindowApp) : IO (WindowApp × Bool) := do
  let mut paths : List String := []
  for file in w.ui.draftFiles do
    if !file.preview.isEmpty && (w.atlas.lookup file.preview).isNone then
      paths := file.preview :: paths
  for c in w.ui.contacts do
    if !c.avatarPath.isEmpty && (w.atlas.lookup c.avatarPath).isNone then
      paths := c.avatarPath :: paths
  for m in w.ui.messages do
    if m.mediaPath.endsWith ".rgba" && (w.atlas.lookup m.mediaPath).isNone then
      paths := m.mediaPath :: paths
  if paths.isEmpty then return (w, false)
  let mut atlas := w.atlas
  let mut loadedAny := false
  for p in paths.reverse do
    if (atlas.lookup p).isNone then
      if let some img ← loadRgbaFile p then
        atlas := atlas.insert p img
        loadedAny := true
  return ({ w with atlas := atlas }, loadedAny)

private def enqueueRpc (w : WindowApp) (req : Json) : WindowApp :=
  { w with pendingRpcs := w.pendingRpcs ++ [req] }

private def selectedContactNats (st : RelayState) : List Nat :=
  let parsed := st.selection.selected.filterMap String.toNat?
  if parsed.isEmpty && st.activeContactId > 0 then [st.activeContactId] else parsed

private def applyPaletteChoice (w : WindowApp) (it : PaletteItem) : WindowApp :=
  let st := { w.ui with kitPalette := w.ui.kitPalette.close }
  if it.id == "cmd:sync" then
    enqueueRpc { w with ui := { st with syncing := true } } (mkRpcSync st.activeContactId true)
  else if it.id == "cmd:vu" then
    let st' := reduce st (.sendReadReceipt st.activeContactId)
    enqueueRpc { w with ui := st' } (mkRpcSendReadReceipt st.activeContactId)
  else if it.id == "cmd:bridges" then
    { w with ui := reduce st .toggleBridgeSheet }
  else if it.id == "cmd:theme" then
    { w with ui := reduce st .toggleTheme }
  else if it.id == "ch:sms" then
    { w with ui := reduce st (.selectChannelFilter (.only .sms)) }
  else if it.id.startsWith "contact:" then
    match ((it.id.drop 8).toString.toNat?) with
    | some cid =>
      let st' := reduce (reduce st (.selectFilter .all)) (.selectContact cid)
      enqueueRpc { w with ui := st' } (mkRpcSelectContact cid)
    | none => { w with ui := st }
  else
    { w with ui := st }

private def applyContextMenuChoice (w : WindowApp) (it : MenuItem) : WindowApp :=
  let st := { w.ui with kitContextMenu := none }
  let cid := st.activeContactId
  if it.id == "ctx:vu" then
    enqueueRpc { w with ui := reduce st (.sendReadReceipt cid) } (mkRpcSendReadReceipt cid)
  else if it.id == "ctx:stealth" then
    enqueueRpc { w with ui := reduce st (.selectContact cid) } (mkRpcMarkReadLocally (selectedContactNats st))
  else if it.id == "chan:wa" then
    { w with ui := reduce st (.setComposerChannel .whatsapp) }
  else if it.id == "chan:sg" then
    { w with ui := reduce st (.setComposerChannel .signal) }
  else if it.id == "chan:tg" then
    { w with ui := reduce st (.setComposerChannel .telegram) }
  else if it.id == "chan:sms" then
    { w with ui := reduce st (.setComposerChannel .sms) }
  else if it.id == "react:heart" || it.id == "react:up" || it.id == "react:fire" then
    let emoji := if it.id == "react:heart" then "❤️" else if it.id == "react:up" then "👍" else "🔥"
    match (st.messages.filter (·.contactId == cid)).getLast? with
    | some m => enqueueRpc { w with ui := st } (mkRpcReact m.id emoji false)
    | none => { w with ui := st }
  else if it.id == "ctx:pin" then
    let curPinned := (activeContact? st).map (·.isPinned) |>.getD false
    enqueueRpc { w with ui := reduce st (.togglePin cid) } (mkRpcSetPinned [cid] (!curPinned))
  else if it.id == "ctx:merge" then
    match selectedContactNats st with
    | p :: s :: _ => enqueueRpc { w with ui := st } (mkRpcMergeContacts p s)
    | _ => { w with ui := st }
  else if it.id == "ctx:sync" then
    enqueueRpc { w with ui := { st with syncing := true } } (mkRpcSync cid true)
  else if it.id == "ctx:theme" then
    { w with ui := reduce st .toggleTheme }
  else if it.id == "ctx:archive" then
    enqueueRpc { w with ui := reduce st (.toggleArchive cid) } (mkRpcSetArchived (selectedContactNats st) true)
  else if it.id.startsWith "media:open:" then
    { w with ui := st, pendingOpenMedia := some ((it.id.drop 11).toString) }
  else if it.id.startsWith "media:save:" then
    { w with ui := st, pendingSaveMedia := some ((it.id.drop 11).toString) }
  else
    { w with ui := st }

private def triggerComposerSend (w : WindowApp) : WindowApp :=
  let st := w.ui
  let body := st.composer.text.trimAscii.toString
  let files := st.draftFiles.filter (·.contactId == st.activeContactId)
  if st.activeContactId == 0 || !st.composer.imePreeditText.isEmpty ||
      w.pendingAttachPick != 0 || w.picking.any (·.1 == st.activeContactId) then w
  else if !files.isEmpty then
    if st.uploading != 0 then w
    else if st.composerChannel == .sms then
      { w with ui := { st with fileError := some (st.activeContactId, "Choose Telegram, Signal or WhatsApp") } }
    else
      let queue := files.zipIdx.map fun (file, i) => (file, st.composerChannel, if i == 0 then body else "")
      { w with mediaQueue := queue, ui := { st with uploading := st.activeContactId, fileError := none } }
  else if body.isEmpty then w
  else
    let m : ChatMessage := {
      id := st.nextLocalMsgId, contactId := st.activeContactId, channel := st.composerChannel
      body, sender := "Thomas", isOutgoing := true, delivery := .pending
      replyToSender := st.replyDraft.map (·.sender) |>.getD ""
      replyToText := st.replyDraft.map (·.snippet) |>.getD "" }
    let lastId := st.messages.foldl (fun n msg => max n msg.id) 0
    let item : LocalSend := { message := m, reply := st.replyDraft, afterId := lastId }
    { w with ui := { st with
      localSends := st.localSends ++ [item]
      threadScrollPx := 0
      threadScroll := {}
      composer := clearedComposer st.composer
      nextLocalMsgId := m.id + 1
      replyDraft := none
      manualChannel := false } }

private def finishSend (st : RelayState) (id : Nat) (raw : String) : RelayState :=
  let response := (Json.parse raw).toOption
  let rowId := response.map (fun j => if jBool j "ok" false then jNat j "message_row_id" else 0) |>.getD 0
  let failed := response.any (fun j => !jBool j "ok" true)
  let sends := st.localSends.map fun item =>
    if item.message.id != id then item else
    { item with rowId, message := { item.message with delivery := if failed then .failed else .unconfirmed } }
  let next := { st with localSends := sends }
  -- A delayed response must not reopen an old conversation or replace its draft.
  if response.any (fun j => jNat j "active_contact_id" == st.activeContactId) then
    (applySnapshotJson next raw).1
  else next

private def restoreSend (st : RelayState) : RelayState :=
  if !st.composer.text.isEmpty || !st.composer.imePreeditText.isEmpty || st.replyDraft.isSome then st
  else match st.localSends.find? (fun item => item.message.contactId == st.activeContactId &&
      (item.message.delivery == .failed || item.message.delivery == .unconfirmed)) with
    | none => st
    | some item =>
      { st with
        composer := st.composer.insertText item.message.body
        composerFocused := true
        replyDraft := item.reply
        composerChannel := item.message.channel
        manualChannel := true
        localSends := st.localSends.filter (·.message.id != item.message.id) }

private def stepHitActivate (w : WindowApp) (hid : Nat) : WindowApp :=
  let st := w.ui
  let shift := (w.mods &&& 1) != 0
  let cmd := (w.mods &&& 2) != 0 || (w.mods &&& 8) != 0
  if hid == topbarToggleHitId then
    { w with ui := reduce st .toggleSidebar }
  else if hid == Ui.widSidebarFilterAll then
    { w with ui := reduce st (.selectFilter .all) }
  else if hid == Ui.widSidebarFilterUnread then
    { w with ui := reduce st (.selectFilter .unread) }
  else if hid == Ui.widSidebarFilterFavs then
    { w with ui := reduce st (.selectFilter .favorites) }
  else if hid == Ui.widSidebarFilterAlerts then
    { w with ui := reduce st (.selectFilter .alerts) }
  else if hid == Ui.widSidebarFilterArchived then
    { w with ui := reduce st (.selectFilter .archived) }
  else if hid == Ui.widSidebarChanAny then
    { w with ui := reduce st (.selectChannelFilter .any) }
  else if hid == Ui.widSidebarChanWa then
    { w with ui := reduce st (.selectChannelFilter
        (if st.channelFilter == .only .whatsapp then .any else .only .whatsapp)) }
  else if hid == Ui.widSidebarChanSg then
    { w with ui := reduce st (.selectChannelFilter
        (if st.channelFilter == .only .signal then .any else .only .signal)) }
  else if hid == Ui.widSidebarChanTg then
    { w with ui := reduce st (.selectChannelFilter
        (if st.channelFilter == .only .telegram then .any else .only .telegram)) }
  else if hid == Ui.widSidebarChanSms then
    { w with ui := reduce st (.selectChannelFilter
        (if st.channelFilter == .only .sms then .any else .only .sms)) }
  else if hid == Ui.widSidebarBridges || hid == Ui.widSidebarFooter then
    { w with ui := reduce st .toggleBridgeSheet }
  else if hid == Ui.widSidebarSyncNow || hid == Ui.widSyncNow || hid == topbarNewHitId then
    enqueueRpc { w with ui := { st with syncing := true } } (mkRpcSync st.activeContactId true)
  else if hid == Ui.widOpenPalette || hid == topbarSearchHitId then
    { w with ui := reduce st .openPalette }
  else if hid == Ui.widSendVu then
    enqueueRpc { w with ui := reduce st (.sendReadReceipt st.activeContactId) }
      (mkRpcSendReadReceipt st.activeContactId)
  else if hid == Ui.widTogglePin then
    let curPinned := (activeContact? st).map (·.isPinned) |>.getD false
    enqueueRpc { w with ui := reduce st (.togglePin st.activeContactId) }
      (mkRpcSetPinned [st.activeContactId] (!curPinned))
  else if hid == Ui.widThemeToggle then
    { w with ui := reduce st .toggleTheme }
  else if hid == Ui.widThreadMenu then
    let cm := { (Ui.buildThreadContextMenu st w.pointerX w.pointerY) with subOpen := none }
    { w with ui := { st with kitContextMenu := some cm } }
  else if hid == Ui.widBatchRead then
    let cids := selectedContactNats st
    let st' := cids.foldl (fun acc cid => reduce acc (.selectContact cid)) st
    enqueueRpc { w with ui := st' } (mkRpcMarkReadLocally cids)
  else if hid == Ui.widBatchPin then
    let cids := selectedContactNats st
    enqueueRpc w (mkRpcSetPinned cids true)
  else if hid == Ui.widBatchMerge then
    match selectedContactNats st with
    | p :: s :: _ => enqueueRpc w (mkRpcMergeContacts p s)
    | _ => w
  else if hid == Ui.widBatchArchive then
    let cids := selectedContactNats st
    enqueueRpc w (mkRpcSetArchived cids true)
  else if hid == Ui.widCycleChannel then
    { w with ui := reduce st .cycleComposerChannel }
  else if hid == Ui.widSetChanWa then
    { w with ui := reduce st (.setComposerChannel .whatsapp) }
  else if hid == Ui.widSetChanSg then
    { w with ui := reduce st (.setComposerChannel .signal) }
  else if hid == Ui.widSetChanTg then
    { w with ui := reduce st (.setComposerChannel .telegram) }
  else if hid == Ui.widSetChanSms then
    { w with ui := reduce st (.setComposerChannel .sms) }
  else if hid == Ui.widComposerInput then
    { w with ui := { st with composerFocused := true } }
  else if hid == Ui.widRestoreSend then
    { w with ui := restoreSend st }
  else if hid == Ui.widSendBtn then
    triggerComposerSend w
  else if hid == Ui.widCancelReply then
    { w with ui := reduce st .cancelReply }
  else if hid == Ui.widAttachFile then
    if w.picking.isSome || st.uploading == st.activeContactId then w
    else { w with pendingAttachPick := st.activeContactId }
  else if hid >= Ui.widRemoveFile && hid < Ui.widRemoveFile + 3 then
    let files := st.draftFiles.filter (·.contactId == st.activeContactId)
    match files[hid - Ui.widRemoveFile]? with
    | some file =>
      if st.uploading == st.activeContactId then w
      else { w with ui := { st with draftFiles := st.draftFiles.erase file, fileError := none } }
    | none => w
  else if hid >= Ui.widMsgLinkBase then
    match (Ui.threadMessages st).find? (·.id == Ui.linkMessage hid) with
    | some m => { w with pendingOpenUrl := Ui.linkForHit? m hid }
    | none => w
  else if hid >= Ui.widMsgMediaBase then
    let mid := hid - Ui.widMsgMediaBase
    match st.messages.find? (·.id == mid) with
    | some m => if !m.mediaPath.isEmpty then { w with pendingOpenMedia := some m.mediaPath } else w
    | none => w
  else if hid >= Ui.widMsgHeartBase then
    let mid := hid - Ui.widMsgHeartBase
    enqueueRpc w (mkRpcReact mid "❤️" false)
  else if hid >= Ui.widMsgReplyBase then
    let mid := hid - Ui.widMsgReplyBase
    match st.messages.find? (·.id == mid) with
    | some m => { w with ui := reduce st (.startReply m.id m.sender m.body) }
    | none => w
  else if hid >= Ui.widMsgRowBase then
    -- Hover-only bubble row: no click action, it exists so Reply / Heart can appear on hover.
    w
  else if hid > Ui.widRosterBase then
    let cid := hid - Ui.widRosterBase
    if !(visibleContacts st).any (·.id == cid) then w
    else
      let st' := reduce st (.selectRosterRow (toString cid) shift cmd)
      if shift || cmd then { w with ui := st' }
      else enqueueRpc { w with ui := st' } (mkRpcSelectContact cid)
  else
    w

private def searchFocusChange (before after : WindowApp) (_ : Event) : Option Nat :=
  if before.ui.kitPalette.isOpen == after.ui.kitPalette.isOpen then none
  else if after.ui.kitPalette.isOpen then some Ui.widSearchInput
  else some Ui.widComposerInput

private def scrollDraft (w : WindowApp) (sp : ScrollPhysics) (previous : SubPx) : WindowApp :=
  { w with draftScroll := sp, ui := { w.ui with
      composer := { w.ui.composer with wheelTop := some sp.offsetSub }
      composerScrollbar := w.ui.composerScrollbar.onScrollDelta (Int.ofNat sp.offsetSub - previous) w.eventNowMs } }

private def updateComposerDrag (buf : LeanUI.Widgets.ComposerBuffer) (region : Runtime.ScrollRegion)
    (x y : Int) : LeanUI.Widgets.ComposerBuffer :=
  buf.dragTo (editorRows region.textLines buf.displayText.length)
    (x - region.bounds.x - pxToSub 2) (y - region.bounds.y + region.offsetY) (some region.bounds.h.toNat)

private def stepWindowEvent (rt : Runtime.RuntimeState WindowApp)
    (w : WindowApp) (ev : Event) : WindowApp × Damage :=
  let sc := max 1 rt.wayland.scale120
  let logW : Int := Int.ofNat (max 320 ((rt.vulkan.width * 120) / sc))
  let logH : Int := Int.ofNat (max 240 ((rt.vulkan.height * 120) / sc))
  let full := some rt.viewportDeviceRect
  let theme := resolveTheme .operational (if w.ui.isDark then .dark else .light) (frosted := true)
  let composerRegion := rt.scrollRegions.find? (·.id == LeanUI.Widgets.composerViewportId)
  let withComposer (next : LeanUI.Widgets.ComposerBuffer) (hide : Bool) (app : WindowApp := w) :=
    ({ app with ui := { reduce app.ui (.setComposer next) with composerHideCaret := hide } },
      if next == app.ui.composer && hide == app.ui.composerHideCaret then none else full)
  match ev with
  | .time ms =>
    ({ w with eventNowMs := ms.toNat }, none)
  | .modifiers m =>
    ({ w with mods := m }, none)
  | .pointerLeave =>
    let sb := w.ui.composerScrollbar.onPointerLeave
    let rSb := w.ui.rosterScrollbar.onPointerLeave
    let tSb := w.ui.threadScrollbar.onPointerLeave
    if w.ui.hoveredHitId.isSome || sb != w.ui.composerScrollbar ||
       rSb != w.ui.rosterScrollbar || tSb != w.ui.threadScrollbar then
      ({ w with ui := { w.ui with hoveredHitId := none, composerScrollbar := sb, rosterScrollbar := rSb, threadScrollbar := tSb } }, full)
    else (w, none)
  | .windowFocus false =>
    let sb := w.ui.composerScrollbar.onWindowBlur
    let rSb := w.ui.rosterScrollbar.onWindowBlur
    let tSb := w.ui.threadScrollbar.onWindowBlur
    let rSp := w.ui.rosterScroll.onScrollStop false w.eventNowMs
    let tSp := w.ui.threadScroll.onScrollStop false w.eventNowMs
    ({ w with draftScroll := {}, ui := { w.ui with composerScrollbar := sb, rosterScrollbar := rSb, threadScrollbar := tSb, rosterScroll := rSp, threadScroll := tSp } },
     if sb != w.ui.composerScrollbar || rSb != w.ui.rosterScrollbar || tSb != w.ui.threadScrollbar then full else none)
  | .pointerMove px py =>
    let lx : Int := px / subPerPx
    let ly : Int := py / subPerPx
    let sb := match composerRegion with
      | some r =>
        if r.bounds.contains px py then
          w.ui.composerScrollbar.onPointerMove (r.bounds.w / subPerPx) (lx - r.bounds.x / subPerPx)
        else w.ui.composerScrollbar.onPointerLeave
      | none => w.ui.composerScrollbar.onPointerLeave
    let rosterRegion := rt.scrollRegions.find? (·.id == Ui.widRosterScroll)
    let threadRegion := rt.scrollRegions.find? (·.id == Ui.widThreadScroll)
    let rosterDrag := rt.activeScrollbarDrag.any (·.regionId == Ui.widRosterScroll)
    let threadDrag := rt.activeScrollbarDrag.any (·.regionId == Ui.widThreadScroll)
    let rSb := match rosterRegion with
      | some r => w.ui.rosterScrollbar.onPointerMoveInBounds r.bounds px py rosterDrag
      | none => w.ui.rosterScrollbar.onPointerLeave
    let tSb := match threadRegion with
      | some r => w.ui.threadScrollbar.onPointerMoveInBounds r.bounds px py threadDrag
      | none => w.ui.threadScrollbar.onPointerLeave
    let sbChanged := sb != w.ui.composerScrollbar || rSb != w.ui.rosterScrollbar || tSb != w.ui.threadScrollbar
    let w := { w with
      pointerX := lx
      pointerY := ly
      ui := { w.ui with composerScrollbar := sb, rosterScrollbar := rSb, threadScrollbar := tSb } }
    if let some r := composerRegion.filter (fun _ => rt.pressedEntity == some Ui.widComposerInput) then
      withComposer (updateComposerDrag w.ui.composer r px py) false w
    else if let some cm := w.ui.kitContextMenu then
      let cm' := LeanUI.Kit.ContextMenu.onPointerMove cm logW logH lx ly
      ({ w with ui := { w.ui with kitContextMenu := some cm' } },
       if sbChanged || cm' != cm then full else none)
    else
      let (lay', dragged) := w.ui.shellLayout.onDividerDrag lx
      -- Innermost region wins (nested Reply / Heart / Link buttons must beat their bubble row).
      let hovered := LeanUI.hitTest rt.hitRegions px py
      let changed := dragged || hovered != w.ui.hoveredHitId
      ({ w with ui := { w.ui with shellLayout := lay', hoveredHitId := hovered } },
       if changed || sbChanged then full else none)
  | .pointerButton px py btn down =>
    let lx : Int := px / subPerPx
    let ly : Int := py / subPerPx
    let w := { w with pointerX := lx, pointerY := ly, draftScroll := {} }
    if let some cm := w.ui.kitContextMenu then
      if down then
        let (nextCm, chosen?) := LeanUI.Kit.ContextMenu.onPointerClick cm logW logH lx ly
        let w1 := { w with ui := { w.ui with kitContextMenu := nextCm } }
        match chosen? with
        | some it => (applyContextMenuChoice w1 it, full)
        | none => (w1, full)
      else (w, none)
    else if btn == 0x111 && down then -- Right-click opens adaptive ContextMenu (media menu on images)
      let hovered := LeanUI.hitTest rt.hitRegions px py
      match hovered with
      | some hid =>
        if hid >= Ui.widMsgMediaBase && hid < Ui.widMsgLinkBase then
          let mid := hid - Ui.widMsgMediaBase
          match w.ui.messages.find? (·.id == mid) with
          | some m =>
            if !m.mediaPath.isEmpty then
              ({ w with ui := { w.ui with kitContextMenu := some (Ui.buildMediaContextMenu m.mediaPath lx ly) } }, full)
            else
              let cm := { (Ui.buildThreadContextMenu w.ui lx ly) with subOpen := none }
              ({ w with ui := { w.ui with kitContextMenu := some cm } }, full)
          | none =>
            let cm := { (Ui.buildThreadContextMenu w.ui lx ly) with subOpen := none }
            ({ w with ui := { w.ui with kitContextMenu := some cm } }, full)
        else
          let st1 :=
            if hid > Ui.widRosterBase && hid < Ui.widMsgRowBase then
              let cid := hid - Ui.widRosterBase
              let cidStr := toString cid
              if w.ui.selection.isSelected cidStr then w.ui
              else reduce w.ui (.selectContact cid)
            else w.ui
          let cm := { (Ui.buildThreadContextMenu st1 lx ly) with subOpen := none }
          ({ w with ui := { st1 with kitContextMenu := some cm } }, full)
      | none =>
        let cm := { (Ui.buildThreadContextMenu w.ui lx ly) with subOpen := none }
        ({ w with ui := { w.ui with kitContextMenu := some cm } }, full)
    else if btn == 0x110 then
      let (lay', usedDiv) := w.ui.shellLayout.onDividerButton lx down w.eventNowMs
      if usedDiv then
        ({ w with ui := { w.ui with shellLayout := lay' } }, full)
      else if let some r := composerRegion.filter (fun r => down && r.bounds.contains px py) then
        let buf := w.ui.composer
        let next := buf.clickAt (editorRows r.textLines buf.displayText.length)
          (px - r.bounds.x - pxToSub 2) (py - r.bounds.y + r.offsetY) (w.mods &&& 1 != 0) (some r.bounds.h.toNat)
        withComposer next false w
      else if down && w.ui.kitPalette.isOpen then
        let hitsAt := rt.hitRegions.filter (fun (_, r) => r.contains px py)
        let inCard := hitsAt.any (fun (id, _) => id == paletteCardHitId || id >= paletteRowHitBase)
        if !inCard then
          ({ w with ui := { w.ui with kitPalette := w.ui.kitPalette.close } }, full)
        else (w, none)
      else
        let sbW : Int := Int.ofNat (if w.ui.shellLayout.sidebarVisible then w.ui.shellLayout.effectiveSidebarWidthPx else 0)
        if lx < sbW then
          let (rSp, consumed) :=
            if down then w.ui.rosterScroll.onPointerButtonDown true
            else w.ui.rosterScroll.onPointerButtonUp true
          ({ w with ui := { w.ui with shellLayout := lay', rosterScroll := rSp } },
           if consumed && down then full else none)
        else
          let (tSp, consumed) :=
            if down then w.ui.threadScroll.onPointerButtonDown true
            else w.ui.threadScroll.onPointerButtonUp true
          ({ w with ui := { w.ui with shellLayout := lay', threadScroll := tSp } },
           if consumed && down then full else none)
    else (w, none)
  | .scroll sx sy _ dy =>
    let lx : Int := sx / subPerPx
    let ly : Int := sy / subPerPx
    let finger := rt.wayland.axisSource == 1 || rt.wayland.axisSource == 2
    let w := { w with pointerX := lx, pointerY := ly }
    if w.ui.kitContextMenu.isSome || w.ui.kitPalette.isOpen then (w, none)
    else if let some r := composerRegion.filter (fun r => r.limitY > 0 && r.bounds.contains sx sy) then
      -- A batch can contain several deltas before layout publishes a new offset.
      let top := min r.limitY (w.ui.composer.wheelTop.getD r.offsetY)
      let sp := if w.draftScroll.offsetSub == top then w.draftScroll.withLimitSub r.limitY
                else w.draftScroll.setOffsetSub r.limitY top
      let w := { w with ui := { w.ui with
        threadScroll := w.ui.threadScroll.onScrollStop false w.eventNowMs
        rosterScroll := w.ui.rosterScroll.onScrollStop false w.eventNowMs } }
      (scrollDraft w (sp.applyScrollDelta dy w.eventNowMs finger) top, full)
    else
      let w := { w with draftScroll := {} }
      let sbW : Int := Int.ofNat (if w.ui.shellLayout.sidebarVisible then w.ui.shellLayout.effectiveSidebarWidthPx else 0)
      if lx < sbW then
        let (_, limitSub) := Ui.rosterScrollMetrics w.ui sbW.toNat logH.toNat
        let sp0 := w.ui.rosterScroll.withLimitSub limitSub
        let sp1 := sp0.applyScrollDelta dy w.eventNowMs finger
        let moved := sp1.offsetSub != w.ui.rosterScroll.offsetSub
        let rSb := w.ui.rosterScrollbar.onScrollMoved (moved || dy != 0) w.eventNowMs
        if moved || rSb != w.ui.rosterScrollbar then
          ({ w with ui := { w.ui with
              rosterScroll := sp1, rosterScrollPx := sp1.offsetPx, rosterScrollbar := rSb } }, full)
        else (w, none)
      else
        let limitSub : SubPx :=
          match rt.scrollRegions.find? (·.id == Ui.widThreadScroll) with
          | some r => r.limitY
          | none => 0
        let sp0 := w.ui.threadScroll.withLimitSub limitSub
        let sp1 := sp0.applyScrollDelta (-dy) w.eventNowMs finger
        let moved := sp1.offsetSub != w.ui.threadScroll.offsetSub
        let tSb := w.ui.threadScrollbar.onScrollMoved (moved || dy != 0) w.eventNowMs
        if moved || tSb != w.ui.threadScrollbar then
          ({ w with ui := { w.ui with
              threadScroll := sp1, threadScrollPx := sp1.offsetPx, threadScrollbar := tSb } }, full)
        else (w, none)
  | .scrollStop isFinger =>
    let lift := isFinger && w.ui.kitContextMenu.isNone && !w.ui.kitPalette.isOpen
    let sbW : Int := Int.ofNat (if w.ui.shellLayout.sidebarVisible then w.ui.shellLayout.effectiveSidebarWidthPx else 0)
    let rSp := w.ui.rosterScroll.onScrollStop (lift && w.pointerX < sbW) w.eventNowMs
    let tSp := w.ui.threadScroll.onScrollStop (lift && w.pointerX >= sbW) w.eventNowMs
    let draft := w.draftScroll.onScrollStop lift w.eventNowMs
    let coast := rSp.coasting || tSp.coasting || draft.coasting
    ({ w with draftScroll := draft, ui := { w.ui with rosterScroll := rSp, threadScroll := tSp } },
     if coast then full else none)
  | .scrollTo regionId offSub =>
    if regionId == Widgets.composerViewportId then
      match composerRegion with
      | some r => (scrollDraft w (w.draftScroll.setOffsetSub r.limitY offSub) r.offsetY, full)
      | none => (w, none)
    else if regionId == Ui.widRosterScroll then
      let sbW := if w.ui.shellLayout.sidebarVisible then w.ui.shellLayout.effectiveSidebarWidthPx else 0
      let (_, limitSub) := Ui.rosterScrollMetrics w.ui sbW logH.toNat
      let sp1 := w.ui.rosterScroll.setOffsetSub limitSub offSub
      let rSb := w.ui.rosterScrollbar.onScrollMoved true w.eventNowMs
      ({ w with ui := { w.ui with rosterScroll := sp1, rosterScrollPx := sp1.offsetPx, rosterScrollbar := rSb } }, full)
    else if regionId == Ui.widThreadScroll then
      let limitSub : SubPx :=
        match rt.scrollRegions.find? (·.id == Ui.widThreadScroll) with
        | some r => r.limitY
        | none => w.ui.threadScroll.limitPx * subPerPx
      let offFromBottom := limitSub - min offSub limitSub
      let sp1 := w.ui.threadScroll.setOffsetSub limitSub offFromBottom
      let tSb := w.ui.threadScrollbar.onScrollMoved true w.eventNowMs
      ({ w with ui := { w.ui with threadScroll := sp1, threadScrollPx := sp1.offsetPx, threadScrollbar := tSb } }, full)
    else (w, none)
  | .activate hid =>
    if w.ui.kitContextMenu.isSome then (w, none)
    else if w.ui.kitPalette.isOpen && hid >= paletteRowHitBase then
      let idx := hid - paletteRowHitBase
      let catalog := Ui.buildPaletteCatalog w.ui theme
      let filtered := w.ui.kitPalette.filterItems catalog
      match filtered[idx]? with
      | some it => (applyPaletteChoice w it, full)
      | none => (w, none)
    else if w.ui.kitPalette.isOpen then (w, none)
    else
      (stepHitActivate w hid, full)
  | .key sym mods kst =>
    let w := { w with mods := mods }
    if kst == .released then (w, none)
    else if let some cm := w.ui.kitContextMenu then
      let (nextCm, chosen?) := LeanUI.Kit.ContextMenu.onKey cm sym
      let w1 := { w with ui := { w.ui with kitContextMenu := nextCm } }
      match chosen? with
      | some it => (applyContextMenuChoice w1 it, full)
      | none => (w1, full)
    else
      -- Typing already filters at render time. Only navigation and activation need results here.
      let filtered := if w.ui.kitPalette.isOpen &&
          [0xff0d, 0xff8d, 0xff52, 0xff97, 0xff54, 0xff99, 0xff55, 0xff56, 0xff57, 0xff9a, 0xff9b, 0xff9c].contains sym then
        w.ui.kitPalette.filterItems (Ui.buildPaletteCatalog w.ui theme)
      else #[]
      let pageStep := paletteMaxVisibleRows (max 1 ((rt.vulkan.height * 120) / sc))
      let (pal', chosen?, consumed) := w.ui.kitPalette.onKey filtered sym mods (kst == .repeated) pageStep
      if consumed then
        let w1 := { w with ui := { w.ui with kitPalette := pal' } }
        match chosen? with
        | some it => (applyPaletteChoice w1 it, full)
        | none => (w1, full)
      else
        let primary := ((mods &&& 2) != 0 || (mods &&& 8) != 0) && (mods &&& 4) == 0
        let lower := if 0x41 ≤ sym && sym ≤ 0x5a then sym + 0x20 else sym
        if primary && lower == 0x76 && !w.ui.kitPalette.isOpen &&
            (rt.focus.owner == some Ui.widComposerInput || w.ui.composerFocused) then
          if w.picking.isSome || kst == .repeated || w.ui.uploading == w.ui.activeContactId then (w, none)
          else ({ w with pendingAttachPick := w.ui.activeContactId, pasteRequested := true }, full)
        else if primary && lower == 0x62 then -- Cmd+B toggle sidebar
          ({ w with ui := reduce w.ui .toggleSidebar }, full)
        else if primary && lower == 0x72 then -- Cmd+R sync now
          (enqueueRpc { w with ui := { w.ui with syncing := true } } (mkRpcSync w.ui.activeContactId true), full)
        else if primary && lower == 0x75 then -- Cmd+U send VU read receipt
          (enqueueRpc { w with ui := reduce w.ui (.sendReadReceipt w.ui.activeContactId) }
             (mkRpcSendReadReceipt w.ui.activeContactId), full)
        else if primary && lower == 0x74 then -- Cmd+T toggle Dark/Light
          ({ w with ui := reduce w.ui .toggleTheme }, full)
        else if (mods &&& 2) != 0 && sym == 0xff09 then -- Ctrl+Tab cycle channel
          ({ w with ui := reduce w.ui .cycleComposerChannel }, full)
        else if sym == 0xff1b then -- Escape
          ({ w with ui := reduce w.ui .escape }, full)
        else if rt.focus.owner == some Ui.widComposerInput then
          -- Return arrives as `.composerReturn` from the runtime; this handles caret keys,
          -- Backspace / Delete and undo / redo on the shared editor buffer.
          let rows := composerRegion.map (fun r => editorRows r.textLines w.ui.composer.displayText.length)
          let lines := composerRegion.map (fun r => max 1 (r.bounds.h.toNat / pxToSub 18))
          let buf := { w.ui.composer with maxPillLines := lines.getD 1 }
          match buf.editKey? sym mods (rows.getD []) with
          | some buf => ({ w with ui := reduce w.ui (.setComposer buf) }, full)
          | none => (w, none)
        else
          (w, none)
  | .composerReturn shift =>
    if w.ui.kitContextMenu.isSome || w.ui.kitPalette.isOpen then (w, none)
    else if shift then
      let (buf, hide) := w.ui.composer.editCompositionEvent (.text "\n")
      withComposer buf hide
    else (triggerComposerSend w, full)
  | .text utf8 =>
    if w.ui.kitContextMenu.isSome then (w, none)
    else if w.ui.kitPalette.isOpen then
      ({ w with ui := { w.ui with kitPalette := w.ui.kitPalette.insertText utf8 } }, full)
    else
      let (buf, hide) := w.ui.composer.editCompositionEvent (.text utf8)
      withComposer buf hide
  | .preedit utf8 cb ce =>
    if w.ui.kitContextMenu.isSome then (w, none)
    else if w.ui.kitPalette.isOpen then
      ({ w with ui := { w.ui with kitPalette := w.ui.kitPalette.setPreeditWithCaret utf8 cb ce } }, full)
    else
      let (buf, hide) := w.ui.composer.editCompositionEvent (.preedit utf8 cb ce)
      withComposer buf hide
  | .imeBatch delBefore delAfter commit pre cb ce =>
    if w.ui.kitContextMenu.isSome then (w, none)
    else if w.ui.kitPalette.isOpen then
      ({ w with ui := { w.ui with kitPalette := w.ui.kitPalette.applyImeBatchWithCaret delBefore delAfter commit pre cb ce } }, full)
    else
      let (buf, hide) := w.ui.composer.editCompositionEvent (.imeBatch delBefore delAfter commit pre cb ce)
      withComposer buf hide
  | _ => (w, none)

-- =============================================================================
-- 4. Headless Self-Test, Golden Suite (8 Dark/Light PNGs), & Live Verifier
-- =============================================================================

/-- Render any `RelayState` deterministically to a PNG via `composeRelayScene`. -/
def renderStatePng (fonts : KitFontBank) (st : RelayState) (outPath : System.FilePath)
    (wPx : Nat := 1280) (hPx : Nat := 800) (atlas : ImageAtlas := {}) : IO Unit := do
  let glyphAtlas0 : Text.GlyphAtlasCache := { pageWidth := 1024, pageHeight := 1024, pad := 1 }
  let (glyphAtlas, _, shellScene, _, _) ← Ui.composeRelayScene (toTreeShaper fonts) glyphAtlas0 wPx hPx 120 st atlas.lookup atlas.generation
  let sbDevW := st.shellLayout.effectiveSidebarWidthDev 120
  let backdrop : Scene :=
    if sbDevW > 0 then
      let c0 : Color := if st.isDark then 0x1E2430FF else 0xEAE6DCFF
      let c1 : Color := if st.isDark then 0x151820FF else 0xDFDBD0FF
      #[.linear ⟨0, 0, (sbDevW : Int), (hPx : Int)⟩ c0 c1 135 0]
    else #[]
  let fullScene := backdrop ++ shellScene
  if let some parent := outPath.parent then
    IO.FS.createDirAll parent
  let (cpuFb, _) := Vulkan.rasterizeScene wPx hPx 0x000000FF glyphAtlas fullScene atlas.toImageStore
  let vkCtx : Vulkan.VulkanContext := { width := wPx, height := hPx, framebuffer := cpuFb }
  Vulkan.writeFramebufferPNG vkCtx outPath

/-- Render the complete 8-image Dark & Light golden suite covering connected multi-channel
    inbox, offline Razr SMS standby outbox, Shift-click multi-selection + cascading ContextMenu,
    and `560px` CommandPalette. -/
def renderGoldenSuite (outDir : System.FilePath) : IO Unit := do
  IO.FS.createDirAll outDir
  let fonts ← KitFontBank.openDefault
  try
    for (isDark, suffix) in [(true, "dark"), (false, "light")] do
      -- 1. Connected 4-channel inbox (TG + SMS + WA merged, Sent on Razr + VU ✓)
      --    Hovering bubble `102` proves the progressive Reply / Heart actions.
      let stConnected := { (demoRelayState isDark (mobileConnected := true)) with
        hoveredHitId := some (Ui.widMsgRowBase + 102) }
      renderStatePng fonts stConnected (outDir / s!"relay_inbox_connected_{suffix}.png")

      -- 2. Razr Standby mode with queued outgoing SMS (`Queued · Razr` + `Queue SMS` CTA)
      let stQueued := { (demoRelayState isDark (mobileConnected := false)) with
        composer := relayComposer.insertText "Code portail hangar Nord: 4821#"
        hoveredHitId := some (Ui.widMsgRowBase + 104) }
      renderStatePng fonts stQueued (outDir / s!"relay_sms_queued_{suffix}.png")

      -- 3. Shift-click multi-selection (`2 sel` + `LIER` merge bar) + cascading `Compose via Channel ▸` ContextMenu
      let base3 := demoRelayState isDark (mobileConnected := true)
      let stSel := reduce (reduce base3 (.selectRosterRow "1" false false)) (.selectRosterRow "2" true false)
      let cm : ContextMenuState := {
        (Ui.buildThreadContextMenu stSel 460 180) with
        hovered := some 2
        subOpen := some 2
        subHovered := some 3
        inSub := true
      }
      renderStatePng fonts { stSel with kitContextMenu := some cm }
        (outDir / s!"relay_context_menu_{suffix}.png")

      -- 4. `560px` `Cmd+K` CommandPalette filtering across merged channels
      let base4 := demoRelayState isDark (mobileConnected := true)
      let palOpen := (base4.kitPalette.openFresh).insertText "SMS"
      renderStatePng fonts { base4 with kitPalette := palOpen }
        (outDir / s!"relay_palette_{suffix}.png")
  finally
    fonts.close
  IO.println s!"Rendered 8 Relay Desktop Dark & Light goldens to {outDir}"

private def checkDraftScroll (fonts : KitFontBank) (atlas : Text.GlyphAtlasCache) (demo : RelayState) : IO Unit := do
  let draft := reduce demo (.setComposerText (String.join (List.replicate 300 "example ")))
  let render := fun st => Ui.composeRelaySceneWithScroll (toTreeShaper fonts) atlas 1280 800 120 st
  let ((_, _, _, hits, order), boxes) ← render draft
  let some r := boxes.find? (·.id == Widgets.composerViewportId)
    | throw <| IO.userError "missing draft viewport"
  unless r.bounds.h == pxToSub 216 && r.limitY > pxToSub 40 && r.offsetY == r.limitY do
    throw <| IO.userError s!"unexpected draft height or initial offset {r.bounds.h} {r.offsetY}/{r.limitY}"
  let rt : Runtime.RuntimeState WindowApp := {
    app := { ui := draft }, hitRegions := hits, focusableOrder := order, scrollRegions := toScrollRegions boxes
    wayland := { axisSource := 1 }, focus := { owner := some Ui.widComposerInput } }
  let x := r.bounds.x + pxToSub 2
  let y := r.bounds.y + pxToSub 8
  let run := fun state events => Runtime.applyEventBatch state events stepWindowEvent searchFocusChange
  let up := run rt #[.time 100, .scroll x y 0 (-640), .scrollStop true]
  let ((_, _, scene, _, _), moved) ← render up.app.ui
  let some m := moved.find? (·.id == Widgets.composerViewportId)
    | throw <| IO.userError "lost draft viewport"
  let thumb := scene.any fun
    | .quad rect _ _ _ _ => rect.w == 6 && rect.h >= 28 && rect.right * subPerPx == r.bounds.right - pxToSub 3
    | _ => false
  unless thumb && m.offsetY < r.offsetY && up.app.draftScroll.coasting &&
      up.app.ui.threadScrollPx == draft.threadScrollPx && up.app.ui.rosterScrollPx == draft.rosterScrollPx do
    throw <| IO.userError s!"draft gesture failed {thumb} {m.offsetY} {up.app.draftScroll.coasting}"
  let start := run up #[.scroll x y 0 (-1000000)]
  let (_, atTop) ← render start.app.ui
  let click := run { start with scrollRegions := toScrollRegions atTop } #[.pointerButton x y 0x110 true]
  unless start.app.ui.composer.wheelTop == some 0 && click.app.ui.composer.cursorOffset == 0 &&
      (run start #[.text "!"]).app.ui.composer.wheelTop.isNone &&
      (run start #[.scrollTo Widgets.composerViewportId r.limitY]).app.ui.composer.wheelTop == some r.limitY do
    throw <| IO.userError "draft click, caret reveal or thumb drag failed"

/-- Deterministic headless `--self-test` run during `nix build` `checkPhase`. -/
def runSelfTest : IO Unit := do
  -- 1. Operational Dark & Light `ui-style` token parity
  let dark := resolveTheme .operational .dark (frosted := true)
  let light := resolveTheme .operational .light (frosted := true)
  unless dark.palette.canvas == 0x141414FF && dark.palette.sidebar == 0x121313C7 &&
         light.palette.canvas == 0xFFFFFFFF && light.palette.sidebar == 0xF6F6F4DB do
    throw <| IO.userError "relay-shell self-test: operational theme token mismatch"

  -- 2. Stealth reading & offline-to-online SMS queue invariants
  let st0 := demoRelayState true (mobileConnected := false)
  let st1 := reduce st0 (.selectContact 2) -- Benjamin Flores had unreadLocal := 2, hasUnackedRemote := true
  let ben? := st1.contacts.find? (·.id == 2)
  unless (ben?.map (·.unreadLocal) == some 0) && (ben?.map (·.hasUnackedRemote) == some true) do
    throw <| IO.userError "relay-shell self-test: stealth read leaked or failed to clear local unread"

  let st2 := reduce (reduce { st1 with activeContactId := 1, composerChannel := .sms }
    (.setComposerText "Ping Razr")) (.submitComposer "10:01")
  unless st2.pendingSmsCount == st1.pendingSmsCount + 1 do
    throw <| IO.userError "relay-shell self-test: offline SMS did not increment pendingSmsCount"

  let st3 := reduce st2 .onMobileReconnected
  unless st3.mobileSmsConnected && st3.pendingSmsCount == 0 &&
         st3.messages.all (fun m => m.delivery != .queued) do
    throw <| IO.userError "relay-shell self-test: mobile reconnect did not drain queued SMS"

  -- 3. `LeanUI.Json` snapshot decoder round-trip
  let sampleSnap :=
    "{\"ok\":true,\"active_contact_id\":7,\"pending_sms_count\":1," ++
    "\"bridges\":[{\"id\":\"WA\",\"connected\":true,\"status\":\"connected\",\"detail\":\"WA ok\"}," ++
    "{\"id\":\"SMS\",\"connected\":false,\"status\":\"standby\",\"detail\":\"Razr standby\"}]," ++
    "\"contacts\":[{\"id\":7,\"display_name\":\"Claire\",\"channels\":[\"TG\",\"SMS\"]," ++
    "\"is_pinned\":true,\"unread_local\":1,\"has_unacked_remote\":true,\"queued_count\":1," ++
    "\"last_timestamp_ms\":1765242000000,\"last_channel\":\"SMS\",\"last_body\":\"Queued SMS\"}]," ++
    "\"messages\":[{\"id\":42,\"contact_id\":7,\"channel\":\"SMS\",\"sender\":\"Thomas\"," ++
    "\"body\":\"Queued SMS\",\"timestamp_ms\":1765242000000,\"is_outgoing\":true," ++
    "\"delivery_status\":\"queued\",\"reactions\":[{\"emoji\":\"❤️\",\"count\":1,\"mine\":true}]}]}"
  let (parsed, ok) := applySnapshotJson st0 sampleSnap 1765242100000
  unless ok && parsed.activeContactId == 7 && parsed.contacts.length == 1 &&
         parsed.messages.length == 1 && parsed.pendingSmsCount == 1 && !parsed.mobileSmsConnected do
    throw <| IO.userError "relay-shell self-test: JSON snapshot parser mismatch"

  let incoming := sampleSnap.replace "\"last_channel\":\"SMS\"" "\"last_channel\":\"SMS\",\"last_incoming_channel\":\"TG\""
  let routed := (applySnapshotJson parsed incoming).1
  unless routed.composerChannel == .telegram &&
      (applySnapshotJson (reduce routed (.setComposerChannel .sms)) incoming).1.composerChannel == .sms do
    throw <| IO.userError "last inbound channel or manual override lost"
  let photo : DraftFile := ⟨7, "/photo.jpg", ""⟩
  let doc : DraftFile := ⟨7, "/doc.pdf", ""⟩
  let other : DraftFile := ⟨8, "/other.png", ""⟩
  let staged := { routed with draftFiles := [photo, other, doc] }
  let removed := stepHitActivate { ui := staged } Ui.widRemoveFile
  unless removed.ui.draftFiles == [other, doc] && removed.mediaQueue.isEmpty &&
      (triggerComposerSend removed).mediaQueue == [(doc, .telegram, "")] do
    throw <| IO.userError "file removal or attachment-only send failed"
  let batch := triggerComposerSend { ui := reduce staged (.setComposerText "caption") }
  unless batch.mediaQueue == [(photo, .telegram, "caption"), (doc, .telegram, "")] &&
      (triggerComposerSend batch).mediaQueue == batch.mediaQueue do
    throw <| IO.userError "attachment recipient or caption mismatch"
  let away := selectContactCore batch.ui 8
  unless away.composer.text.isEmpty && (selectContactCore away 7).composer.text == "caption" do
    throw <| IO.userError "attachment caption moved between contacts"
  let pending := (triggerComposerSend { ui := reduce routed (.setComposerText "test") }).ui
  let rejected := finishSend pending routed.nextLocalMsgId "{\"ok\":false,\"contacts\":[],\"active_contact_id\":7}"
  let polled := (applySnapshotJson rejected incoming).1
  unless polled.localSends.length == 1 && (restoreSend polled).composer.text == "test" &&
      (finishSend pending routed.nextLocalMsgId "").localSends.head?.map (·.message.delivery) == some .unconfirmed do
    throw <| IO.userError "failed or unconfirmed send lost on refresh"
  let ack := (incoming.replace "\"ok\":true" "\"ok\":true,\"message_row_id\":43").replace "\"id\":42" "\"id\":43"
  let ack := ack.replace "\"channel\":\"SMS\"" "\"channel\":\"TG\""
  unless (finishSend pending routed.nextLocalMsgId ack).localSends.isEmpty do
    throw <| IO.userError "acknowledged message duplicated"

  -- Wave 6B: modal ContextMenu blocks background activate/composerReturn/text & stale roster hit is inert
  let cmOpen := { st0 with
    composer := { text := "keep", cursorOffset := 4 }
    kitContextMenu := some (Ui.buildThreadContextMenu st0 100 100) }
  let wCm : WindowApp := { ui := cmOpen }
  let rtCm : Runtime.RuntimeState WindowApp := { app := wCm }
  let afterCmAct := (stepWindowEvent rtCm wCm (.activate (Ui.widRosterBase + 2))).1
  let afterCmRet := (stepWindowEvent rtCm wCm (.composerReturn false)).1
  let afterCmTxt := (stepWindowEvent rtCm wCm (.text "x")).1
  let stFiltered := { st0 with contacts := [] }
  let afterStaleRoster := stepHitActivate { ui := stFiltered } (Ui.widRosterBase + 2)
  unless afterCmAct.pendingRpcs.isEmpty && afterCmRet.ui.composer.text == "keep" &&
      afterCmTxt.ui.composer.text == "keep" && afterStaleRoster.pendingRpcs.isEmpty do
    throw <| IO.userError "relay-shell self-test: modal ContextMenu or stale roster hit leaked"

  -- 4. Full HarfBuzz triad shaping + scene assembly across Dark & Light modes
  let fonts ← KitFontBank.openDefault
  try
    for isDark in [true, false] do
      let atlas0 : Text.GlyphAtlasCache := { pageWidth := 1024, pageHeight := 1024, pad := 1 }
      let (_, _, scene, hits, _) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 1280 800 120 (demoRelayState isDark true)
      unless scene.size > 80 && hits.length >= 14 do
        throw <| IO.userError s!"relay-shell self-test: scene under-populated (dark={isDark}, prims={scene.size}, hits={hits.length})"
      let demo := demoRelayState isDark true
      checkDraftScroll fonts atlas0 demo
      let target := "https://x.com/name/status/2132964268027048296?s=52&t=abcdefghijklmnopqrstuvwxyz"
      let pendingLink := { demo.messages.head! with id := 900000, isOutgoing := true, body := target }
      let queued := { demo with localSends := [{ message := pendingLink, reply := none, afterId := 104 }] }
      unless (stepHitActivate { ui := queued } (Ui.linkHit pendingLink.id 0)).pendingOpenUrl == some target do
        throw <| IO.userError "link in local send did not open"
      for width in [680, 1280] do
        let photo := { demo.messages.head! with
          id := 101, body := "🖼️\n" ++ target ++ " (https://example.org/a(b))."
          mediaPath := "preview.rgba", mediaW := 180, mediaH := 180 }
        let chat := { demo with messages := [photo, { photo with id := 102, body := "Next", mediaPath := "" }] }
        let lookup : Ui.TexLookup := fun path =>
          if path == photo.mediaPath then some ⟨0, 0, 180, 180⟩ else none
        let (_, _, _, regions, _) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 width 800 120 chat lookup
        let some (_, img) := regions.find? (·.1 == Ui.widMsgMediaBase + photo.id)
          | throw <| IO.userError "missing inline photo"
        let some (_, row) := regions.find? (·.1 == Ui.widMsgRowBase + photo.id)
          | throw <| IO.userError "missing photo row"
        for url in [target, "https://example.org/a(b)"], i in [:2] do
          let hit := Ui.linkHit photo.id i
          let some (_, r) := regions.find? (·.1 == hit)
            | throw <| IO.userError "missing caption link"
          unless r.y >= img.y + img.h && r.y + r.h <= row.y + row.h &&
              r.x + r.w <= img.x + img.w && r.w > 0 &&
              LeanUI.hitTest regions (r.x + r.w / 2) (r.y + r.h / 2) == some hit &&
              (stepHitActivate { ui := chat } hit).pendingOpenUrl == some url do
            throw <| IO.userError s!"caption link {i} at {width}: {repr r}, image {repr img}, row {repr row}"
      unless Ui.photoCaption "🖼️\nhello" == "hello" && Ui.photoCaption "🖼 Photo" == "" do
        throw <| IO.userError "photo notification marker leaked into caption"
      let initial : Runtime.RuntimeState WindowApp := {
        app := { ui := reduce routed (.setComposerText "draft") }
        focus := { owner := some Ui.widComposerInput }, focusableOrder := [Ui.widComposerInput] }
      for mods in [2, 8] do
        let pasted := Runtime.applyEventBatch initial #[.key 0x76 mods .pressed] stepWindowEvent searchFocusChange
        unless pasted.app.pasteRequested && pasted.app.pendingAttachPick == routed.activeContactId &&
            (triggerComposerSend pasted.app).ui.composer.text == "draft" do
          throw <| IO.userError "paste did not stage for the active composer"
      let opened := Runtime.applyEventBatch initial #[.key 0x46 9 .pressed] stepWindowEvent searchFocusChange
      let (_, _, _, _, order) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 1280 800 120 opened.app.ui
      let ready := { opened with focusableOrder := order, pendingFocusTarget := none, imeCyclePending := false }
      let typed := Runtime.applyEventBatch ready #[.text "Cl", .imeBatch 0 0 "aire" "" 0 0]
        stepWindowEvent searchFocusChange
      unless typed.app.ui.kitPalette.query == "Claire" && typed.app.ui.composer.text == "draft" do
        throw <| IO.userError "search did not receive committed text after rendering"
      let closed := Runtime.applyEventBatch typed #[.key 0xff1b 0 .pressed] stepWindowEvent searchFocusChange
      unless !closed.app.ui.kitPalette.isOpen && closed.focus.owner == some Ui.widComposerInput do
        throw <| IO.userError "search did not return focus to the composer"
  finally
    fonts.close
  IO.println "relay-shell self-test: ok (operational tokens + stealth read + SMS reconnect outbox + JSON + Dark/Light scene)"

/-- Connect to a live `relay-locald` socket, run `sync`, decode real synced threads, and render
    offscreen Dark & Light PNG snapshots without opening any desktop window. -/
def runLiveVerify (sockPath : String) (outDark outLight : System.FilePath) : IO UInt32 := do
  let up ← ensureLocaldRunning sockPath
  unless up do
    IO.eprintln s!"relay-shell --live-verify: relay-locald unreachable at {sockPath}"
    return 1
  let raw ← callLocald sockPath (mkRpcSync 0 false) 18000
  let (stDark, ok) := applySnapshotJson { isDark := true } raw 0
  unless ok && !stDark.contacts.isEmpty do
    IO.eprintln s!"relay-shell --live-verify: sync returned 0 contacts (raw={String.ofList (raw.toList.take 200)})"
    return 1
  let (wLoaded, _) ← syncImageCache { ui := stDark }
  let fonts ← KitFontBank.openDefault
  try
    renderStatePng fonts stDark outDark 1280 800 wLoaded.atlas
    renderStatePng fonts { stDark with isDark := false } outLight 1280 800 wLoaded.atlas
  finally
    fonts.close
  IO.println s!"relay-shell live-verify: ok (contacts={stDark.contacts.length}, active={stDark.activeContactId}, messages={stDark.messages.length}, mobileSmsConnected={stDark.mobileSmsConnected}, pendingSms={stDark.pendingSmsCount})"
  return 0

/-- Send a message through `relay-locald` over `AF_UNIX` from the compiled Lean binary (headless CLI mode). -/
def runHeadlessSend (sockPath : String) (cid : Nat) (chCode toTarget text : String) : IO UInt32 := do
  let up ← ensureLocaldRunning sockPath
  unless up do
    IO.eprintln s!"relay-shell --rpc-send: relay-locald unreachable at {sockPath}"
    return 1
  let ch := Channel.fromCode chCode
  let raw ← callLocald sockPath (mkRpcSendMessage cid ch text "" "" toTarget) 15000
  let (st, ok) := applySnapshotJson {} raw 0
  unless ok do
    IO.eprintln s!"relay-shell --rpc-send failed: {raw}"
    return 1
  let lastDeliv := st.messages.getLast?.map (fun m => m.delivery.badgeLabel) |>.getD "unknown"
  IO.println s!"relay-shell rpc-send: ok (active={st.activeContactId}, messages={st.messages.length}, lastDelivery={lastDeliv}, pendingSms={st.pendingSmsCount}, mobileSmsConnected={st.mobileSmsConnected})"
  return 0

-- =============================================================================
-- 5. Interactive Wayland + Vulkan 1.3 Window Loop (`Runtime.runWindow`)
-- =============================================================================

def runInteractive : IO Unit := do
  let sockPath ← resolveRelaySocketPath
  let isDark0 ← detectInitialIsDark
  let up ← ensureLocaldRunning sockPath
  let initUi : RelayState :=
    if up then { isDark := isDark0 }
    else demoRelayState isDark0 (mobileConnected := false)
  -- Bridge refreshes belong to the daemon. Open Wayland concurrently with
  -- the local inbox read, even when the daemon's store is busy.
  let initialSnapshot ← if up then
      some <$> IO.asTask (prio := .dedicated) (callLocald sockPath (mkRpcSnapshot 0) 2500)
    else pure none
  let initApp : WindowApp := { ui := initUi, initialSnapshot, lastSyncPollMs := ← IO.monoMsNow }
  let fonts ← KitFontBank.openDefault
  try
    let rcfg : Runtime.RuntimeConfig := { width := 1280, height := 800, title := "Relay" }
    let rt0 ← Runtime.openWindowRuntime rcfg "relay" initApp
    let rt0 := { rt0 with focus := { owner := some Ui.widComposerInput } }
    let shaper := toTreeShaper fonts
    let pollFrame (rt : Runtime.RuntimeState WindowApp) : IO (WindowApp × Damage) := do
      let mut w := rt.app
      let mut dirty := false
      if let some task := w.initialSnapshot then
        if !w.pendingRpcs.isEmpty || w.ui.activeContactId != 0 then
          w := { w with initialSnapshot := none }
        else if ← IO.hasFinished task then
          let (loaded, ok) := applySnapshotJson w.ui (task.get.toOption.getD "")
          w := { w with initialSnapshot := none, ui := if ok then loaded else w.ui }
          dirty := ok
      if let some url := w.pendingOpenUrl then
        w := { w with pendingOpenUrl := none }
        try
          let _ ← IO.Process.spawn { cmd := "xdg-open", args := #[url], stdin := .null, stdout := .null, stderr := .null }
        catch _ => pure ()
      if let some mpath := w.pendingOpenMedia then
        w := { w with pendingOpenMedia := none }
        try
          let mut target : Option System.FilePath := none
          if !mpath.endsWith ".rgba" then
            let direct := System.FilePath.mk mpath
            if ← direct.pathExists then
              target := some direct
          else
            let stem := (mpath.dropEnd 5).toString
            for ext in [".orig.jpg", ".orig.png", ".orig.webp"] do
              let cand := System.FilePath.mk (stem ++ ext)
              if ← cand.pathExists then
                target := some cand
                break
            if target.isNone then
              if let some img ← loadRgbaFile mpath then
                let tmpPng := System.FilePath.mk "/tmp/relay_image_view.png"
                let vkCtx : Vulkan.VulkanContext := { width := img.width, height := img.height, framebuffer := img.rgba }
                Vulkan.writeFramebufferPNG vkCtx tmpPng
                target := some tmpPng
          if let some p := target then
            let _ ← IO.Process.spawn { cmd := "xdg-open", args := #[p.toString], stdin := .null, stdout := .null, stderr := .null }
        catch _ => pure ()
      if let some mpath := w.pendingSaveMedia then
        w := { w with pendingSaveMedia := none }
        try
          let mut srcPath : Option System.FilePath := none
          let mut defName := "relay_photo.png"
          if !mpath.endsWith ".rgba" then
            let direct := System.FilePath.mk mpath
            if ← direct.pathExists then
              srcPath := some direct
              let base := (mpath.splitOn "/").getLast?.getD "document"
              -- Strip `doc_<id>_` prefix if present so the user sees the clean filename
              let parts := base.splitOn "_"
              defName :=
                if parts.length >= 3 && parts[0]! == "doc" then
                  String.intercalate "_" (parts.drop 2)
                else base
          else
            let stem := (mpath.dropEnd 5).toString
            for (ext, short) in [(".orig.jpg", "jpg"), (".orig.png", "png"), (".orig.webp", "webp")] do
              let cand := System.FilePath.mk (stem ++ ext)
              if ← cand.pathExists then
                srcPath := some cand
                defName := s!"relay_photo.{short}"
                break
            if srcPath.isNone then
              if let some img ← loadRgbaFile mpath then
                let tmpPng := System.FilePath.mk "/tmp/relay_image_save.png"
                let vkCtx : Vulkan.VulkanContext := { width := img.width, height := img.height, framebuffer := img.rgba }
                Vulkan.writeFramebufferPNG vkCtx tmpPng
                srcPath := some tmpPng
                defName := "relay_photo.png"
          if let some sp := srcPath then
            let req := Json.mkObj [
              ("op", .str "save_media_portal"),
              ("src_path", .str sp.toString),
              ("default_name", .str defName)
            ]
            let _ ← callLocald sockPath req 2000
        catch _ => pure ()
      if w.pendingAttachPick != 0 then
        let cid := w.pendingAttachPick
        let paste := w.pasteRequested
        let slots := 3 - (w.ui.draftFiles.filter (·.contactId == cid)).length
        w := { w with pendingAttachPick := 0, pasteRequested := false }
        if !paste && slots == 0 then
          w := { w with ui := { w.ui with fileError := some (cid, "Attach up to three files") } }
        else
          let req := Json.mkObj [("op", .str (if paste then "paste" else "pick_media")), ("slots", jNum slots)]
          let task ← IO.asTask (prio := .dedicated) (callLocald sockPath req 310000)
          w := { w with picking := some (cid, task) }
        dirty := true
      if let some (cid, task) := w.picking then
        if ← IO.hasFinished task then
          let j := (Json.parse (task.get.toOption.getD "")).toOption.getD Json.null
          let entries := if (jArr j "files").isEmpty then #[j] else jArr j "files"
          let mut files := w.ui.draftFiles
          for entry in entries do
            let path := jStr entry "file_path"
            if !path.isEmpty && !files.any (fun f => f.contactId == cid && f.path == path) then
              files := files ++ [⟨cid, path, jStr entry "preview"⟩]
          let txt := jStr j "text"
          let ui := if txt.isEmpty || cid != w.ui.activeContactId then w.ui
            else
              let (buf, _) := w.ui.composer.editCompositionEvent (.text txt)
              reduce w.ui (.setComposer buf)
          let err := if jBool j "ok" then none else some (cid, jStr j "error" "Could not read selection")
          w := { w with picking := none, ui := { ui with draftFiles := files, fileError := err } }
          dirty := true
      if let (file, ch, caption) :: rest := w.mediaQueue then
        let cid := file.contactId
        if let some task := w.upload then
          if ← IO.hasFinished task then
            let raw := task.get.toOption.getD ""
            let j := (Json.parse raw).toOption.getD Json.null
            if jBool j "ok" then
              let st := w.ui
              let clear := st.activeContactId == cid && st.composer.text.trimAscii.toString == caption
              let saved := st.savedDrafts.filter fun d => d.1 != cid || d.2.trimAscii.toString != caption
              let next := { st with draftFiles := st.draftFiles.erase file
                                    savedDrafts := saved
                                    uploading := if rest.isEmpty then 0 else cid
                                    composer := if clear then clearedComposer st.composer else st.composer }
              w := { w with upload := none, mediaQueue := rest, ui := next }
            else
              let err := jStr j "error" "Delivery unconfirmed. Check before retrying."
              w := { w with upload := none, mediaQueue := []
                            ui := { w.ui with uploading := 0, fileError := some (cid, err) } }
            dirty := true
        else
          let req := mkRpcSendMedia cid ch file.path caption
          let task ← IO.asTask (prio := .dedicated) (callLocald sockPath req 85000)
          w := { w with upload := some task }
      -- Serialize sends off the render thread. A timeout is not permission to resend.
      if let some (mid, task) := w.sending then
        if ← IO.hasFinished task then
          w := { w with sending := none, ui := finishSend w.ui mid (task.get.toOption.getD "") }
          dirty := true
      if w.sending.isNone then
        if let some item := w.ui.localSends.find? (·.message.delivery == .pending) then
          let m := item.message
          let req := mkRpcSendMessage m.contactId m.channel m.body m.replyToSender m.replyToText ""
            (item.reply.map (·.messageId) |>.getD 0)
          let task ← IO.asTask (prio := .dedicated) (callLocald sockPath req 25000)
          w := { w with sending := some (m.id, task) }
      if !w.pendingRpcs.isEmpty then
        let queue := w.pendingRpcs
        w := { w with pendingRpcs := [] }
        for req in queue do
          let resp ← callLocald sockPath req 12000
          let (ui', ok) := applySnapshotJson w.ui resp 0
          if ok || ui'.statusBanner != w.ui.statusBanner then
            w := { w with ui := ui' }
            dirty := true
      let nowMs ← IO.monoMsNow
      let prevNow := w.eventNowMs
      let untilMs := w.ui.composerScrollbar.visibleUntilMs
      w := { w with eventNowMs := nowMs }
      if untilMs != 0 && prevNow < untilMs && nowMs >= untilMs then dirty := true
      if w.draftScroll.coasting then
        if let some r := rt.scrollRegions.find? (fun r => r.id == Widgets.composerViewportId &&
            r.limitY > 0 && w.ui.composer.wheelTop == some w.draftScroll.offsetSub) then
          let (sp, moved) := (w.draftScroll.withLimitSub r.limitY).stepCoastSub nowMs
          w := scrollDraft w sp w.draftScroll.offsetSub
          if moved then dirty := true
        else w := { w with draftScroll := {} }
      if w.ui.rosterScroll.coasting then
        let (rSp', moved) := w.ui.rosterScroll.stepCoastSub nowMs
        let rSb' := w.ui.rosterScrollbar.onScrollMoved moved nowMs
        w := { w with ui := { w.ui with rosterScroll := rSp', rosterScrollPx := rSp'.offsetPx, rosterScrollbar := rSb' } }
        if moved then dirty := true
      if w.ui.threadScroll.coasting then
        let (tSp', moved) := w.ui.threadScroll.stepCoastSub nowMs
        let tSb' := w.ui.threadScrollbar.onScrollMoved moved nowMs
        w := { w with ui := { w.ui with threadScroll := tSp', threadScrollPx := tSp'.offsetPx, threadScrollbar := tSb' } }
        if moved then dirty := true
      let rosterHasOverflow := rt.scrollRegions.any (fun r => r.id == Ui.widRosterScroll && r.limitY > 0)
      let threadHasOverflow := rt.scrollRegions.any (fun r => r.id == Ui.widThreadScroll && r.limitY > 0)
      let rosterDrag := rt.activeScrollbarDrag.any (·.regionId == Ui.widRosterScroll)
      let threadDrag := rt.activeScrollbarDrag.any (·.regionId == Ui.widThreadScroll)
      if w.ui.rosterScrollbar.needsAnimationTick rosterHasOverflow nowMs rosterDrag ||
         w.ui.threadScrollbar.needsAnimationTick threadHasOverflow nowMs threadDrag then
        dirty := true
      if up && w.initialSnapshot.isNone && nowMs - w.lastSyncPollMs >= 3000 then
        let resp ← callLocald sockPath (mkRpcSnapshot w.ui.activeContactId) 2500
        let (ui', ok) := applySnapshotJson w.ui resp 0
        w := { w with lastSyncPollMs := nowMs }
        if ok && (ui'.contacts != w.ui.contacts || ui'.messages != w.ui.messages ||
                  ui'.localSends != w.ui.localSends || ui'.composerChannel != w.ui.composerChannel ||
                  ui'.mobileSmsConnected != w.ui.mobileSmsConnected ||
                  ui'.pendingSmsCount != w.ui.pendingSmsCount ||
                  ui'.contacts.any (fun c => !c.avatarPath.isEmpty && (w.atlas.lookup c.avatarPath).isNone) ||
                  ui'.messages.any (fun m => !m.mediaPath.isEmpty && (w.atlas.lookup m.mediaPath).isNone)) then
          w := { w with ui := ui' }
          dirty := true
      let (wImg, imgLoaded) ← syncImageCache w
      w := wImg
      if imgLoaded then dirty := true
      if w.ui.syncing then
        w := { w with ui := { w.ui with spinnerPhase := (w.ui.spinnerPhase + 1) % 12 } }
        dirty := true
      return (w, if dirty then some rt.viewportDeviceRect else none)

    let viewFrame (rt : Runtime.RuntimeState WindowApp) :
        IO (Runtime.FrameView × List Runtime.ScrollRegion) := do
      let sc := max 1 rt.wayland.scale120
      let devW := rt.vulkan.width
      let devH := rt.vulkan.height
      let effFocus : FocusState :=
        if !rt.windowFocused then {}
        else if rt.focus.owner.isSome then rt.focus
        else if rt.app.ui.composerFocused then { owner := some Ui.widComposerInput }
        else {}
      let rosterDrag := rt.activeScrollbarDrag.any (·.regionId == Ui.widRosterScroll)
      let threadDrag := rt.activeScrollbarDrag.any (·.regionId == Ui.widThreadScroll)
      let (fv, scBoxes) ← Ui.composeRelaySceneWithScroll shaper rt.atlas devW devH sc rt.app.ui rt.app.atlas.lookup rt.app.atlas.generation effFocus rt.app.eventNowMs rosterDrag threadDrag
      return (fv, toScrollRegions scBoxes)

    let relayCursorShape (rt : Runtime.RuntimeState WindowApp) : Option UInt32 :=
      let w := rt.app
      let lay := w.ui.shellLayout
      let sbW : Int := Int.ofNat (if lay.sidebarVisible then lay.sidebarWidthPx else 0)
      if lay.resizingDivider || (lay.sidebarVisible && (w.pointerX - sbW).natAbs <= 4) then
        some 21 -- col-resize on sidebar divider
      else if w.ui.kitContextMenu.isSome then
        some 4  -- pointer in open context menu
      else
        match rt.hoveredEntity.orElse (fun _ => w.ui.hoveredHitId) with
        | some hid =>
          if hid == Ui.widComposerInput then some 9 -- text I-beam in composer
          else if hid >= Ui.widMsgRowBase && hid < Ui.widMsgReplyBase then some 1 -- plain bubble hover
          else some 4 -- pointer on buttons, links, roster rows, filter pills, reply/react, footer
        | none => some 1

    let relayFocusTraps (w : WindowApp) : List (List EntityId) :=
      if w.ui.kitContextMenu.isSome then [[]]
      else if w.ui.kitPalette.isOpen then
        [paletteCardHitId :: (List.range 64).map (paletteRowHitBase + ·)]
      else []

    let rtFinal ← Runtime.runWindow rt0 stepWindowEvent viewFrame
      (focusChange := searchFocusChange)
      (pollFrame := pollFrame) (images := fun w => w.atlas.toImageStore)
      (focusTraps := relayFocusTraps)
      (cursorShape := relayCursorShape)
      (animationVisible := fun rt =>
        let rOv := rt.scrollRegions.any (fun r => r.id == Ui.widRosterScroll && r.limitY > 0)
        let tOv := rt.scrollRegions.any (fun r => r.id == Ui.widThreadScroll && r.limitY > 0)
        let rDr := rt.activeScrollbarDrag.any (·.regionId == Ui.widRosterScroll)
        let tDr := rt.activeScrollbarDrag.any (·.regionId == Ui.widThreadScroll)
        up || rt.app.sending.isSome ||
          rt.app.draftScroll.coasting || rt.app.ui.rosterScroll.coasting || rt.app.ui.threadScroll.coasting ||
          rt.app.ui.rosterScrollbar.needsAnimationTick rOv rt.app.eventNowMs rDr ||
          rt.app.ui.threadScrollbar.needsAnimationTick tOv rt.app.eventNowMs tDr ||
          rt.app.eventNowMs < rt.app.ui.composerScrollbar.visibleUntilMs)
      (animationPeriodMs := fun rt =>
        let rOv := rt.scrollRegions.any (fun r => r.id == Ui.widRosterScroll && r.limitY > 0)
        let tOv := rt.scrollRegions.any (fun r => r.id == Ui.widThreadScroll && r.limitY > 0)
        let rDr := rt.activeScrollbarDrag.any (·.regionId == Ui.widRosterScroll)
        let tDr := rt.activeScrollbarDrag.any (·.regionId == Ui.widThreadScroll)
        if rt.app.draftScroll.coasting || rt.app.ui.rosterScroll.coasting || rt.app.ui.threadScroll.coasting ||
           rt.app.ui.rosterScrollbar.needsAnimationTick rOv rt.app.eventNowMs rDr ||
           rt.app.ui.threadScrollbar.needsAnimationTick tOv rt.app.eventNowMs tDr then 16
        else if rt.app.initialSnapshot.isSome then 16
        else if rt.app.sending.isSome || rt.app.picking.isSome || rt.app.ui.uploading != 0 then 80
        else 1000)
    Runtime.shutdownRuntime rtFinal
  finally
    fonts.close

end RelayDesktop

def main (args : List String) : IO UInt32 := do
  match args with
  | ["--self-test"] =>
    RelayDesktop.runSelfTest
    return 0
  | ["--headless-golden", outPath] =>
    let fonts ← LeanUI.Kit.Shaper.KitFontBank.openDefault
    try
      RelayDesktop.renderStatePng fonts (RelayDesktop.demoRelayState true true) (System.FilePath.mk outPath)
    finally
      fonts.close
    return 0
  | ["--headless-golden", outPath, "--light"] =>
    let fonts ← LeanUI.Kit.Shaper.KitFontBank.openDefault
    try
      RelayDesktop.renderStatePng fonts (RelayDesktop.demoRelayState false true) (System.FilePath.mk outPath)
    finally
      fonts.close
    return 0
  | ["--headless-golden", outPath, "--dark"] =>
    let fonts ← LeanUI.Kit.Shaper.KitFontBank.openDefault
    try
      RelayDesktop.renderStatePng fonts (RelayDesktop.demoRelayState true true) (System.FilePath.mk outPath)
    finally
      fonts.close
    return 0
  | ["--headless-golden-suite", outDir] =>
    RelayDesktop.renderGoldenSuite (System.FilePath.mk outDir)
    return 0
  | ["--live-verify", sockPath, outDark, outLight] =>
    RelayDesktop.runLiveVerify sockPath (System.FilePath.mk outDark) (System.FilePath.mk outLight)
  | ["--rpc-send", sockPath, cidStr, chCode, toTarget, text] =>
    RelayDesktop.runHeadlessSend sockPath (cidStr.toNat?.getD 0) chCode toTarget text
  | _ =>
    RelayDesktop.runInteractive
    return 0
