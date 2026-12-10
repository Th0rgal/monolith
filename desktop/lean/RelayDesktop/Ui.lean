import LeanUI.Defs
import LeanUI.Style
import LeanUI.Layout
import LeanUI.Scene
import LeanUI.Kit.Theme
import LeanUI.Kit.Icons
import LeanUI.Kit.Selection
import LeanUI.Kit.ContextMenu
import LeanUI.Kit.CommandPalette
import LeanUI.Kit.SidebarTree
import LeanUI.Kit.AppShell
import LeanUI.Widgets.Composer
import RelayDesktop.State
/-!
# RelayDesktop.Ui — Zero-GTK Native `LeanUI.Kit.AppShell` 3-Pane Messaging Interface (`0` FFI)

Implements the Operational Dark (`#141414` + `78%` `#121313` frosted sidebar) and Light
(`#FFFFFF` + `86%` `#F6F6F4` frosted sidebar) desktop UI for **Relay**, matching `Orb Desktop`,
`Scribe Desktop`, `Folio Photos`, `Fuji Bridge v2`, and `Murmure Settings`.

Design language: **Orb chrome + Signal calm.** Quiet surfaces, `1px` hairlines, semantic accents
only, and zero decorative chrome — anything not needed on the current screen is progressive
(hover-only message actions), conditional (strips and pills that appear only when they carry
information), or folded into the `Cmd+K` palette and the `•••` thread menu:
- **Pane 1 (`220px` Resizable Frosted `SidebarTree`)**: `INBOX` (`All`, `Unread`, `Favorites`,
  `Alerts & OTP`, `Archived`) and `CHANNELS` (`WhatsApp`, `Signal`, `Telegram`, `Mobile SMS` with
  live bridge connection dots). Re-clicking the active channel clears the filter; the footer row
  is the Razr / bridge-health entry point.
- **Pane 2 (`284px` Conversation Roster)**: title + `Cmd+K` pill, Shift/Cmd multi-select batch bar
  (`Read`, `Pin`, `LIER` contact merge, `Arch`), circular monogram avatars, channel dots instead of
  `[WA·SG·TG]` text prefixes, `Lilex` `tnum` timestamps, and stealth-unread indicators.
- **Pane 3 (Conversation Thread & Native Composer)**: `35px` header (avatar, name, pin star,
  channel dots, `VU ✓` only while a remote read is unacknowledged, `•••` menu), an SMS queue strip
  only while messages are waiting for the Razr, bubbles with hover-only Reply / Heart, and a
  Signal-style composer (channel chip, `Message…` field, round send button — or `Queue SMS` while
  the mobile bridge is offline).
-/
namespace RelayDesktop.Ui

open LeanUI
open LeanUI.Kit
open LeanUI.Kit.Theme
open LeanUI.Kit.Icons
open LeanUI.Kit.SidebarTree
open LeanUI.Kit.ContextMenu
open LeanUI.Kit.CommandPalette
open LeanUI.Kit.AppShell
open RelayDesktop

-- =============================================================================
-- Stable Widget / Hit-Region IDs
-- =============================================================================

-- Sidebar rows (100..129)
def widSidebarFilterAll : Nat := 101
def widSidebarFilterUnread : Nat := 102
def widSidebarFilterFavs : Nat := 103
def widSidebarFilterAlerts : Nat := 104
def widSidebarFilterArchived : Nat := 105

def widSidebarChanAny : Nat := 110
def widSidebarChanWa : Nat := 111
def widSidebarChanSg : Nat := 112
def widSidebarChanTg : Nat := 113
def widSidebarChanSms : Nat := 114

def widSidebarBridges : Nat := 120
def widSidebarSyncNow : Nat := 121
def widSidebarFooter : Nat := 125

-- Topbar & batch controls (200..229)
def widOpenPalette : Nat := 201
def widSendVu : Nat := 202
def widTogglePin : Nat := 203
def widSyncNow : Nat := 204
def widThemeToggle : Nat := 205
def widThreadMenu : Nat := 206
def widBatchRead : Nat := 210
def widBatchPin : Nat := 211
def widBatchMerge : Nat := 212
def widBatchArchive : Nat := 213

-- Composer controls (300..319)
def widCycleChannel : Nat := 301
/-- The composer must be text-input entity `1` (`LeanUI.isTextInputEntity`) so the runtime
routes committed text, IME and Return to it; `2` is its send button. -/
def widComposerInput : Nat := 1
def widSendBtn : Nat := 2
def widCancelReply : Nat := 304
def widSetChanWa : Nat := 310
def widSetChanSg : Nat := 311
def widSetChanTg : Nat := 312
def widSetChanSms : Nat := 313

-- Dynamic indexed hit bases
def widRosterBase : Nat := 10000      -- 10000 + contact.id
def widMsgRowBase : Nat := 40000      -- 40000 + msg.id  (hover-only bubble row, no click action)
def widMsgReplyBase : Nat := 100000   -- 100000 + msg.id
def widMsgHeartBase : Nat := 200000   -- 200000 + msg.id

-- =============================================================================
-- Pure Layout & Typography Helpers
-- =============================================================================

private def symPad (x y : SubPx) : Edges := Edges.trbl y x y x

private def labelNode (wPx hPx : Nat) (st : TextStyle) (txt : String) (clip : Bool := true) : WidgetNode :=
  let box := BoxStyle.row 0 |>.withFixedSize (pxToSub wPx) (pxToSub hPx)
  let box' := if clip then { box with clip := true } else box
  WidgetNode.text box' st.lineHeightSub [unshapedRun st txt]

private def truncateChars (s : String) (maxChars : Nat) : String :=
  let cs := s.toList
  if cs.length <= maxChars then s
  else if maxChars <= 1 then "…"
  else String.ofList (cs.take (maxChars - 1)) ++ "…"

/-- Word-wrap a message body into at most `maxLines` lines of `maxCols` characters so bubbles
never clip horizontally. -/
def wrapTextLines (raw : String) (maxCols : Nat) (maxLines : Nat := 4) : List String := Id.run do
  let cols := max 18 maxCols
  let clean := raw.replace "\r" ""
  let paragraphs := clean.splitOn "\n"
  let mut out : Array String := #[]
  for para in paragraphs do
    let words := (para.splitOn " ").filter (!·.isEmpty)
    if words.isEmpty then
      if !out.isEmpty && out.size < maxLines then
        out := out.push ""
    else
      let mut cur := ""
      for w in words do
        let wFit := if w.toList.length > cols then truncateChars w cols else w
        let cand := if cur.isEmpty then wFit else cur ++ " " ++ wFit
        if cand.toList.length <= cols then
          cur := cand
        else
          if !cur.isEmpty then
            out := out.push cur
          cur := wFit
      if !cur.isEmpty then
        out := out.push cur
  if out.isEmpty then
    return [truncateChars raw cols]
  if out.size <= maxLines then
    return out.toList
  let kept := (out.toList.take (maxLines - 1))
  let lastLine := truncateChars (out[maxLines - 1]!) (cols - 1) ++ "…"
  return kept ++ [lastLine]

/-- Semantic channel tint matching `ui-style` (`WA` green, `SG` blue, `TG` sky, `SMS` amber). -/
def channelTint (theme : Theme) : Channel → Color
  | .whatsapp => if theme.isDark then 0x199E70FF else 0x10855BFF
  | .signal => if theme.isDark then 0x86AEE4FF else 0x2D6FD1FF
  | .telegram => if theme.isDark then 0x4DB8E8FF else 0x0369A1FF
  | .sms => if theme.isDark then 0xE5A43BFF else 0xB37400FF

def initialsOf (name : String) : String :=
  let words := (name.splitOn " ").filter fun w => !w.trimAscii.toString.isEmpty
  match words with
  | [] => "RL"
  | [w] =>
    let alnum := w.toList.filter Char.isAlphanum
    String.ofList (alnum.take 2) |>.toUpper
  | w1 :: w2 :: _ =>
    let c1 := (w1.toList.find? Char.isAlphanum).getD 'R'
    let c2 := (w2.toList.find? Char.isAlphanum).getD 'L'
    String.ofList [c1, c2] |>.toUpper

private def pillButton (wid : Nat) (wPx hPx : Nat) (bg borderCol fg : Color)
    (txt : String) (mono : Bool := false) (theme : Theme) : WidgetNode :=
  let tStyle : TextStyle :=
    if mono then
      { Theme.telemetryNumberText theme with
        sizeSub := pxToSub 11, lineHeightSub := pxToSub 15, weight := 600, color := fg }
    else
      { Theme.bodyText theme with
        sizeSub := pxToSub 12, lineHeightSub := pxToSub 16, weight := 500, color := fg }
  WidgetNode.rrect
    (BoxStyle.row 0
      |>.withPadding (symPad (pxToSub 8) (pxToSub 3))
      |>.withAlign .center
      |>.withJustify .center
      |>.withFixedSize (pxToSub wPx) (pxToSub hPx))
    bg
    (CornerRadii.uniform (pxToSub 7))
    (BorderStyle.uniform (pxToSub 1) borderCol)
    [WidgetNode.text (BoxStyle.row 0) (pxToSub 16) [unshapedRun tStyle txt]]
    (if wid == 0 then none else some wid)

private def channelBadgeChip (theme : Theme) (ch : Channel) (wid : Nat := 0) : WidgetNode :=
  let tint := channelTint theme ch
  let bg := withAlpha tint (if theme.isDark then 0x26 else 0x18)
  let bd := withAlpha tint (if theme.isDark then 0x60 else 0x48)
  let wPx : Nat := if ch == .sms then 36 else 28
  let st : TextStyle :=
    { Theme.telemetryNumberText theme with
      sizeSub := pxToSub 10, lineHeightSub := pxToSub 13, weight := 600, color := tint }
  WidgetNode.rrect
    (BoxStyle.row 0
      |>.withAlign .center
      |>.withJustify .center
      |>.withFixedSize (pxToSub wPx) (pxToSub 17))
    bg
    (CornerRadii.uniform (pxToSub 5))
    (BorderStyle.uniform (pxToSub 1) bd)
    [WidgetNode.text (BoxStyle.row 0) (pxToSub 13) [unshapedRun st ch.code]]
    (if wid == 0 then none else some wid)

/-- Perfectly round `d`-pixel dot (channel identity, status, `•••` glyph). -/
private def dotNode (d : Nat) (col : Color) : WidgetNode :=
  WidgetNode.rrect
    (BoxStyle.row 0 |>.withFixedSize (pxToSub d) (pxToSub d))
    col
    (CornerRadii.uniform (pxToSub (max 1 (d / 2))))
    BorderStyle.none

/-- Width in pixels of `channelDots` for `n` channels (capped at `4`). -/
private def channelDotsW (n : Nat) : Nat :=
  let k := min 4 n
  if k == 0 then 0 else k * 5 + (k - 1) * 3

/-- Quiet channel identity: up to `4` `5px` semantic dots instead of `[WA·SG·TG]` text. -/
private def channelDots (theme : Theme) (chs : List Channel) : WidgetNode :=
  WidgetNode.box (BoxStyle.row (pxToSub 3) |>.withAlign .center)
    ((chs.take 4).map fun ch => dotNode 5 (channelTint theme ch))

/-- Circular monogram avatar (`Signal`-style) tinted by the contact's last channel. -/
private def monogramAvatar (theme : Theme) (name : String) (ch : Channel) (size : Nat) : WidgetNode :=
  let tint := channelTint theme ch
  let bg := withAlpha tint (if theme.isDark then 0x26 else 0x18)
  let bd := withAlpha tint (if theme.isDark then 0x58 else 0x42)
  let big := size >= 32
  let st : TextStyle :=
    { Theme.bodyText theme with
      sizeSub := pxToSub (if big then 12 else 10)
      lineHeightSub := pxToSub (if big then 16 else 14)
      weight := 600
      color := tint }
  WidgetNode.rrect
    (BoxStyle.row 0 |>.withAlign .center |>.withJustify .center
      |>.withFixedSize (pxToSub size) (pxToSub size))
    bg
    (CornerRadii.uniform (pxToSub (size / 2)))
    (BorderStyle.uniform (pxToSub 1) bd)
    [WidgetNode.text (BoxStyle.row 0) (pxToSub 16) [unshapedRun st (initialsOf name)]]

/-- Borderless icon button that only tints on hover (`wid = 0` renders it inert). -/
private def iconButton (wid : Nat) (ic : String) (wPx hPx icPx : Nat)
    (fg hovFg : Color) (hovered : Bool) : WidgetNode :=
  WidgetNode.rrect
    (BoxStyle.row 0 |>.withAlign .center |>.withJustify .center
      |>.withFixedSize (pxToSub wPx) (pxToSub hPx))
    (if hovered then withAlpha fg 0x18 else 0x00000000)
    (CornerRadii.uniform (pxToSub 6))
    BorderStyle.none
    [icon ic (if hovered then hovFg else fg) icPx]
    (if wid == 0 then none else some wid)

/-- Three-dot `•••` glyph for the thread overflow menu. -/
private def moreIcon (col : Color) : WidgetNode :=
  WidgetNode.box (BoxStyle.row (pxToSub 3) |>.withAlign .center |>.withJustify .center)
    [dotNode 3 col, dotNode 3 col, dotNode 3 col]

-- =============================================================================
-- 1. Frosted Left Sidebar (`LeanUI.Kit.SidebarTree`)
-- =============================================================================

def activeSidebarRowId (st : RelayState) : String :=
  if st.showBridgeSheet then "nav:bridges"
  else
    match st.channelFilter with
    | .only .whatsapp => "ch:wa"
    | .only .signal => "ch:sg"
    | .only .telegram => "ch:tg"
    | .only .sms => "ch:sms"
    | .any => st.filter.id

def buildSidebarRows (st : RelayState) (theme : Theme) : Array SidebarRow :=
  let pal := theme.palette
  let bridgeDot (ch : Channel) : Option Color :=
    if ch == .sms then
      some (if st.mobileSmsConnected then pal.success else pal.warning)
    else
      some (if isChannelConnected st ch then pal.success else pal.danger)
  let unreadAll := totalUnreadCount st
  let unreadAlerts := totalAlertsUnread st
  let favCount := totalFavoritesCount st
  annotateTreeRails #[
    { widgetId := 100, id := "hdr:inbox", kind := .sectionHeader, title := "INBOX" },
    { widgetId := widSidebarFilterAll
      id := InboxFilter.all.id
      kind := .nav
      title := "All"
      icon := "list" },
    { widgetId := widSidebarFilterUnread
      id := InboxFilter.unread.id
      kind := .nav
      title := "Unread"
      icon := "sparkles"
      badge := if unreadAll > 0 then some unreadAll else none },
    { widgetId := widSidebarFilterFavs
      id := InboxFilter.favorites.id
      kind := .nav
      title := "Favorites"
      icon := "star"
      badge := if favCount > 0 then some favCount else none },
    { widgetId := widSidebarFilterAlerts
      id := InboxFilter.alerts.id
      kind := .nav
      title := "Alerts & OTP"
      icon := "info"
      badge := if unreadAlerts > 0 then some unreadAlerts else none },
    { widgetId := widSidebarFilterArchived
      id := InboxFilter.archived.id
      kind := .nav
      title := "Archived"
      icon := "archive" },
    { widgetId := 109, id := "hdr:channels", kind := .sectionHeader, title := "CHANNELS" },
    { widgetId := widSidebarChanWa
      id := "ch:wa"
      kind := .nav
      title := "WhatsApp"
      icon := "cloud"
      statusDot := bridgeDot .whatsapp },
    { widgetId := widSidebarChanSg
      id := "ch:sg"
      kind := .nav
      title := "Signal"
      icon := "check"
      statusDot := bridgeDot .signal },
    { widgetId := widSidebarChanTg
      id := "ch:tg"
      kind := .nav
      title := "Telegram"
      icon := "cloud-upload"
      statusDot := bridgeDot .telegram },
    { widgetId := widSidebarChanSms
      id := "ch:sms"
      kind := .nav
      title := "Mobile SMS"
      icon := "phone"
      statusDot := bridgeDot .sms
      badge := if st.pendingSmsCount > 0 then some st.pendingSmsCount else none },
    { widgetId := widSidebarFooter
      id := "nav:bridges"
      kind := .footer
      title := if st.mobileSmsConnected then "Razr · Connected" else "Razr · Standby"
      icon := "phone"
      isRunning := st.syncing
      statusDot := bridgeDot .sms }
  ]

-- =============================================================================
-- 2. Command Palette (`Cmd+K`) & Context Menu Builders
-- =============================================================================

def buildPaletteCatalog (st : RelayState) (theme : Theme) : Array PaletteItem := Id.run do
  let mut items : Array PaletteItem := #[
    { id := "cmd:sync", title := "Sync Now (24h Backfill & Drain SMS Outbox)", subtitle := "Refresh Spark WA/SG/TG bridges and probe Razr Mobile SMS", icon := "refresh", shortcut := "Cmd+R" },
    { id := "cmd:vu", title := "Send Read Receipt (VU)", subtitle := "Acknowledge active conversation remotely", icon := "check", shortcut := "Cmd+U" },
    { id := "cmd:bridges", title := "Bridge Health & Mobile SMS Outbox", subtitle := "Inspect WhatsApp, Signal, Telegram & Razr 60 Ultra status", icon := "wifi", shortcut := "Cmd+B" },
    { id := "cmd:theme", title := "Toggle Dark / Light Theme", subtitle := "Switch between Operational Obsidian and Alabaster", icon := if st.isDark then "sun" else "moon", shortcut := "Cmd+T" },
    { id := "ch:sms", title := "Filter: Mobile SMS Conversations", subtitle := "Show threads with incoming or mobile-sent SMS", icon := "phone", shortcut := "4" }
  ]
  for c in st.contacts do
    let chTags := String.intercalate " · " (c.channels.map Channel.code)
    items := items.push {
      id := s!"contact:{c.id}"
      title := c.displayName
      subtitle := s!"{chTags} · {truncateChars c.lastBody 60}"
      icon := if c.channels.contains .sms then "phone" else "compose"
      shortcut := c.lastTimeLabel
      iconColor := some (channelTint theme c.lastChannel)
      keywords := chTags ++ " " ++ c.phoneOrHandle ++ " " ++ c.lastBody
    }
  return items

def buildThreadContextMenu (st : RelayState) (x y : Int) : ContextMenuState :=
  let c? := activeContact? st
  let isPinned := c?.map (·.isPinned) |>.getD false
  let hasUnacked := c?.map (·.hasUnackedRemote) |>.getD false
  let canMerge := st.selection.selected.length == 2
  { x := x
    y := y
    subOpen := some 2
    items := #[
      MenuItem.action "ctx:vu" "Send Read Receipt" "check" "Cmd+U" false (!hasUnacked),
      MenuItem.action "ctx:stealth" "Mark Read (Ghost)" "sparkles" "Cmd+M",
      MenuItem.folderSubmenu "ctx:chan" "Compose via Channel" #[
        MenuItem.action "chan:wa" "WhatsApp (WA)" "cloud" "" false false (st.composerChannel == .whatsapp),
        MenuItem.action "chan:sg" "Signal (SG)" "check" "" false false (st.composerChannel == .signal),
        MenuItem.action "chan:tg" "Telegram (TG)" "cloud-upload" "" false false (st.composerChannel == .telegram),
        MenuItem.action "chan:sms" "Mobile SMS (Razr)" "phone" "" false false (st.composerChannel == .sms)
      ] "sliders",
      MenuItem.folderSubmenu "ctx:react" "React to Last Message" #[
        MenuItem.action "react:heart" "Heart  ❤️" "heart",
        MenuItem.action "react:up" "Thumbs Up  👍" "check",
        MenuItem.action "react:fire" "Fire  🔥" "sparkles"
      ] "heart",
      MenuItem.separator,
      MenuItem.action "ctx:pin" (if isPinned then "Unpin Favorite" else "Pin to Favorites") "star",
      MenuItem.action "ctx:merge" "Merge 2 Contacts" "tag" "" false (!canMerge),
      MenuItem.action "ctx:sync" "Sync & Drain SMS" "refresh" "Cmd+R",
      MenuItem.action "ctx:theme" (if st.isDark then "Switch to Light" else "Switch to Dark")
        (if st.isDark then "sun" else "moon") "Cmd+T",
      MenuItem.separator,
      MenuItem.action "ctx:archive" "Archive Thread" "archive" "" true
    ] }

-- =============================================================================
-- 3. Middle Conversation Roster Column (`284px`)
-- =============================================================================

/-- Round contact avatar (`size` px) with a small channel badge on its bottom-right edge. -/
private def rosterAvatar (theme : Theme) (name : String) (ch : Channel) (size : Nat) (ringCol : Color) : WidgetNode :=
  let pal := theme.palette
  let tint := channelTint theme ch
  let st : TextStyle :=
    { Theme.bodyText theme with
      sizeSub := pxToSub 13, lineHeightSub := pxToSub 16, weight := 600, color := pal.textSecondary }
  let badge : Nat := 12
  let textTop : Nat := (size - 16) / 2
  WidgetNode.rrect
    (BoxStyle.col 0 |>.withFixedSize (pxToSub size) (pxToSub size))
    (if theme.isDark then 0x2A2A2EFF else 0xE9E8E4FF)
    (CornerRadii.uniform (pxToSub (size / 2)))
    BorderStyle.none
    [ WidgetNode.box
        (BoxStyle.row 0 |>.withJustify .center
          |>.withPadding (Edges.trbl (pxToSub textTop) 0 0 0)
          |>.withFixedSize (pxToSub size) (pxToSub (size - badge + 1)))
        [measuredLabel (pxToSub 16) [unshapedRun st (initialsOf name)]]
    , WidgetNode.box
        (BoxStyle.row 0 |>.withJustify .end_ |>.withFixedSize (pxToSub (size + 1)) (pxToSub badge))
        [ WidgetNode.rrect (BoxStyle.row 0 |>.withFixedSize (pxToSub badge) (pxToSub badge))
            tint (CornerRadii.uniform (pxToSub (badge / 2)))
            (BorderStyle.uniform (pxToSub 2) ringCol) ] ]

/-- Quiet roster row (v2): round avatar with a channel badge, name and time on one line, a
one-line preview, and an accent count pill only when something is unread. -/
private def buildRosterRow (st : RelayState) (theme : Theme) (rosterW : Nat) (c : ContactSummary) : WidgetNode :=
  let pal := theme.palette
  let cidStr := toString c.id
  let isActive := c.id == st.activeContactId
  let isSelected := st.selection.isSelected cidStr
  let isHovered := st.hoveredHitId == some (widRosterBase + c.id)
  let rowBg : Color :=
    if isActive || isSelected then
      (if theme.isDark then 0x26262AFF else 0xE8E8E5FF)
    else if isHovered then
      (if theme.isDark then 0x1D1D20FF else 0xF0F0EEFF)
    else pal.surface
  let unread := c.unreadLocal > 0
  let avatar := rosterAvatar theme c.displayName c.lastChannel 40 rowBg

  let innerW : Nat := rosterW - 12 - 20 - 40 - 12
  let timeW : Nat := 40
  let nameSt : TextStyle :=
    { Theme.bodyText theme with
      sizeSub := pxToSub 13, lineHeightSub := pxToSub 18
      weight := if unread then 600 else 500, color := pal.textStrong }
  let starSt : TextStyle := { nameSt with weight := 400, color := pal.textFaint }
  let timeSt : TextStyle :=
    { Theme.mutedText theme with
      sizeSub := pxToSub 11, lineHeightSub := pxToSub 16, weight := 400
      color := if unread then pal.accent else pal.textFaint }
  let nameChars : Nat := max 8 ((innerW - timeW - 8) / 7)
  let topLine :=
    WidgetNode.box
      (BoxStyle.row (pxToSub 6) |>.withAlign .center |>.withJustify .spaceBetween
        |>.withFixedSize (pxToSub innerW) (pxToSub 18))
      [ measuredLabel (pxToSub 18)
          ((if c.isPinned then [unshapedRun starSt "★ "] else []) ++
            [unshapedRun nameSt (truncateChars c.displayName (if c.isPinned then nameChars - 2 else nameChars))])
      , WidgetNode.box (BoxStyle.row 0 |>.withJustify .end_ |>.withFixedSize (pxToSub timeW) (pxToSub 16))
          [measuredLabel (pxToSub 16) [unshapedRun timeSt c.lastTimeLabel]] ]

  let prefixTxt :=
    if c.lastOutgoing then (if c.queuedCount > 0 then "Queued: " else "You: ") else ""
  let pillW : Nat := if unread then (if c.unreadLocal >= 10 then 26 else 18) else 0
  let prevSt : TextStyle :=
    { Theme.mutedText theme with
      sizeSub := pxToSub 12, lineHeightSub := pxToSub 16, weight := 400
      color := if unread then pal.textSecondary else pal.textMuted }
  let prefSt : TextStyle :=
    { prevSt with color := if c.queuedCount > 0 && c.lastOutgoing then pal.warning else pal.textFaint }
  let prevChars : Nat := max 8 ((innerW - pillW - 8) / 6)
  let pill : List WidgetNode :=
    if unread then
      let pSt : TextStyle :=
        { Theme.bodyText theme with
          sizeSub := pxToSub 10, lineHeightSub := pxToSub 14, weight := 600, color := pal.sendFg }
      [ WidgetNode.rrect
          (BoxStyle.row 0 |>.withAlign .center |>.withJustify .center
            |>.withFixedSize (pxToSub pillW) (pxToSub 16))
          pal.accent (CornerRadii.uniform (pxToSub 8)) BorderStyle.none
          [measuredLabel (pxToSub 14) [unshapedRun pSt (if c.unreadLocal > 99 then "99" else toString c.unreadLocal)]] ]
    else []
  let botLine :=
    WidgetNode.box
      (BoxStyle.row (pxToSub 6) |>.withAlign .center |>.withJustify .spaceBetween
        |>.withFixedSize (pxToSub innerW) (pxToSub 16))
      ([ WidgetNode.box ({ BoxStyle.row 0 with clip := true, maxWidth := pxToSub (innerW - pillW - 6) })
          [measuredLabel (pxToSub 16)
            ((if prefixTxt.isEmpty then [] else [unshapedRun prefSt prefixTxt]) ++
              [unshapedRun prevSt (truncateChars c.lastBody (prevChars - prefixTxt.length))])] ]
        ++ pill)

  WidgetNode.box
    (BoxStyle.col 0
      |>.withPadding (Edges.trbl (pxToSub 1) (pxToSub 6) (pxToSub 1) (pxToSub 6))
      |>.withFixedSize (pxToSub rosterW) (pxToSub 62))
    [ WidgetNode.rrect
        (BoxStyle.row (pxToSub 12)
          |>.withPadding (symPad (pxToSub 10) (pxToSub 10))
          |>.withAlign .center
          |>.withFixedSize (pxToSub (rosterW - 12)) (pxToSub 60))
        rowBg
        (CornerRadii.uniform (pxToSub 10))
        BorderStyle.none
        [ avatar
        , WidgetNode.box
            (BoxStyle.col (pxToSub 3) |>.withFixedSize (pxToSub innerW) (pxToSub 37))
            [topLine, botLine] ]
        (some (widRosterBase + c.id)) ]

private def buildRosterPane (st : RelayState) (theme : Theme) (rosterW stageH : Nat) : WidgetNode :=
  let pal := theme.palette
  let hdrTitle :=
    match st.channelFilter with
    | .only ch => ch.label
    | .any => st.filter.title
  let hdrSt : TextStyle :=
    { Theme.bodyText theme with
      sizeSub := pxToSub 13, lineHeightSub := pxToSub 18, weight := 600, color := pal.textStrong }

  let topbar :=
    WidgetNode.box
      (BoxStyle.col 0 |>.withFixedSize (pxToSub rosterW) (pxToSub 35))
      [ WidgetNode.box
          (BoxStyle.row (pxToSub 8)
            |>.withPadding (symPad (pxToSub 12) 0)
            |>.withAlign .center
            |>.withJustify .spaceBetween
            |>.withFixedSize (pxToSub rosterW) (pxToSub 34)
            |>.withBg pal.header)
          [ labelNode 164 18 hdrSt hdrTitle
          , pillButton widOpenPalette 84 23 pal.elevatedSurface pal.border pal.textSecondary "Cmd+K" true theme ]
      , WidgetNode.rrect
          (BoxStyle.row 0 |>.withFixedSize (pxToSub rosterW) (pxToSub 1))
          pal.borderSubtle
          CornerRadii.zero ]

  let selCount := st.selection.selected.length
  let batchH : Nat := if selCount > 1 then 34 else 0
  let batchStrip : List WidgetNode :=
    if selCount > 1 then
      let bSt : TextStyle :=
        { Theme.telemetryNumberText theme with
          sizeSub := pxToSub 11, lineHeightSub := pxToSub 15, weight := 600, color := pal.accent }
      [ WidgetNode.box
          (BoxStyle.col 0 |>.withFixedSize (pxToSub rosterW) (pxToSub 34))
          [ WidgetNode.box
              (BoxStyle.row (pxToSub 5)
                |>.withPadding (symPad (pxToSub 10) (pxToSub 4))
                |>.withAlign .center
                |>.withJustify .spaceBetween
                |>.withFixedSize (pxToSub rosterW) (pxToSub 33)
                |>.withBg (withAlpha pal.accent (if theme.isDark then 0x1A else 0x10)))
              [ labelNode 62 15 bSt s!"{selCount} sel"
              , WidgetNode.box
                  (BoxStyle.row (pxToSub 4) |>.withAlign .center)
                  [ pillButton widBatchRead 46 22 pal.elevatedSurface pal.border pal.textStrong "Read" false theme
                  , pillButton widBatchPin 40 22 pal.elevatedSurface pal.border pal.textStrong "Pin" false theme
                  , pillButton widBatchMerge 48 22
                      (if selCount == 2 then withAlpha pal.accent 0x26 else pal.elevatedSurface)
                      (if selCount == 2 then pal.accent else pal.border)
                      (if selCount == 2 then pal.accent else pal.textMuted)
                      "LIER" true theme
                  , pillButton widBatchArchive 46 22 pal.elevatedSurface pal.border pal.danger "Arch" false theme ] ]
          , WidgetNode.rrect
              (BoxStyle.row 0 |>.withFixedSize (pxToSub rosterW) (pxToSub 1))
              pal.borderSubtle
              CornerRadii.zero ] ]
    else []

  let listH : Nat := stageH - min stageH (35 + batchH)
  let maxRows : Nat := max 1 (listH / 62)
  let vis := (visibleContacts st).take maxRows
  let rowsNodes : List WidgetNode :=
    if vis.isEmpty then
      let emptySt : TextStyle :=
        { Theme.mutedText theme with
          sizeSub := pxToSub 12, lineHeightSub := pxToSub 16, color := pal.textMuted }
      [ WidgetNode.box
          (BoxStyle.col (pxToSub 6) |>.withPadding (symPad (pxToSub 16) (pxToSub 24))
            |>.withFixedSize (pxToSub rosterW) (pxToSub 80))
          [labelNode (rosterW - 32) 18 emptySt "No conversations in this filter"] ]
    else
      vis.map (buildRosterRow st theme rosterW)

  WidgetNode.box
    (BoxStyle.col 0 |>.withFixedSize (pxToSub rosterW) (pxToSub stageH) |>.withBg pal.surface)
    ([topbar] ++ batchStrip ++ [
      WidgetNode.box
        ({ (BoxStyle.col 0 |>.withFixedSize (pxToSub rosterW) (pxToSub listH)) with clip := true })
        rowsNodes
    ])

-- =============================================================================
-- 4. Right Conversation Thread, Bridge Health Sheet & Native Composer
-- =============================================================================

/-- Day number (UTC) of a millisecond timestamp, `none` when unknown. -/
private def dayOf (tsMs : Nat) : Option Nat :=
  if tsMs == 0 then none else some (tsMs / 86400000)

/-- `dd/mm` civil date of a UTC day number (for centred date separators). -/
private def dayLabel (day : Nat) : String :=
  let z : Int := Int.ofNat day + 719468
  let era : Int := (if z >= 0 then z else z - 146096) / 146097
  let doe : Nat := (z - era * 146097).toNat
  let yoe : Nat := (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
  let doy : Nat := doe - (365 * yoe + yoe / 4 - yoe / 100)
  let mp : Nat := (5 * doy + 2) / 153
  let d : Nat := doy - (153 * mp + 2) / 5 + 1
  let m : Nat := if mp < 10 then mp + 3 else mp - 9
  let p2 (n : Nat) := if n < 10 then s!"0{n}" else toString n
  s!"{p2 d}/{p2 m}"

/-- Width of the centred thread column (Orb's transcript column: at most `720px`). -/
def threadColW (chatW : Nat) : Nat := min 720 (chatW - min chatW 48)

/-- One thread message in the v2 language (Orb transcript + Signal calm):
- incoming text sits directly on the canvas; a run of messages from the same sender shares one
  `Name · time` line (name only when it differs from the contact, i.e. in groups);
- outgoing text is an Orb user card (`elevatedSurface`, hairline, radius `10`) that hugs its
  text, right-aligned, with its time under the last card of a run;
- unread is a `3px` accent rail, queued / failed an amber / red card outline;
- Reply / Heart appear in the free gutter only while the row is hovered. -/
private def buildMessageBubble (st : RelayState) (theme : Theme) (chatW : Nat)
    (contactName : String) (prev? next? : Option ChatMessage) (m : ChatMessage)
    : WidgetNode × Nat :=
  let pal := theme.palette
  let colW := threadColW chatW
  let sameRun (o? : Option ChatMessage) : Bool :=
    match o? with
    | some o => o.isOutgoing == m.isOutgoing && o.sender == m.sender && dayOf o.timestampMs == dayOf m.timestampMs
    | none => false
  let runStart := !sameRun prev?
  let runEnd := !sameRun next?
  let newDay : Option Nat :=
    match dayOf m.timestampMs, prev? with
    | some d, some p => if dayOf p.timestampMs == some d then none else some d
    | some d, none => some d
    | none, _ => none
  let rowHovered :=
    st.hoveredHitId == some (widMsgRowBase + m.id) ||
    st.hoveredHitId == some (widMsgReplyBase + m.id) ||
    st.hoveredHitId == some (widMsgHeartBase + m.id)
  let actW : Nat := 52
  let maxTextW : Nat := if m.isOutgoing then (colW - actW) * 78 / 100 else colW - actW - 14
  let lines := wrapTextLines m.body ((maxTextW - 24) / 7) 60
  let lineH : Nat := 20
  let bodySt : TextStyle :=
    { Theme.bodyText theme with
      sizeSub := pxToSub 13, lineHeightSub := pxToSub lineH, weight := 400, color := pal.textPrimary }
  let metaSt (col : Color) : TextStyle :=
    { Theme.mutedText theme with
      sizeSub := pxToSub 11, lineHeightSub := pxToSub 16, weight := 400, color := col }
  let textCol : WidgetNode :=
    WidgetNode.box (BoxStyle.col 0)
      (lines.map fun ln => measuredLabel (pxToSub lineH) [unshapedRun bodySt (if ln.isEmpty then " " else ln)])

  -- Compact quote: a 2px channel-tinted bar and one muted line.
  let hasQuote := !m.replyToText.isEmpty
  let quoteNode : List WidgetNode :=
    if hasQuote then
      let qSt : TextStyle :=
        { Theme.mutedText theme with
          sizeSub := pxToSub 12, lineHeightSub := pxToSub 16, weight := 400, color := pal.textMuted }
      [ WidgetNode.box (BoxStyle.row (pxToSub 7) |>.withAlign .center |>.withPadding (Edges.trbl 0 0 (pxToSub 4) 0))
          [ WidgetNode.rrect (BoxStyle.row 0 |>.withFixedSize (pxToSub 2) (pxToSub 14))
              (withAlpha (channelTint theme m.channel) 0xB0) (CornerRadii.uniform (pxToSub 1))
          , measuredLabel (pxToSub 16)
              [unshapedRun qSt (truncateChars s!"{m.replyToSender}: {m.replyToText}" ((maxTextW - 30) / 6))] ] ]
    else []
  let quoteH : Nat := if hasQuote then 20 else 0

  let hasReactions := !m.reactions.isEmpty
  let reactNode : List WidgetNode :=
    if hasReactions then
      let rSt : TextStyle :=
        { Theme.bodyText theme with
          sizeSub := pxToSub 11, lineHeightSub := pxToSub 14, weight := 500, color := pal.textSecondary }
      [ WidgetNode.box (BoxStyle.row (pxToSub 4) |>.withPadding (Edges.trbl (pxToSub 4) 0 0 0))
          (m.reactions.take 4 |>.map fun rc =>
            WidgetNode.rrect
              (BoxStyle.row 0 |>.withPadding (symPad (pxToSub 7) (pxToSub 2)) |>.withAlign .center)
              (if rc.mine then withAlpha pal.accent (if theme.isDark then 0x22 else 0x14) else pal.elevatedSurface)
              (CornerRadii.uniform (pxToSub 9))
              (BorderStyle.uniform (pxToSub 1) (if rc.mine then withAlpha pal.accent 0x66 else pal.borderSubtle))
              [measuredLabel (pxToSub 14) [unshapedRun rSt (if rc.count > 1 then s!"{rc.emoji} {rc.count}" else rc.emoji)]]) ]
    else []
  let reactH : Nat := if hasReactions then 22 else 0

  let actions : WidgetNode :=
    WidgetNode.box (BoxStyle.row (pxToSub 2) |>.withAlign .center |>.withJustify .center
        |>.withFixedSize (pxToSub actW) (pxToSub 22))
      (if rowHovered then
        [ iconButton (widMsgReplyBase + m.id) "arrow-left" 22 22 12 pal.textMuted pal.textStrong
            (st.hoveredHitId == some (widMsgReplyBase + m.id))
        , iconButton (widMsgHeartBase + m.id) "heart" 22 22 12 pal.textMuted pal.textStrong
            (st.hoveredHitId == some (widMsgHeartBase + m.id)) ]
      else [])

  let statusTag : Option (String × Color) :=
    if m.isOutgoing then
      match m.delivery with
      | .sent => none
      | .sentMobile => some ("via Razr", pal.textMuted)
      | .queued => some ("Queued · sends when Razr connects", pal.warning)
      | .failed => some ("Failed", pal.danger)
    else none
  let chTag := m.channel.code

  let (content, contentH) : WidgetNode × Nat :=
    if m.isOutgoing then
      let (bd, bw) : Color × Nat :=
        match m.delivery with
        | .queued => (withAlpha pal.warning 0xA0, 1)
        | .failed => (withAlpha pal.danger 0xB0, 1)
        | _ => (pal.border, 1)
      let card :=
        WidgetNode.rrect
          (BoxStyle.col 0 |>.withPadding (symPad (pxToSub 11) (pxToSub 7)))
          pal.elevatedSurface
          (CornerRadii.uniform (pxToSub 10))
          (BorderStyle.uniform (pxToSub bw) bd)
          (quoteNode ++ [textCol])
      let showMeta := runEnd || statusTag.isSome || m.edited
      let metaTxt :=
        String.intercalate " · " ([m.timeLabel, chTag] ++ (if m.edited then ["edited"] else [])
          ++ (statusTag.map (·.1)).toList |>.filter (!·.isEmpty))
      let metaCol := (statusTag.map (·.2)).getD pal.textFaint
      let metaNode : List WidgetNode :=
        if showMeta then
          [ WidgetNode.box (BoxStyle.row 0 |>.withPadding (Edges.trbl (pxToSub 3) (pxToSub 2) 0 0))
              [measuredLabel (pxToSub 16) [unshapedRun (metaSt metaCol) metaTxt]] ]
        else []
      let h := 14 + quoteH + lines.length * lineH + reactH + (if showMeta then 19 else 0)
      (WidgetNode.box (BoxStyle.row (pxToSub 4) |>.withAlign .start |>.withJustify .end_
          |>.withFixedSize (pxToSub colW) (pxToSub h))
        [ actions
        , WidgetNode.box (BoxStyle.col 0 |>.withAlign .«end») ([card] ++ reactNode ++ metaNode) ], h)
    else
      let isGroupSender := !m.sender.isEmpty && m.sender != contactName
      let headParts := (if isGroupSender then [truncateChars m.sender 28] else []) ++ [m.timeLabel, chTag]
      let headNode : List WidgetNode :=
        if runStart then
          let nameSt : TextStyle :=
            { Theme.bodyText theme with
              sizeSub := pxToSub 12, lineHeightSub := pxToSub 16, weight := 600, color := pal.textSecondary }
          [ WidgetNode.box (BoxStyle.row (pxToSub 6) |>.withAlign .center |>.withPadding (Edges.trbl 0 0 (pxToSub 3) 0))
              ((if isGroupSender then [measuredLabel (pxToSub 16) [unshapedRun nameSt (truncateChars m.sender 28)]] else [])
                ++ [measuredLabel (pxToSub 16)
                     [unshapedRun (metaSt pal.textFaint)
                       (String.intercalate " · " ((headParts.drop (if isGroupSender then 1 else 0)).filter (!·.isEmpty)))]]) ]
        else []
      let unread := !m.isReadLocally
      let rail :=
        WidgetNode.rrect (BoxStyle.row 0 |>.withFixedSize (pxToSub 3) (pxToSub (lines.length * lineH)))
          (if unread then pal.accent else 0x00000000) (CornerRadii.uniform (pxToSub 1))
      let h := (if runStart then 19 else 0) + quoteH + lines.length * lineH + reactH
      (WidgetNode.box (BoxStyle.row 0 |>.withAlign .start |>.withFixedSize (pxToSub colW) (pxToSub h))
        [ WidgetNode.box (BoxStyle.col 0 |>.withPadding (Edges.trbl (pxToSub (if runStart then 19 else 0)) 0 0 0)
            |>.withFixedSize (pxToSub 14) (pxToSub h)) [rail]
        , WidgetNode.box (BoxStyle.col 0 |>.withFixedSize (pxToSub (colW - 14 - actW)) (pxToSub h))
            (headNode ++ quoteNode ++ [textCol] ++ reactNode)
        , actions ], h)

  let gapTop : Nat := if runStart then 14 else 4
  let sepH : Nat := if newDay.isSome then 34 else 0
  let sepNode : List WidgetNode :=
    match newDay with
    | some d =>
      let sSt : TextStyle :=
        { Theme.mutedText theme with
          sizeSub := pxToSub 11, lineHeightSub := pxToSub 16, weight := 500, color := pal.textFaint }
      [ WidgetNode.box (BoxStyle.row 0 |>.withAlign .center |>.withJustify .center
          |>.withFixedSize (pxToSub chatW) (pxToSub sepH))
          [measuredLabel (pxToSub 16) [unshapedRun sSt (dayLabel d)]] ]
    | none => []
  let rowH : Nat := sepH + gapTop + contentH
  let row :=
    WidgetNode.box (BoxStyle.col 0 |>.withFixedSize (pxToSub chatW) (pxToSub rowH))
      (sepNode ++
        [ WidgetNode.box
            (BoxStyle.row 0 |>.withJustify .center |>.withPadding (Edges.trbl (pxToSub gapTop) 0 0 0)
              |>.withFixedSize (pxToSub chatW) (pxToSub (gapTop + contentH)))
            [content]
            (some (widMsgRowBase + m.id)) ])
  (row, rowH)

private def buildBridgeSheetView (st : RelayState) (theme : Theme) (chatW bodyH : Nat) : WidgetNode :=
  let pal := theme.palette
  let cardW : Nat := min 640 (max 380 (chatW - 48))
  let h1St : TextStyle :=
    { Theme.headingText theme with
      sizeSub := pxToSub 18, lineHeightSub := pxToSub 24, weight := 600, color := pal.textStrong }
  let subSt : TextStyle :=
    { Theme.mutedText theme with
      sizeSub := pxToSub 12, lineHeightSub := pxToSub 17, color := pal.textSecondary }
  let rowNodes : List WidgetNode := st.bridges.map fun b =>
    let okCol := if b.connected then pal.success else (if b.channel == .sms then pal.warning else pal.danger)
    let badgeTxt := if b.connected then "CONNECTED" else (if b.channel == .sms then "STANDBY QUEUE" else "OFFLINE")
    let tSt : TextStyle :=
      { Theme.bodyText theme with
        sizeSub := pxToSub 13, lineHeightSub := pxToSub 18, weight := 600, color := pal.textStrong }
    let dSt : TextStyle :=
      { Theme.mutedText theme with
        sizeSub := pxToSub 12, lineHeightSub := pxToSub 16, color := pal.textSecondary }
    WidgetNode.rrect
      (BoxStyle.row (pxToSub 12)
        |>.withPadding (symPad (pxToSub 14) (pxToSub 10))
        |>.withAlign .center
        |>.withJustify .spaceBetween
        |>.withFixedSize (pxToSub cardW) (pxToSub 56))
      pal.surface
      (CornerRadii.uniform (pxToSub 10))
      (BorderStyle.uniform (pxToSub 1) pal.border)
      [ WidgetNode.box
          (BoxStyle.row (pxToSub 10) |>.withAlign .center)
          [ channelBadgeChip theme b.channel
          , WidgetNode.box
              (BoxStyle.col (pxToSub 2) |>.withFixedSize (pxToSub (cardW - 210)) (pxToSub 36))
              [ labelNode (cardW - 210) 18 tSt b.channel.label
              , labelNode (cardW - 210) 16 dSt (truncateChars b.detail 54) ] ]
      , pillButton 0 116 24 (withAlpha okCol 0x20) (withAlpha okCol 0x55) okCol badgeTxt true theme ]

  WidgetNode.box
    (BoxStyle.col (pxToSub 12)
      |>.withPadding (symPad (pxToSub 24) (pxToSub 22))
      |>.withFixedSize (pxToSub chatW) (pxToSub bodyH))
    ([ labelNode cardW 24 h1St "Relay Bridges & Mobile SMS Outbox"
     , labelNode cardW 18 subSt
         s!"WA/SG/TG run 24/7 on DGX Spark · Mobile SMS syncs & drains queued SMS ({st.pendingSmsCount} pending) when Razr connects"
     ] ++ rowNodes ++ [
       pillButton widSyncNow 236 32 pal.textStrong pal.textStrong pal.canvas
         "Sync Bridges & Probe Razr Now" false theme
     ])

private def buildConversationPane (st : RelayState) (theme : Theme) (chatW stageH : Nat) : WidgetNode :=
  let pal := theme.palette
  let activeC := activeContact? st
  let titleTxt := activeC.map (·.displayName) |>.getD "Relay Unified Inbox"
  let hasUnacked := activeC.map (·.hasUnackedRemote) |>.getD false
  let isPinned := activeC.map (·.isPinned) |>.getD false
  let contactChs := activeC.map (·.channels) |>.getD []

  let titleSt : TextStyle :=
    { Theme.bodyText theme with
      sizeSub := pxToSub 14, lineHeightSub := pxToSub 18, weight := 600, color := pal.textStrong }

  let vuBg := withAlpha pal.success (if theme.isDark then 0x22 else 0x16)
  let vuBd := withAlpha pal.success 0x55
  let vuFg := pal.success
  let menuHovered := st.hoveredHitId == some widThreadMenu
  let menuBtn :=
    WidgetNode.rrect
      (BoxStyle.row 0 |>.withAlign .center |>.withJustify .center
        |>.withFixedSize (pxToSub 26) (pxToSub 24))
      (if menuHovered then withAlpha pal.textPrimary 0x14 else 0x00000000)
      (CornerRadii.uniform (pxToSub 7))
      BorderStyle.none
      [moreIcon (if menuHovered then pal.textStrong else pal.textSecondary)]
      (some widThreadMenu)

  -- 1. Aligned 35px thread topbar (`y = 0..34`, `1px` border at `y = 35`)
  let topbar :=
    WidgetNode.box
      (BoxStyle.col 0 |>.withFixedSize (pxToSub chatW) (pxToSub 35))
      [ WidgetNode.box
          (BoxStyle.row (pxToSub 10)
            |>.withPadding (symPad (pxToSub 14) 0)
            |>.withAlign .center
            |>.withJustify .spaceBetween
            |>.withFixedSize (pxToSub chatW) (pxToSub 34)
            |>.withBg pal.header)
          [ WidgetNode.box
              (BoxStyle.row (pxToSub 8) |>.withAlign .center)
              ([ monogramAvatar theme titleTxt (activeC.map (·.lastChannel) |>.getD .telegram) 22
               , measuredLabel (pxToSub 18) [unshapedRun titleSt (truncateChars titleTxt 24)] ]
               ++ (if isPinned then [icon "star" pal.warning 11] else [])
               ++ [channelDots theme contactChs])
          , WidgetNode.box
              (BoxStyle.row (pxToSub 6) |>.withAlign .center)
              ((if hasUnacked then
                  [pillButton widSendVu 62 23 vuBg vuBd vuFg "VU ✓" true theme]
                else [])
               ++ [menuBtn]) ]
      , WidgetNode.rrect
          (BoxStyle.row 0 |>.withFixedSize (pxToSub chatW) (pxToSub 1))
          pal.borderSubtle
          CornerRadii.zero ]

  if st.showBridgeSheet then
    WidgetNode.box
      (BoxStyle.col 0 |>.withFixedSize (pxToSub chatW) (pxToSub stageH))
      [topbar, buildBridgeSheetView st theme chatW (stageH - min stageH 35)]
  else
    -- 2. Conditional SMS queue strip — only while messages are actually waiting for the Razr.
    -- v2: queued SMS are already marked on their card, in the composer hint and on the sidebar
    -- badge, so the strip is gone.
    let showSmsStrip := false
    let smsStripH : Nat := if showSmsStrip then 26 else 0
    let smsStripNodes : List WidgetNode :=
      if showSmsStrip then
        let sCol := pal.warning
        let sBg := withAlpha sCol (if theme.isDark then 0x16 else 0x10)
        let sTxt := s!"{st.pendingSmsCount} SMS queued · sends when Razr connects"
        let sSt : TextStyle :=
          { Theme.mutedText theme with
            sizeSub := pxToSub 11, lineHeightSub := pxToSub 15, weight := 500, color := sCol }
        [ WidgetNode.box
            (BoxStyle.col 0 |>.withFixedSize (pxToSub chatW) (pxToSub 26))
            [ WidgetNode.box
                (BoxStyle.row (pxToSub 8)
                  |>.withPadding (symPad (pxToSub 16) 0)
                  |>.withAlign .center
                  |>.withFixedSize (pxToSub chatW) (pxToSub 25)
                  |>.withBg sBg)
                [ icon "phone" sCol 11
                , labelNode (chatW - 56) 15 sSt (truncateChars sTxt ((chatW - 56) / 6)) ]
            , WidgetNode.rrect
                (BoxStyle.row 0 |>.withFixedSize (pxToSub chatW) (pxToSub 1))
                pal.borderSubtle
                CornerRadii.zero ] ]
      else []

    -- 3. Composer: lean-ui's shared Orb pill (`buildComposerWidget`, 42px) plus a Relay
    -- under-row (`via <Channel> ⌄`, offline-SMS hint), with an optional reply chip above.
    let hasReply := st.replyDraft.isSome
    let composerH : Nat := 10 + 42 + 30 + (if hasReply then 30 else 0)
    let timelineH : Nat := stageH - min stageH (35 + smsStripH + composerH)

    let contactName := activeC.map (·.displayName) |>.getD ""
    let threadMsgs := (st.messages.filter fun m => m.contactId == st.activeContactId).toArray
    let builtAll : List (WidgetNode × Nat) := (List.range threadMsgs.size).map fun i =>
      buildMessageBubble st theme chatW contactName
        (if i == 0 then none else threadMsgs[i - 1]?) threadMsgs[i + 1]? threadMsgs[i]!
    let budgetH : Nat := timelineH - min timelineH 12
    let fittingRev : List WidgetNode := Id.run do
      let mut used : Nat := 0
      let mut acc : List WidgetNode := []
      for (node, h) in builtAll.reverse do
        if used + h <= budgetH || acc.isEmpty then
          acc := node :: acc
          used := used + h
        else break
      return acc

    let timelineBody : WidgetNode :=
      if fittingRev.isEmpty then
        let eSt : TextStyle :=
          { Theme.mutedText theme with
            sizeSub := pxToSub 13, lineHeightSub := pxToSub 18, color := pal.textMuted }
        WidgetNode.box
          (BoxStyle.col 0 |>.withAlign .center |>.withJustify .center
            |>.withFixedSize (pxToSub chatW) (pxToSub timelineH))
          [measuredLabel (pxToSub 18) [unshapedRun eSt
            (if st.activeContactId == 0 then "Select a conversation, or press Cmd+K" else "No messages yet")]]
      else
        WidgetNode.box
          ({ (BoxStyle.col 0
               |>.withPadding (Edges.trbl 0 0 (pxToSub 12) 0)
               |>.withJustify .end_
               |>.withFixedSize (pxToSub chatW) (pxToSub timelineH)) with clip := true })
          fittingRev

    let colW : Nat := min 748 (chatW - min chatW 68)
    let metaSt (col : Color) (w : Nat := 500) : TextStyle :=
      { Theme.mutedText theme with
        sizeSub := pxToSub 12, lineHeightSub := pxToSub 18, weight := w, color := col }

    let replyChip : List WidgetNode :=
      match st.replyDraft with
      | some rd =>
        [ WidgetNode.box
            (BoxStyle.row (pxToSub 8) |>.withAlign .center |>.withJustify .spaceBetween
              |>.withPadding (symPad (pxToSub 14) 0)
              |>.withFixedSize (pxToSub colW) (pxToSub 30))
            [ WidgetNode.box (BoxStyle.row (pxToSub 7) |>.withAlign .center)
                [ WidgetNode.rrect (BoxStyle.row 0 |>.withFixedSize (pxToSub 2) (pxToSub 14))
                    (channelTint theme st.composerChannel) (CornerRadii.uniform (pxToSub 1))
                , measuredLabel (pxToSub 18) [unshapedRun (metaSt pal.textSecondary)
                    (truncateChars s!"Replying to {rd.sender}: {rd.snippet}" ((colW - 70) / 6))] ]
            , iconButton widCancelReply "close" 22 22 11 pal.textMuted pal.textStrong
                (st.hoveredHitId == some widCancelReply) ] ]
      | none => []

    let smsOffline := st.composerChannel == .sms && !st.mobileSmsConnected
    let chTint := channelTint theme st.composerChannel
    let chHovered := st.hoveredHitId == some widCycleChannel
    let chSelector :=
      WidgetNode.rrect
        (BoxStyle.row (pxToSub 5) |>.withAlign .center |>.withPadding (symPad (pxToSub 6) (pxToSub 1)))
        (if chHovered then withAlpha pal.textPrimary 0x12 else 0x00000000)
        (CornerRadii.uniform (pxToSub 6))
        BorderStyle.none
        [ dotNode 6 chTint
        , measuredLabel (pxToSub 18) [unshapedRun (metaSt pal.textMuted 400) "via"]
        , measuredLabel (pxToSub 18) [unshapedRun (metaSt (if chHovered then pal.textStrong else pal.textSecondary)) st.composerChannel.label]
        , WidgetNode.mk none false false (BoxStyle.row 0 |>.withFixedSize (pxToSub 10) (pxToSub 10))
            (.vectorIcon WidgetNode.downChevronPaths pal.textMuted) [] ]
        (some widCycleChannel)
    let hint : List WidgetNode :=
      if smsOffline then
        [ WidgetNode.box (BoxStyle.row (pxToSub 5) |>.withAlign .center)
            [ icon "phone" pal.warning 11
            , measuredLabel (pxToSub 18) [unshapedRun (metaSt pal.warning 400) "Razr offline · queues until it connects"] ] ]
      else if hasUnacked then
        [ measuredLabel (pxToSub 18) [unshapedRun (metaSt pal.textFaint 400) "Sending marks the thread as read"] ]
      else []
    let underRow :=
      WidgetNode.box
        (BoxStyle.row (pxToSub 8) |>.withAlign .center |>.withJustify .spaceBetween
          |>.withPadding (Edges.trbl (pxToSub 4) (pxToSub 8) 0 (pxToSub 6))
          |>.withFixedSize (pxToSub colW) (pxToSub 30))
        ([chSelector] ++ hint)

    let buf := { st.composer with
      placeholder := match activeC with
        | some c => s!"Message {truncateChars c.displayName 32}"
        | none => "Message…" }
    let composerFocused := st.composerFocused && !st.kitPalette.isOpen
    let pillDock :=
      -- The pill clips one 18px line; Relay's body type is 20px, so pin the editor line to 18px
      -- (otherwise the clip overflows and paints a scrollbar thumb inside the pill).
      LeanUI.Widgets.buildComposerWidget { theme with typo := { theme.typo with lineBase := pxToSub 18 } } (pxToSub chatW) (pxToSub (10 + 42 + 30)) buf
        (controls := some underRow) (focused := composerFocused)

    let composerBar :=
      WidgetNode.box
        (BoxStyle.col 0 |>.withAlign .center |>.withFixedSize (pxToSub chatW) (pxToSub composerH))
        (replyChip ++ [pillDock])

    WidgetNode.box
      (BoxStyle.col 0 |>.withFixedSize (pxToSub chatW) (pxToSub stageH))
      ([topbar] ++ smsStripNodes ++ [timelineBody, composerBar])

-- =============================================================================
-- 5. Full `AppShellFrameSpec` Composer
-- =============================================================================

def buildStageWidget (st : RelayState) (theme : Theme) (stageW stageH : Nat) : WidgetNode :=
  let pal := theme.palette
  let rosterW : Nat := min 292 (max 236 ((stageW * 30) / 100))
  let chatW : Nat := max 320 (stageW - min stageW (rosterW + 1))
  WidgetNode.box
    (BoxStyle.row 0 |>.withFixedSize (pxToSub stageW) (pxToSub stageH))
    [ buildRosterPane st theme rosterW stageH
    , WidgetNode.rrect
        (BoxStyle.col 0 |>.withFixedSize (pxToSub 1) (pxToSub stageH))
        pal.borderSubtle
        CornerRadii.zero
    , buildConversationPane st theme chatW stageH ]

def buildAppShellSpec (st : RelayState) (winW winH : Nat) : AppShellFrameSpec :=
  let theme := resolveTheme .operational (if st.isDark then .dark else .light) (frosted := true)
  let sbSel := ({} : SelectionState String).plainClick (activeSidebarRowId st)
  { theme := theme
    layout := st.shellLayout
    topbar := {
      title := "Relay"
      showToggle := true
      showSearch := true
      showNew := true
      newIcon := "refresh"
    }
    sidebarRows := buildSidebarRows st theme
    sidebarSelection := sbSel
    hoveredHitId := st.hoveredHitId
    spinnerPhase := st.spinnerPhase
    stageWidget := some (buildStageWidget st theme
      (max 320 (winW - min winW st.shellLayout.effectiveSidebarWidthPx))
      (max 240 winH))
    contextMenu := st.kitContextMenu
    palette := st.kitPalette
    paletteItems := st.kitPalette.filterItems (buildPaletteCatalog st theme) }

end RelayDesktop.Ui
