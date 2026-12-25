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
open LeanUI.Kit.ShellController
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

@[extern "relay_theme_open"]
opaque themeOpen : IO UInt32
@[extern "relay_theme_poll"]
opaque themePoll : IO UInt32
@[extern "relay_theme_close"]
opaque themeClose : IO Unit

private def fixedTheme : IO (Option Bool) := do
  for key in ["RELAY_THEME", "LEANUI_COLOR_SCHEME", "ORB_COLOR_SCHEME"] do
    if let some raw ← IO.getEnv key then
      match raw.trimAscii.toString.toLower with
      | "dark" => return some true
      | "light" => return some false
      | _ => pure ()
  return none

private def followAppearance (st : RelayState) (scheme : UInt32) : RelayState :=
  if scheme == 0 then st else { st with isDark := scheme == 1 }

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

private def voicePeaks (j : Json) : Array Nat :=
  (jArr j "waveform").map fun v => (Json.FromJson.fromJson? v : Except String Nat).toOption.getD 0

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
      isHidden := jBool j "is_hidden" false
      isArchived := jBool j "is_archived" false
      isAlert := jBool j "is_alert" false
      recentSms := jBool j "recent_sms" false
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
      typing := jStr j "typing"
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
      clientId := jStr j "client_message_id"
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
      isCall := jBool j "is_call"
      canEdit := jBool j "can_edit"
      edited := jNat j "edited_at_ms" 0 > 0
      voice := jBool j "voice"
      playing := jBool j "playing"
      positionMs := jNat j "position_ms"
      durationMs := jNat j "duration_ms"
      waveform := voicePeaks j
      scanning := jBool j "scanning"
      transcribing := jBool j "transcribing"
      transcript := jStr j "transcript"
      voiceError := jStr j "voice_error"
      cachedTranscript := jBool j "cached"
      mediaPath := jStr j "media_path" ""
      mediaW := jNat j "media_w" 0
      mediaH := jNat j "media_h" 0
      reactions := chips
    }

/-- Consume each confirmed row once. A repeated body already in the thread is not an ack. -/
private def reconcileSends (sends : List LocalSend) (msgs : List ChatMessage) : List LocalSend := Id.run do
  if sends.isEmpty then return []
  -- Reserve exact receipts before matching ambiguous RPC failures by text.
  let reserved := sends.filterMap fun item => if item.rowId == 0 then none else some item.rowId
  let mut remaining := msgs.filter fun row => !reserved.contains row.id
  let mut kept := []
  let mut consumed : List ChatMessage := []
  for item in sends do
    let m := item.message
    let sameThread := fun (row : ChatMessage) =>
      row.isOutgoing && row.contactId == m.contactId && row.channel == m.channel
    let matched := if item.rowId != 0 then
        msgs.find? fun row => sameThread row && row.id == item.rowId
      else if !m.clientId.isEmpty then
        remaining.find? fun row => sameThread row && row.clientId == m.clientId
      else if m.delivery == .unconfirmed || (m.delivery == .failed && item.attachment.isNone) then
        remaining.find? fun row =>
          sameThread row && row.id > item.afterId && row.body == m.body &&
          (m.delivery != .failed || ((row.delivery == .sent || row.delivery == .sentMobile) &&
            row.replyToSender == m.replyToSender && row.replyToText == m.replyToText &&
            row.mediaPath.isEmpty && !row.voice))
      else none
    match matched with
    | some row =>
      consumed := row :: consumed
      remaining := remaining.filter (·.id != row.id)
    | none => kept := item :: kept
  -- A second poll of the same snapshot must not confirm another identical draft.
  return kept.reverse.map fun item =>
    let m := item.message
    let afterId := consumed.foldl (fun n row =>
      if row.contactId == m.contactId && row.channel == m.channel && row.body == m.body then
        max n row.id else n) item.afterId
    { item with afterId }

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
        let contacts := if jBool j "scoped" && activeCid == st.activeContactId then
            contacts ++ st.contacts.filter (·.id != activeCid)
          else contacts
        let msgs := (jArr j "messages").toList.filterMap (parseChatMessage nowMs)
        let bridgesJson := jArr j "bridges"
        let bridges :=
          if bridgesJson.isEmpty then st.bridges
          else bridgesJson.toList.map parseBridgeInfo
        let smsConnected :=
          (bridges.find? (·.channel == .sms)).map (·.connected) |>.getD st.mobileSmsConnected
        let pendingSms := jNat j "pending_sms_count" 0
        let activeChanged := activeCid != st.activeContactId
        let target := jNat j "notification_message_id" 0
        let opening := target > 0
        let base := if opening then
            { (st.switchDraft activeCid) with
              filter := .all, channelFilter := .any
              rosterScrollPx := 0, showBridgeSheet := false, newRecipientOpen := false
              kitPalette := st.kitPalette.close, kitContextMenu := none, favoriteTarget := none, reactionTarget := none
              selection := st.selection.plainClick (toString activeCid) }
          else st.switchDraft activeCid
        let keepManual := !activeChanged && st.manualChannel
        let keepDraft := !activeChanged && (st.currentNote.isSome || (st.draftFiles.any (·.contactId == activeCid)) || !st.composer.text.isEmpty || !st.composer.imePreeditText.isEmpty || st.replyDraft.isSome)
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
        ({ base with
           contacts := contacts
           activeContactId := activeCid
           notificationTarget := target
           threadAnchor :=
             if opening then
               if msgs.getLast?.any (·.id == target) then none
               else (msgs.find? (·.id == target)).map fun m => (m.id, 0)
             else if activeChanged then none else st.threadAnchor
           threadScrollPx := if opening || activeChanged then 0 else st.threadScrollPx
           messages := msgs
           bridges := bridges
           mobileSmsConnected := smsConnected
           pendingSmsCount := pendingSms
           composerChannel := nextChan
           manualChannel := keepManual
           localSends := reconcileSends st.localSends msgs
           selection := if opening then base.selection else nextSel
           syncing := false
           statusBanner := jStr j "last_error" "" }, true)

-- =============================================================================
-- 2. JSON-RPC Request Builders & `relay-locald` Auto-Launcher
-- =============================================================================

private def jNum (n : Nat) : Json := .num { mantissa := Int.ofNat n }

def mkRpcPing : Json := Json.mkObj [("op", .str "ping")]

def mkRpcSnapshot (activeCid : Nat := 0) : Json :=
  Json.mkObj [("op", .str "snapshot"), ("consume_notification", .bool true), ("active_contact_id", jNum activeCid)]

def mkRpcSync (activeCid : Nat := 0) (lookback24h : Bool := false) : Json :=
  Json.mkObj [
    ("op", .str "sync"), ("consume_notification", .bool true),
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
    (replyMsgId : Nat := 0) (tags : List SignalTag := []) : Json :=
  Json.mkObj [
    ("op", .str "send"),
    ("mentions", .arr (tags.toArray.map fun t => Json.mkObj [
      ("start", jNum t.start), ("handle", .str t.handle), ("recipient", .str t.recipient)])),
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

def mkRpcSendMedia (cid : Nat) (ch : Channel) (filePath caption : String) (preview : String := "") : Json :=
  Json.mkObj [
    ("op", .str "send_media"),
    ("contact_id", jNum cid),
    ("channel", .str ch.code),
    ("file_path", .str filePath),
    ("preview", .str preview),
    ("caption", .str caption)
  ]

/-- Load a 4-byte LE `(w: u16, h: u16)` + premultiplied RGBA8 cache file written by `relay-locald`. -/
private def decodeRgba (bytes : ByteArray) : Option RasterImage := do
    if bytes.size < 8 then none
    let w : Nat := bytes[0]!.toNat + bytes[1]!.toNat * 256
    let h : Nat := bytes[2]!.toNat + bytes[3]!.toNat * 256
    let needed := w * h * 4
    if w == 0 || h == 0 || bytes.size < 4 + needed then none
    return { width := w, height := h, rgba := bytes.extract 4 (4 + needed), generation := 1 }
def loadRgbaFile (path : String) : IO (Option RasterImage) := do
  if path.isEmpty then return none
  try
    return decodeRgba (← IO.FS.readBinFile path)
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

@[extern "relay_player"]
opaque playerStep (action : UInt32) (path : @& String) (targetMs : UInt32 := 0) : IO ByteArray

@[extern "relay_player_property"]
opaque playerProperty (key : UInt32) : IO UInt32

structure Viewer where
  playback : Ui.Playback := {}
  hideAt : Nat := 0
  targetMs : Nat := 0
  video : Bool
  source : String
  frame : Option RasterImage := none
  loading : Bool := true
  failed : Bool := false
  action : UInt32 := 0
  deriving Inhabited

structure TextPress where
  target : Nat
  x : Int
  y : Int
  ms : Nat
  count : Nat
  deriving Inhabited

def TextPress.near (p : TextPress) (x y : Int) : Bool :=
  (p.x - x).natAbs <= pxToSub 4 && (p.y - y).natAbs <= pxToSub 4

inductive ScrollTarget where
  | thread | roster | composer
  deriving BEq, Inhabited

instance : Inhabited ShellControllerState := ⟨{}⟩

structure WindowApp where
  restoreComposerFocus : Bool := false
  shellCtrl : ShellControllerState := {}
  textPress : Option TextPress := none
  messageLines : Array Ui.MessageLine := #[]
  messageRange : Option Ui.MessageRange := none
  selectingMessage : Bool := false
  viewer : Option Viewer := none
  viewerGeneration : Nat := 1000000000
  ui : RelayState
  mods : UInt32 := 0
  eventNowMs : Nat := 0
  scrollAt : Nat := 0
  scrollFrame : Nat := 0
  scrollVelocity : Float := 0
  scrollRest : Int := 0
  scrollTarget : ScrollTarget := .thread
  coasting : Bool := false
  thumbUntil : Nat := 0
  pointerInside : Bool := false
  lastDivClickMs : Nat := 0
  lastSyncPollMs : Nat := 0
  snapshotTask : Option (Nat × Task (Except IO.Error String)) := none
  revision : String := ""
  tailClient : String := ""
  threadTail : Option (Nat × Nat) := none
  followStartMs : Nat := 0
  followDistance : Nat := 0
  pendingRpcs : List Json := []
  mentionTask : Option (Nat × Channel × Task (Except IO.Error String)) := none
  noteTask : Option (String × String × Task (Except IO.Error String)) := none
  lastNotePoll : Nat := 0
  editTask : Option (Json × Task (Except IO.Error String)) := none
  reacting : Option (Nat × Task (Except IO.Error String)) := none
  sending : Option (Nat × Task (Except IO.Error String)) := none
  pendingOpenUrl : Option String := none
  pendingOpenMedia : Option String := none
  pendingSaveMedia : Option String := none
  pendingAttachPick : Nat := 0
  favoriteDirty : Bool := false
  favoriteSearch : Option Nat := none
  favoriteTask : Option (Nat × Task (Except IO.Error String)) := none
  pasteRequested : Bool := false
  pendingCopy : Option String := none
  editorRows : List EditorRow := []
  editorHeight : Nat := 18
  picking : Option (Nat × Task (Except IO.Error String)) := none
  atlas : ImageAtlas := {}
  /-- Last logical pointer position, used to anchor the `•••` thread menu & route scroll events. -/
  pointerX : Int := 0
  pointerY : Int := 0
  deriving Inhabited

private def followThread (w : WindowApp) (chatW nowMs : Nat) : WindowApp := Id.run do
  let st := w.ui
  let last := (Ui.threadMessages st).getLast?
  let client := (last.map (·.clientId)).getD ""
  let tail := last.map fun m => (m.contactId, m.id)
  let mut distance := w.followDistance
  let mut start := w.followStartMs
  if st.threadAnchor.isSome || w.threadTail.map Prod.fst != tail.map Prod.fst then
    distance := 0
  else if tail != w.threadTail && (client.isEmpty || client != w.tailClient) then
    if let some (_, previous) := w.threadTail then
      let theme := resolveTheme .operational (if st.isDark then .dark else .light) (frosted := true)
      let added := Ui.appendedHeight st theme w.atlas.lookup chatW previous
      if added > 0 then
        distance := min 240 (st.threadScrollPx + added)
        start := nowMs
  let remaining := 160 - (nowMs - start)
  let gap := distance * remaining * remaining / (160 * 160)
  return { w with threadTail := tail, tailClient := client, followStartMs := start
                  followDistance := if gap == 0 then 0 else distance
                  ui := { st with threadScrollPx := gap } }

private def iconDir : IO System.FilePath := do
  let sheet := System.FilePath.mk ((← IO.getEnv "RELAY_REACTIONS").getD ".lake/reactions.rgba")
  return (sheet.parent.getD ".") / "favorites"

private def searchIcons (dark : Bool) : IO String := do
  let names ← IO.FS.readFile ((← iconDir) / "names")
  let fg := if dark then "f4f4f5ff" else "111318ff"
  let accent := if dark then "86aee4ff" else "2d6fd1ff"
  let out ← IO.Process.output { cmd := "fuzzel", args := #[
    "--config=/dev/null", "--dmenu", "--only-match", "--prompt=Favorite icon  ",
    "--lines=9", "--width=34", "--override=main.font=IBM Plex Sans:size=12", "--layer=overlay",
    "-b", if dark then "1c1c1eff" else "ffffffff", "-t", fg, "-S", fg, "-m", accent, "-M", accent,
    "-s", if dark then "343438ff" else "eceef2ff", "-C", if dark then "454545ff" else "dce0e6ff"] } names
  if out.exitCode == 2 then return ""
  if out.exitCode != 0 then throw <| IO.userError "Emoji search unavailable"
  return (out.stdout.trimAscii.toString.splitOn " ").headD ""

private def encodeIcons (icons : List (Nat × String)) : String :=
  Json.compress (Json.mkObj [("icons", .arr (icons.toArray.map fun (cid, icon) =>
    Json.mkObj [("id", jNum cid), ("icon", .str icon)]))])

private def decodeIcons (raw : String) : List (Nat × String) :=
  (jArr ((Json.parse raw).toOption.getD Json.null) "icons").toList.filterMap fun row =>
    let icon := jStr row "icon"
    if icon.isEmpty || icon.contains "/" || icon.length > 64 then none else some (jNat row "id", icon)

private def setFavoriteIcon (w : WindowApp) (cid : Nat) (icon : String) : WindowApp :=
  let others := w.ui.favoriteIcons.filter (·.1 != cid)
  let icons := if icon == "❤️" then others else (cid, icon) :: others
  { w with favoriteDirty := true, ui := { w.ui with favoriteIcons := icons } }

private def loadFavoriteIcons (a : ImageAtlas) (st : RelayState) : IO ImageAtlas := do
  let mut atlas := a
  let icons := (if st.favoriteTarget.isSome then Ui.favoriteChoices else []) ++ st.favoriteIcons.map Prod.snd
  for icon in icons do
    let key := "favorite:" ++ icon
    if icon != "❤️" && (atlas.lookup key).isNone then
      if let some img ← loadRgbaFile ((← iconDir) / (icon ++ ".rgba")).toString then
        atlas := atlas.insert key img
  return atlas

private def loadReactionSheet (atlas : ImageAtlas) : IO ImageAtlas := do
  if (atlas.lookup "relay:reactions").isSome then return atlas
  let path := (← IO.getEnv "RELAY_REACTIONS").getD ".lake/reactions.rgba"
  if let some img ← loadRgbaFile path then
    return atlas.insert "relay:reactions" img
  return atlas

/-- Incrementally pack any newly-synced avatar or media `.rgba` files into the single GPU atlas. -/
private def syncImageCache (w : WindowApp) : IO (WindowApp × Bool) := do
  let initial := w.atlas.generation
  let w := { w with atlas := ← loadFavoriteIcons (← loadReactionSheet w.atlas) w.ui }
  let mut paths : List String := []
  for file in w.ui.draftFiles do
    if !file.preview.isEmpty && (w.atlas.lookup file.preview).isNone then
      paths := file.preview :: paths
  for c in w.ui.contacts do
    if !c.avatarPath.isEmpty && (w.atlas.lookup c.avatarPath).isNone then
      paths := c.avatarPath :: paths
  for m in w.ui.messages ++ w.ui.localSends.map (·.message) do
    if m.mediaPath.endsWith ".rgba" && (w.atlas.lookup m.mediaPath).isNone then
      paths := m.mediaPath :: paths
  if paths.isEmpty then return (w, initial != w.atlas.generation)
  let mut atlas := w.atlas
  let mut loadedAny := initial != w.atlas.generation
  for p in paths.reverse do
    if (atlas.lookup p).isNone then
      if let some img ← loadRgbaFile p then
        atlas := atlas.insert p img
        loadedAny := true
  return ({ w with atlas := atlas }, loadedAny)

private def openAttachment (w : WindowApp) (path : String) : IO WindowApp := do
  let video := Ui.videoPath path
  let rgba := path.endsWith ".rgba"
  if !rgba && !video && ![".jpg", ".jpeg", ".png", ".webp", ".gif", ".avif", ".bmp"].any (fun ext => path.toLower.endsWith ext) then
    try
      let _ ← IO.Process.spawn { cmd := "xdg-open", args := #[path], stdin := .null, stdout := .null, stderr := .null }
    catch _ => pure ()
    return w
  let mut source := path
  if rgba then
    let stem := (path.dropEnd 5).toString
    for ext in [".orig.jpg", ".orig.png", ".orig.webp"] do
      if ← System.FilePath.pathExists (stem ++ ext) then
        source := stem ++ ext
        break
  let fallback ← if rgba then loadRgbaFile path else pure none
  let native := !source.endsWith ".rgba"
  let gen := w.viewerGeneration + 1
  let frame := fallback.map fun img => { img with generation := gen }
  let viewer : Viewer := {
    video, source, frame, loading := native, failed := !native && fallback.isNone
    action := if native then 1 else 0 }
  return { w with viewer := some viewer, viewerGeneration := gen, coasting := false }

private def pollViewer (w : WindowApp) : IO (WindowApp × Bool) := do
  let some v := w.viewer | return (w, false)
  if v.action == 2 then
    let _ ← playerStep 2 ""
    return ({ w with viewer := none }, true)
  if v.failed || (v.action == 0 && !v.video && v.frame.isSome && !v.loading) then return (w, false)
  let bytes ← playerStep v.action v.source v.targetMs.toUInt32
  let mut next := { v with action := 0 }
  if v.video && v.playback.visible then
    let now ← IO.monoMsNow
    let deadline := if v.hideAt == 0 then now + 2200 else v.hideAt
    let paused := (← playerProperty 2) != 0
    let duration := (← playerProperty 1).toNat
    let position := (← playerProperty 0).toNat
    let visible := paused || v.playback.dragging || v.playback.hover.isSome || now < deadline
    next := { next with hideAt := deadline, playback := { v.playback with paused, duration, position, visible } }
  if bytes.isEmpty then return ({ w with viewer := some next }, next.playback != v.playback)
  let gen := w.viewerGeneration + 1
  let img := (decodeRgba bytes).map fun f => { f with generation := gen }
  let frame := img.orElse fun _ => v.frame
  return ({ w with viewerGeneration := gen
                   viewer := some { next with frame, failed := frame.isNone, loading := false } }, true)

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
  else if it.id == "filter:alerts" then
    { w with ui := reduce st (.selectFilter .alerts) }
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
  if it.id == "copy-selection" then
    { w with ui := st, pendingCopy := w.messageRange.bind (·.copy? st) }
  else if it.id.startsWith "copy-message:" then
    let mid := (it.id.drop "copy-message:".length).toString.toNat?
    { w with ui := st, pendingCopy := mid.bind (Ui.messageCopyText? st) }
  else if it.id.startsWith "edit:" then
    let mid := ((it.id.drop 5).toString.toNat?).getD 0
    match st.messages.find? (fun m => m.id == mid && m.contactId == cid && m.canEdit) with
    | some m =>
      { w with ui := { st with
        editing := some (m, st.composer, st.replyDraft), replyDraft := none
        composer := relayComposer.insertText m.body, selectionAnchor := none, composerFocused := true, fileError := none } }
    | none => { w with ui := st }
  else if it.id == "ctx:vu" then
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
  else if it.id == "ctx:icon" then
    { w with ui := { st with favoriteTarget := some cid, hoveredHitId := none } }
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
  else if it.id == "ctx:hide" then
    let hidden := !(activeContact? st).any (·.isHidden)
    let contacts := st.contacts.map fun c => if c.id == cid then { c with isHidden := hidden } else c
    enqueueRpc { w with ui := { st with contacts } } (Json.mkObj [
      ("op", .str "set_hidden"), ("contact_id", jNum cid), ("hidden", .bool hidden)])
  else if it.id == "ctx:archive" then
    enqueueRpc { w with ui := reduce st (.toggleArchive cid) } (mkRpcSetArchived (selectedContactNats st) true)
  else if it.id.startsWith "media:open:" then
    { w with ui := st, pendingOpenMedia := some ((it.id.drop 11).toString) }
  else if it.id.startsWith "media:save:" then
    { w with ui := st, pendingSaveMedia := some ((it.id.drop 11).toString) }
  else
    { w with ui := st }

private def noteAction (w : WindowApp) (action : String) : WindowApp :=
  let st := w.ui
  let cid := st.activeContactId
  if action == "record" then
    if cid == 0 || st.note.isSome || st.composerChannel == .sms || st.replyDraft.isSome ||
       w.picking.isSome || w.pendingAttachPick != 0 || st.draftFiles.any (·.contactId == cid) then w
    else { w with ui := { st with note := some { cid }, fileError := none, manualChannel := true } }
  else match st.currentNote with
  | none => w
  | some n =>
    if !n.action.isEmpty || (n.recording && action != "stop" && action != "discard") then w
    else if action == "send" && (st.composerChannel == .sms || st.replyDraft.isSome) then
      { w with ui := { st with fileError := some (cid, "Clear reply and choose Telegram, Signal or WhatsApp") } }
    else if action == "transcribe" && n.included then
      { w with ui := { (reduce st (.setComposerText n.beforeText)) with
                        note := some { n with included := false }, fileError := none } }
    else
      let next := { n with action, sendChannel := st.composerChannel, sendText := st.composer.text }
      { w with ui := { st with note := some next, fileError := none } }

private def finishNote (st : RelayState) (n : VoiceDraft) (action caption : String) (j : Json) : RelayState :=
  let ok := jBool j "ok"
  let err := jStr j "error" (if ok then "" else if action == "send" then
    "Delivery unconfirmed. Check before retrying." else "Voice note unavailable")
  let error := if err.isEmpty then none else some (n.cid, err)
  let current := st.activeContactId == n.cid
  let text := if current then st.composer.text else (st.savedDrafts.lookup n.cid).getD ""
  let updateText := fun (t : String) =>
    if current then reduce st (.setComposerText t)
    else { st with savedDrafts := (n.cid, t) :: st.savedDrafts.filter (·.1 != n.cid) }
  let next := { n with action := if action == "status" then n.action else ""
                       recording := jBool j "recording" false
                       duration := jNat j "duration_ms" n.duration
                       position := jNat j "position_ms" n.position
                       peaks := if (jArr j "waveform").isEmpty then n.peaks else voicePeaks j
                       playing := jBool j "playing" false }
  if !ok then
    let gone := action == "record" || action == "stop" || jBool j "expired" || (action == "status" && n.recording)
    { st with note := if gone then none else some next, fileError := error }
  else if action == "send" || action == "discard" then
    let base := if action == "discard" && n.included then updateText n.beforeText
                else if action == "send" && !jBool j "keep_text" && text == caption then updateText ""
                else st
    { base with note := none, fileError := error }
  else if action == "transcribe" then
    let full := (if text.isEmpty then "" else text ++ "\n") ++ jStr j "text"
    { (updateText full) with note := some { next with included := true, beforeText := text }, fileError := none }
  else
    { st with note := some { next with key := jStr j "key" n.key }
              fileError := if action == "status" && error.isNone then st.fileError else error }

private def pollNote (w : WindowApp) (sockPath : String) (now : Nat) : IO (WindowApp × Bool) := do
  let some n := w.ui.note | return (w, false)
  if let some (action, caption, task) := w.noteTask then
    unless ← IO.hasFinished task do return (w, false)
    let j := (Json.parse (task.get.toOption.getD "")).toOption.getD Json.null
    let ui := finishNote w.ui n action caption j
    let changed := action != "status" || ui.note != w.ui.note || ui.fileError != w.ui.fileError
    return ({ w with ui, noteTask := none, lastSyncPollMs := if action == "send" then 0 else w.lastSyncPollMs }, changed)
  let action := if !n.action.isEmpty then n.action
    else if n.recording && n.cid != w.ui.activeContactId then "stop"
    else if (n.recording || n.playing) && now - w.lastNotePoll >= (if n.recording then 40 else 500) then "status"
    else ""
  if action.isEmpty then return (w, false)
  let caption := if action == "send" then n.sendText else ""
  let req := Json.mkObj [("op", .str "voice_draft"), ("durable", .bool true), ("action", .str action), ("contact_id", jNum n.cid),
    ("key", .str n.key), ("position_ms", jNum n.seekTo), ("channel", .str n.sendChannel.code), ("caption", .str caption)]
  let task ← IO.asTask (prio := .dedicated) (callLocald sockPath req (if action == "transcribe" then 510000 else 110000))
  let next := if action == "status" then n else { n with action }
  return ({ w with ui := { w.ui with note := some next }, lastNotePoll := now,
                   noteTask := some (action, caption, task) }, action != "status")

private def triggerComposerSend (w : WindowApp) : WindowApp :=
  let st := w.ui
  let body := st.composer.text.trimAscii.toString
  let client := fun (n : Nat) => if st.sendSession.isEmpty then "" else st.sendSession ++ "-" ++ toString n
  let files := st.draftFiles.filter (·.contactId == st.activeContactId)
  if st.activeContactId == 0 || !st.composer.imePreeditText.isEmpty then w
  else if let some (m, _, _) := st.editing then
    if st.savingEdit || m.contactId != st.activeContactId || body.isEmpty || body == m.body.trimAscii.toString then w
    else enqueueRpc { w with ui := { st with savingEdit := true, fileError := none } } (Json.mkObj [
      ("op", .str "edit"), ("message_id", jNum m.id), ("contact_id", jNum m.contactId),
      ("original", .str m.body), ("text", .str body)])
  else if st.currentNote.isSome then noteAction w "send"
  else if !files.isEmpty then
    if st.composerChannel == .sms then
      { w with ui := { st with fileError := some (st.activeContactId, "Choose Telegram, Signal or WhatsApp") } }
    else
      let lastId := st.messages.foldl (fun n msg => max n msg.id) 0
      let sends := files.zipIdx.map fun (file, i) =>
        let caption := if i == 0 then body else ""
        let name := (file.path.splitOn "/").getLast?.getD "Attachment"
        let m : ChatMessage := {
          clientId := client (st.nextLocalMsgId + i), timestampMs := st.wallMs, timeLabel := formatTimestampLabel st.wallMs
          id := st.nextLocalMsgId + i, contactId := file.contactId, channel := st.composerChannel
          body := if caption.isEmpty then (if file.preview.isEmpty then "📄 " else "📷 ") ++ name else caption
          mediaPath := if file.preview.isEmpty then file.path else file.preview, sender := "Thomas", isOutgoing := true, delivery := .pending }
        ({ message := m, reply := none, afterId := lastId, attachment := some (file, caption) } : LocalSend)
      { w with ui := { st with
        draftFiles := st.draftFiles.filter (·.contactId != st.activeContactId)
        tags := [], composer := clearedComposer st.composer, selectionAnchor := none, fileError := none
        localSends := st.localSends ++ sends, nextLocalMsgId := st.nextLocalMsgId + sends.length
        manualChannel := false } }
  else if body.isEmpty then w
  else
    let m : ChatMessage := {
      clientId := client (st.nextLocalMsgId), timestampMs := st.wallMs, timeLabel := formatTimestampLabel st.wallMs
      id := st.nextLocalMsgId, contactId := st.activeContactId, channel := st.composerChannel
      body, sender := "Thomas", isOutgoing := true, delivery := .pending
      replyToSender := st.replyDraft.map (·.sender) |>.getD ""
      replyToText := st.replyDraft.map (·.snippet) |>.getD "" }
    let lastId := st.messages.foldl (fun n msg => max n msg.id) 0
    let leading := st.composer.text.length - st.composer.text.trimAsciiStart.toString.length
    let tags := (st.tags.filter (·.channel == m.channel)).map fun t => { t with start := t.start - leading }
    let item : LocalSend := { message := m, tags, reply := st.replyDraft, afterId := lastId }
    { w with ui := { st with
      localSends := st.localSends ++ [item]
      tags := [], selectionAnchor := none, composer := clearedComposer st.composer
      nextLocalMsgId := m.id + 1
      replyDraft := none
      manualChannel := false } }

private def finishSend (st : RelayState) (id : Nat) (raw : String) : RelayState :=
  let response := (Json.parse raw).toOption
  let rowId := response.map (fun j => if jBool j "ok" false then jNat j "message_row_id" else 0) |>.getD 0
  let accepted := response.any (fun j => jBool j "accepted")
  let failed := response.any (fun j => !jBool j "ok" true)
  let sends := st.localSends.map fun item =>
    if item.message.id != id then item else
    { item with rowId, message := { item.message with delivery := if failed then .failed else if accepted then .pending else .unconfirmed } }
  let next := { st with localSends := sends }
  -- A delayed response must not reopen an old conversation or replace its draft.
  if response.any (fun j => jNat j "active_contact_id" == st.activeContactId) then
    (applySnapshotJson next raw).1
  else next

private def restoreSend (st : RelayState) : RelayState :=
  if st.draftFiles.any (·.contactId == st.activeContactId) || !st.composer.text.isEmpty || !st.composer.imePreeditText.isEmpty || st.replyDraft.isSome then st
  else match st.localSends.find? (fun item => item.message.contactId == st.activeContactId &&
      (item.message.delivery == .failed || item.message.delivery == .unconfirmed)) with
    | none => st
    | some item =>
      { st with
        tags := item.tags, composer := st.composer.insertText ((item.attachment.map Prod.snd).getD item.message.body)
        draftFiles := st.draftFiles ++ (item.attachment.map Prod.fst).toList
        composerFocused := true
        replyDraft := item.reply
        composerChannel := item.message.channel
        manualChannel := true
        localSends := st.localSends.filter (·.message.id != item.message.id) }

private def stepHitActivate (w : WindowApp) (hid : Nat) : WindowApp :=
  let st := w.ui
  let shift := (w.mods &&& 1) != 0
  let cmd := (w.mods &&& 2) != 0 || (w.mods &&& 8) != 0
  if let some cid := st.favoriteTarget then
    let closed := { w with ui := { st with favoriteTarget := none, hoveredHitId := none } }
    if hid == Ui.widFavoriteMore then { closed with favoriteSearch := some cid }
    else if hid >= Ui.widFavoriteBase then
      match Ui.favoriteChoices[hid - Ui.widFavoriteBase]? with
      | some icon => setFavoriteIcon closed cid icon
      | none => closed
    else closed
  else if let some mid := st.reactionTarget then
    let closed := { w with ui := { st with reactionTarget := none, hoveredHitId := none } }
    if hid == Ui.widMoreReactions then
      { w with ui := { st with moreReactions := true, hoveredHitId := none } }
    else if hid >= Ui.widReactionBase then
      match (Ui.reactionChoices st)[hid - Ui.widReactionBase]?,
          st.messages.find? (fun m => m.id == mid && m.contactId == st.activeContactId) with
      | some emoji, some m =>
        let existing := m.reactions.find? (fun r => r.mine && Ui.normalizedEmoji r.emoji == Ui.normalizedEmoji emoji)
        enqueueRpc closed (mkRpcReact mid ((existing.map (·.emoji)).getD emoji) existing.isSome)
      | _, _ => closed
    else closed
  else if hid >= Ui.widMentionBase && hid < Ui.widMentionBase + 4 then
    let selected := st.mentionIndex % st.mentionMatches.length
    { w with ui := st.pickMention (selected - selected % 4 + (hid - Ui.widMentionBase)) }
  else if hid == topbarToggleHitId then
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
  else if hid == Ui.widRetryFailed then
    match st.messages.find? (fun m => m.delivery == .failed && !m.clientId.isEmpty && m.contactId == st.activeContactId) with
    | none => w
    | some m => enqueueRpc w (Json.mkObj [("op", .str "retry"), ("contact_id", jNum m.contactId),
        ("client_message_id", .str m.clientId)])
  else if hid == Ui.widRestoreSend then
    { w with ui := restoreSend st }
  else if hid == Ui.widSendBtn || hid == Ui.widSendNote then
    triggerComposerSend w
  else if hid == Ui.widCancelEdit then
    { w with ui := st.endEdit }
  else if hid == Ui.widCancelReply then
    { w with ui := reduce st .cancelReply }
  else if hid == Ui.widRecord then noteAction w "record"
  else if hid == Ui.widStopRecording then noteAction w "stop"
  else if hid == Ui.widPreviewNote then noteAction w "preview"
  else if hid == Ui.widIncludeText then noteAction w "transcribe"
  else if hid == Ui.widDiscardNote then noteAction w "discard"
  else if hid == Ui.widAttachFile then
    if st.currentNote.isSome || w.picking.isSome then w
    else { w with pendingAttachPick := st.activeContactId }
  else if hid >= Ui.widRemoveFile && hid < Ui.widRemoveFile + 3 then
    let files := st.draftFiles.filter (·.contactId == st.activeContactId)
    match files[hid - Ui.widRemoveFile]? with
    | some file =>
      { w with ui := { st with draftFiles := st.draftFiles.erase file, fileError := none } }
    | none => w
  else if hid >= Ui.widMsgLinkBase then
    match (Ui.threadMessages st).find? (·.id == Ui.linkMessage hid) with
    | some m => { w with pendingOpenUrl := Ui.linkForHit? m hid }
    | none => w
  else if hid >= Ui.widVoiceSeek && hid < Ui.widVoiceText then
    w -- The pointer release commits the seek, including drags outside the track.
  else if hid >= Ui.widVoicePlay then
    let transcript := hid >= Ui.widVoiceText
    let mid := hid - (if transcript then Ui.widVoiceText else Ui.widVoicePlay)
    if st.messages.any (fun m => m.id == mid && m.voice && m.contactId == st.activeContactId) then
      enqueueRpc w (Json.mkObj [("op", .str (if transcript then "transcribe" else "play_voice")),
        ("contact_id", jNum st.activeContactId), ("message_id", jNum mid)])
    else w
  else if hid >= Ui.widMsgMediaBase then
    let mid := hid - Ui.widMsgMediaBase
    match (Ui.threadMessages st).find? (·.id == mid) with
    | some m =>
      let draft := st.localSends.find? (·.message.id == mid) >>= (·.attachment)
      let path := (draft.map (·.1.path)).getD m.mediaPath
      if !path.isEmpty then { w with pendingOpenMedia := some path } else w
    | none => w
  else if hid >= Ui.widMsgReactBase then
    let mid := hid - Ui.widMsgReactBase
    { w with ui := { st with reactionTarget := some mid, moreReactions := false } }
  else if hid >= Ui.widMsgReplyBase then
    let mid := hid - Ui.widMsgReplyBase
    match st.messages.find? (·.id == mid) with
    | some m => { w with ui := reduce st (.startReply m.id m.sender m.body) }
    | none => w
  else if hid >= Ui.widMsgRowBase then
    -- Hover-only bubble row: no click action, it exists so Reply / React can appear on hover.
    w
  else if hid > Ui.widRosterBase then
    let cid := hid - Ui.widRosterBase
    let st' := reduce st (.selectRosterRow (toString cid) shift cmd)
    if shift || cmd then { w with ui := st' }
    else enqueueRpc { w with ui := st' } (mkRpcSelectContact cid)
  else
    w

-- Restore real keyboard focus after a frame evicts the editor or a chat is reselected.
private def relayFocusChange (before after : WindowApp) (ev : Event) : Option Nat :=
  let blocked (w : WindowApp) := w.viewer.isSome || w.ui.kitContextMenu.isSome ||
    w.ui.currentNote.any (·.recording) || w.ui.reactionTarget.isSome || w.ui.favoriteTarget.isSome
  if after.ui.kitPalette.isOpen then
    if !before.ui.kitPalette.isOpen || (ev matches .windowFocus true) then some Ui.widSearchInput else none
  else if blocked after then none
  else if before.ui.kitPalette.isOpen || blocked before ||
      (!before.ui.mentionDismissed && after.ui.mentionDismissed) then some Ui.widComposerInput
  else match ev with
    | .activate _ | .windowFocus true => some Ui.widComposerInput
    | .time 0 => if after.restoreComposerFocus then some Ui.widComposerInput else none
    | _ => none

private def moveScroll (w : WindowApp) (width height : Nat) (delta : Int) : WindowApp :=
  if w.scrollTarget == .composer then
    let buf := w.ui.composer
    let content := Ui.editorContentHeight w.editorRows
    let viewport := pxToSub w.editorHeight
    let top := Ui.draftTop w.editorRows w.editorHeight buf
    let next := scrollStep content viewport top delta
    -- Typing clears wheelTop and returns control to caret reveal, even mid-fling.
    if next == top || (w.coasting && buf.wheelTop.isNone) then
      { w with coasting := false }
    else
      { w with ui := { w.ui with composer := { buf with wheelTop := some next } } }
  else
    let acc := w.scrollRest + delta
    let step := acc / subPerPx
    let w := { w with scrollRest := acc - step * subPerPx }
    if step == 0 then w
    else if w.scrollTarget == .roster then
      let listH := height - (130 + if w.ui.selection.selected.length > 1 then 34 else 0)
      let limit := (visibleContacts w.ui).length * 54 - listH
      let pos := min limit w.ui.rosterScrollPx
      let next := min limit (Int.ofNat pos + step).toNat
      { w with ui := { w.ui with rosterScrollPx := next }, coasting := w.coasting && pos != next }
    else
      let theme := resolveTheme .operational (if w.ui.isDark then .dark else .light) (frosted := true)
      let anchor := Ui.scrollThread w.ui theme w.atlas.lookup
        (max 1 (width - w.ui.shellLayout.effectiveSidebarWidthPx)) height step w.editorHeight
      { w with ui := { w.ui with threadAnchor := anchor, threadScrollPx := 0 }
               followDistance := 0, coasting := w.coasting && anchor != w.ui.threadAnchor }

private def advanceScroll (w : WindowApp) (width height now : Nat) : WindowApp := Id.run do
  let mut w := w
  if w.coasting && now > w.scrollFrame then
    let dt := Float.ofNat (min 64 (now - w.scrollFrame))
    let v := w.scrollVelocity * Float.exp (-dt / 380.0)
    let delta := (w.scrollVelocity * dt * 64.0).toInt64.toInt
    w := moveScroll { w with scrollVelocity := v, coasting := v.abs >= 0.012 } width height delta
  let untilMs := if w.scrollTarget == .roster && (w.coasting || w.thumbUntil == 1) then now + 800 else w.thumbUntil
  let hover := w.pointerInside && w.pointerX < Int.ofNat w.ui.shellLayout.effectiveSidebarWidthPx
  return { w with scrollFrame := now, thumbUntil := untilMs, ui := { w.ui with rosterThumb := hover || now < untilMs } }

private def editDraft (w : WindowApp) (sym mods : UInt32) : Option WindowApp := Id.run do
  let st := w.ui
  let buf := st.composer
  if !buf.imePreeditText.isEmpty then return none
  let (a, b) := st.editorRange
  let shift := mods &&& 1 != 0
  let primary := mods &&& 10 != 0
  let move := fun (pos : Nat) (anchor : Option Nat) =>
    { st with selectionAnchor := anchor, composer := { buf with
      cursorOffset := pos, imePreeditOffset := pos, preferredX := none, wheelTop := none } }
  if primary && sym == 0x61 then
    return some { w with ui := move buf.text.length (some 0) }
  if primary && (sym == 0x63 || sym == 0x78) then
    if a == b then return some w
    let txt := ((buf.text.drop a).take (b-a)).toString
    let ui := if sym == 0x78 then reduce st (.setComposer (st.replaceSelection "")) else st
    return some { w with ui, pendingCopy := some txt }
  if a != b && (sym == 0xff08 || sym == 0xffff) then
    return some { w with ui := reduce st (.setComposer (st.replaceSelection "")) }
  if a != b && !shift && !primary && (sym == 0xff51 || sym == 0xff53) then
    return some { w with ui := move (if sym == 0xff51 then a else b) none }
  let nav := 0xff50 <= sym && sym <= 0xff54 || sym == 0xff57
  let anchor := if shift && nav then some (st.selectionAnchor.getD buf.cursorOffset) else none
  if primary && (sym == 0xff52 || sym == 0xff54) then
    return some { w with ui := move (if sym == 0xff52 then 0 else buf.text.length) anchor }
  let key := if primary && sym == 0xff51 then 0xff50 else if primary && sym == 0xff53 then 0xff57 else sym
  let buf := { buf with maxPillLines := max 1 (w.editorHeight / 18) }
  match buf.editKey? key (if nav then 0 else mods) w.editorRows with
  | some next => return some { w with ui := { st.updateDraft next with selectionAnchor := anchor } }
  | none => return none

private def scrubVoice (w : WindowApp) (hits : List (Nat × Rect)) (mid : Nat) (x : Int)
    (commit : Bool) : WindowApp := Id.run do
  let cleared := { w with ui := { w.ui with voiceScrub := none } }
  let some (_, r) := hits.find? (·.1 == Ui.widVoiceSeek + mid) | return cleared
  if mid == 0 then
    let some n := w.ui.currentNote | return cleared
    if n.recording || !n.action.isEmpty then return cleared
    let ms := min (n.duration - 1) ((x - r.x).toNat * n.duration / max 1 r.w.toNat)
    if commit then
      return { cleared with ui := { cleared.ui with note := some { n with action := "seek", seekTo := ms } } }
    return { w with ui := { w.ui with voiceScrub := some (0, ms) } }
  let some m := w.ui.messages.find? (fun m => m.id == mid && m.voice && m.contactId == w.ui.activeContactId)
    | return cleared
  let ms := min (m.durationMs - 1) ((x - r.x).toNat * m.durationMs / max 1 r.w.toNat)
  if commit then
    return enqueueRpc cleared (Json.mkObj [("op", .str "seek_voice"), ("contact_id", jNum m.contactId),
      ("message_id", jNum mid), ("position_ms", jNum ms)])
  return { w with ui := { w.ui with voiceScrub := some (mid, ms) } }

private def textPress (w : WindowApp) (target : Nat) (x y : Int) : TextPress :=
  let count := match w.textPress with
    | some last =>
      if w.mods &&& 1 == 0 && last.target == target && last.near x y && last.count < 3 &&
          last.ms > 0 && last.ms <= w.eventNowMs && w.eventNowMs - last.ms <= 400 then last.count + 1
      else 1
    | none => 1
  { target, x, y, ms := w.eventNowMs, count }

-- Keep the word/line range through the synthetic activation and button-up.
private def pointDraft (w : WindowApp) (hits : List (Nat × Rect)) (px py : Int)
    (start : Bool) : WindowApp := Id.run do
  let st := w.ui
  let buf := { st.composer with selectionAnchor := st.selectionAnchor }
  if !buf.imePreeditText.isEmpty || st.kitPalette.isOpen then return w
  let some (_, pill) := hits.find? (·.1 == Ui.widComposerInput) | return w
  let top := Ui.draftTop w.editorRows w.editorHeight buf
  let (x, y) := Ui.draftPoint pill top px py
  let press := if start then some (textPress w Ui.widComposerInput px py) else w.textPress
  if !start && press.any (fun p => p.count > 1 && p.near px py) then return w
  let height := some (pxToSub w.editorHeight)
  let next := match (if start then press.map (·.count) else none) with
    | some 2 => buf.doubleClickAt w.editorRows x y
    | some 3 => buf.tripleClickAt w.editorRows x y height
    | some _ => buf.clickAt w.editorRows x y (w.mods &&& 1 != 0) height
    | none => buf.dragTo w.editorRows x y height
  let offset := Ui.editorTop w.editorRows w.editorHeight next.cursorOffset top
  return { w with textPress := press.filter (·.near px py), messageRange := none
                  ui := { st with composerFocused := true, selectionAnchor := next.selectionAnchor.filter (· != next.cursorOffset)
                                  composer := { next.clearSelection with wheelTop := if offset == 0 then none else some offset } } }

private def messageAt (w : WindowApp) (hid : Nat) (x y : Int) : Option Ui.MessageLine :=
  w.messageLines.find? fun l =>
    (hid == Ui.widMsgRowBase + l.mid || (hid >= Ui.widMsgLinkBase && Ui.linkMessage hid == l.mid)) &&
    l.clip.contains x y && x >= l.origin.x && x <= l.origin.x + l.row.widthSub

private def startMessage (w : WindowApp) (line : Ui.MessageLine) (x y : Int) : WindowApp := Id.run do
  let some text := Ui.captionFor? w.ui line.mid | return w
  let press := textPress w (Ui.widMsgRowBase + line.mid) x y
  let buf := { relayComposer with text }
  let rel := x - line.origin.x
  let next := match press.count with
    | 2 => buf.doubleClickAt [line.row] rel 0
    | 3 => buf.tripleClickAt [line.row] rel 0
    | _ => buf.clickAt [line.row] rel 0
  let anchor := next.selectionAnchor.getD next.cursorOffset
  return { w with textPress := some press, selectingMessage := true
                  ui := { w.ui with selectionAnchor := none }
                  messageRange := some ⟨line.mid, text, anchor, next.cursorOffset⟩ }

private def dragMessage (w : WindowApp) (x y : Int) : WindowApp := Id.run do
  let some sel := w.messageRange | return w
  if w.textPress.any (fun p => p.count > 1 && p.near x y) then return w
  let lines := w.messageLines.filter (·.mid == sel.mid)
  let some line := (lines.find? (fun l => y < l.clip.y + l.clip.h)).orElse (fun _ => lines.back?)
    | return w
  let pos := hitTestEditorRowX line.row (x - line.origin.x)
  return { w with textPress := w.textPress.filter (·.near x y), messageRange := some { sel with pos } }

private def stepWindowEvent (rt : Runtime.RuntimeState WindowApp)
    (w : WindowApp) (ev : Event) : WindowApp × Damage :=
  let sc := max 1 rt.wayland.scale120
  let logW : Int := Int.ofNat (max 320 ((rt.vulkan.width * 120) / sc))
  let logH : Int := Int.ofNat (max 240 ((rt.vulkan.height * 120) / sc))
  let full := some rt.viewportDeviceRect
  let theme := resolveTheme .operational (if w.ui.isDark then .dark else .light) (frosted := true)
  if let some v := w.viewer then
    let update := fun (next : Viewer) =>
      ({ w with viewer := some { next with hideAt := 0 } }, full)
    let p := { v.playback with visible := true }
    let point := fun (x y : Int) (down release : Bool) =>
      let hover := LeanUI.hitTest rt.hitRegions x y
      let dragging := p.dragging || (down && hover == some Ui.viewerSeek)
      let preview := if dragging || hover == some Ui.viewerSeek then
          (rt.hitRegions.find? (·.1 == Ui.viewerSeek)).map fun (_, r) =>
            min (p.duration - 1) ((x - r.x).toNat * p.duration / max 1 r.w.toNat)
        else none
      let playback := { p with hover, preview, dragging := dragging && !release }
      if dragging && release && preview.isSome then
        update { v with playback := { playback with preview := if hover == some Ui.viewerSeek then preview else none }
                        action := 6, targetMs := preview.getD 0 }
      else update { v with playback }
    match ev with
    | .pointerMove x y => point x y false false
    | .pointerButton x y 0x110 down => point x y down (!down)
    | .pointerLeave =>
      update { v with playback := { p with hover := none, preview := none, dragging := false,
                                            visible := p.paused } }
    | _ =>
      let action := match ev with
        | .key 0xff1b _ .pressed => 2
        | .key 0x20 _ .pressed => 3
        | .key 0xff51 _ .pressed => 4
        | .key 0xff53 _ .pressed => 5
        | .activate id =>
          if id == Ui.viewerClose then 2 else if id == Ui.viewerToggle then 3
          else if id == Ui.viewerBack then 4 else if id == Ui.viewerForward then 5 else 0
        | _ => 0
      if action == 2 || (v.video && !v.failed && action != 0 && v.action != 1 && v.action != 2) then
        update { v with action := action.toUInt32, playback := p }
      else (w, none)
  else if (w.ui.favoriteTarget.isSome || w.ui.currentNote.any (·.recording)) && !w.ui.kitPalette.isOpen &&
      (match ev with
       | .text _ | .preedit .. | .imeBatch .. | .composerReturn _ => true
       | _ => false) then (w, none)
  else
  match ev with
  | .time ms =>
    let (shell, now) := w.shellCtrl.stepClock ms.toNat
    ({ w with shellCtrl := shell, eventNowMs := now }, none)
  | .modifiers m =>
    ({ w with mods := m }, none)
  | .windowFocus false =>
    ({ w with selectingMessage := false, textPress := none, mods := 0 }, none)
  | .pointerLeave =>
    let w := { w with shellCtrl := w.shellCtrl.onBlurOrLeave
                      pointerInside := false, textPress := none, selectingMessage := false }
    if w.ui.hoveredHitId.isSome then
      ({ w with ui := { w.ui with hoveredHitId := none } }, full)
    else (w, none)
  | .pointerMove px py =>
    let lx : Int := px / subPerPx
    let ly : Int := py / subPerPx
    let w := { w with pointerX := lx, pointerY := ly, pointerInside := true }
    if w.selectingMessage then (dragMessage w px py, full)
    else if rt.pressedEntity == some Ui.widComposerInput then
      (pointDraft w rt.hitRegions px py false, full)
    else if let some (mid, _) := w.ui.voiceScrub then
      (scrubVoice w rt.hitRegions mid px false, full)
    else if let some cm := w.ui.kitContextMenu then
      let cm' := LeanUI.Kit.ContextMenu.onPointerMove cm logW logH lx ly
      ({ w with ui := { w.ui with kitContextMenu := some cm' } }, full)
    else
      let (lay', dragged) := w.ui.shellLayout.onDividerDrag lx
      -- Innermost region wins (nested Reply / React / Link buttons must beat their bubble row).
      let hovered := LeanUI.hitTest rt.hitRegions px py
      let changed := dragged || hovered != w.ui.hoveredHitId
      ({ w with ui := { w.ui with shellLayout := lay', hoveredHitId := hovered } },
       if changed then full else none)
  | .pointerButton px py btn down =>
    let lx : Int := px / subPerPx
    let ly : Int := py / subPerPx
    let w := { w with pointerX := lx, pointerY := ly, coasting := false, scrollVelocity := 0 }
    if w.ui.reactionTarget.isSome || w.ui.favoriteTarget.isSome then
      if down && (btn != 0x110 || (LeanUI.hitTest rt.hitRegions px py).isNone) then
        ({ w with ui := { w.ui with favoriteTarget := none, reactionTarget := none, hoveredHitId := none } }, full)
      else (w, none)
    else if let some cm := w.ui.kitContextMenu then
      let shell0 := { w.shellCtrl with
        contextMenuOpen := true
        paletteOpen := w.ui.kitPalette.isOpen
        modalOpen := false
        activeDividerDrag := w.ui.shellLayout.resizingDivider }
      let inside :=
        (ContextMenu.primaryRect cm logW logH).contains lx ly
          || (ContextMenu.secondaryRect cm logW logH).any (·.contains lx ly)
          || (ContextMenu.tertiaryRect cm logW logH).any (·.contains lx ly)
      if down && btn == 0x110 then
        let (shell1, tgt) := shell0.routePointerDown inside false
        match tgt with
        | .swallowed =>
          ({ w with shellCtrl := shell1, ui := { w.ui with kitContextMenu := none } }, full)
        | .overlay =>
          let (nextCm, chosen?) := LeanUI.Kit.ContextMenu.onPointerClick cm logW logH lx ly
          let w1 := { w with shellCtrl := { shell1 with contextMenuOpen := nextCm.isSome }
                             ui := { w.ui with kitContextMenu := nextCm } }
          match chosen? with
          | some it => (applyContextMenuChoice w1 it, full)
          | none => (w1, full)
        | .divider | .content => (w, none)
      else if !down && btn == 0x110 && shell0.swallowNextPointerUp then
        let (shell1, _) := shell0.routePointerUp
        ({ w with shellCtrl := shell1 }, none)
      else (w, none)
    else if btn == 0x111 && down then -- Right-click opens adaptive ContextMenu (media menu on images)
      let hovered := LeanUI.hitTest rt.hitRegions px py
      match hovered with
      | some hid =>
        if hid >= Ui.widMsgMediaBase && hid < Ui.widVoicePlay then
          let mid := hid - Ui.widMsgMediaBase
          let media := (Ui.threadMessages w.ui).find? (fun m => m.id == mid && !m.mediaPath.isEmpty)
          -- Locally queued message rows also fall in this hit ID range.
          let (cm, target) := match media with
            | some m => (Ui.buildMediaContextMenu m.mediaPath lx ly, mid)
            | none => (Ui.buildThreadContextMenu w.ui lx ly, hid - Ui.widMsgRowBase)
          let cm := Ui.withCopyMessage cm w.ui target
          ({ w with ui := { w.ui with kitContextMenu := some cm } }, full)
        else
          let st1 :=
            if hid > Ui.widRosterBase && hid < Ui.widMsgRowBase then
              let cid := hid - Ui.widRosterBase
              let cidStr := toString cid
              if w.ui.selection.isSelected cidStr && cid == w.ui.activeContactId then w.ui
              else
                let selected := reduce w.ui (.selectContact cid)
                { selected with contacts := w.ui.contacts
                                selection := if w.ui.selection.isSelected cidStr then w.ui.selection else selected.selection }
            else w.ui
          let cm := { (Ui.buildThreadContextMenu st1 lx ly) with subOpen := none }
          let mid := if hid >= Ui.widMsgLinkBase then Ui.linkMessage hid else hid - Ui.widMsgRowBase
          let cm := if hid >= Ui.widMsgRowBase then Ui.withCopyMessage cm st1 mid else cm
          let cm := if w.messageRange.any (fun sel => sel.mid == mid && (sel.copy? st1).isSome) then
              { cm with items := #[MenuItem.action "copy-selection" "Copy selection" "copy"] ++ cm.items }
            else cm
          let editable := st1.messages.any fun m =>
            m.id == mid && m.contactId == st1.activeContactId && m.canEdit && !m.voice && m.mediaPath.isEmpty
          let cm := if editable && st1.editing.isNone && !st1.savingEdit && st1.currentNote.isNone then
              { cm with items := #[MenuItem.action s!"edit:{mid}" "Edit message" "compose", MenuItem.separator] ++ cm.items }
            else cm
          ({ w with ui := { st1 with kitContextMenu := some cm } }, full)
      | none =>
        let cm := { (Ui.buildThreadContextMenu w.ui lx ly) with subOpen := none }
        ({ w with ui := { w.ui with kitContextMenu := some cm } }, full)
    else if btn == 0x110 then
      let (lay', usedDiv) := w.ui.shellLayout.onDividerButton lx down w.eventNowMs
      let hid := (LeanUI.hitTest rt.hitRegions px py).getD 0
      let line := if down && !w.ui.kitPalette.isOpen then messageAt w hid px py else none
      let w := if down && line.isNone then
          { w with messageRange := none, selectingMessage := false,
                   textPress := if hid == Ui.widComposerInput then w.textPress else none }
        else w
      if !down && w.selectingMessage then
        ({ (dragMessage w px py) with selectingMessage := false }, full)
      else if let some l := line then (startMessage w l px py, full)
      else if (if down then some hid else rt.pressedEntity) == some Ui.widComposerInput then
        (pointDraft w rt.hitRegions px py down, full)
      else if !down && w.ui.voiceScrub.isSome then
        (scrubVoice w rt.hitRegions (w.ui.voiceScrub.getD (0, 0)).1 px true, full)
      else if down && !w.ui.kitPalette.isOpen && hid >= Ui.widVoiceSeek && hid < Ui.widVoiceText then
        (scrubVoice w rt.hitRegions (hid - Ui.widVoiceSeek) px false, full)
      else if usedDiv then
        ({ w with ui := { w.ui with shellLayout := lay' } }, full)
      else if down && w.ui.kitPalette.isOpen then
        let hitsAt := rt.hitRegions.filter (fun (_, r) => r.contains px py)
        let inCard := hitsAt.any (fun (id, _) => id == paletteCardHitId || id >= paletteRowHitBase)
        if !inCard then
          ({ w with ui := { w.ui with kitPalette := w.ui.kitPalette.close } }, full)
        else (w, none)
      else
        ({ w with ui := { w.ui with shellLayout := lay' } }, none)
    else (w, none)
  | .scroll sx sy _ dy =>
    let lx : Int := sx / subPerPx
    let ly : Int := sy / subPerPx
    let w := { w with pointerX := lx, pointerY := ly }
    let hit := LeanUI.hitTest rt.hitRegions sx sy
    if w.ui.kitContextMenu.isSome || w.ui.kitPalette.isOpen then (w, none)
    else if w.ui.reactionTarget.isSome || w.ui.favoriteTarget.isSome then
      ({ w with ui := { w.ui with favoriteTarget := none, reactionTarget := none, hoveredHitId := none } }, full)
    else if hit.any (fun id =>
        id >= Ui.widMentionBase && id < Ui.widMentionBase + 4) then
      let last := w.ui.mentionMatches.length - 1
      let i := w.ui.mentionIndex
      let next := if dy > 0 then min last (i + 4) else i - 4
      ({ w with ui := { w.ui with mentionIndex := next } }, full)
    else
      let target : ScrollTarget :=
        if hit == some Ui.widComposerInput && Ui.editorContentHeight w.editorRows > pxToSub w.editorHeight then .composer
        else if lx < Int.ofNat w.ui.shellLayout.effectiveSidebarWidthPx then .roster
        else .thread
      let finger := rt.wayland.axisSource == 1 || rt.wayland.axisSource == 2
      let delta := if finger then dy * 53 / 32 else dy * 7 / 2
      let gap := w.eventNowMs - w.scrollAt
      let fresh := target != w.scrollTarget || w.coasting || gap > 120
      let dt := if fresh || gap == 0 then 16 else gap
      let v := Float.ofInt delta / (64.0 * Float.ofNat dt)
      let velocity := if !finger then 0.0 else if fresh || w.scrollVelocity * v <= 0 then v
                      else w.scrollVelocity * 0.45 + v * 0.55
      let w := { w with scrollTarget := target, scrollAt := w.eventNowMs, coasting := false
                        scrollRest := if fresh then 0 else w.scrollRest
                        scrollVelocity := max (-24.0) (min 24.0 velocity)
                        thumbUntil := if target == .roster then 1 else w.thumbUntil }
      (moveScroll w logW.toNat logH.toNat delta, full)
  | .scrollTo id offset =>
    let w := { w with coasting := false, scrollVelocity := 0, scrollRest := 0 }
    if id == Widgets.composerViewportId then
      ({ w with ui := { w.ui with composer := { w.ui.composer with wheelTop := some offset } } }, full)
    else if id == Ui.widRosterScroll then
      ({ w with ui := { w.ui with rosterScrollPx := offset / subPerPx, rosterThumb := true } }, full)
    else if id == Ui.widThreadScroll then
      let aligned := { w.ui with threadAnchor := none, threadScrollPx := 0 }
      let limit := (rt.scrollRegions.find? (·.id == id)).map (·.limitY) |>.getD 0
      let anchor := Ui.scrollThread aligned theme w.atlas.lookup
        (max 1 (logW.toNat - aligned.shellLayout.effectiveSidebarWidthPx)) logH.toNat
        (Int.ofNat offset - limit) w.editorHeight
      ({ w with followDistance := 0, ui := { aligned with threadAnchor := anchor } }, full)
    else (w, none)
  | .scrollStop finger =>
    let coast := finger && w.eventNowMs - w.scrollAt <= 115 && w.scrollVelocity.abs >= 0.025
    ({ w with coasting := coast }, full)
  | .activate hid =>
    if w.selectingMessage && (hid < Ui.widMsgLinkBase ||
        w.messageRange.any (fun sel => sel.anchor != sel.pos) || w.textPress.isNone) then (w, none)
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
    let keep := sym == 0xffe3 || sym == 0xffe4 || sym == 0xffeb || sym == 0xffec ||
      (mods &&& 10 != 0 && (sym == 0x63 || sym == 0x43))
    let w := { w with mods := mods, textPress := none
                      messageRange := if keep || kst == .released then w.messageRange else none }
    let shell0 := { w.shellCtrl with
      paletteOpen := w.ui.kitPalette.isOpen
      contextMenuOpen := w.ui.kitContextMenu.isSome
      modalOpen := false
      activeDividerDrag := w.ui.shellLayout.resizingDivider }
    let (shell1, keyTgt) :=
      if kst == .released then (shell0, ShellRouteTarget.content)
      else shell0.routeKey true (sym == 0xff1b) (shell0.paletteOpen && !w.ui.kitPalette.preedit.isEmpty)
    if kst == .released then (w, none)
    else if w.ui.reactionTarget.isSome || w.ui.favoriteTarget.isSome then
      ({ w with ui := { w.ui with favoriteTarget := none, reactionTarget := none, hoveredHitId := none } }, full)
    else if keyTgt == .swallowed then
      let ui :=
        if shell0.paletteOpen then { w.ui with kitPalette := w.ui.kitPalette.close }
        else { w.ui with kitContextMenu := none }
      ({ w with shellCtrl := shell1, ui := ui }, full)
    else if let some cm := w.ui.kitContextMenu then
      let (nextCm, chosen?) := LeanUI.Kit.ContextMenu.onKey cm sym
      let w1 := { w with ui := { w.ui with kitContextMenu := nextCm } }
      match chosen? with
      | some it => (applyContextMenuChoice w1 it, full)
      | none => (w1, full)
    else
      -- Typing already filters at render time. Only navigation and activation need results here.
      let filtered := if w.ui.kitPalette.isOpen &&
          [0xff0d, 0xff8d, 0xff52, 0xff97, 0xff54, 0xff99, 0xff57].contains sym then
        w.ui.kitPalette.filterItems (Ui.buildPaletteCatalog w.ui theme)
      else #[]
      let (pal', chosen?, consumed) := w.ui.kitPalette.onKey filtered sym mods (kst == .repeated)
      if consumed then
        let w1 := { w with ui := { w.ui with kitPalette := pal' } }
        match chosen? with
        | some it => (applyPaletteChoice w1 it, full)
        | none => (w1, full)
      else
        let primary := ((mods &&& 2) != 0 || (mods &&& 8) != 0) && (mods &&& 4) == 0
        let lower := if 0x41 ≤ sym && sym ≤ 0x5a then sym + 0x20 else sym
        let count := w.ui.mentionMatches.length
        if primary && lower == 0x63 && !w.ui.kitPalette.isOpen &&
            w.messageRange.any (fun sel => (sel.copy? w.ui).isSome) then
          ({ w with pendingCopy := w.messageRange.bind (·.copy? w.ui) }, full)
        else if w.ui.currentNote.any (·.recording) && !w.ui.kitPalette.isOpen then
          if sym == 0xff1b then (noteAction w "discard", full) else (w, none)
        else if count > 0 && mods &&& 0xf == 0 && (sym == 0xff52 || sym == 0xff54) then
          let delta := if sym == 0xff52 then count - 1 else 1
          ({ w with ui := { w.ui with mentionIndex := (w.ui.mentionIndex + delta) % count } }, full)
        else if sym == 0xff1b && w.ui.mentionQuery.isSome then
          ({ w with ui := { w.ui with mentionDismissed := true } }, full)
        else if primary && lower == 0x76 && !w.ui.kitPalette.isOpen &&
            (rt.focus.owner == some Ui.widComposerInput || w.ui.composerFocused) then
          if w.picking.isSome || kst == .repeated then (w, none)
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
        else if !w.ui.kitPalette.isOpen && mods &&& 4 == 0 &&
            (rt.focus.owner == some Ui.widComposerInput || w.ui.composerFocused) then
          match editDraft w lower (mods &&& 0xf) with
          | some next => (next, full)
          | none => (w, none)
        else
          (w, none)
  | .composerReturn shift =>
    if w.ui.kitPalette.isOpen then (w, none)
    else if shift then ({ w with ui := reduce w.ui (.setComposer (w.ui.replaceSelection "\n")) }, full)
    else if !w.ui.mentionMatches.isEmpty then
      ({ w with ui := w.ui.pickMention (w.ui.mentionIndex % w.ui.mentionMatches.length) }, full)
    else (triggerComposerSend w, full)
  | .text utf8 =>
    if w.ui.kitPalette.isOpen then
      ({ w with ui := { w.ui with kitPalette := w.ui.kitPalette.insertText utf8 } }, full)
    else ({ w with ui := reduce w.ui (.setComposer (w.ui.replaceSelection utf8)) }, full)
  | .preedit utf8 _ _ =>
    if w.ui.kitPalette.isOpen then
      ({ w with ui := { w.ui with kitPalette := w.ui.kitPalette.setPreedit utf8 } }, full)
    else ({ w with ui := reduce w.ui (.setPreedit utf8) }, full)
  | .imeBatch delBefore delAfter commit pre _ _ =>
    if w.ui.kitPalette.isOpen then
      let pal1 := if commit.isEmpty then w.ui.kitPalette else w.ui.kitPalette.insertText commit
      ({ w with ui := { w.ui with kitPalette := pal1.setPreedit pre } }, full)
    else if commit.isEmpty && delBefore == 0 && delAfter == 0 then
      ({ w with ui := reduce w.ui (.setPreedit pre) }, full)
    else
      let (a, b) := w.ui.editorRange
      let buf := if !commit.isEmpty && a != b && delBefore == 0 && delAfter == 0 then
          (w.ui.replaceSelection commit).setPreedit pre
        else w.ui.composer.applyImeBatch delBefore delAfter commit pre
      ({ w with ui := reduce w.ui (.setComposer buf) }, full)
  | _ => (w, none)

-- =============================================================================
-- 4. Headless Self-Test, Golden Suite (8 Dark/Light PNGs), & Live Verifier
-- =============================================================================

/-- Render any `RelayState` deterministically to a PNG via `composeRelayScene`. -/
def renderStatePng (fonts : KitFontBank) (st : RelayState) (outPath : System.FilePath)
    (wPx : Nat := 1280) (hPx : Nat := 800) (atlas : ImageAtlas := {}) : IO Unit := do
  let atlas ← loadFavoriteIcons (← loadReactionSheet atlas) st
  let emoji ← Text.openFont 100 "Noto Color Emoji"
  let glyphAtlas0 : Text.GlyphAtlasCache := { fallbackFonts := #[emoji], pageWidth := 1024, pageHeight := 1024, pad := 1 }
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
  for face in glyphAtlas.fallbackFonts do Text.closeFont face
  Vulkan.writeFramebufferPNG vkCtx outPath

/-- Render the Dark & Light golden suite covering voice notes, connected multi-channel
    inbox, offline Razr SMS standby outbox, Shift-click multi-selection + cascading ContextMenu,
    and `560px` CommandPalette. -/
def renderGoldenSuite (outDir : System.FilePath) : IO Unit := do
  IO.FS.createDirAll outDir
  let fonts ← KitFontBank.openDefault
  try
    for (isDark, suffix) in [(true, "dark"), (false, "light")] do
      -- 1. Connected 4-channel inbox (TG + SMS + WA merged, Sent on Razr + VU ✓)
      --    Hovering bubble `102` proves the progressive Reply / React actions.
      let stConnected := { (demoRelayState isDark (mobileConnected := true)) with
        hoveredHitId := some (Ui.widMsgRowBase + 102) }
      renderStatePng fonts stConnected (outDir / s!"relay_inbox_connected_{suffix}.png")

      let peaks := #[8, 24, 68, 96, 42, 63, 54, 18, 5, 6, 51, 74, 34, 24, 76, 86, 33, 12, 4, 17, 55, 82, 44, 27]
      let voice := { stConnected with messages := stConnected.messages.map fun m =>
        if m.id == 104 then
          { m with voice := true, playing := true, positionMs := 13000, durationMs := 35000
                   waveform := peaks ++ peaks.reverse ++ peaks ++ peaks.reverse
                   transcript := "On se retrouve devant le hangar dans dix minutes." }
        else m }
      renderStatePng fonts voice (outDir / s!"relay_voice_{suffix}.png")

      let live := { stConnected with
        composerChannel := Channel.whatsapp
        note := some { cid := stConnected.activeContactId, action := "", recording := true,
                       duration := 4800, peaks := peaks ++ peaks.reverse ++ peaks ++ peaks.reverse ++ peaks } }
      renderStatePng fonts live (outDir / s!"relay_live_{suffix}.png")
      let review := { stConnected with
        composerChannel := Channel.telegram
        note := some { cid := stConnected.activeContactId, action := "", recording := false,
                       duration := 18000, included := true, peaks := peaks ++ peaks.reverse ++ peaks ++ peaks.reverse } }
      renderStatePng fonts (reduce review (.setComposerText "Je suis en route, à tout de suite !"))
        (outDir / s!"relay_record_{suffix}.png")
      renderStatePng fonts { stConnected with favoriteTarget := some 1, favoriteIcons := [(1, "💙")] }
        (outDir / s!"relay_favorites_{suffix}.png")
      let picker := { stConnected with reactionTarget := some 102 }
      renderStatePng fonts picker (outDir / s!"relay_reactions_{suffix}.png")
      renderStatePng fonts { picker with moreReactions := true } (outDir / s!"relay_more_{suffix}.png")
      renderStatePng fonts { stConnected with threadScrollPx := 28 }
        (outDir / s!"relay_scroll_{suffix}.png") 1080 330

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
  IO.println s!"Rendered 20 Relay Desktop Dark & Light goldens to {outDir}"

private def checkDraftScroll (fonts : KitFontBank) (ac : Text.GlyphAtlasCache)
    (pointer : Runtime.RuntimeState WindowApp) (long : RelayState) (wrapped : Ui.EditorLayout) : IO Unit := do
  let keys := fun (rt : Runtime.RuntimeState WindowApp) events =>
    Runtime.applyEventBatch rt events stepWindowEvent relayFocusChange
  let top := Ui.editorContentHeight wrapped.rows - pxToSub wrapped.height
  let draftW := long.shellLayout.effectiveSidebarWidthPx + 400
  let (_, _, prims, draftHits, _) ← Ui.composeRelayScene (toTreeShaper fonts) ac draftW 800 120 long
  let some (_, draftPill) := draftHits.find? (·.1 == Ui.widComposerInput)
    | throw <| IO.userError "missing wrapped composer"
  let x := draftPill.x + pxToSub 46
  let y := draftPill.y + pxToSub 20
  let hasThumb := prims.any fun
    | .quad r _ _ _ _ => r.w == 6 && r.h >= 28 && r.bottom * subPerPx == draftPill.bottom - pxToSub 13
    | _ => false
  let editor := { pointer with
    hitRegions := draftHits
    wayland := { pointer.wayland with axisSource := 1 }
    app := { ui := long, editorRows := wrapped.rows, editorHeight := wrapped.height } }
  let up := keys editor #[.scroll x y 0 (-640), .scrollStop true]
  let coasted := advanceScroll { up.app with scrollFrame := 100 } 1080 800 116
  let start := keys up #[.scroll x y 0 (-1000000), .scrollStop true]
  let atTop := advanceScroll { start.app with scrollFrame := 100 } 1080 800 116
  let placed := keys start #[.pointerButton x y 0x110 true, .pointerButton x y 0x110 false]
  let down := keys start #[.scroll x y 0 1000000]
  let dragged := keys start #[.scrollTo Widgets.composerViewportId top]
  let movedTop := up.app.ui.composer.wheelTop.getD top
  unless hasThumb && wrapped.gutter == pxToSub 12 do
    throw <| IO.userError "missing draft scrollbar or gutter"
  let edge := keys start #[.pointerButton x (draftPill.y + pxToSub 32) 0x110 true]
  unless edge.app.ui.composer.cursorOffset == 0 do
    throw <| IO.userError "click near the bottom of the first visible line missed"
  unless dragged.app.ui.composer.wheelTop == some top && down.app.ui.composer.wheelTop == some top &&
      movedTop < top && coasted.ui.composer.wheelTop.getD top < movedTop &&
      atTop.ui.composer.wheelTop == some 0 && !atTop.coasting &&
      atTop.ui.threadAnchor == long.threadAnchor && atTop.ui.rosterScrollPx == long.rosterScrollPx &&
      placed.app.ui.composer.cursorOffset == 0 &&
      (keys start #[.text "!"]).app.ui.composer.wheelTop.isNone do
    throw <| IO.userError "draft scrolling, momentum, hit testing or caret reveal failed"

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
  let some change := (Ui.buildThreadContextMenu st0 0 0).items.find? (·.id == "ctx:icon")
    | throw <| IO.userError "missing favorite menu"
  let opened := applyContextMenuChoice { ui := st0 } change
  let blue := stepHitActivate opened (Ui.widFavoriteBase + 4)
  let cid := st0.activeContactId
  let repinned := reduce (reduce blue.ui (.togglePin cid)) (.togglePin cid)
  unless blue.pendingRpcs.isEmpty && blue.ui.favoriteTarget.isNone && blue.favoriteDirty &&
      Ui.favoriteIcon repinned cid == "💙" && Ui.favoriteIcon repinned (cid+1) == "❤️" &&
      decodeIcons (encodeIcons blue.ui.favoriteIcons) == [(cid, "💙")] &&
      (stepHitActivate (applyContextMenuChoice blue change) Ui.widFavoriteBase).ui.favoriteIcons.isEmpty &&
      (stepHitActivate opened Ui.widFavoriteMore).favoriteSearch == some cid do
    throw <| IO.userError "favorite icon isolation or persistence failed"
  let original : ChatMessage := {
    id := 42, contactId := st0.activeContactId, channel := .telegram
    sender := "Me", body := "before", isOutgoing := true, canEdit := true }
  let drafted := reduce { st0 with messages := [original] } (.setComposerText "draft")
  let body := "hello 👋\nhttps://example.org\tend"
  let chat := { drafted with messages := [{ original with body }] }
  let menu := Ui.withCopyMessage (Ui.buildThreadContextMenu chat 0 0) chat original.id
  let some item := menu.items[0]? | throw <| IO.userError "missing message menu"
  let copied := applyContextMenuChoice { ui := chat, messageRange := some {
    mid := original.id, text := body.replace "\t" " ", anchor := 0, pos := 5 } } item
  unless copied.pendingCopy == some body && copied.ui.composer.text == "draft" &&
      copied.pendingRpcs.isEmpty && (applyContextMenuChoice { ui := { chat with messages := [] } } item).pendingCopy.isNone do
    throw <| IO.userError "relay-shell self-test: copy message must copy the full active message"
  let editing := applyContextMenuChoice { ui := drafted } (MenuItem.action "edit:42" "Edit message" "compose")
  let saved := triggerComposerSend { editing with ui := reduce editing.ui (.setComposerText "after") }
  unless editing.ui.composer.text == "before" && (reduce editing.ui .escape).composer.text == "draft" &&
      (triggerComposerSend editing).pendingRpcs.isEmpty && saved.ui.localSends.isEmpty &&
      saved.pendingRpcs.any (fun j => jStr j "op" == "edit" && jNat j "message_id" == 42 && jStr j "text" == "after") &&
      (triggerComposerSend saved).pendingRpcs.length == 1 do
    throw <| IO.userError "relay-shell self-test: editing must preserve drafts and never send a new message"
  let picker := stepHitActivate { ui := st0 } (Ui.widMsgReactBase + 101)
  let expanded := stepHitActivate picker Ui.widMoreReactions
  let chosen := stepHitActivate expanded (Ui.widReactionBase + 6)
  let laugh := stepHitActivate picker (Ui.widReactionBase + 3)
  let choices := Ui.reactionChoices picker.ui
  unless choices.length == 24 && choices.eraseDups == choices &&
      !choices.contains "😂" && !choices.contains "😮" &&
      laugh.pendingRpcs == [mkRpcReact 101 "🤣"] &&
      (Ui.reactionChoices { picker.ui with reactionTarget := some 102 })[3]? == some "😂" do
    throw <| IO.userError "relay-shell self-test: reaction choices must follow the target channel"
  let removed := stepHitActivate picker Ui.widReactionBase
  unless picker.pendingRpcs.isEmpty && expanded.ui.moreReactions &&
      chosen.ui.reactionTarget.isNone && chosen.pendingRpcs == [mkRpcReact 101 "🔥"] &&
      removed.pendingRpcs == [mkRpcReact 101 "❤️" true] do
    throw <| IO.userError "relay-shell self-test: reaction picker target or toggle mismatch"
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
    "\"contacts\":[{\"id\":7,\"typing\":\"TG\",\"display_name\":\"Claire\",\"channels\":[\"TG\",\"SMS\"]," ++
    "\"is_pinned\":true,\"unread_local\":1,\"has_unacked_remote\":true,\"queued_count\":1," ++
    "\"last_timestamp_ms\":1765242000000,\"last_channel\":\"SMS\",\"last_body\":\"Queued SMS\"}]," ++
    "\"messages\":[{\"id\":42,\"contact_id\":7,\"channel\":\"SMS\",\"sender\":\"Thomas\"," ++
    "\"body\":\"Queued SMS\",\"timestamp_ms\":1765242000000,\"is_outgoing\":true," ++
    "\"delivery_status\":\"queued\",\"reactions\":[{\"emoji\":\"❤️\",\"count\":1,\"mine\":true}]}]}"
  let (parsed, ok) := applySnapshotJson st0 sampleSnap 1765242100000
  unless ok && parsed.activeContactId == 7 && parsed.contacts.length == 1 && parsed.contacts.any (·.typing == "TG") &&
         parsed.messages.length == 1 && parsed.pendingSmsCount == 1 && !parsed.mobileSmsConnected do
    throw <| IO.userError "relay-shell self-test: JSON snapshot parser mismatch"

  let clicked := sampleSnap.replace "\"ok\":true" "\"ok\":true,\"notification_message_id\":42"
  let opened := (applySnapshotJson { parsed with channelFilter := .only .sms } clicked).1
  unless opened.notificationTarget == 42 && opened.threadAnchor.isNone && opened.channelFilter == .any do
    throw <| IO.userError "notification did not reveal the requested message"
  let incoming := sampleSnap.replace "\"last_channel\":\"SMS\"" "\"last_channel\":\"SMS\",\"last_incoming_channel\":\"TG\""
  let routed := (applySnapshotJson parsed incoming).1
  unless routed.composerChannel == .telegram &&
      (applySnapshotJson (reduce routed (.setComposerChannel .sms)) incoming).1.composerChannel == .sms do
    throw <| IO.userError "last inbound channel or manual override lost"
  let alert : ContactSummary := {
    id := 8, displayName := "Service", channels := [.sms], lastChannel := .sms
    unreadLocal := 1, isAlert := true, recentSms := true, lastTimestampMs := 200 }
  let favorite := { routed.contacts.head! with lastTimestampMs := 100 }
  let inbox := { routed with contacts := [favorite, alert] }
  let sms := (stepHitActivate { ui := { inbox with filter := .favorites } } Ui.widSidebarChanSms).ui
  let otp := (stepHitActivate { ui := { inbox with channelFilter := .only .telegram } } Ui.widSidebarFilterAlerts).ui
  unless visibleContactIds inbox == ["8", "7"] && visibleContactIds sms == ["8", "7"] &&
      visibleContactIds otp == ["8"] && totalAlertsUnread inbox == 1 && totalUnreadCount inbox == 2 &&
      visibleContactIds (selectContactCore inbox 8) == ["7", "8"] &&
      visibleContactIds (reduce inbox (.toggleArchive 8)) == ["7"] do
    throw <| IO.userError "SMS alert hidden, miscounted, or stuck above favorites"
  let photo : DraftFile := ⟨7, "/photo.jpg", ""⟩
  let doc : DraftFile := ⟨7, "/doc.pdf", ""⟩
  let other : DraftFile := ⟨8, "/other.png", ""⟩
  let staged := { routed with draftFiles := [photo, other, doc] }
  let removed := stepHitActivate { ui := staged } Ui.widRemoveFile
  unless removed.ui.draftFiles == [other, doc] &&
      (triggerComposerSend removed).ui.localSends.map (·.attachment) == [some (doc, "")] do
    throw <| IO.userError "file removal or attachment-only send failed"
  let batch := triggerComposerSend { ui := reduce staged (.setComposerText "caption") }
  unless batch.ui.localSends.map (·.attachment) == [some (photo, "caption"), some (doc, "")] &&
      batch.ui.draftFiles == [other] && batch.ui.composer.text.isEmpty &&
      (triggerComposerSend batch).ui.localSends == batch.ui.localSends do
    throw <| IO.userError "attachment recipient or caption mismatch"
  let away := selectContactCore batch.ui 8
  let back := selectContactCore (finishSend away routed.nextLocalMsgId "{\"ok\":false}") 7
  unless away.composer.text.isEmpty && back.composer.text.isEmpty &&
      (restoreSend back).composer.text == "caption" && (restoreSend back).draftFiles.contains photo do
    throw <| IO.userError "attachment recovery lost the caption or file"
  let fresh := reduce batch.ui (.setComposerText "next message")
  let confirmed := finishSend fresh routed.nextLocalMsgId
    ((incoming.replace "\"ok\":true" "\"ok\":true,\"message_row_id\":42").replace "\"channel\":\"SMS\"" "\"channel\":\"TG\"")
  unless confirmed.composer.text == "next message" && confirmed.localSends.map (·.attachment) == [some (doc, "")] do
    throw <| IO.userError "attachment acknowledgement changed next draft or pending files"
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

  let delivered := ((incoming.replace "\"id\":42" "\"id\":43").replace "\"channel\":\"SMS\"" "\"channel\":\"TG\"").replace "Queued SMS" "test"
  let delivered := delivered.replace "\"delivery_status\":\"queued\"" "\"delivery_status\":\"sent\""
  let recovered := (applySnapshotJson rejected delivered).1
  unless recovered.localSends.isEmpty && (restoreSend recovered).composer.text.isEmpty do
    throw <| IO.userError "late sent row left a failed draft"
  let row := recovered.messages.head!
  let failed := rejected.localSends.head!
  let duplicate := { failed with message := { failed.message with id := failed.message.id + 1 } }
  let once := reconcileSends [failed, duplicate] [row]
  unless once.length == 1 && reconcileSends once [row] == once &&
      (reconcileSends [failed, { duplicate with rowId := row.id }] [row]).map (·.message.id) == [failed.message.id] &&
      reconcileSends [failed] [{ row with id := failed.afterId }, { row with delivery := .failed },
        { row with isOutgoing := false }, { row with channel := .sms }, { row with contactId := 8 },
        { row with replyToText := "other" }] == [failed] do
    throw <| IO.userError "unrelated or reused row cleared a failed draft"

  for key in ["RELAY_TEST_IMAGE", "RELAY_TEST_VIDEO"] do
    if let some path ← IO.getEnv key then
      let mut app ← openAttachment { ui := routed } path
      let mut frames := 0
      for _ in [:250] do
        let (next, changed) ← pollViewer app
        app := next
        if changed && app.viewer.any (·.frame.isSome) then frames := frames + 1
        if frames >= (if key == "RELAY_TEST_VIDEO" then 2 else 1) then break
        IO.sleep 12
      if key == "RELAY_TEST_VIDEO" && frames >= 2 then
        let _ ← playerStep 3 ""
        let duration := (← playerProperty 1).toNat
        let target := duration / 2
        let _ ← playerStep 6 "" target.toUInt32
        let mut reached := false
        for _ in [:100] do
          IO.sleep 10
          let _ ← playerStep 0 ""
          let pos := (← playerProperty 0).toNat
          if duration > 0 && pos <= target + 80 && target <= pos + 80 then
            reached := true
            break
        unless reached && (← playerProperty 2) == 1 do
          throw <| IO.userError "paused video seek missed target or resumed playback"
        let _ ← playerStep 3 ""
        unless (← playerProperty 2) == 0 do throw <| IO.userError "video did not resume"
      let _ ← playerStep 2 ""
      unless frames >= (if key == "RELAY_TEST_VIDEO" then 2 else 1) do
        throw <| IO.userError s!"Failed to decode {key} ({frames} frames)"

  -- 4. Full HarfBuzz triad shaping + scene assembly across Dark & Light modes
  let fonts ← KitFontBank.openDefault
  try
    for isDark in [true, false] do
      let atlas0 : Text.GlyphAtlasCache := { pageWidth := 1024, pageHeight := 1024, pad := 1 }
      let img : RasterImage := { width := 640, height := 360, rgba := ByteArray.empty }
      let (_, _, viewerScene, controls, viewerFocus) ← Ui.composeViewer (toTreeShaper fonts) atlas0 1280 800 120 isDark true false (some img) { duration := 60000 }
      unless viewerScene.size > 1 && [Ui.viewerClose, Ui.viewerToggle, Ui.viewerBack, Ui.viewerForward, Ui.viewerSeek].all
          (fun id => controls.any (fun hit => hit.1 == id && hit.2.w > 0)) do
        throw <| IO.userError "missing viewer controls"
      let (_, _, scene, hits, chatOrder) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 1280 800 120 (demoRelayState isDark true)
      unless scene.size > 80 && hits.length >= 14 do
        throw <| IO.userError s!"relay-shell self-test: scene under-populated (dark={isDark}, prims={scene.size}, hits={hits.length})"
      let demo := demoRelayState isDark true
      let switched := followAppearance demo (if isDark then 2 else 1)
      unless switched.isDark != isDark && (followAppearance switched 0).isDark == switched.isDark &&
          switched.activeContactId == demo.activeContactId && switched.composer.text == demo.composer.text do
        throw <| IO.userError "live appearance update lost state"
      let target := "https://x.com/name/status/2132964268027048296?s=52&t=abcdefghijklmnopqrstuvwxyz"
      let pendingLink := { demo.messages.head! with id := 900000, isOutgoing := true, body := target }
      let queued := { demo with localSends := [{ message := pendingLink, reply := none, afterId := 104 }] }
      unless (stepHitActivate { ui := queued } (Ui.linkHit pendingLink.id 0)).pendingOpenUrl == some target do
        throw <| IO.userError "link in local send did not open"
      for width in [680, 1280] do
        let localFile := { demo.messages.head! with mediaPath := "/outgoing/Ticket.pdf", body := "Gate 2" }
        unless Ui.messageCopyText? { demo with messages := [localFile] } localFile.id == some "Gate 2" &&
            (Ui.messageCopyText? { demo with messages := [{ localFile with body := "[Document] Ticket.pdf" }] } localFile.id).isNone do
          throw <| IO.userError "plain file or local caption mismatch"
        for outgoing in [true, false] do
          let doc := { demo.messages.head! with
            id := 101, isOutgoing := outgoing, body := "[Document] Ticket.pdf\nGate 2\n" ++ target
            mediaPath := "doc_101_Ticket.pdf" }
          let chat := { demo with messages := [doc] }
          let (_, _, _, regions, _) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 width 800 120 chat
          let some (_, card) := regions.find? (·.1 == Ui.widMsgMediaBase + doc.id)
            | throw <| IO.userError "missing document card"
          let some (_, link) := regions.find? (·.1 == Ui.linkHit doc.id 0)
            | throw <| IO.userError "missing document caption"
          unless link.y >= card.y + card.h && Ui.messageCopyText? chat doc.id == some ("Gate 2\n" ++ target) do
            throw <| IO.userError "document caption overlaps card or includes filename"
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
      unless Ui.photoCaption "🖼️\nhello" == "hello" && Ui.photoCaption "🖼 Photo" == "" &&
          Ui.photoCaption "① View-once media · Preview unavailable" == "View-once media" do
        throw <| IO.userError "photo notification marker leaked into caption"
      let hidden := { demo with contacts := demo.contacts.map fun c => { c with isHidden := c.id == 1 } }
      unless (visibleContacts hidden).getLast?.any (·.id == 1) do
        throw <| IO.userError "hidden favorite did not move to bottom"
      let coast := advanceScroll { ui := demo, scrollTarget := .roster, coasting := true
                                   scrollFrame := 100, scrollVelocity := 1.0 } 1080 240 116
      unless coast.ui.rosterScrollPx == 16 && coast.ui.rosterThumb && coast.scrollVelocity < 1.0 &&
          !(advanceScroll { coast with coasting := false } 1080 240 1000).ui.rosterThumb do
        throw <| IO.userError "roster inertia or thumb timeout failed"
      let rosterY := fun (px : Nat) => do
        let (_, _, _, rows, _) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 1080 280 120
          { demo with rosterScrollPx := px }
        let some (_, r) := rows.find? (·.1 == Ui.widRosterBase + 2)
          | throw <| IO.userError "partially scrolled roster missing"
        pure r.y.toNat
      unless (← rosterY 0) == (← rosterY 1) + subPerPx do
        throw <| IO.userError "roster did not scroll by one pixel"
      let voice := { demo with messages := demo.messages.map fun m =>
        if m.id == 104 then { m with voice := true, transcript := "Bonjour", durationMs := 20000, waveform := #[20, 100, 30] } else m }
      let (_, _, _, buttons, _) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 1280 800 120 voice
      unless buttons.any (·.1 == Ui.widVoicePlay + 104) && buttons.any (·.1 == Ui.widVoiceText + 104) do
        throw <| IO.userError "voice controls missing"
      let some (_, bar) := buttons.find? (·.1 == Ui.widVoiceSeek + 104)
        | throw <| IO.userError "voice waveform missing"
      let x := bar.x + bar.w / 2
      let scrub := scrubVoice { ui := voice } buttons 104 x false
      unless LeanUI.hitTest buttons x (bar.y + bar.h / 2) == some (Ui.widVoiceSeek + 104) &&
          scrub.ui.voiceScrub == some (104, 10000) &&
          (scrubVoice scrub buttons 104 x true).pendingRpcs.length == 1 do
        throw <| IO.userError "voice scrub failed"
      let composer := { demo with composerChannel := Channel.telegram }
      let (_, _, _, micHits, _) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 1280 800 120 composer
      let some (_, mic) := micHits.find? (·.1 == Ui.widRecord)
        | throw <| IO.userError "missing inline microphone"
      let some (_, send) := micHits.find? (·.1 == Ui.widSendBtn)
        | throw <| IO.userError "missing send button"
      unless mic.y == send.y && mic.x + mic.w < send.x &&
          LeanUI.hitTest micHits (mic.x + mic.w / 2) (mic.y + mic.h / 2) == some Ui.widRecord do
        throw <| IO.userError "inline microphone hit region"
      let start := stepHitActivate { ui := composer } Ui.widRecord
      let some draft := start.ui.note | throw <| IO.userError "missing recording draft"
      unless (triggerComposerSend start).ui.note == some draft do
        throw <| IO.userError "recording must be reviewed before send"
      let live := finishNote composer draft "record" "" (Json.mkObj [
        ("ok", .bool true), ("recording", .bool true), ("key", .str "test"),
        ("duration_ms", jNum 880), ("waveform", .arr #[jNum 18, jNum 92, jNum 35])])
      unless live.currentNote.any (fun n => n.peaks == #[18, 92, 35]) do
        throw <| IO.userError "missing live audio levels"
      let (_, _, _, liveHits, _) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 1280 800 120 live
      unless [Ui.widStopRecording, Ui.widDiscardNote].all (fun id => liveHits.any (·.1 == id)) &&
          !liveHits.any (fun h => [Ui.widSendBtn, Ui.widVoiceSeek, Ui.widRecord].contains h.1) do
        throw <| IO.userError "recording controls must replace send and scrub"
      let review := { draft with recording := false, action := "", key := "demo", duration := 18000, peaks := #[34, 20] }
      let included := finishNote composer review "transcribe" ""
        (Json.mkObj [("ok", .bool true), ("text", .str "Bonjour")])
      let (_, _, _, reviewHits, _) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 1280 800 120 included
      unless [Ui.widPreviewNote, Ui.widIncludeText, Ui.widDiscardNote, Ui.widVoiceSeek, Ui.widSendBtn].all
          (fun id => reviewHits.any (·.1 == id)) && included.composer.text == "Bonjour" &&
          (stepHitActivate { ui := included } Ui.widIncludeText).ui.composer.text.isEmpty &&
          (triggerComposerSend { ui := included }).ui.note.any (fun n => n.action == "send" && n.sendText == "Bonjour") do
        throw <| IO.userError "voice review and transcript controls failed"
      let sheet ← loadReactionSheet {}
      let (_, _, _, options, _) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 1280 800 120
        { demo with reactionTarget := some 102 } sheet.lookup sheet.generation
      unless options.length == 7 && options.any (·.1 == Ui.widMoreReactions) do
        throw <| IO.userError "relay-shell self-test: missing reaction buttons"
      let favoriteState := { demo with favoriteTarget := some demo.activeContactId }
      let favorites ← loadFavoriteIcons sheet favoriteState
      let (_, _, _, buttons, _) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 1280 800 120
        favoriteState favorites.lookup favorites.generation
      unless buttons.length == 13 && buttons.any (·.1 == Ui.widFavoriteMore) &&
          buttons.any (·.1 == Ui.widFavoriteBase + 4) do
        throw <| IO.userError "missing favorite icon buttons"
      if ← (← iconDir).pathExists then
        unless (favorites.lookup "favorite:💙").isSome do
          throw <| IO.userError "missing blue heart tile"
      let rowY := fun (st : RelayState) => do
        let (_, _, _, rows, _) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 1080 280 120
          st
        let some (_, r) := rows.find? (·.1 == Ui.widMsgRowBase + 104)
          | throw <| IO.userError "relay-shell self-test: partial row missing"
        pure r.y.toNat
      let theme := resolveTheme .operational (if isDark then .dark else .light) (frosted := true)
      let width := 1080 - demo.shellLayout.effectiveSidebarWidthPx
      let scroll := fun st delta => Ui.scrollThread st theme (fun _ => none) width 280 delta
      let reading := { demo with threadAnchor := scroll demo (-40) }
      let beforeY ← rowY reading
      unless reading.threadAnchor.isSome &&
          beforeY == (← rowY { reading with threadAnchor := scroll reading 1 }) + subPerPx do
        throw <| IO.userError "relay-shell self-test: message did not scroll by one pixel"
      let send := fun st => triggerComposerSend { ui := reduce st (.setComposerText "draft") }
      let receive := fun (st : RelayState) => { st with messages := st.messages ++
        [{ st.messages.head! with id := 105, body := "reply" }] }
      unless (← rowY (send reading).ui) == beforeY && (← rowY (receive reading)) == beforeY do
        throw <| IO.userError "relay-shell self-test: append moved the reading position"
      let bottom := { reading with threadAnchor := scroll reading 10000 }
      let pinned := followThread { ui := bottom } width 0
      for updated in [(send bottom).ui, receive bottom] do
        let moving := followThread { pinned with ui := updated } width 10
        let settled := followThread moving width 180
        unless bottom.threadAnchor.isNone && moving.ui.threadScrollPx > 0 &&
            settled.ui.threadScrollPx == 0 && settled.ui.threadAnchor.isNone do
          throw <| IO.userError "relay-shell self-test: bottom follow did not settle"
      let initial : Runtime.RuntimeState WindowApp := {
        app := { ui := reduce routed (.setComposerText "draft") }
        focus := { owner := some Ui.widComposerInput }, focusableOrder := [Ui.widComposerInput] }
      let keys := fun (rt : Runtime.RuntimeState WindowApp) events =>
        Runtime.applyEventBatch rt events stepWindowEvent relayFocusChange
      let some (rowId, row) := hits.find? (fun (id, _) =>
          id > Ui.widRosterBase && id < Ui.widMsgRowBase && id != Ui.widRosterBase + demo.activeContactId)
        | throw <| IO.userError "missing conversation row"
      let x := row.x + row.w / 2
      let y := row.y + row.h / 2
      let click := #[Event.pointerButton x y 0x110 true, .pointerButton x y 0x110 false]
      let chat := { initial with app := { ui := demo }, focus := {}, hitRegions := hits, focusableOrder := chatOrder }
      let selected := keys chat (click.push (.text "Hi"))
      let again := keys { selected with focus := {}, pendingFocusTarget := none } (click.push (.text "!"))
      unless selected.app.ui.activeContactId == rowId - Ui.widRosterBase &&
          selected.app.ui.composer.text == "Hi" && again.app.ui.composer.text == "Hi!" &&
          again.focus.owner == some Ui.widComposerInput do
        throw <| IO.userError "conversation click did not route typing to the composer"
      let resumed := keys { again with focus := {}, pendingFocusTarget := none }
        #[.windowFocus true, .text "?"]
      unless resumed.app.ui.composer.text == "Hi!?" do
        throw <| IO.userError "window focus did not restore composer input"
      let some (_, track) := controls.find? (·.1 == Ui.viewerSeek)
        | throw <| IO.userError "missing video timeline"
      let movie : Runtime.RuntimeState WindowApp := { initial with
        hitRegions := controls, focusableOrder := viewerFocus
        app := { initial.app with viewer := some { video := true, source := "", playback := { duration := 60000 } } } }
      let y := track.y + track.h / 2
      let mid := track.x + track.w / 2
      let drag := keys movie #[.pointerButton track.x y 0x110 true, .pointerMove mid y]
      let seek := keys drag #[.pointerButton mid y 0x110 false]
      let endSeek := keys drag #[.pointerButton (track.x + track.w + 100) y 0x110 false]
      unless drag.app.viewer.any (fun v => v.playback.dragging && v.playback.preview == some 30000) &&
          seek.app.viewer.any (fun v => v.action == 6 && v.targetMs == 30000 && !v.playback.dragging) &&
          endSeek.app.viewer.any (fun v => v.action == 6 && v.targetMs == 59999) &&
          (keys seek #[.key 0x20 0 .pressed]).app.viewer.any (·.action == 3) do
        throw <| IO.userError "video drag, release or Space failed"
      let (_, _, hidden, hiddenHits, _) ← Ui.composeViewer (toTreeShaper fonts) atlas0 1280 800 120
        isDark true false (some img) { visible := false }
      unless hidden.size == 1 && hiddenHits.isEmpty do throw <| IO.userError "hidden video controls remained active"
      -- Drive the real shaper and runtime together, including synthesized link activation.
      let sample := { demo.messages.head! with
                      id := 123, channel := .telegram, body := "café first\nsecond @alice_s, @bob42! x@host.com https://example.org",
                      mediaPath := "", voice := false }
      let sampleState := { demo with messages := [sample], activeContactId := sample.contactId }
      let geometry ← IO.mkRef (default : Ui.EditorLayout)
      let (_, _, plain, regions, _) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 1440 900 180
        sampleState (onEditor := geometry.set)
      let rendered := (← geometry.get).messages
      let some a := rendered[0]? | throw <| IO.userError "missing first message line"
      let some b := rendered[1]? | throw <| IO.userError "missing second message line"
      let some url := rendered[2]? | throw <| IO.userError "missing link line"
      let chat := { initial with hitRegions := regions, app := { ui := sampleState, messageLines := rendered } }
      let ax := a.origin.x + (a.row.stops[5]!).2
      let ay := a.origin.y + a.origin.h / 2
      let bx := b.origin.x + (b.row.stops[6]!).2
      let bottomY := b.origin.y + b.origin.h / 2
      let select := fun (x y u v : Int) => keys chat #[.pointerButton x y 0x110 true, .pointerMove u v,
        .pointerButton u v 0x110 false, .key 0x63 2 .pressed]
      let pickedText := select ax ay bx bottomY
      unless pickedText.app.pendingCopy == some "first\nsecond" &&
          (select bx bottomY ax ay).app.pendingCopy == pickedText.app.pendingCopy do
        throw <| IO.userError s!"message range copy failed: {repr pickedText.app.pendingCopy}"
      let (_, _, marked, _, _) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 1440 900 180
        sampleState (selection := pickedText.app.messageRange)
      unless marked.size >= plain.size + 2 do throw <| IO.userError "message highlight missing"
      let atChar := fun (i : Nat) => b.origin.x + (b.row.stops[i]!).2 + 1
      let click := fun i => (select (atChar i) bottomY (atChar i) bottomY).app.pendingOpenUrl
      unless click 8 == some "https://t.me/alice_s?profile" &&
          click 18 == some "https://t.me/bob42?profile" &&
          (click 15).isNone && (click 26).isNone do
        throw <| IO.userError "inline Telegram mention hit boundaries failed"
      let taggedText := select (atChar 7) bottomY (atChar 23) bottomY
      unless taggedText.app.pendingOpenUrl.isNone && taggedText.app.pendingCopy == some "@alice_s, @bob42" do
        throw <| IO.userError "dragging across mentions should select text"
      let ux := url.origin.x + 1
      let uy := url.origin.y + url.origin.h / 2
      let linkDrag := select ux uy (ux + (url.row.stops[5]!).2) uy
      unless linkDrag.app.pendingOpenUrl.isNone && linkDrag.app.pendingCopy == some "https" &&
          (select ux uy ux uy).app.pendingOpenUrl == some "https://example.org" do
        throw <| IO.userError "link click and selection confused"
      let group := { routed with
        contacts := [{ id := routed.activeContactId, displayName := "Team", isGroup := true, channels := [.signal] }]
        composerChannel := .signal, mentionChannel := .signal, mentionContact := routed.activeContactId
        mentionMembers := [("Alice", "Alice"), ("Bob", "Bob")], mentionIds := [("Alice", "a"), ("Bob", "b")] }
      let typing := keys { initial with app := { ui := reduce group (.setComposerText "") } } #[.text "Salut @"]
      let (_, _, _, hits, _) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 width 800 120 typing.app.ui
      let some (_, row) := hits.find? (·.1 == Ui.widMentionBase)
        | throw <| IO.userError "missing Signal mention row"
      let picked := keys typing #[.key 0xff54 0 .pressed, .composerReturn false]
      let sent := keys picked #[.composerReturn false]
      unless LeanUI.hitTest hits (row.x + row.w / 2) (row.y + row.h / 2) == some Ui.widMentionBase &&
          (stepHitActivate typing.app Ui.widMentionBase).ui.composer.text == "Salut @Alice " &&
          (keys typing #[.key 0xff1b 0 .pressed]).app.ui.mentionMatches.isEmpty &&
          picked.app.ui.composer.text == "Salut @Bob " && picked.app.ui.localSends.isEmpty &&
          sent.app.ui.tags.isEmpty && sent.app.ui.localSends.any (·.tags == [⟨6, "Bob", "b", .signal⟩]) do
        throw <| IO.userError "Signal mention navigation, selection or send failed"
      for ch in [Channel.whatsapp, Channel.telegram] do
        let draft := { group with composerChannel := ch, mentionChannel := ch }
        let chosen := (reduce draft (.setComposerText "👋 @bo")).pickMention 0
        unless chosen.composer.text == "👋 @Bob " && chosen.tags == [⟨2, "Bob", "b", ch⟩] &&
            (reduce chosen (.setComposerText "👋 @Rob ")).tags.isEmpty do
          throw <| IO.userError "Group mention selection or invalidation failed"
      let capturing := { initial with app := { ui := reduce live (.setComposerText "draft") } }
      let cancelled := keys capturing #[.text "hidden", .composerReturn false, .key 0xff1b 0 .pressed]
      unless cancelled.app.ui.composer.text == "draft" &&
          cancelled.app.ui.currentNote.any (·.action == "discard") && cancelled.app.pendingRpcs.isEmpty do
        throw <| IO.userError "recording must preserve caption and allow Escape to cancel"
      for mod in [8, 2] do
        let selected := keys initial #[.key 0x61 mod .pressed]
        let copied := keys selected #[.key 0x63 mod .pressed]
        let cut := keys selected #[.key 0x78 mod .pressed]
        let restored := keys cut #[.key 0x7a mod .pressed]
        unless copied.app.pendingCopy == some "draft" && copied.app.ui.composer.text == "draft" &&
            cut.app.ui.composer.text.isEmpty && restored.app.ui.composer.text == "draft" &&
            (keys selected #[.text "é😁"]).app.ui.composer.text == "é😁" do
          throw <| IO.userError "selection/copy/cut/undo failed"
      let emoji ← Text.openFont 100 "Noto Color Emoji"
      let seeded := { atlas0 with fallbackFonts := #[emoji] }
      -- Narrow glyphs still fit on one shaped row after the shared pill predicts a wrap.
      -- The 660px editor estimate crosses its limit at 95 × 7px.
      for count in [94, 95] do
        let draft := reduce routed (.setComposerText (String.ofList (List.replicate count 'i')))
        let (_, _, prims, hits, _) ← Ui.composeRelayScene (toTreeShaper fonts) seeded 1280 800 120 draft
        let some (_, input) := hits.find? (·.1 == Ui.widComposerInput)
          | throw <| IO.userError "missing single-line composer"
        let centered := prims.any fun
          | .clipPush r => r.h == 18 && r.w > 400 && r.y * subPerPx == input.y + pxToSub 12
          | _ => false
        unless input.h == pxToSub 42 && centered do
          throw <| IO.userError s!"single-line composer shifted at {count} characters"
      let multiline := reduce routed (.setComposerText "é 😁\nligne deux\n")
      let (ac, sceneLayout) ← Ui.measureEditor (toTreeShaper fonts) seeded 120 theme multiline 700 800
      unless sceneLayout.gutter == 0 && sceneLayout.height == 54 && sceneLayout.runs.any (fun r => r.glyphs.any (·.isColor)) do
        throw <| IO.userError "expected three rows and a color emoji"
      let (_, _, _, targets, _) ← Ui.composeRelayScene (toTreeShaper fonts) ac 1280 800 120 multiline
      unless targets.any (fun t => t.1 == Ui.widComposerInput && t.2.h == pxToSub 78) do
        throw <| IO.userError "multiline pill did not expand"
      let some (_, pill) := targets.find? (·.1 == Ui.widComposerInput)
        | throw <| IO.userError "missing composer"
      let pointer := { initial with
        hitRegions := targets
        app := { ui := multiline, editorRows := sceneLayout.rows, editorHeight := sceneLayout.height } }
      let x := pill.x + pxToSub 46
      let y := pill.y + pxToSub 20
      let y2 := y + pxToSub 18
      let drag := keys pointer #[.pointerButton x y 0x110 true, .pointerMove x y2,
        .pointerButton x y2 0x110 false, .key 0x63 8 .pressed]
      let reverse := keys pointer #[.pointerButton x y2 0x110 true, .pointerMove x y,
        .pointerButton x y 0x110 false, .text "new "]
      let click := keys drag #[.pointerButton x y 0x110 true, .pointerButton x y 0x110 false,
        .pointerMove x y2, .text "!"]
      unless drag.app.pendingCopy == some "é 😁\n" && reverse.app.ui.composer.text == "new ligne deux\n" &&
          click.app.ui.composer.text == "!" ++ multiline.composer.text do
        throw <| IO.userError "composer pointer selection, replacement or release failed"
      let second := sceneLayout.rows[1]!
      let atCol := fun col => x + (second.stops[col]!).2
      let tap := fun (t : UInt32) (px py : Int) =>
        #[Event.time t, .pointerButton px py 0x110 true, .pointerButton px py 0x110 false]
      let twice := tap 100 (atCol 2) y2 ++ tap 220 (atCol 2) y2
      let word := keys pointer twice
      let line := keys word (tap 330 (atCol 2) y2)
      unless (keys word #[.key 0x63 8 .pressed]).app.pendingCopy == some "ligne" &&
          (keys line #[.key 0x63 2 .pressed]).app.pendingCopy == some "ligne deux\n" &&
          (keys word #[.text "new"]).app.ui.composer.text == "é 😁\nnew deux\n" &&
          (keys pointer (tap 100 x y2 ++ tap 700 x y2)).app.ui.selectionAnchor.isNone &&
          (keys pointer (tap 100 x y2 ++ tap 210 (atCol 6) y2)).app.ui.selectionAnchor.isNone do
        throw <| IO.userError "composer double/triple click selection or click reset failed"
      let msgWord := keys chat (tap 100 ax ay ++ tap 250 ax ay ++ #[.key 0x63 8 .pressed])
      unless msgWord.app.pendingCopy == some "first" do throw <| IO.userError "message double-click missed word"
      let across := keys pointer #[.pointerButton (atCol 1) y2 0x110 true,
        .pointerMove (atCol 5) y2, .pointerButton (atCol 5) y2 0x110 false,
        .key 0x63 8 .pressed]
      let extend := keys across #[.modifiers 1, .pointerButton (atCol 6) y2 0x110 true,
        .pointerButton (atCol 6) y2 0x110 false, .modifiers 0, .key 0x63 8 .pressed]
      unless across.app.pendingCopy == some "igne" && extend.app.pendingCopy == some "igne " do
        throw <| IO.userError "horizontal drag or Shift-click lost the anchor"
      let long := reduce routed (.setComposerText (String.join (List.replicate 100 "exemple ")))
      let (_, wrapped) ← Ui.measureEditor (toTreeShaper fonts) ac 120 theme long 400 800
      unless wrapped.height == 216 && wrapped.rows.length > 12 do
        throw <| IO.userError "soft wrapping or height cap failed"
      let top := Ui.editorTop wrapped.rows wrapped.height long.composer.cursorOffset
      let firstVisible := wrapped.rows[wrapped.rows.length - 12]!
      let (dx, dy) := Ui.draftPoint pill top x y
      unless top > 0 && hitTestEditorRows wrapped.rows dx dy == firstVisible.start do
        throw <| IO.userError "pointer missed the scrolled editor row"
      checkDraftScroll fonts ac pointer long wrapped
      Text.closeFont emoji
      let partialSelection := keys initial #[.key 0xff51 1 .pressed, .key 0x63 8 .pressed]
      let newline := keys partialSelection #[.key 0xff0d 1 .pressed]
      unless partialSelection.app.pendingCopy == some "t" && newline.app.ui.composer.text == "draf\n" do
        throw <| IO.userError "Shift+Left or Shift+Return failed"
      let pasted := Runtime.applyEventBatch initial #[.key 0x76 8 .pressed] stepWindowEvent relayFocusChange
      unless pasted.app.pasteRequested && pasted.app.pendingAttachPick == routed.activeContactId do
        throw <| IO.userError "Cmd+V did not target the focused composer"
      let opened := Runtime.applyEventBatch initial #[.key 0x46 9 .pressed] stepWindowEvent relayFocusChange
      let (_, _, _, _, order) ← Ui.composeRelayScene (toTreeShaper fonts) atlas0 1280 800 120 opened.app.ui
      let ready := { opened with focusableOrder := order, pendingFocusTarget := none, imeCyclePending := false }
      let typed := Runtime.applyEventBatch ready #[.text "Cl", .imeBatch 0 0 "aire" "" 0 0]
        stepWindowEvent relayFocusChange
      unless typed.app.ui.kitPalette.query == "Claire" && typed.app.ui.composer.text == "draft" do
        throw <| IO.userError "search did not receive committed text after rendering"
      let closed := Runtime.applyEventBatch typed #[.key 0xff1b 0 .pressed] stepWindowEvent relayFocusChange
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

private def runRelayWindow (isDark0 : Bool) (themeFd : Option UInt32) : IO Unit := do
  let sockPath ← resolveRelaySocketPath
  let up ← ensureLocaldRunning sockPath
  let mut initUi : RelayState :=
    if up then { isDark := isDark0 }
    else demoRelayState isDark0 (mobileConnected := false)
  -- The daemon refreshes bridges in the background. Fetch the cached inbox
  -- alongside window setup and let the normal poller handle the result.
  let snapshotTask ← if up then do
      let task ← IO.asTask (prio := .dedicated) (callLocald sockPath (mkRpcSnapshot 0) 2500)
      pure (some (0, task))
    else pure none
  let now0 ← IO.monoMsNow
  let epoch := ((← IO.Process.output { cmd := "date", args := #["+%s%3N"] }).stdout.trimAscii.toString.toNat?).getD 0
  let session := (← IO.FS.readFile "/proc/sys/kernel/random/uuid").trimAscii.toString
  let iconFile := System.FilePath.mk (sockPath ++ ".favorites.json")
  if ← iconFile.pathExists then
    try initUi := { initUi with favoriteIcons := decodeIcons (← IO.FS.readFile iconFile) }
    catch _ => IO.eprintln "Cannot read favorite icons"
  initUi := { initUi with sendSession := session, wallMs := epoch }
  let initApp : WindowApp := { ui := initUi, snapshotTask, lastSyncPollMs := now0 }
  let fonts ← KitFontBank.openDefault
  try
    let rcfg : Runtime.RuntimeConfig := { width := 1280, height := 800, title := "Relay" }
    let rt0 ← Runtime.openWindowRuntime rcfg "relay" initApp
    -- Try color glyphs before the generic sans fallback (DejaVu has monochrome faces).
    -- The runtime closes fallback faces on shutdown.
    let emoji ← Text.openFont 100 "Noto Color Emoji"
    let lastLayout ← IO.mkRef (default : Ui.EditorLayout)
    let rt0 := { rt0 with
      atlas := { rt0.atlas with fallbackFonts := #[emoji] }
      focus := { owner := some Ui.widComposerInput }
      pendingFocusTarget := some Ui.widComposerInput }
    let shaper := toTreeShaper fonts
    let pollFrame (rt : Runtime.RuntimeState WindowApp) : IO (WindowApp × Damage) := do
      let layout ← lastLayout.get
      let mut w := { rt.app with editorRows := layout.rows, editorHeight := layout.height, messageLines := layout.messages }
      let wall := epoch + ((← IO.monoMsNow) - now0)
      w := { w with ui := { w.ui with wallMs := wall } }
      let (updated, noteDirty) ← pollNote w sockPath (← IO.monoMsNow)
      w := updated
      let mut dirty := noteDirty
      if let some cid := w.favoriteSearch then
        let task ← IO.asTask (prio := .dedicated) (searchIcons w.ui.isDark)
        w := { w with favoriteSearch := none, favoriteTask := some (cid, task) }
      if let some (cid, task) := w.favoriteTask then
        if ← IO.hasFinished task then
          w := { w with favoriteTask := none }
          match task.get with
          | .ok icon => if !icon.isEmpty then w := setFavoriteIcon w cid icon
          | .error _ => w := { w with ui := { w.ui with fileError := some (cid, "Emoji search unavailable") } }
          dirty := true
      if w.favoriteDirty then
        w := { w with favoriteDirty := false }
        try
          let tmp := System.FilePath.mk (iconFile.toString ++ "." ++ session)
          IO.FS.writeFile tmp (encodeIcons w.ui.favoriteIcons)
          IO.FS.rename tmp iconFile
        catch _ =>
          w := { w with ui := { w.ui with fileError := some (w.ui.activeContactId, "Could not save favorite icon") } }
        dirty := true
      if let some (cid, channel, task) := w.mentionTask then
        if ← IO.hasFinished task then
          w := { w with mentionTask := none }
          if cid == w.ui.activeContactId && channel == w.ui.composerChannel then
            let j := (Json.parse (task.get.toOption.getD "")).toOption.getD Json.null
            let rows := (jArr j "members").toList
            let ids := rows.map fun row => (jStr row "handle", jStr row "recipient")
            let members := rows.filterMap fun row =>
              let handle := jStr row "handle"
              if handle.isEmpty || (channel != .telegram && (jStr row "recipient").isEmpty) then none else some (jStr row "name", handle)
            w := { w with ui := { w.ui with mentionContact := cid, mentionChannel := channel, mentionIds := ids, mentionMembers := members } }
            dirty := true
      if w.ui.mentionQuery.isNone && (w.ui.mentionMembers.isEmpty || w.ui.composer.text.isEmpty) then
        w := { w with ui := { w.ui with mentionContact := 0 } }
      if w.mentionTask.isNone && w.ui.mentionQuery.isSome &&
          (w.ui.mentionContact != w.ui.activeContactId || w.ui.mentionChannel != w.ui.composerChannel) then
        let cid := w.ui.activeContactId
        let req := Json.mkObj [("op", .str "mentions"), ("contact_id", jNum cid), ("channel", .str w.ui.composerChannel.code)]
        let task ← IO.asTask (prio := .dedicated) (callLocald sockPath req 8000)
        w := { w with mentionTask := some (cid, w.ui.composerChannel, task) }
      if let some txt := w.pendingCopy then
        w := { w with pendingCopy := none }
        try
          -- Pass private text over stdin. wl-copy forks a clipboard owner.
          let child ← do
            let (pipe, child) ← (← IO.Process.spawn { cmd := "wl-copy", stdin := .piped, stdout := .null, stderr := .null }).takeStdin
            pipe.putStr txt
            pipe.flush
            pure child
          if (← child.wait) != 0 then throw (IO.userError "wl-copy failed")
        catch _ =>
          w := { w with ui := { w.ui with fileError := some (w.ui.activeContactId, "Copy failed") } }
          dirty := true
      if let some url := w.pendingOpenUrl then
        w := { w with pendingOpenUrl := none }
        try
          let _ ← IO.Process.spawn { cmd := "xdg-open", args := #[url], stdin := .null, stdout := .null, stderr := .null }
        catch _ => pure ()
      if let some mpath := w.pendingOpenMedia then
        w := { w with pendingOpenMedia := none }
        w ← openAttachment w mpath
        dirty := true
      let (viewed, changed) ← pollViewer w
      w := viewed
      dirty := dirty || changed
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
        let slots := if w.ui.editing.isSome || w.ui.currentNote.isSome then 0 else 3 - (w.ui.draftFiles.filter (·.contactId == cid)).length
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
            else reduce w.ui (.setComposer (w.ui.replaceSelection txt))
          let err := if jBool j "ok" then none else some (cid, jStr j "error" "Could not read selection")
          w := { w with picking := none, ui := { ui with draftFiles := files, fileError := err } }
          dirty := true
      -- Serialize sends off the render thread. A timeout is not permission to resend.
      if let some (mid, task) := w.sending then
        if ← IO.hasFinished task then
          w := { w with sending := none, lastSyncPollMs := 0, ui := finishSend w.ui mid (task.get.toOption.getD "") }
          dirty := true
      if w.sending.isNone then
        if let some item := w.ui.localSends.find? (fun i => i.message.delivery == .pending && i.rowId == 0) then
          let m := item.message
          let req := match item.attachment with
            | some (file, caption) => mkRpcSendMedia m.contactId m.channel file.path caption file.preview
            | none => mkRpcSendMessage m.contactId m.channel m.body m.replyToSender m.replyToText ""
                (item.reply.map ReplyDraft.messageId |>.getD 0) item.tags
          let req := match req with
            | .obj fields => Json.obj (fields.push ("client_message_id", .str m.clientId))
            | _ => req
          let timeout := if item.attachment.isSome then 85000 else 25000
          let task ← IO.asTask (prio := .dedicated) (callLocald sockPath req timeout)
          w := { w with sending := some (m.id, task) }
      if let some (req, task) := w.editTask then
        if ← IO.hasFinished task then
          let result := (Json.parse (task.get.toOption.getD "")).toOption.getD Json.null
          let ui := { w.ui with savingEdit := false }
          let ui := if !jBool result "ok" then
              { ui with fileError := some (jNat req "contact_id", jStr result "error" "Edit unconfirmed. Sync and check.") }
            else if ui.editing.any (fun e => e.1.id == jNat req "message_id") then
              if ui.composer.text.trimAscii.toString == jStr req "text" then ui.endEdit
              else { ui with editing := ui.editing.map fun (m, draft, reply) =>
                ({ m with body := jStr req "text" }, draft, reply) }
            else ui
          w := { w with editTask := none, lastSyncPollMs := 0, ui }
          dirty := true
      if let some (cid, task) := w.reacting then
        if ← IO.hasFinished task then
          let result := (Json.parse (task.get.toOption.getD "")).toOption.getD Json.null
          let err := if jBool result "ok" then none else
            some (cid, jStr result "error" "Reaction unconfirmed. Check before retrying.")
          w := { w with reacting := none, lastSyncPollMs := 0, ui := { w.ui with reactionError := err } }
          dirty := true
      if !w.pendingRpcs.isEmpty then
        let queue := w.pendingRpcs
        w := { w with pendingRpcs := [] }
        for req in queue do
          if jStr req "op" == "edit" then
            let task ← IO.asTask (prio := .dedicated) (callLocald sockPath req 25000)
            w := { w with editTask := some (req, task) }
            continue
          if jStr req "op" == "react" then
            if w.reacting.isSome then
              w := { w with pendingRpcs := w.pendingRpcs ++ [req] }
            else
              let cid := (w.ui.messages.find? (·.id == jNat req "message_id")).map (·.contactId)
              let task ← IO.asTask (prio := .dedicated) (callLocald sockPath req 25000)
              w := { w with reacting := some (cid.getD w.ui.activeContactId, task),
                            ui := { w.ui with reactionError := none } }
              dirty := true
            continue
          let resp ← callLocald sockPath req 12000
          let (ui', ok) := applySnapshotJson w.ui resp 0
          if ok || ui'.statusBanner != w.ui.statusBanner then
            w := { w with ui := ui' }
            dirty := true
      let nowMs ← IO.monoMsNow
      let voicePending := w.ui.messages.any (fun m => m.scanning || m.transcribing)
      if let some (cid, task) := w.snapshotTask then
        if ← IO.hasFinished task then
          let resp := task.get.toOption.getD ""
          w := { w with snapshotTask := none }
          let parsed := (Json.parse resp).toOption.getD Json.null
          if !jBool parsed "unchanged" && (cid == w.ui.activeContactId || jNat parsed "notification_message_id" > 0) then
            let (ui', ok) := applySnapshotJson w.ui resp 0
            let initial := w.revision.isEmpty
            if ok then w := { w with revision := jStr parsed "revision" }
            let opened := ui'.notificationTarget != 0
            if ok && (initial || opened || w.ui.notificationTarget != 0 || ui'.activeContactId != w.ui.activeContactId || ui'.contacts != w.ui.contacts || ui'.messages != w.ui.messages ||
                      ui'.localSends != w.ui.localSends || ui'.composerChannel != w.ui.composerChannel ||
                      ui'.mobileSmsConnected != w.ui.mobileSmsConnected ||
                      ui'.pendingSmsCount != w.ui.pendingSmsCount ||
                      ui'.contacts.any (fun c => !c.avatarPath.isEmpty && (w.atlas.lookup c.avatarPath).isNone) ||
                      ui'.messages.any (fun m => m.mediaPath.endsWith ".rgba" && (w.atlas.lookup m.mediaPath).isNone)) then
              w := if opened then
                { w with ui := ui', coasting := false, followDistance := 0, messageRange := none }
              else { w with ui := ui' }
              dirty := true
      let reveal := fun (m : ChatMessage) =>
        if m.delivery == .pending && wall >= m.timestampMs + 300 then { m with showClock := true } else m
      if w.ui.messages.any (fun m => !m.showClock && (reveal m).showClock) ||
          w.ui.localSends.any (fun i => !i.message.showClock && (reveal i.message).showClock) then
        w := { w with ui := { w.ui with messages := w.ui.messages.map reveal
                                        localSends := w.ui.localSends.map fun i => { i with message := reveal i.message } } }
        dirty := true
      let busy := w.ui.localSends.any (fun i => i.message.contactId == w.ui.activeContactId && i.message.delivery == .pending) || w.ui.messages.any (·.delivery == .pending)
      if up && w.snapshotTask.isNone && nowMs - w.lastSyncPollMs >= (if busy then 120 else if w.ui.messages.any (·.playing) then 250 else if voicePending then 750 else 1500) then
        let cid := w.ui.activeContactId
        -- Use only rows from the last painted frame. A stale snapshot must
        -- never mark a newer arrival (or a background window) as read.
        let visible := if rt.windowFocused && w.viewer.isNone && !w.ui.showBridgeSheet &&
            !w.ui.kitPalette.isOpen && w.ui.kitContextMenu.isNone && !w.coasting then
          w.ui.messages.filterMap fun m =>
            if m.contactId == cid && !m.isOutgoing && !m.isReadLocally &&
                rt.hitRegions.any (fun (hid, r) => hid == Ui.widMsgRowBase + m.id && r.h >= pxToSub 12) then
              some (jNum m.id)
            else none
          else []
        let req := match mkRpcSnapshot cid with
          | .obj fields =>
            let fields := if visible.isEmpty then fields else fields.push ("visible_ids", .arr visible.toArray)
            Json.obj (fields.push ("revision", .str (if voicePending || w.ui.messages.any (·.playing) then "" else w.revision)))
          | other => other
        let task ← IO.asTask (prio := .dedicated) (callLocald sockPath req 2500)
        w := { w with snapshotTask := some (cid, task), lastSyncPollMs := nowMs }
      let (wImg, imgLoaded) ← syncImageCache w
      w := wImg
      if imgLoaded then dirty := true
      let logW := rt.vulkan.width * 120 / max 1 rt.wayland.scale120
      let moved := advanceScroll w logW (rt.vulkan.height * 120 / max 1 rt.wayland.scale120) nowMs
      if moved.ui.rosterThumb != w.ui.rosterThumb || w.coasting then dirty := true
      w := moved
      let next := followThread w (max 1 (logW - w.ui.shellLayout.effectiveSidebarWidthPx)) nowMs
      if next.ui.threadScrollPx != w.ui.threadScrollPx then dirty := true
      w := next
      if w.ui.syncing then
        w := { w with ui := { w.ui with spinnerPhase := (w.ui.spinnerPhase + 1) % 12 } }
        dirty := true
      if themeFd.isSome then
        let ui := followAppearance w.ui (← themePoll)
        if ui.isDark != w.ui.isDark then
          w := { w with ui }
          dirty := true
      let restoreComposerFocus := rt.windowFocused && rt.focus.owner.isNone &&
        rt.focusableOrder.contains Ui.widComposerInput
      w := { w with restoreComposerFocus }
      return (w, if dirty then some rt.viewportDeviceRect else none)

    let viewFrame (rt : Runtime.RuntimeState WindowApp) :
        IO (Runtime.FrameView × List Runtime.ScrollRegion) := do
      let sc := max 1 rt.wayland.scale120
      let devW := rt.vulkan.width
      let devH := rt.vulkan.height
      if let some v := rt.app.viewer then
        let fv ← Ui.composeViewer shaper rt.atlas devW devH sc rt.app.ui.isDark v.video v.failed v.frame v.playback
        return (fv, [])
      let effFocus : FocusState := if rt.windowFocused then rt.focus else {}
      let fv ← Ui.composeRelayScene shaper rt.atlas devW devH sc rt.app.ui rt.app.atlas.lookup rt.app.atlas.generation effFocus
        lastLayout.set rt.app.messageRange
      return (fv, toScrollRegions (← lastLayout.get).scrolls)

    let relayCursorShape (rt : Runtime.RuntimeState WindowApp) : Option UInt32 :=
      let w := rt.app
      let lay := w.ui.shellLayout
      let sbW : Int := Int.ofNat (if lay.sidebarVisible then lay.sidebarWidthPx else 0)
      if let some v := w.viewer then
        some (if v.playback.hover.isSome then 4 else 1)
      else if lay.resizingDivider || (lay.sidebarVisible && (w.pointerX - sbW).natAbs <= 4) then
        some 21 -- col-resize on sidebar divider
      else if w.ui.kitContextMenu.isSome then
        some 4  -- pointer in open context menu
      else
        match rt.hoveredEntity.orElse (fun _ => w.ui.hoveredHitId) with
        | some hid =>
          if hid == Ui.widComposerInput then some 9 -- text I-beam in composer
          else if hid >= Ui.widMsgRowBase && hid < Ui.widMsgReplyBase then
            some (if (messageAt w hid (w.pointerX * subPerPx) (w.pointerY * subPerPx)).isSome then 9 else 1)
          else some 4 -- pointer on buttons, links, roster rows, filter pills, reply/react, footer
        | none => some 1

    let rtFinal ← Runtime.runWindow rt0 stepWindowEvent viewFrame
      (extraFd := themeFd) (hasProducer := fun _ => themeFd.isSome)
      (focusChange := relayFocusChange)
      (pollFrame := pollFrame) (images := fun w => match w.viewer with
        | some v => v.frame.toList.toArray
        | none => w.atlas.toImageStore)
      (cursorShape := relayCursorShape)
      (animationVisible := fun rt =>
        let sp : ScrollPhysics := { coasting := rt.app.coasting }
        needsFrameFromShell sp {} rt.app.eventNowMs false false rt.app.ui.syncing (rt.app.followDistance > 0) false false
          || rt.app.viewer.isSome || up
          || rt.app.ui.note.any (fun n => n.recording || n.playing || !n.action.isEmpty)
          || rt.app.mentionTask.isSome || rt.app.sending.isSome)
      (animationPeriodMs := fun rt => if rt.app.viewer.any (fun v => !v.failed && (v.video || v.loading)) || rt.app.coasting || rt.app.followDistance > 0 then 16 else if rt.app.ui.note.any (·.recording) then 20 else if rt.app.snapshotTask.isSome || rt.app.ui.messages.any (·.delivery == .pending) || rt.app.mentionTask.isSome || rt.app.sending.isSome || rt.app.picking.isSome || rt.app.noteTask.isSome then 80 else if rt.app.ui.note.any (fun n => n.playing) || rt.app.ui.messages.any (·.playing) then 250 else 1000)
    if let some n := rtFinal.app.ui.note then
      if !n.key.isEmpty && n.action != "send" then
        let _ ← callLocald sockPath (Json.mkObj [("op", .str "voice_draft"), ("durable", .bool true), ("action", .str "discard"),
          ("contact_id", jNum n.cid), ("key", .str n.key)]) 500
    let _ ← playerStep 2 ""
    Runtime.shutdownRuntime rtFinal
  finally
    fonts.close

def runInteractive : IO Unit := do
  if let some pinned ← fixedTheme then return ← runRelayWindow pinned none
  -- Subscribe before reading so a change during startup stays queued.
  let fd ← themeOpen
  try
    let dark := match ← detectSystemThemeMode with
      | .light => false
      | _ => true
    runRelayWindow dark (if fd == 0 then none else some (fd - 1))
  finally
    themeClose

/-- Synthetic key-to-composed-scene benchmark. Never opens a socket or contacts a provider. -/
def runSendBench (dir : String) : IO Unit := do
  let fonts ← KitFontBank.openDefault
  try
    for dark in [true, false] do
      let theme := if dark then "dark" else "light"
      let base := { (demoRelayState dark true) with sendSession := "test-session", wallMs := 1797897600000 }
      let start : WindowApp := { ui := reduce base (.setComposerText "Synthetic instant send") }
      let mut atlas : Text.GlyphAtlasCache := { pageWidth := 1024, pageHeight := 1024, pad := 1 }
      let mut samples := []
      for i in [:41] do
        let t ← IO.monoNanosNow
        let sent := triggerComposerSend start
        let (cache, _, _, _, _) ← Ui.composeRelayScene (toTreeShaper fonts) atlas 1280 800 120 sent.ui
        let elapsed := (← IO.monoNanosNow) - t
        atlas := cache
        if i > 0 then samples := elapsed :: samples
      let sorted := samples.mergeSort
      IO.println s!"{theme} send-to-scene n=40 median_us={sorted[19]! / 1000} p95_us={sorted[37]! / 1000}"
      let sent := (triggerComposerSend start).ui
      let item := sent.localSends.head!
      let ack := { item.message with id := 12345, delivery := .sent }
      let confirmed := { sent with messages := sent.messages ++ [ack], localSends := reconcileSends sent.localSends [ack] }
      unless confirmed.localSends.isEmpty && (Ui.threadMessages confirmed).length == (Ui.threadMessages sent).length do
        throw <| IO.userError "client ID reconciliation failed"
      let again := (triggerComposerSend { ui := reduce sent (.setComposerText item.message.body) }).ui
      unless (reconcileSends again.localSends [ack]).length == 1 do
        throw <| IO.userError "identical messages collapsed"
      renderStatePng fonts sent (System.FilePath.mk (dir ++ "/" ++ theme ++ "-pending.png"))
      renderStatePng fonts confirmed (System.FilePath.mk (dir ++ "/" ++ theme ++ "-sent.png"))
  finally
    fonts.close

end RelayDesktop

def main (args : List String) : IO UInt32 := do
  match args with
  | ["--send-bench", dir] =>
    RelayDesktop.runSendBench dir
    return 0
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
