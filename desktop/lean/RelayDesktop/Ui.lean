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
import RelayDesktop.State
/-!
# RelayDesktop.Ui — Zero-GTK Native `LeanUI.Kit.AppShell` 3-Pane Messaging Interface (`0` FFI)

Implements the Operational Dark (`#141414` + `78%` `#121313` frosted sidebar) and Light
(`#FFFFFF` + `86%` `#F6F6F4` frosted sidebar) desktop UI for **Relay**, matching `Orb Desktop`,
`Scribe Desktop`, `Folio Photos`, `Fuji Bridge v2`, and `Murmure Settings`:
- **Pane 1 (`220px` Resizable Frosted `SidebarTree`)**: `INBOX` (`All`, `Unread`, `Favorites`,
  `Alerts & OTP`, `Archived`), `CHANNELS` (`All`, `WhatsApp`, `Signal`, `Telegram`, `Mobile SMS`
  with live bridge connection dots & queued SMS badge), and `BRIDGES` (`Bridge Health & Outbox`).
- **Pane 2 (`284px` Conversation Roster)**: Search/`Cmd+K` pill, Shift/Cmd multi-select batch bar
  (`Read`, `Pin`, `LIER` contact merge, `Arch`), monogram squircle avatars, merged channel chips
  (`WA` `SG` `TG` `SMS`), `Lilex` `tnum` timestamps, and stealth-unread indicators.
- **Pane 3 (Conversation Thread & Native Composer)**: `35px` aligned header (`Ghost Mode`, `VU ✓`
  explicit read-receipt button, `Pin`, `Sync`, `Dark`/`Light`), live Mobile SMS connectivity &
  reconnect-outbox banner, multi-line wrapped message bubbles with reply quotes & reactions, and
  native bottom composer with clickable channel selector (`via WA`/`SG`/`TG`/`SMS`) + `Send` /
  `Queue SMS` primary CTA.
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

-- Topbar & batch controls (200..229)
def widOpenPalette : Nat := 201
def widSendVu : Nat := 202
def widTogglePin : Nat := 203
def widSyncNow : Nat := 204
def widThemeToggle : Nat := 205
def widBatchRead : Nat := 210
def widBatchPin : Nat := 211
def widBatchMerge : Nat := 212
def widBatchArchive : Nat := 213

-- Composer controls (300..319)
def widCycleChannel : Nat := 301
def widComposerInput : Nat := 302
def widSendBtn : Nat := 303
def widCancelReply : Nat := 304
def widSetChanWa : Nat := 310
def widSetChanSg : Nat := 311
def widSetChanTg : Nat := 312
def widSetChanSms : Nat := 313

-- Dynamic indexed hit bases
def widRosterBase : Nat := 10000      -- 10000 + contact.id
def widMsgReplyBase : Nat := 50000    -- 50000 + msg.id
def widMsgHeartBase : Nat := 70000    -- 70000 + msg.id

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
  let smsBadgeText :=
    if st.pendingSmsCount > 0 then s!"{st.pendingSmsCount}Q"
    else if st.mobileSmsConnected then "LIVE"
    else "QUEUE"
  annotateTreeRails #[
    { widgetId := 100, id := "hdr:inbox", kind := .sectionHeader, title := "INBOX" },
    { widgetId := widSidebarFilterAll
      id := InboxFilter.all.id
      kind := .nav
      title := "All Messages"
      icon := "list"
      badge := if unreadAll > 0 then some unreadAll else none },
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
      icon := "heart"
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
    { widgetId := widSidebarChanAny
      id := "ch:any"
      kind := .item
      depth := 0
      title := "All Channels"
      icon := "sliders"
      badge := some st.contacts.length },
    { widgetId := widSidebarChanWa
      id := "ch:wa"
      kind := .item
      depth := 0
      title := "WhatsApp"
      icon := "cloud"
      statusDot := bridgeDot .whatsapp
      badge := some (channelContactCount st .whatsapp) },
    { widgetId := widSidebarChanSg
      id := "ch:sg"
      kind := .item
      depth := 0
      title := "Signal"
      icon := "check"
      statusDot := bridgeDot .signal
      badge := some (channelContactCount st .signal) },
    { widgetId := widSidebarChanTg
      id := "ch:tg"
      kind := .item
      depth := 0
      title := "Telegram"
      icon := "cloud-upload"
      statusDot := bridgeDot .telegram
      badge := some (channelContactCount st .telegram) },
    { widgetId := widSidebarChanSms
      id := "ch:sms"
      kind := .item
      depth := 0
      title := "Mobile SMS"
      icon := "phone"
      statusDot := bridgeDot .sms
      badgeText := smsBadgeText },
    { widgetId := 119, id := "hdr:system", kind := .sectionHeader, title := "SYSTEM" },
    { widgetId := widSidebarBridges
      id := "nav:bridges"
      kind := .nav
      title := "Bridge Health"
      icon := "wifi"
      isRunning := st.syncing },
    { widgetId := 125
      id := "footer:razr"
      kind := .footer
      title := if st.mobileSmsConnected then "Razr 60 Ultra · Connected" else "Razr · Standby Outbox"
      icon := "phone"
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
      subtitle := s!"[{chTags}]  {truncateChars c.lastBody 64}"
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
      MenuItem.action "ctx:vu" "Send Receipt (VU)" "check" "Cmd+U" false (!hasUnacked),
      MenuItem.action "ctx:stealth" "Mark Read (Ghost)" "sparkles" "Cmd+M",
      MenuItem.folderSubmenu "ctx:chan" "Compose via Channel" #[
        MenuItem.action "chan:wa" "WhatsApp (WA)" "cloud" "" false false (st.composerChannel == .whatsapp),
        MenuItem.action "chan:sg" "Signal (SG)" "check" "" false false (st.composerChannel == .signal),
        MenuItem.action "chan:tg" "Telegram (TG)" "cloud-upload" "" false false (st.composerChannel == .telegram),
        MenuItem.action "chan:sms" "Mobile SMS (Razr)" "phone" "" false false (st.composerChannel == .sms)
      ] "sliders",
      MenuItem.folderSubmenu "ctx:react" "React to Message" #[
        MenuItem.action "react:heart" "Heart  ❤️" "heart",
        MenuItem.action "react:up" "Thumbs Up  👍" "check",
        MenuItem.action "react:fire" "Fire  🔥" "sparkles"
      ] "heart",
      MenuItem.separator,
      MenuItem.action "ctx:pin" (if isPinned then "Unpin Favorite" else "Pin to Favorites") "star",
      MenuItem.action "ctx:merge" "Merge 2 Contacts" "tag" "" false (!canMerge),
      MenuItem.action "ctx:sync" "Sync & Drain SMS" "refresh" "Cmd+R",
      MenuItem.separator,
      MenuItem.action "ctx:archive" "Archive Thread" "archive" "" true
    ] }

-- =============================================================================
-- 3. Middle Conversation Roster Column (`284px`)
-- =============================================================================

private def buildRosterRow (st : RelayState) (theme : Theme) (rosterW : Nat) (c : ContactSummary) : WidgetNode :=
  let pal := theme.palette
  let cidStr := toString c.id
  let isActive := c.id == st.activeContactId
  let isSelected := st.selection.isSelected cidStr
  let isHovered := st.hoveredHitId == some (widRosterBase + c.id)
  let rowBg : Color :=
    if isActive || isSelected then
      withAlpha pal.accent (if theme.isDark then 0x28 else 0x18)
    else if isHovered then
      withAlpha pal.textPrimary (if theme.isDark then 0x10 else 0x0C)
    else
      0x00000000

  -- Monogram squircle avatar (36x36)
  let tint := channelTint theme c.lastChannel
  let avBg := withAlpha tint (if theme.isDark then 0x26 else 0x18)
  let avBd := withAlpha tint (if theme.isDark then 0x58 else 0x42)
  let avTxtSt : TextStyle :=
    { Theme.bodyText theme with
      sizeSub := pxToSub 12, lineHeightSub := pxToSub 16, weight := 600, color := tint }
  let avatar :=
    WidgetNode.rrect
      (BoxStyle.row 0 |>.withAlign .center |>.withJustify .center
        |>.withFixedSize (pxToSub 36) (pxToSub 36))
      avBg
      (CornerRadii.uniform (pxToSub 10))
      (BorderStyle.uniform (pxToSub 1) avBd)
      [WidgetNode.text (BoxStyle.row 0) (pxToSub 16) [unshapedRun avTxtSt (initialsOf c.displayName)]]

  let innerW : Nat := rosterW - 72
  let timeW : Nat := 54
  let nameW : Nat := innerW - timeW - 6
  let nameSt : TextStyle :=
    { Theme.bodyText theme with
      sizeSub := pxToSub 13
      lineHeightSub := pxToSub 17
      weight := if c.unreadLocal > 0 then 600 else 500
      color := pal.textStrong }
  let timeSt : TextStyle :=
    { Theme.telemetryNumberText theme with
      sizeSub := pxToSub 11
      lineHeightSub := pxToSub 15
      weight := 400
      color := if c.unreadLocal > 0 then pal.accent else pal.textMuted }

  let topLine :=
    WidgetNode.box
      (BoxStyle.row (pxToSub 6) |>.withAlign .center |>.withJustify .spaceBetween
        |>.withFixedSize (pxToSub innerW) (pxToSub 18))
      [ labelNode nameW 17 nameSt (truncateChars (if c.isPinned then "★ " ++ c.displayName else c.displayName) 22)
      , labelNode timeW 15 timeSt c.lastTimeLabel ]

  let chText := String.intercalate "·" (c.channels.take 3 |>.map Channel.code)
  let prefixTxt := if c.lastOutgoing then "You: " else ""
  let previewStr := truncateChars (s!"[{chText}] {prefixTxt}{c.lastBody}") 30
  let prevSt : TextStyle :=
    { Theme.mutedText theme with
      sizeSub := pxToSub 11
      lineHeightSub := pxToSub 15
      weight := if c.unreadLocal > 0 then 500 else 400
      color := if c.unreadLocal > 0 then pal.textStrong else pal.textSecondary }

  let statusDotNode : WidgetNode :=
    if c.unreadLocal > 0 then
      WidgetNode.rrect
        (BoxStyle.row 0 |>.withFixedSize (pxToSub 8) (pxToSub 8))
        pal.accent
        (CornerRadii.uniform (pxToSub 4))
    else if c.queuedCount > 0 then
      WidgetNode.rrect
        (BoxStyle.row 0 |>.withFixedSize (pxToSub 8) (pxToSub 8))
        pal.warning
        (CornerRadii.uniform (pxToSub 4))
    else if c.hasUnackedRemote then
      WidgetNode.rrect
        (BoxStyle.row 0 |>.withFixedSize (pxToSub 8) (pxToSub 8))
        0x00000000
        (CornerRadii.uniform (pxToSub 4))
        (BorderStyle.uniform (pxToSub 1) pal.textMuted)
    else
      WidgetNode.box (BoxStyle.row 0 |>.withFixedSize (pxToSub 8) (pxToSub 8)) []

  let botLine :=
    WidgetNode.box
      (BoxStyle.row (pxToSub 6) |>.withAlign .center |>.withJustify .spaceBetween
        |>.withFixedSize (pxToSub innerW) (pxToSub 17))
      [ labelNode (innerW - 14) 15 prevSt previewStr
      , statusDotNode ]

  WidgetNode.box
    (BoxStyle.col 0 |>.withFixedSize (pxToSub rosterW) (pxToSub 65))
    [ WidgetNode.rrect
        (BoxStyle.row (pxToSub 10)
          |>.withPadding (symPad (pxToSub 12) (pxToSub 10))
          |>.withAlign .center
          |>.withFixedSize (pxToSub rosterW) (pxToSub 64))
        rowBg
        CornerRadii.zero
        BorderStyle.none
        [ avatar
        , WidgetNode.box
            (BoxStyle.col (pxToSub 4) |>.withFixedSize (pxToSub innerW) (pxToSub 39))
            [topLine, botLine] ]
        (some (widRosterBase + c.id))
    , WidgetNode.rrect
        (BoxStyle.row 0 |>.withFixedSize (pxToSub rosterW) (pxToSub 1))
        pal.borderSubtle
        CornerRadii.zero ]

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
  let maxRows : Nat := max 1 (listH / 65)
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

private def buildMessageBubble (theme : Theme) (chatW : Nat) (m : ChatMessage) : WidgetNode × Nat :=
  let pal := theme.palette
  let innerPadX : Nat := 14
  let maxBubbleW : Nat := min 520 (max 260 ((chatW * 70) / 100))
  let maxCols : Nat := max 24 ((maxBubbleW - innerPadX * 2) / 7)
  let lines := wrapTextLines m.body maxCols 4
  let hasQuote := !m.replyToText.isEmpty
  let hasReactions := !m.reactions.isEmpty

  let quoteH : Nat := if hasQuote then 24 else 0
  let textBlockH : Nat := lines.length * 18
  let metaH : Nat := 18
  let reactH : Nat := if hasReactions then 22 else 0
  let gapCount : Nat := 1 + (if hasQuote then 1 else 0) + (if hasReactions then 1 else 0)
  let bubbleH : Nat := 16 + quoteH + textBlockH + metaH + reactH + gapCount * 5
  let rowH : Nat := bubbleH + 8

  let (bubbleBg, bubbleBd) : Color × Color :=
    if m.isOutgoing then
      if m.delivery == .queued then
        (if theme.isDark then 0x2B2418FF else 0xFEF7E8FF,
         if theme.isDark then 0x6B5322FF else 0xE6C88AFF)
      else
        (if theme.isDark then 0x26272EFF else 0xEBF0F7FF,
         if theme.isDark then 0x383A45FF else 0xCBD5E1FF)
    else if !m.isReadLocally then
      (if theme.isDark then 0x182436FF else 0xEAF2FEFF,
       withAlpha pal.accent 0x66)
    else if !m.isReadReceiptSent then
      (if theme.isDark then 0x1F2026FF else 0xF3F5F9FF,
       pal.border)
    else
      (if theme.isDark then 0x1A1A1EFF else 0xFFFFFFFF,
       pal.border)

  let bodyW : Nat := maxBubbleW - innerPadX * 2
  let bodySt : TextStyle :=
    { Theme.bodyText theme with
      sizeSub := pxToSub 13, lineHeightSub := pxToSub 18, weight := 400, color := pal.textStrong }

  let quoteNodes : List WidgetNode :=
    if hasQuote then
      let qSt : TextStyle :=
        { Theme.mutedText theme with
          sizeSub := pxToSub 11, lineHeightSub := pxToSub 15, weight := 500, color := pal.textSecondary }
      let qTxt := truncateChars (s!"{m.replyToSender}: {m.replyToText}") (maxCols - 2)
      [ WidgetNode.box
          (BoxStyle.row (pxToSub 8) |>.withAlign .center
            |>.withFixedSize (pxToSub bodyW) (pxToSub 22))
          [ WidgetNode.rrect
              (BoxStyle.row 0 |>.withFixedSize (pxToSub 3) (pxToSub 18))
              (channelTint theme m.channel)
              (CornerRadii.uniform (pxToSub 1))
          , labelNode (bodyW - 14) 16 qSt qTxt ] ]
    else []

  let textNodes : WidgetNode :=
    WidgetNode.box
      (BoxStyle.col 0 |>.withFixedSize (pxToSub bodyW) (pxToSub textBlockH))
      (lines.map fun ln => labelNode bodyW 18 bodySt ln)

  let statusTag : String :=
    if m.isOutgoing then m.delivery.badgeLabel
    else if !m.isReadLocally then "Stealth Unread"
    else if !m.isReadReceiptSent then "Ghost · Unseen by sender"
    else "VU ✓"

  let statusColor : Color :=
    if m.isOutgoing && m.delivery == .queued then pal.warning
    else if !m.isOutgoing && !m.isReadReceiptSent then pal.accent
    else pal.textMuted

  let metaSt : TextStyle :=
    { Theme.telemetryNumberText theme with
      sizeSub := pxToSub 10, lineHeightSub := pxToSub 14, weight := 500, color := statusColor }
  let actSt : TextStyle :=
    { Theme.mutedText theme with
      sizeSub := pxToSub 10, lineHeightSub := pxToSub 14, weight := 600, color := pal.textMuted }

  let senderPrefix := if !m.isOutgoing then truncateChars m.sender 16 ++ " · " else ""
  let editTag := if m.edited then " · edited" else ""
  let metaLabel := s!"{senderPrefix}{m.timeLabel}{editTag} · {statusTag}"

  let metaRow :=
    WidgetNode.box
      (BoxStyle.row (pxToSub 6) |>.withAlign .center |>.withJustify .spaceBetween
        |>.withFixedSize (pxToSub bodyW) (pxToSub 18))
      [ WidgetNode.box
          (BoxStyle.row (pxToSub 6) |>.withAlign .center)
          [ channelBadgeChip theme m.channel
          , labelNode (bodyW - 118) 14 metaSt metaLabel ]
      , WidgetNode.box
          (BoxStyle.row (pxToSub 6) |>.withAlign .center)
          [ WidgetNode.rrect
              (BoxStyle.row 0 |>.withAlign .center |>.withJustify .center
                |>.withFixedSize (pxToSub 38) (pxToSub 16))
              pal.elevatedSurface
              (CornerRadii.uniform (pxToSub 4))
              BorderStyle.none
              [WidgetNode.text (BoxStyle.row 0) (pxToSub 14) [unshapedRun actSt "Reply"]]
              (some (widMsgReplyBase + m.id))
          , WidgetNode.rrect
              (BoxStyle.row 0 |>.withAlign .center |>.withJustify .center
                |>.withFixedSize (pxToSub 22) (pxToSub 16))
              pal.elevatedSurface
              (CornerRadii.uniform (pxToSub 4))
              BorderStyle.none
              [icon "heart" pal.textMuted 10]
              (some (widMsgHeartBase + m.id)) ] ]

  let reactNodes : List WidgetNode :=
    if hasReactions then
      let rSt : TextStyle :=
        { Theme.bodyText theme with
          sizeSub := pxToSub 11, lineHeightSub := pxToSub 15, weight := 500, color := pal.textStrong }
      [ WidgetNode.box
          (BoxStyle.row (pxToSub 6) |>.withAlign .center
            |>.withFixedSize (pxToSub bodyW) (pxToSub 20))
          (m.reactions.take 4 |>.map fun rc =>
            WidgetNode.rrect
              (BoxStyle.row 0 |>.withPadding (symPad (pxToSub 6) (pxToSub 2))
                |>.withAlign .center |>.withJustify .center
                |>.withFixedSize (pxToSub 42) (pxToSub 19))
              (if rc.mine then withAlpha pal.accent 0x24 else pal.elevatedSurface)
              (CornerRadii.uniform (pxToSub 9))
              (BorderStyle.uniform (pxToSub 1) (if rc.mine then pal.accent else pal.border))
              [WidgetNode.text (BoxStyle.row 0) (pxToSub 15) [unshapedRun rSt s!"{rc.emoji} {rc.count}"]]) ]
    else []

  let bubble :=
    WidgetNode.rrect
      (BoxStyle.col (pxToSub 5)
        |>.withPadding (symPad (pxToSub innerPadX) (pxToSub 8))
        |>.withFixedSize (pxToSub maxBubbleW) (pxToSub bubbleH))
      (if !m.isOutgoing && m.isReadLocally && m.isReadReceiptSent && !theme.isDark then 0xFFFFFFFF else bubbleBg)
      (CornerRadii.uniform (pxToSub 11))
      (BorderStyle.uniform (pxToSub 1) bubbleBd)
      (quoteNodes ++ [textNodes, metaRow] ++ reactNodes)

  let outerRow :=
    WidgetNode.box
      (BoxStyle.row 0
        |>.withPadding (symPad (pxToSub 18) (pxToSub 4))
        |>.withJustify (if m.isOutgoing then .end_ else .start)
        |>.withFixedSize (pxToSub chatW) (pxToSub rowH))
      [bubble]
  (outerRow, rowH)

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
  let contactChs := activeC.map (·.channels) |>.getD [.telegram, .whatsapp, .signal, .sms]

  let titleSt : TextStyle :=
    { Theme.bodyText theme with
      sizeSub := pxToSub 14, lineHeightSub := pxToSub 18, weight := 600, color := pal.textStrong }

  let vuBg := if hasUnacked then withAlpha pal.success (if theme.isDark then 0x26 else 0x18) else pal.elevatedSurface
  let vuBd := if hasUnacked then withAlpha pal.success 0x66 else pal.border
  let vuFg := if hasUnacked then pal.success else pal.textMuted

  -- 1. Aligned 35px thread topbar (`y = 0..34`, `1px` border at `y = 35`)
  let topbar :=
    WidgetNode.box
      (BoxStyle.col 0 |>.withFixedSize (pxToSub chatW) (pxToSub 35))
      [ WidgetNode.box
          (BoxStyle.row (pxToSub 10)
            |>.withPadding (symPad (pxToSub 16) 0)
            |>.withAlign .center
            |>.withJustify .spaceBetween
            |>.withFixedSize (pxToSub chatW) (pxToSub 34)
            |>.withBg pal.header)
          [ WidgetNode.box
              (BoxStyle.row (pxToSub 8) |>.withAlign .center)
              ([labelNode (min 220 (max 110 (chatW - 390))) 18 titleSt (truncateChars titleTxt 26)] ++
               (contactChs.take 4 |>.map fun ch =>
                 let wid :=
                   match ch with
                   | .whatsapp => widSetChanWa
                   | .signal => widSetChanSg
                   | .telegram => widSetChanTg
                   | .sms => widSetChanSms
                 channelBadgeChip theme ch wid))
          , WidgetNode.box
              (BoxStyle.row (pxToSub 6) |>.withAlign .center)
              [ pillButton widSendVu 66 23 vuBg vuBd vuFg (if hasUnacked then "VU ✓" else "Seen") true theme
              , pillButton widTogglePin 52 23 pal.elevatedSurface pal.border
                  (if isPinned then pal.warning else pal.textSecondary)
                  (if isPinned then "★ Pin" else "Pin") false theme
              , pillButton widSyncNow 56 23 pal.elevatedSurface pal.border pal.textSecondary "Sync" false theme
              , pillButton widThemeToggle 60 23 pal.elevatedSurface pal.border pal.textSecondary
                  (if theme.isDark then "Dark" else "Light") false theme ] ]
      , WidgetNode.rrect
          (BoxStyle.row 0 |>.withFixedSize (pxToSub chatW) (pxToSub 1))
          pal.borderSubtle
          CornerRadii.zero ]

  if st.showBridgeSheet then
    WidgetNode.box
      (BoxStyle.col 0 |>.withFixedSize (pxToSub chatW) (pxToSub stageH))
      [topbar, buildBridgeSheetView st theme chatW (stageH - min stageH 35)]
  else
    -- 2. Mobile SMS Live / Standby Queue Banner (when SMS channel active or present on thread)
    let showSmsStrip := st.composerChannel == .sms || contactChs.contains .sms || st.pendingSmsCount > 0
    let smsStripH : Nat := if showSmsStrip then 29 else 0
    let smsStripNodes : List WidgetNode :=
      if showSmsStrip then
        let sCol := if st.mobileSmsConnected then pal.success else pal.warning
        let sBg := withAlpha sCol (if theme.isDark then 0x1A else 0x12)
        let sTxt :=
          if st.mobileSmsConnected then
            "Razr 60 Ultra Connected · Mobile-sent & incoming SMS synced live · Instant cellular SMS"
          else if st.pendingSmsCount > 0 then
            s!"Razr 60 Ultra Standby · {st.pendingSmsCount} outgoing SMS queued locally — transmits automatically when Razr connects"
          else
            "Razr 60 Ultra Standby · Compose SMS anytime — queued locally and sent automatically on mobile connect"
        let sSt : TextStyle :=
          { Theme.mutedText theme with
            sizeSub := pxToSub 11, lineHeightSub := pxToSub 15, weight := 500, color := sCol }
        [ WidgetNode.box
            (BoxStyle.col 0 |>.withFixedSize (pxToSub chatW) (pxToSub 29))
            [ WidgetNode.box
                (BoxStyle.row (pxToSub 8)
                  |>.withPadding (symPad (pxToSub 16) 0)
                  |>.withAlign .center
                  |>.withFixedSize (pxToSub chatW) (pxToSub 28)
                  |>.withBg sBg)
                [ icon "phone" sCol 12
                , labelNode (chatW - 56) 15 sSt (truncateChars sTxt ((chatW - 56) / 6)) ]
            , WidgetNode.rrect
                (BoxStyle.row 0 |>.withFixedSize (pxToSub chatW) (pxToSub 1))
                pal.borderSubtle
                CornerRadii.zero ] ]
      else []

    -- 3. Bottom Composer Geometry (`56px`, or `82px` when `replyDraft` is active)
    let hasReply := st.replyDraft.isSome
    let composerH : Nat := if hasReply then 82 else 56
    let timelineH : Nat := stageH - min stageH (35 + smsStripH + composerH)

    -- Select trailing messages that fit comfortably inside `timelineH`
    let threadMsgs := st.messages.filter fun m => m.contactId == st.activeContactId
    let builtAll := threadMsgs.map (buildMessageBubble theme chatW)
    let budgetH : Nat := timelineH - min timelineH 16
    let fittingRev : List WidgetNode := Id.run do
      let mut used : Nat := 0
      let mut acc : List WidgetNode := []
      for (node, h) in builtAll.reverse do
        if used + h <= budgetH || acc.isEmpty then
          acc := node :: acc
          used := used + h
      return acc

    let timelineBody : WidgetNode :=
      if fittingRev.isEmpty then
        let eSt : TextStyle :=
          { Theme.mutedText theme with
            sizeSub := pxToSub 13, lineHeightSub := pxToSub 18, color := pal.textMuted }
        WidgetNode.box
          (BoxStyle.col 0
            |>.withPadding (symPad (pxToSub 24) (pxToSub 32))
            |>.withFixedSize (pxToSub chatW) (pxToSub timelineH))
          [labelNode (chatW - 48) 20 eSt "Select a conversation or press Cmd+K to jump to any contact"]
      else
        WidgetNode.box
          ({ (BoxStyle.col 0
               |>.withPadding (Edges.trbl (pxToSub 8) 0 (pxToSub 8) 0)
               |>.withJustify .end_
               |>.withFixedSize (pxToSub chatW) (pxToSub timelineH)) with clip := true })
          fittingRev

    -- 4. Native Composer Bar
    let replyStripNodes : List WidgetNode :=
      match st.replyDraft with
      | some rd =>
        let rSt : TextStyle :=
          { Theme.mutedText theme with
            sizeSub := pxToSub 11, lineHeightSub := pxToSub 15, weight := 500, color := pal.accent }
        [ WidgetNode.box
            (BoxStyle.row (pxToSub 8)
              |>.withPadding (symPad (pxToSub 16) 0)
              |>.withAlign .center
              |>.withJustify .spaceBetween
              |>.withFixedSize (pxToSub chatW) (pxToSub 26)
              |>.withBg pal.surface)
            [ labelNode (chatW - 96) 15 rSt (truncateChars s!"Replying to {rd.sender}: {rd.snippet}" ((chatW - 96) / 7))
            , pillButton widCancelReply 52 20 pal.elevatedSurface pal.border pal.textMuted "Cancel" false theme ] ]
      | none => []

    let chTint := channelTint theme st.composerChannel
    let chBtn :=
      pillButton widCycleChannel 76 34
        (withAlpha chTint (if theme.isDark then 0x26 else 0x18))
        (withAlpha chTint 0x66)
        chTint
        s!"via {st.composerChannel.code}"
        true
        theme

    let sendW : Nat := if st.composerChannel == .sms && !st.mobileSmsConnected then 98 else 78
    let inputW : Nat := max 140 (chatW - min (chatW - 140) (76 + sendW + 48))
    let hasTyped := !st.composerText.isEmpty || !st.composerPreedit.isEmpty
    let inputDisplay :=
      if hasTyped then
        st.composerText ++ st.composerPreedit ++ (if st.composerFocused then "│" else "")
      else
        s!"Message {truncateChars titleTxt 20} via {st.composerChannel.label}… (Ghost Mode · Enter to send)"
    let inputSt : TextStyle :=
      { Theme.bodyText theme with
        sizeSub := pxToSub 13
        lineHeightSub := pxToSub 18
        weight := 400
        color := if hasTyped then pal.textStrong else pal.textMuted }
    let inputBox :=
      WidgetNode.rrect
        (BoxStyle.row 0
          |>.withPadding (symPad (pxToSub 12) (pxToSub 8))
          |>.withAlign .center
          |>.withFixedSize (pxToSub inputW) (pxToSub 34))
        pal.canvas
        (CornerRadii.uniform (pxToSub 8))
        (BorderStyle.uniform (pxToSub 1) (if st.composerFocused then pal.accent else pal.border))
        [labelNode (inputW - 24) 18 inputSt (truncateChars inputDisplay ((inputW - 24) / 7))]
        (some widComposerInput)

    let sendLabel := if st.composerChannel == .sms && !st.mobileSmsConnected then "Queue SMS" else "Send"
    let canSend := !st.composerText.trimAscii.toString.isEmpty
    let sendBg := if canSend then pal.textStrong else pal.elevatedSurface
    let sendBd := if canSend then pal.textStrong else pal.border
    let sendFg := if canSend then pal.canvas else pal.textMuted
    let sendBtn := pillButton widSendBtn sendW 34 sendBg sendBd sendFg sendLabel false theme

    let composerBar :=
      WidgetNode.box
        (BoxStyle.col 0 |>.withFixedSize (pxToSub chatW) (pxToSub composerH) |>.withBg pal.header)
        ([ WidgetNode.rrect
             (BoxStyle.row 0 |>.withFixedSize (pxToSub chatW) (pxToSub 1))
             pal.borderSubtle
             CornerRadii.zero
         ] ++ replyStripNodes ++ [
           WidgetNode.box
             (BoxStyle.row (pxToSub 8)
               |>.withPadding (symPad (pxToSub 14) (pxToSub 10))
               |>.withAlign .center
               |>.withJustify .spaceBetween
               |>.withFixedSize (pxToSub chatW) (pxToSub 55))
             [chBtn, inputBox, sendBtn]
         ])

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
