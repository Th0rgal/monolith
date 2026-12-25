import LeanUI.Defs
import LeanUI.Kit.Theme
import LeanUI.Kit.Selection
import LeanUI.Kit.ContextMenu
import LeanUI.Kit.CommandPalette
import LeanUI.Kit.AppShell
import LeanUI.Widgets.Composer
/-!
# RelayDesktop.State — Pure Verified Domain Model & Reducer for Relay Desktop (`0` FFI)

Unified 4-channel stealth-read messaging state (`WhatsApp`, `Signal`, `Telegram`, `Mobile SMS`):
- **Stealth Reading (Ghost Mode)**: opening or reading a thread clears `unreadLocal` while strictly
  preserving `hasUnackedRemote` and `isReadReceiptSent`. Read receipts are only sent on explicit
  `sendReadReceipt` (`VU ✓`) or outgoing reply.
- **Mobile SMS Connected vs Standby Outbox**: when `mobileSmsConnected = true`, outgoing SMS enter
  `.sent`; when `mobileSmsConnected = false`, outgoing SMS enter `.queued` and increment
  `pendingSmsCount`, transitioning automatically to `.sent` when `onMobileReconnected` fires.
- **Multi-Identity Contact Merging (`LIER`) & Multi-Selection (`LeanUI.Kit.SelectionState`)**:
  Shift-click contiguous range and Cmd/Ctrl-click toggle across conversation threads.
-/
namespace RelayDesktop

open LeanUI
open LeanUI.Kit
open LeanUI.Kit.ContextMenu
open LeanUI.Kit.CommandPalette
open LeanUI.Kit.AppShell

inductive Channel where
  | whatsapp
  | signal
  | telegram
  | sms
  deriving DecidableEq, Repr, Inhabited

namespace Channel

def code : Channel → String
  | .whatsapp => "WA"
  | .signal => "SG"
  | .telegram => "TG"
  | .sms => "SMS"

def label : Channel → String
  | .whatsapp => "WhatsApp"
  | .signal => "Signal"
  | .telegram => "Telegram"
  | .sms => "Mobile SMS"

def fromCode (s : String) : Channel :=
  let u := s.trimAscii.toString.toUpper
  if u == "WA" || u == "WHATSAPP" then .whatsapp
  else if u == "SG" || u == "SIGNAL" then .signal
  else if u == "TG" || u == "TELEGRAM" then .telegram
  else if u == "SMS" || u == "MMS" then .sms
  else .whatsapp

def next : Channel → Channel
  | .whatsapp => .signal
  | .signal => .telegram
  | .telegram => .sms
  | .sms => .whatsapp

end Channel

inductive InboxFilter where
  | all
  | unread
  | favorites
  | alerts
  | archived
  deriving DecidableEq, Repr, Inhabited

namespace InboxFilter

def id : InboxFilter → String
  | .all => "filter:all"
  | .unread => "filter:unread"
  | .favorites => "filter:favorites"
  | .alerts => "filter:alerts"
  | .archived => "filter:archived"

def title : InboxFilter → String
  | .all => "All Messages"
  | .unread => "Unread"
  | .favorites => "Favorites"
  | .alerts => "Alerts & OTP"
  | .archived => "Archived"

end InboxFilter

inductive ChannelFilter where
  | any
  | only (ch : Channel)
  deriving DecidableEq, Repr, Inhabited

inductive DeliveryState where
  | sent
  | sentMobile
  | pending
  | unconfirmed
  | queued
  | failed
  deriving DecidableEq, Repr, Inhabited

namespace DeliveryState

def fromString (s : String) : DeliveryState :=
  let l := s.trimAscii.toString.toLower
  if l == "queued" then .queued
  else if l == "sending" || l == "pending" then .pending
  else if l == "unconfirmed" then .unconfirmed
  else if l == "sent_mobile" then .sentMobile
  else if l == "failed" then .failed
  else .sent

def badgeLabel : DeliveryState → String
  | .pending => "Sending…"
  | .unconfirmed => "Not confirmed"
  | .sent => "Sent"
  | .sentMobile => "Sent on Razr"
  | .queued => "Queued · Razr"
  | .failed => "Failed"

end DeliveryState

structure BridgeInfo where
  channel : Channel
  connected : Bool := false
  status : String := "standby"
  detail : String := ""
  deriving DecidableEq, Repr, Inhabited

structure ReactionChip where
  emoji : String
  count : Nat := 1
  mine : Bool := false
  deriving DecidableEq, Repr, Inhabited

structure ChatMessage where
  clientId : String := ""
  showClock : Bool := false
  id : Nat
  contactId : Nat
  channel : Channel
  sender : String
  body : String
  timeLabel : String := ""
  timestampMs : Nat := 0
  isOutgoing : Bool := false
  isReadLocally : Bool := true
  isReadReceiptSent : Bool := true
  delivery : DeliveryState := .sent
  replyToSender : String := ""
  replyToText : String := ""
  edited : Bool := false
  isCall : Bool := false
  canEdit : Bool := false
  voice : Bool := false
  playing : Bool := false
  positionMs : Nat := 0
  durationMs : Nat := 0
  waveform : Array Nat := #[]
  scanning : Bool := false
  transcribing : Bool := false
  transcript : String := ""
  voiceError : String := ""
  cachedTranscript : Bool := false
  mediaPath : String := ""
  mediaW : Nat := 0
  mediaH : Nat := 0
  reactions : List ReactionChip := []
  deriving DecidableEq, Repr, Inhabited

structure ContactSummary where
  id : Nat
  displayName : String
  isGroup : Bool := false
  avatarPath : String := ""
  channels : List Channel := [.whatsapp]
  phoneOrHandle : String := ""
  isPinned : Bool := false
  isHidden : Bool := false
  isArchived : Bool := false
  isAlert : Bool := false
  recentSms : Bool := false
  unreadLocal : Nat := 0
  hasUnackedRemote : Bool := false
  queuedCount : Nat := 0
  lastTimeLabel : String := ""
  lastTimestampMs : Nat := 0
  lastChannel : Channel := .whatsapp
  lastIncoming : Option Channel := none
  lastSender : String := ""
  typing : String := ""
  lastBody : String := ""
  lastOutgoing : Bool := false
  deriving DecidableEq, Repr, Inhabited

/-- Relay's composer: the shared lean-ui editor buffer on text-input entity `1` (so the runtime
routes committed text and IME to it), send button `2`, attach button `305`. -/
def relayComposer : LeanUI.Widgets.ComposerBuffer :=
  { composerWidgetId := 1, sendButtonId := some 2, attachButtonId := some 305, placeholder := "Message…" }

/-- Empty the composer after a send, keeping its ids, placeholder and undo history. -/
@[simp] def clearedComposer (buf : LeanUI.Widgets.ComposerBuffer) : LeanUI.Widgets.ComposerBuffer :=
  { buf.pushUndoSnapshot with
    text := "", cursorOffset := 0, wheelTop := none, preferredX := none
    imePreeditOffset := 0, imePreeditLen := 0, imePreeditText := "" }

structure ReplyDraft where
  messageId : Nat
  sender : String
  snippet : String
  deriving DecidableEq, Repr, Inhabited

structure DraftFile where
  contactId : Nat
  path : String
  preview : String := ""
  deriving Repr, Inhabited, DecidableEq

/-- Local sends live outside the daemon snapshot until a matching row arrives. -/
structure SignalTag where
  start : Nat
  handle : String
  recipient : String
  channel : Channel := .signal
  deriving DecidableEq, Repr, Inhabited

private def mentionChar (c : Char) := c.isAlphanum || c == '_' || c.toNat >= 128

private def mentionBoundary (c : Char) := c.isWhitespace || "([{".toList.contains c

-- Preserve only tags wholly outside the edited span.
def moveTags (tags : List SignalTag) (old new : String) : List SignalTag := Id.run do
  if tags.isEmpty || old == new then return tags
  let common := fun (a b : List Char) => ((a.zip b).takeWhile fun (x,y) => x == y).length
  let left := common old.toList new.toList
  let right := min (min old.length new.length - left) (common old.toList.reverse new.toList.reverse)
  let chars := new.toList.toArray
  return tags.filterMap fun tag => do
    let start ← if tag.start + tag.handle.length + 1 <= left then some tag.start
      else if tag.start >= old.length - right then some (tag.start + new.length - old.length)
      else none
    guard (start == 0 || chars[start - 1]?.any mentionBoundary)
    guard (!chars[start + tag.handle.length + 1]?.any mentionChar)
    return { tag with start }

structure LocalSend where
  tags : List SignalTag := []
  message : ChatMessage
  reply : Option ReplyDraft
  afterId : Nat
  rowId : Nat := 0
  attachment : Option (DraftFile × String) := none
  deriving DecidableEq, Repr, Inhabited

def ContactSummary.replyChannel (c : ContactSummary) : Channel :=
  match c.lastIncoming with
  | some ch => if c.channels.contains ch then ch else c.lastChannel
  | none => c.lastChannel

structure VoiceDraft where
  cid : Nat
  key : String := ""
  recording : Bool := true
  duration : Nat := 0
  peaks : Array Nat := #[]
  position : Nat := 0
  seekTo : Nat := 0
  playing : Bool := false
  included : Bool := false
  beforeText : String := ""
  sendChannel : Channel := .telegram
  sendText : String := ""
  action : String := "record"
  deriving Inhabited, Repr, BEq

/-- Complete pure state of Relay Desktop. -/
structure RelayState where
  isDark : Bool := true
  shellLayout : ShellLayoutState := { sidebarWidthPx := 304 }
  filter : InboxFilter := .all
  channelFilter : ChannelFilter := .any
  showBridgeSheet : Bool := false
  contacts : List ContactSummary := []
  activeContactId : Nat := 0
  messages : List ChatMessage := []
  bridges : List BridgeInfo := [
    { channel := .whatsapp, connected := true, status := "connected", detail := "Spark WA Bridge · Connected" },
    { channel := .signal, connected := true, status := "connected", detail := "Spark Signal-CLI · Connected" },
    { channel := .telegram, connected := true, status := "connected", detail := "Spark MTProto · Connected" },
    { channel := .sms, connected := false, status := "standby", detail := "Razr 60 Ultra standby · auto-sends on connect" }
  ]
  mobileSmsConnected : Bool := false
  pendingSmsCount : Nat := 0
  composerChannel : Channel := .telegram
  manualChannel : Bool := false
  localSends : List LocalSend := []
  draftFiles : List DraftFile := []
  note : Option VoiceDraft := none
  editing : Option (ChatMessage × LeanUI.Widgets.ComposerBuffer × Option ReplyDraft) := none
  savingEdit : Bool := false
  savedDrafts : List (Nat × String) := []
  reactionError : Option (Nat × String) := none
  fileError : Option (Nat × String) := none
  selectionAnchor : Option Nat := none
  composer : LeanUI.Widgets.ComposerBuffer := relayComposer
  composerFocused : Bool := true
  tags : List SignalTag := []
  savedTags : List (Nat × List SignalTag) := []
  mentionChannel : Channel := .telegram
  mentionIds : List (String × String) := []
  mentionMembers : List (String × String) := []
  mentionContact : Nat := 0
  mentionIndex : Nat := 0
  mentionDismissed : Bool := false
  newRecipientOpen : Bool := false
  newRecipientPhone : String := ""
  replyDraft : Option ReplyDraft := none
  selection : SelectionState String := {}
  kitContextMenu : Option ContextMenuState := none
  kitPalette : PaletteState := { placeholder := "Jump to contact, channel, or command (Cmd+K)…" }
  rosterThumb : Bool := false
  rosterScrollPx : Nat := 0
  /-- None follows the bottom. Otherwise preserve the first row and its clipped pixels. -/
  threadAnchor : Option (Nat × Nat) := none
  /-- Remaining distance during the short animation to the bottom. -/
  threadScrollPx : Nat := 0
  notificationTarget : Nat := 0
  favoriteIcons : List (Nat × String) := []
  favoriteTarget : Option Nat := none
  reactionTarget : Option Nat := none
  moreReactions : Bool := false
  hoveredHitId : Option Nat := none
  voiceScrub : Option (Nat × Nat) := none
  syncing : Bool := false
  spinnerPhase : Nat := 0
  sendSession : String := ""
  wallMs : Nat := 0
  nextLocalMsgId : Nat := 900000
  statusBanner : String := ""
  deriving Repr, Inhabited

def RelayState.editorRange (st : RelayState) : Nat × Nat :=
  let pos := min st.composer.cursorOffset st.composer.text.length
  let anchor := min (st.selectionAnchor.getD pos) st.composer.text.length
  (min anchor pos, max anchor pos)

/-- Replace selected Unicode scalars and retain a single undo step. -/
def RelayState.replaceSelection (st : RelayState) (txt : String) : LeanUI.Widgets.ComposerBuffer :=
  let (a, b) := st.editorRange
  let buf := st.composer
  if a == b then buf.insertText txt else
    let pos := a + txt.length
    { buf.pushUndoSnapshot with
      text := (buf.text.take a).toString ++ txt ++ (buf.text.drop b).toString
      cursorOffset := pos, imePreeditOffset := pos, preferredX := none, wheelTop := none
      imePreeditText := "", imePreeditLen := 0 }


/-- Committed composer text (no IME preedit). -/
def RelayState.composerText (st : RelayState) : String := st.composer.text

/-- Visible contacts matching the active `InboxFilter` and `ChannelFilter`.
    Fresh unread SMS surface above favorites. Hidden contacts stay at the bottom. -/
def visibleContacts (st : RelayState) : List ContactSummary :=
  let filtered := st.contacts.filter fun c =>
    let filterOk :=
      match st.filter with
      | .all => !c.isArchived
      | .unread => !c.isArchived && c.unreadLocal > 0
      | .favorites => !c.isArchived && c.isPinned
      | .alerts => !c.isArchived && c.isAlert
      | .archived => c.isArchived
    let chOk :=
      match st.channelFilter with
      | .any => true
      | .only ch => c.channels.contains ch
    filterOk && chOk
  let hidden := filtered.filter (·.isHidden)
  let filtered := filtered.filter (!·.isHidden)
  let byTime := fun (a b : ContactSummary) => decide (a.lastTimestampMs >= b.lastTimestampMs)
  if st.filter == .alerts || st.channelFilter == .only .sms then
    filtered.mergeSort byTime ++ hidden
  else if st.filter == .all || st.filter == .unread then
    let (fresh, others) := filtered.partition fun c => c.recentSms && c.unreadLocal > 0
    let (pinned, rest) := others.partition (·.isPinned)
    fresh.mergeSort byTime ++ pinned ++ rest ++ hidden
  else
    filtered ++ hidden

def visibleContactIds (st : RelayState) : List String :=
  (visibleContacts st).map fun c => toString c.id

def activeContact? (st : RelayState) : Option ContactSummary :=
  st.contacts.find? fun c => c.id == st.activeContactId

def RelayState.mentionQuery (st : RelayState) : Option String := do
  let note := st.note.filter (·.cid == st.activeContactId)
  let groupText := st.composerChannel != .sms && st.editing.isNone && note.isNone &&
    !st.draftFiles.any (·.contactId == st.activeContactId)
  guard (!note.any (·.recording) && groupText &&
    (activeContact? st).any (·.isGroup) &&
    st.composerFocused && !st.kitPalette.isOpen && !st.mentionDismissed &&
    st.selectionAnchor.isNone && st.composer.imePreeditText.isEmpty)
  let before := (st.composer.text.take st.composer.cursorOffset).toString.toList.reverse
  let query := before.takeWhile mentionChar
  let '@' :: rest := before.drop query.length | none
  guard (rest.head?.all mentionBoundary)
  return String.ofList query.reverse

def RelayState.mentionMatches (st : RelayState) : List (String × String) := Id.run do
  if st.mentionContact != st.activeContactId || st.mentionChannel != st.composerChannel then return []
  let some q := st.mentionQuery | return []
  let needle := q.toLower
  return st.mentionMembers.filter fun (name, handle) =>
    handle.toLower.contains needle || name.toLower.contains needle

def RelayState.updateDraft (st : RelayState) (buf : LeanUI.Widgets.ComposerBuffer) : RelayState :=
  { st with composer := buf, selectionAnchor := none, mentionIndex := 0, mentionDismissed := false
            tags := if st.editing.isSome then st.tags else moveTags st.tags st.composer.text buf.text }

def RelayState.pickMention (st : RelayState) (index : Nat) : RelayState := Id.run do
  let some (_, handle) := st.mentionMatches[index]? | return st
  let some q := st.mentionQuery | return st
  let cursor := st.composer.cursorOffset
  let tail := (st.composer.text.drop cursor).toString
  let stop := cursor + (tail.toList.takeWhile mentionChar).length
  let selected := { st with selectionAnchor := some (cursor - q.length - 1)
                            composer := { st.composer with cursorOffset := stop } }
  let text := "@" ++ handle ++ (if stop == st.composer.text.length then " " else "")
  let next := st.updateDraft (selected.replaceSelection text)
  let start := cursor - q.length - 1
  let tags := if st.composerChannel != .sms then
      match st.mentionIds.lookup handle with
      | some recipient => if recipient.isEmpty then next.tags else
          { start, handle, recipient, channel := st.composerChannel } :: next.tags.filter (·.start != start)
      | none => next.tags
    else next.tags
  return { next with tags, mentionDismissed := true }

def totalUnreadCount (st : RelayState) : Nat :=
  st.contacts.foldl (fun acc c => if !c.isArchived then acc + c.unreadLocal else acc) 0

def totalAlertsUnread (st : RelayState) : Nat :=
  st.contacts.foldl (fun acc c => if !c.isArchived && c.isAlert then acc + c.unreadLocal else acc) 0

def totalFavoritesCount (st : RelayState) : Nat :=
  st.contacts.foldl (fun acc c => if !c.isArchived && c.isPinned then acc + 1 else acc) 0

def channelContactCount (st : RelayState) (ch : Channel) : Nat :=
  st.contacts.foldl (fun acc c => if !c.isArchived && c.channels.contains ch then acc + 1 else acc) 0

def isChannelConnected (st : RelayState) (ch : Channel) : Bool :=
  match ch with
  | .sms => st.mobileSmsConnected
  | _ => (st.bridges.find? (·.channel == ch)).map (·.connected) |>.getD false

/-- Actions handled by Relay Desktop's pure reducer. -/
inductive RelayAction where
  | selectFilter (f : InboxFilter)
  | selectChannelFilter (cf : ChannelFilter)
  | toggleBridgeSheet
  | selectContact (cid : Nat)
  | selectRosterRow (cidStr : String) (shift cmd : Bool)
  | sendReadReceipt (cid : Nat)
  | togglePin (cid : Nat)
  | toggleArchive (cid : Nat)
  | setComposerChannel (ch : Channel)
  | cycleComposerChannel
  | setComposerText (txt : String)
  | appendComposerText (txt : String)
  | backspaceComposer
  | setPreedit (pre : String)
  | setComposer (buf : LeanUI.Widgets.ComposerBuffer)
  | startReply (msgId : Nat) (sender snippet : String)
  | cancelReply
  | submitComposer (timeLabel : String)
  | onMobileReconnected
  | toggleTheme
  | toggleSidebar
  | resizeSidebarTo (widthPx : Nat)
  | openPalette
  | closePalette
  | openContextMenu (cm : ContextMenuState)
  | closeContextMenu
  | escape
  deriving Repr

def RelayState.currentNote (st : RelayState) : Option VoiceDraft :=
  st.note.filter (·.cid == st.activeContactId)

def RelayState.endEdit (st : RelayState) : RelayState :=
  match st.editing with
  | none => st
  | some (_, draft, reply) =>
    { st with editing := none, composer := draft, selectionAnchor := none, replyDraft := reply, fileError := none }

/-- Keep the caption with its conversation even if a picker or upload is still open. -/
def RelayState.switchDraft (st : RelayState) (cid : Nat) : RelayState :=
  if cid == st.activeContactId then st else
  let st := st.endEdit
  let text := (st.savedDrafts.lookup cid).getD ""
  let saved := st.savedDrafts.filter (fun d => d.1 != cid && d.1 != st.activeContactId)
  let saved := if st.activeContactId == 0 || st.composer.text.isEmpty then saved
    else (st.activeContactId, st.composer.text) :: saved
  let others := st.savedTags.filter (fun d => d.1 != cid && d.1 != st.activeContactId)
  let savedTags := if st.tags.isEmpty then others else (st.activeContactId, st.tags) :: others
  { st with savedTags, tags := (st.savedTags.lookup cid).getD [], savedDrafts := saved
            mentionDismissed := false, mentionIndex := 0, selectionAnchor := none
            composer := relayComposer.insertText text, replyDraft := none }

/-- Non-recursive stealth-read contact selection helper shared by `.selectContact` and `.selectRosterRow`. -/
def selectContactCore (st : RelayState) (cid : Nat) : RelayState :=
  let contacts' := st.contacts.map fun c =>
    if c.id == cid then { c with unreadLocal := 0 } else c
  let msgs' := st.messages.map fun m =>
    if m.contactId == cid then { m with isReadLocally := true } else m
  let nextCh :=
    match contacts'.find? (·.id == cid) with
    | some c => c.replyChannel
    | none => st.composerChannel
  { (st.switchDraft cid) with
    activeContactId := cid
    showBridgeSheet := false
    contacts := contacts'
    messages := msgs'
    composerChannel := nextCh
    manualChannel := false
    selection := st.selection.plainClick (toString cid)
    replyDraft := none
    favoriteTarget := none
    reactionTarget := none
    threadAnchor := none
    threadScrollPx := 0 }

/-- Pure state transition function (`0` FFI). -/
def reduce (st : RelayState) (act : RelayAction) : RelayState :=
  match act with
  | .selectFilter f =>
    { st with filter := f, showBridgeSheet := false, rosterScrollPx := 0
              channelFilter := if f == .alerts then .any else st.channelFilter }

  | .selectChannelFilter cf =>
    -- SMS is a direct inbox shortcut, even from Favorites or OTP.
    let reset := cf == .only .sms || (st.filter == .alerts && cf != .any)
    { st with channelFilter := cf, showBridgeSheet := false, rosterScrollPx := 0
              filter := if reset then .all else st.filter }

  | .toggleBridgeSheet =>
    { st with showBridgeSheet := !st.showBridgeSheet }

  | .selectContact cid =>
    -- STEALTH READ: clears `unreadLocal` & marks local `isReadLocally = true`,
    -- while strictly preserving `hasUnackedRemote` and `isReadReceiptSent`!
    selectContactCore st cid

  | .selectRosterRow cidStr shift cmd =>
    let order := visibleContactIds st
    let sel' :=
      if shift then st.selection.shiftClick order cidStr
      else if cmd then st.selection.toggleClick cidStr
      else st.selection.plainClick cidStr
    match cidStr.toNat? with
    | some cid =>
      if !shift && !cmd then
        let st' := selectContactCore st cid
        { st' with selection := sel' }
      else
        { st with selection := sel' }
    | none =>
      { st with selection := sel' }

  | .sendReadReceipt cid =>
    -- Explicit `VU ✓`: acknowledges both local and remote read state.
    let contacts' := st.contacts.map fun c =>
      if c.id == cid then { c with unreadLocal := 0, hasUnackedRemote := false } else c
    let msgs' := st.messages.map fun m =>
      if m.contactId == cid then { m with isReadLocally := true, isReadReceiptSent := true } else m
    { st with contacts := contacts', messages := msgs' }

  | .togglePin cid =>
    { st with
      contacts := st.contacts.map fun c =>
        if c.id == cid then { c with isPinned := !c.isPinned } else c }

  | .toggleArchive cid =>
    { st with
      contacts := st.contacts.map fun c =>
        if c.id == cid then { c with isArchived := !c.isArchived } else c }

  | .setComposerChannel ch =>
    { st with composerChannel := ch, manualChannel := true }

  | .cycleComposerChannel =>
    let nextCh :=
      match activeContact? st with
      | some c =>
        match c.channels with
        | [] => st.composerChannel.next
        | chs =>
          let rec findAfter : List Channel → Option Channel
            | [] => none
            | x :: rest =>
              if x == st.composerChannel then rest.head? else findAfter rest
          (findAfter chs).orElse (fun _ => chs.head?) |>.getD st.composerChannel.next
      | none => st.composerChannel.next
    { st with composerChannel := nextCh, manualChannel := true }

  | .setComposerText txt =>
    st.updateDraft { st.composer.pushUndoSnapshot with
        text := txt, cursorOffset := txt.length, imePreeditOffset := txt.length, wheelTop := none }

  | .appendComposerText txt =>
    st.updateDraft (st.replaceSelection txt)

  | .backspaceComposer =>
    let (a, b) := st.editorRange
    st.updateDraft (if a == b then st.composer.deleteAroundCursor 1 0 else st.replaceSelection "")

  | .setPreedit pre =>
    { st with composer := st.composer.setPreedit pre }

  | .setComposer buf =>
    st.updateDraft buf

  | .startReply mid sender snippet =>
    let st := st.endEdit
    let channel := (st.messages.find? (·.id == mid)).map (·.channel) |>.getD st.composerChannel
    { st with
      replyDraft := some { messageId := mid, sender, snippet }
      composerFocused := true
      composerChannel := channel
      manualChannel := false }

  | .cancelReply =>
    { st with replyDraft := none }

  | .submitComposer timeLabel =>
    let body := st.composer.text.trimAscii.toString
    if body.isEmpty || st.activeContactId == 0 then st
    else
      let isQueuedSms := st.composerChannel == .sms && !st.mobileSmsConnected
      let delivery : DeliveryState := if isQueuedSms then .queued else .sent
      let newMsg : ChatMessage := {
        id := st.nextLocalMsgId
        contactId := st.activeContactId
        channel := st.composerChannel
        sender := "Thomas"
        body := body
        timeLabel := timeLabel
        isOutgoing := true
        isReadLocally := true
        isReadReceiptSent := true
        delivery := delivery
        replyToSender := st.replyDraft.map (·.sender) |>.getD ""
        replyToText := st.replyDraft.map (·.snippet) |>.getD ""
      }
      let contacts' := st.contacts.map fun c =>
        if c.id == st.activeContactId then
          { c with
            unreadLocal := 0
            hasUnackedRemote := false
            queuedCount := if isQueuedSms then c.queuedCount + 1 else c.queuedCount
            lastChannel := st.composerChannel
            lastSender := "Thomas"
            lastBody := body
            lastTimeLabel := timeLabel
            lastOutgoing := true }
        else c
      { st with
        messages := st.messages ++ [newMsg]
        contacts := contacts'
        pendingSmsCount := if isQueuedSms then st.pendingSmsCount + 1 else st.pendingSmsCount
        selectionAnchor := none, composer := clearedComposer st.composer
        replyDraft := none
        nextLocalMsgId := st.nextLocalMsgId + 1 }

  | .onMobileReconnected =>
    let msgs' := st.messages.map fun m =>
      if m.channel == .sms && m.delivery == .queued then { m with delivery := .sent } else m
    let contacts' := st.contacts.map fun c => { c with queuedCount := 0 }
    let bridges' := st.bridges.map fun b =>
      if b.channel == .sms then
        { b with connected := true, status := "connected", detail := "Connected (Razr 60 Ultra · Direct Mesh)" }
      else b
    { st with
      mobileSmsConnected := true
      pendingSmsCount := 0
      messages := msgs'
      contacts := contacts'
      bridges := bridges' }

  | .toggleTheme =>
    { st with isDark := !st.isDark }

  | .toggleSidebar =>
    { st with shellLayout := st.shellLayout.toggleSidebar }

  | .resizeSidebarTo w =>
    { st with shellLayout := { st.shellLayout with sidebarWidthPx := clampSidebarWidth w } }

  | .openPalette =>
    { st with kitPalette := st.kitPalette.openFresh (some "Jump to contact, channel, or command (Cmd+K)…") }

  | .closePalette =>
    { st with kitPalette := { st.kitPalette with isOpen := false } }

  | .openContextMenu cm =>
    { st with kitContextMenu := some cm }

  | .closeContextMenu =>
    { st with kitContextMenu := none }

  | .escape =>
    if st.kitContextMenu.isSome then
      { st with kitContextMenu := none }
    else if st.kitPalette.isOpen then
      { st with kitPalette := { st.kitPalette with isOpen := false } }
    else if st.editing.isSome then st.endEdit
    else if st.replyDraft.isSome then
      { st with replyDraft := none }
    else
      { st with selection := st.selection.escapeReset }

/-- Rich deterministic multi-channel demo state for `--headless-golden-suite` Dark & Light verification. -/
def demoRelayState (isDark : Bool) (mobileConnected : Bool := true) : RelayState :=
  let smsDetail :=
    if mobileConnected then "Connected (Razr 60 Ultra · Direct Mesh)"
    else "Razr 60 Ultra standby · 1 SMS queued (auto-sends on connect)"
  let contacts : List ContactSummary := [
    { id := 1
      displayName := "Claire Martin"
      channels := [.telegram, .sms, .whatsapp]
      phoneOrHandle := "+33 6 42 81 19 04"
      isPinned := true
      unreadLocal := 0
      hasUnackedRemote := true
      queuedCount := if mobileConnected then 0 else 1
      lastTimeLabel := "09:44"
      lastChannel := .sms
      lastSender := "Thomas"
      lastBody := if mobileConnected then "On se retrouve devant le hangar AeCP dans 10 min" else "Je t'envoie le code portail dès que j'atterris"
      lastOutgoing := true },
    { id := 2
      displayName := "Benjamin Flores"
      channels := [.signal, .telegram]
      isPinned := true
      unreadLocal := 2
      hasUnackedRemote := true
      lastTimeLabel := "09:38"
      lastChannel := .signal
      lastSender := "Benjamin Flores"
      lastBody := "LeanUI v2 36/36 goldens bit-identical on Orb PR #2505!"
      lastOutgoing := false },
    { id := 3
      displayName := "AeCP PPL 01/2026"
      isGroup := true
      channels := [.whatsapp]
      unreadLocal := 1
      hasUnackedRemote := true
      lastTimeLabel := "08:52"
      lastChannel := .whatsapp
      lastSender := "Pedro Matias"
      lastBody := "METAR LPCS CAVOK 34008KT — piste 35 active ce matin"
      lastOutgoing := false },
    { id := 4
      displayName := "Esteban"
      channels := [.signal]
      unreadLocal := 0
      hasUnackedRemote := false
      lastTimeLabel := "Yest"
      lastChannel := .signal
      lastSender := "Esteban"
      lastBody := "Super clean le nouveau moteur Vulkan 4-byte DMA-BUF"
      lastOutgoing := false },
    { id := 5
      displayName := "Famille des 3 rivières"
      isGroup := true
      channels := [.whatsapp, .sms]
      unreadLocal := 0
      hasUnackedRemote := false
      lastTimeLabel := "Yest"
      lastChannel := .whatsapp
      lastSender := "Maman"
      lastBody := "Photos de Kyoto bien reçues sur Folio, merci !"
      lastOutgoing := false },
    { id := 6
      displayName := "AUTHMSG"
      channels := [.sms]
      isAlert := true
      unreadLocal := 0
      lastTimeLabel := "Mon"
      lastChannel := .sms
      lastSender := "AUTHMSG"
      lastBody := "Your verification code is 492811. Do not share it."
      lastOutgoing := false }
  ]
  let msgs : List ChatMessage := [
    { id := 101
      contactId := 1
      channel := .telegram
      sender := "Claire Martin"
      body := "Salut ! Tu as vu mes notes vocales sur Scribe Desktop ?"
      timeLabel := "09:31"
      isOutgoing := false
      isReadLocally := true
      isReadReceiptSent := true
      reactions := [{ emoji := "❤️", count := 1, mine := true }] },
    { id := 102
      contactId := 1
      channel := .sms
      sender := "Claire Martin"
      body := "Mon réseau data coupe au club, écris-moi plutôt par SMS."
      timeLabel := "09:36"
      isOutgoing := false
      isReadLocally := true
      isReadReceiptSent := false },
    { id := 103
      contactId := 1
      channel := .sms
      sender := "Thomas"
      body := "Reçu 5/5 ! J'arrive en vélo depuis Belém (envoyé du Razr)."
      timeLabel := "09:39"
      isOutgoing := true
      delivery := .sentMobile },
    { id := 104
      contactId := 1
      channel := .sms
      sender := "Thomas"
      body := if mobileConnected
        then "On se retrouve devant le hangar AeCP dans 10 min"
        else "Je t'envoie le code portail dès que j'atterris"
      timeLabel := "09:44"
      isOutgoing := true
      delivery := if mobileConnected then .sent else .queued
      replyToSender := "Claire Martin"
      replyToText := "Mon réseau data coupe au club, écris-moi plutôt par SMS." }
  ]
  { isDark := isDark
    contacts := contacts
    activeContactId := 1
    messages := msgs
    mobileSmsConnected := mobileConnected
    pendingSmsCount := if mobileConnected then 0 else 1
    composerChannel := .sms
    selection := ({} : SelectionState String).plainClick "1"
    bridges := [
      { channel := .whatsapp, connected := true, status := "connected", detail := "Spark WA Bridge · Connected" },
      { channel := .signal, connected := true, status := "connected", detail := "Spark Signal-CLI · Connected" },
      { channel := .telegram, connected := true, status := "connected", detail := "Spark MTProto · Connected" },
      { channel := .sms, connected := mobileConnected, status := if mobileConnected then "connected" else "standby", detail := smsDetail }
    ] }

end RelayDesktop
