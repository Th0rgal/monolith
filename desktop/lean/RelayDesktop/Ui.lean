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
  only while messages are waiting for the Razr, bubbles with hover-only Reply / Heart / Copy, and a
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
/-- LeanUI reserves 701 for the native search text input. -/
def widSearchInput : Nat := 701
def widRestoreSend : Nat := 9901
def widSendBtn : Nat := 2
def widCancelReply : Nat := 304
def widAttachFile : Nat := 305
def widRemoveFile : Nat := 306
def widSetChanWa : Nat := 310
def widSetChanSg : Nat := 311
def widSetChanTg : Nat := 312
def widSetChanSms : Nat := 313

-- Dynamic indexed hit bases
def widRosterBase : Nat := 10000      -- 10000 + contact.id
def widMsgRowBase : Nat := 40000      -- 40000 + msg.id  (hover-only bubble row, no click action)
def widMsgReplyBase : Nat := 100000   -- 100000 + msg.id
def widMsgHeartBase : Nat := 200000   -- 200000 + msg.id
-- Keep link hits separate from media and voice controls, including local send IDs.
def widMsgLinkBase : Nat := 30000000
def linkHit (mid index : Nat) := widMsgLinkBase + mid * 2048 + index
def linkMessage (hid : Nat) := (hid - widMsgLinkBase) / 2048

def textHit (mid line : Nat) := linkHit mid (1024 + line)
def copyHit (mid : Nat) := linkHit mid 2047
def isBodyHit (id : Nat) := id >= widMsgLinkBase && (id - widMsgLinkBase) % 2048 >= 1024 && id != copyHit (linkMessage id)

def widMsgMediaBase : Nat := 400000   -- 400000 + msg.id (click to zoom, right-click to save)

/-- Pure texture lookup (`filePath → Rect` inside the single GPU atlas at `tex = 0`). -/
abbrev TexLookup := String → Option Rect

def photoCaption (raw : String) : String := Id.run do
  let mut t := raw.trimAscii.toString
  for marker in ["①", "🖼️", "🖼", "📷️", "📷", "[Photo]", "[Image]"] do
    if t.startsWith marker then t := (t.drop marker.length).trimAscii.toString
  return if ["photo", "image", "sent a photo"].contains t.toLower then "" else t

/-- Context menu shown when right-clicking an inline image or document attachment. -/
def buildMediaContextMenu (mediaPath : String) (x y : Int) : ContextMenuState :=
  let isImg := mediaPath.endsWith ".rgba"
  { x := x
    y := y
    subOpen := none
    items := #[
      MenuItem.action s!"media:open:{mediaPath}" (if isImg then "Open Full Size" else "Open File") "search",
      MenuItem.action s!"media:save:{mediaPath}" (if isImg then "Save Image As…" else "Save File As…") "cloud-upload"
    ] }

/-- Extract `(cleanFileName, upperExt)` when a message is a document/file attachment. -/
private def extractDocumentInfo (body mediaPath : String) : Option (String × String) :=
  let t := body.trimAscii.toString
  let isDocBody :=
    t.startsWith "[Document]" || t.startsWith "[File]" ||
    t.startsWith "📄" || t.startsWith "📎"
  let isDocPath := !mediaPath.isEmpty && !mediaPath.endsWith ".rgba"
  if !isDocBody && !isDocPath then none
  else
    let stripped :=
      if t.startsWith "[Document]" then (t.drop 10).trimAscii.toString
      else if t.startsWith "[File]" then (t.drop 6).trimAscii.toString
      else if t.startsWith "📄" then (t.drop 1).trimAscii.toString
      else if t.startsWith "📎" then (t.drop 1).trimAscii.toString
      else t
    let fileName :=
      if !stripped.isEmpty then stripped
      else
        match (mediaPath.splitOn "/").getLast? with
        | some base => base
        | none => "Document"
    let extParts := fileName.splitOn "."
    let ext :=
      if extParts.length >= 2 then
        let rawExt := (extParts.getLast?.getD "FILE").trimAscii.toString.toUpper
        if rawExt.length > 0 && rawExt.length <= 5 then rawExt else "FILE"
      else "FILE"
    some (fileName, ext)
private def sanitizePreview (s : String) : String :=
  ((s.replace "\r\n" " ").replace "\n" " ").replace "\r" " " |>.replace "\t" " "

private def linkTarget? (word : String) : Option String := Id.run do
  if !word.contains '.' && !word.contains ':' then return none
  let t := (word.dropWhile fun c => "([<".toList.contains c).toString
  let lower := t.toLower
  let address ←
    if lower.startsWith "https://" then pure ("https://" ++ (t.drop 8).toString)
    else if lower.startsWith "http://" then pure ("http://" ++ (t.drop 7).toString)
    else if ["www.", "x.com/", "twitter.com/", "mobile.x.com/", "mobile.twitter.com/"].any
        (fun pre => lower.startsWith pre) then pure ("https://" ++ t)
    else return none
  let clean := (address.dropEndWhile fun c => ".,;:!?]>".toList.contains c).toString
  let extra := (clean.splitOn ")").length - (clean.splitOn "(").length
  let target := (clean.dropEnd (min extra (clean.toList.reverse.takeWhile (· == ')')).length)).toString
  if (target.splitOn "://")[1]?.any (fun rest => !rest.isEmpty && !rest.startsWith "/") then
    return some target
  return none

def normalizedCaption (s : String) : String :=
  ((s.replace "\r\n" "\n").replace "\r" "\n").replace "\t" " "

def messageCaption (m : ChatMessage) : String :=
  if m.mediaPath.endsWith ".rgba" then photoCaption m.body else m.body

def linkForHit? (m : ChatMessage) (hid : Nat) : Option String :=
  let words := ((normalizedCaption (messageCaption m)).replace "\n" " ").splitOn " "
  (words.filterMap linkTarget?)[(hid - widMsgLinkBase) % 1024]?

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

-- Thread scrolling needs line counts before the font atlas is available.
-- Allow extra width for capitals, full-width scripts and emoji.
private def charWidth (c : Char) : Nat :=
  if c.toNat >= 0x2e80 then 14
  else if "MWmw@%&".toList.contains c then 12
  else if c.isUpper then 10
  else if ".,:;il!| '".toList.contains c then 4
  else 8

/-- A URL gets its own measured, clickable line. Only its display can be ellipsized.
Use the same line list for layout, painting and scroll offsets. -/
private def messageLines (caption : String) (width limit : Nat) :
    Array (String × Option Nat × Nat) := Id.run do
  let mut lines := #[]
  let mut index := 0
  let mut offset := 0
  for para in (normalizedCaption caption).splitOn "\n" do
    let mut cur := ""
    let mut used := 0
    let mut start := offset
    let mut spaces := 0
    if para.trimAscii.isEmpty then lines := lines.push (" ", none, start)
    for word in para.splitOn " " do
      if lines.size >= limit then return lines
      let pos := offset
      offset := offset + word.length + 1
      if word.isEmpty then
        spaces := spaces + 1
        continue
      if (linkTarget? word).isSome then
        if !cur.isEmpty then lines := lines.push (cur, none, start)
        cur := ""
        used := 0
        -- Keep the visible spelling aligned with the source. Activation normalizes the URL.
        lines := lines.push (word, some index, pos)
        index := index + 1
      else
        let chars := word.toList
        let advance := chars.foldl (fun w c => w + charWidth c) 0
        if !cur.isEmpty && used + 4 * (spaces + 1) + advance > width then
          lines := lines.push (cur, none, start)
          cur := ""
          used := 0
        if cur.isEmpty then start := pos
        else
          for _ in [:spaces + 1] do cur := cur.push ' '
          used := used + 4 * (spaces + 1)
        for c in chars do
          let cw := charWidth c
          if used > 0 && used + cw > width then
            lines := lines.push (cur, none, start)
            if lines.size >= limit then return lines
            start := start + cur.length
            cur := ""
            used := 0
          cur := cur.push c
          used := used + cw
      spaces := 0
    if !cur.isEmpty then lines := lines.push (cur, none, start)
    if lines.size >= limit then break
  return lines.extract 0 limit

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

-- =============================================================================
-- Proper Brand Vector Icons (`[0..160]` optical grid) & Group Illustration
-- =============================================================================

/-- WhatsApp: speech bubble with bottom-left tail + inner telephone handset curve. -/
private def whatsappIconPaths : List (List (Int × Int)) :=
  [ [(80, 22), (110, 28), (132, 50), (138, 80), (132, 110), (110, 132), (80, 138),
     (56, 134), (24, 140), (32, 108), (22, 80), (28, 50), (50, 28), (80, 22)]
  , [(56, 56), (62, 74), (76, 92), (96, 104), (108, 100), (104, 90), (94, 88),
     (84, 82), (74, 70), (70, 58), (62, 52), (56, 56)] ]

/-- Signal: clean full-weight speech bubble with bottom-left tail (no noisy outer dashes). -/
private def signalIconPaths : List (List (Int × Int)) :=
  [ [(80, 22), (110, 28), (132, 50), (138, 80), (132, 110), (110, 132), (80, 138),
     (56, 134), (24, 140), (32, 108), (22, 80), (28, 50), (50, 28), (80, 22)]
  , [(80, 44), (98, 48), (112, 62), (116, 80), (112, 98), (98, 112), (80, 116),
     (62, 112), (48, 98), (44, 80), (48, 62), (62, 48), (80, 44)] ]

/-- Telegram: crisp paper plane pointing upper-right with inner wing crease. -/
private def telegramIconPaths : List (List (Int × Int)) :=
  [ [(20, 78), (140, 26), (116, 134), (78, 104), (56, 120), (58, 92), (20, 78)]
  , [(58, 92), (140, 26)] ]

/-- Mobile SMS: clean rounded message bubble with two horizontal text lines. -/
private def smsIconPaths : List (List (Int × Int)) :=
  [ [(34, 30), (126, 30), (138, 42), (138, 102), (126, 114), (66, 114), (36, 136),
     (42, 114), (34, 114), (22, 102), (22, 42), (34, 30)]
  , [(48, 62), (112, 62)]
  , [(48, 84), (92, 84)] ]

/-- Group illustration: two overlapping person silhouettes (front + back member). -/
private def groupUsersIconPaths : List (List (Int × Int)) :=
  [ [(60, 42), (72, 46), (76, 58), (72, 70), (60, 74), (48, 70), (44, 58), (48, 46), (60, 42)]
  , [(26, 122), (30, 102), (44, 92), (60, 90), (76, 92), (90, 102), (94, 122)]
  , [(106, 48), (116, 52), (120, 62), (116, 72), (106, 76), (96, 72), (92, 62), (96, 52), (106, 48)]
  , [(98, 94), (114, 94), (128, 104), (134, 120)] ]

/-- Curved Signal-style reply arrow pointing left-up. -/
private def replyArrowPaths : List (List (Int × Int)) :=
  [ [(62, 42), (28, 74), (62, 106)]
  , [(28, 74), (96, 74), (118, 82), (130, 100), (132, 122)] ]

/-- Clean smiley-face reaction icon (circle + two eyes + smile arc). -/
private def reactSmilePaths : List (List (Int × Int)) :=
  [ circleOutlinePath
  , [(58, 66), (62, 66)]
  , [(98, 66), (102, 66)]
  , [(54, 96), (66, 108), (80, 112), (94, 108), (106, 96)] ]

def channelIconPaths : Channel → List (List (Int × Int))
  | .whatsapp => whatsappIconPaths
  | .signal => signalIconPaths
  | .telegram => telegramIconPaths
  | .sms => smsIconPaths

private def vectorGlyph (paths : List (List (Int × Int))) (col : Color) (px : Nat) : WidgetNode :=
  WidgetNode.mk none false false (BoxStyle.row 0 |>.withFixedSize (pxToSub px) (pxToSub px))
    (.vectorIcon paths col) []

private def channelIcon (ch : Channel) (col : Color) (px : Nat) : WidgetNode :=
  vectorGlyph (channelIconPaths ch) col px

private def channelIconsRow (theme : Theme) (chs : List Channel) (px : Nat := 13) : WidgetNode :=
  WidgetNode.box (BoxStyle.row (pxToSub 5) |>.withAlign .center)
    ((chs.take 4).map fun ch => channelIcon ch (channelTint theme ch) px)

private def vectorIconButton (wid : Nat) (paths : List (List (Int × Int))) (wPx hPx icPx : Nat)
    (fg hovFg : Color) (hovered : Bool) : WidgetNode :=
  WidgetNode.rrect
    (BoxStyle.row 0 |>.withAlign .center |>.withJustify .center
      |>.withFixedSize (pxToSub wPx) (pxToSub hPx))
    (if hovered then withAlpha fg 0x1E else 0x00000000)
    (CornerRadii.uniform (pxToSub 6))
    BorderStyle.none
    [vectorGlyph paths (if hovered then hovFg else fg) icPx]
    (if wid == 0 then none else some wid)

/-- Inset circular avatar UVs by 3 texels so square-corner white backgrounds on circular logos
never bleed into the anti-aliased SDF edge. -/
private def insetAvatarSrc (r : Rect) : Rect :=
  if r.w >= 24 && r.h >= 24 then ⟨r.x + 3, r.y + 3, r.w - 6, r.h - 6⟩ else r

/-- Circular avatar: renders real profile/group photo via `WidgetPayload.image` (GPU slot `0` atlas)
when cached, else a crisp group illustration when `isGroup = true`, or monogram otherwise. -/
private def contactAvatar (theme : Theme) (name : String) (isGroup : Bool) (avatarPath : String)
    (texLookup : TexLookup) (atlasGen : Nat) (ch : Channel) (size : Nat) : WidgetNode :=
  match texLookup avatarPath with
  | some srcRect =>
    WidgetNode.mk none false false
      (BoxStyle.row 0 |>.withFixedSize (pxToSub size) (pxToSub size))
      (.image 0 (insetAvatarSrc srcRect) (pxToSub (size / 2)) atlasGen)
      []
  | none =>
    let tint := channelTint theme ch
    let bg := withAlpha tint (if theme.isDark then 0x26 else 0x18)
    let bd := withAlpha tint (if theme.isDark then 0x58 else 0x42)
    let big := size >= 32
    let content : WidgetNode :=
      if isGroup then
        vectorGlyph groupUsersIconPaths tint (if big then 18 else 13)
      else
        let st : TextStyle :=
          { Theme.bodyText theme with
            sizeSub := pxToSub (if big then 12 else 10)
            lineHeightSub := pxToSub (if big then 16 else 14)
            weight := 600
            color := tint }
        WidgetNode.text (BoxStyle.row 0) (pxToSub 16) [unshapedRun st (initialsOf name)]
    WidgetNode.rrect
      (BoxStyle.row 0 |>.withAlign .center |>.withJustify .center
        |>.withFixedSize (pxToSub size) (pxToSub size))
      bg
      (CornerRadii.uniform (pxToSub (size / 2)))
      (BorderStyle.uniform (pxToSub 1) bd)
      [content]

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

/-- Round contact avatar (`size` px): real circular photo from GPU slot-0 atlas when cached,
else group illustration or monogram, with a small channel badge on its bottom-right edge. -/
private def rosterAvatar (theme : Theme) (name : String) (isGroup : Bool) (avatarPath : String)
    (texLookup : TexLookup) (atlasGen : Nat) (ch : Channel) (size : Nat) (ringCol : Color) : WidgetNode :=
  let pal := theme.palette
  let tint := channelTint theme ch
  let badge : Nat := 14
  match texLookup avatarPath with
  | some srcRect =>
    WidgetNode.box
      (BoxStyle.col 0 |>.withFixedSize (pxToSub size) (pxToSub size))
      [ WidgetNode.mk none false false
          (BoxStyle.row 0 |>.withFixedSize (pxToSub size) (pxToSub size))
          (.image 0 (insetAvatarSrc srcRect) (pxToSub (size / 2)) atlasGen)
          [] ]
  | none =>
    let inner : WidgetNode :=
      if isGroup then
        WidgetNode.box
          (BoxStyle.row 0 |>.withAlign .center |>.withJustify .center
            |>.withPadding (Edges.trbl (pxToSub 6) 0 0 0)
            |>.withFixedSize (pxToSub size) (pxToSub (size - badge + 2)))
          [vectorGlyph groupUsersIconPaths tint 18]
      else
        let st : TextStyle :=
          { Theme.bodyText theme with
            sizeSub := pxToSub 13, lineHeightSub := pxToSub 16, weight := 600, color := pal.textSecondary }
        let textTop : Nat := (size - 16) / 2
        WidgetNode.box
          (BoxStyle.row 0 |>.withJustify .center
            |>.withPadding (Edges.trbl (pxToSub textTop) 0 0 0)
            |>.withFixedSize (pxToSub size) (pxToSub (size - badge + 2)))
          [measuredLabel (pxToSub 16) [unshapedRun st (initialsOf name)]]
    WidgetNode.rrect
      (BoxStyle.col 0 |>.withFixedSize (pxToSub size) (pxToSub size))
      (if isGroup then withAlpha tint (if theme.isDark then 0x24 else 0x16)
       else if theme.isDark then 0x2A2A2EFF else 0xE9E8E4FF)
      (CornerRadii.uniform (pxToSub (size / 2)))
      (if isGroup then BorderStyle.uniform (pxToSub 1) (withAlpha tint (if theme.isDark then 0x48 else 0x36)) else BorderStyle.none)
      [ inner
      , WidgetNode.box
          (BoxStyle.row 0 |>.withJustify .end_ |>.withFixedSize (pxToSub (size + 1)) (pxToSub badge))
          [ WidgetNode.rrect
              (BoxStyle.row 0 |>.withAlign .center |>.withJustify .center
                |>.withFixedSize (pxToSub badge) (pxToSub badge))
              (if theme.isDark then 0x18181BFF else 0xFFFFFFFF)
              (CornerRadii.uniform (pxToSub (badge / 2)))
              (BorderStyle.uniform (pxToSub 1) ringCol)
              [channelIcon ch tint 9] ] ]

/-- Orb-inspired frosted sidebar conversation row: airy height (`54px`), calm translucent selection,
real photo / group illustration / monogram avatar, muted Orb-style unread pill, and sanitized 1-line preview. -/
private def buildRosterRow (st : RelayState) (theme : Theme) (texLookup : TexLookup) (atlasGen : Nat)
    (rosterW : Nat) (c : ContactSummary) : WidgetNode :=
  let pal := theme.palette
  let cidStr := toString c.id
  let isActive := c.id == st.activeContactId
  let isSelected := st.selection.isSelected cidStr
  let isHovered := st.hoveredHitId == some (widRosterBase + c.id)
  let rowBg : Color :=
    if isActive || isSelected then
      (if theme.isDark then 0xFFFFFF15 else 0x00000010)
    else if isHovered then
      (if theme.isDark then 0xFFFFFF0B else 0x00000008)
    else 0x00000000
  let badgeRing : Color :=
    if isActive || isSelected then (if theme.isDark then 0x26282AFF else 0xE6E6E3FF)
    else (if theme.isDark then 0x181A1BFF else 0xF2F2EFFF)
  let unread := c.unreadLocal > 0
  let hasRealAvatar := (texLookup c.avatarPath).isSome
  let avatarSize : Nat := 36
  let avatar := rosterAvatar theme c.displayName c.isGroup c.avatarPath texLookup atlasGen c.lastChannel avatarSize badgeRing

  let innerW : Nat := rosterW - 16 - 16 - avatarSize - 10
  let timeW : Nat := 38
  let nameSt : TextStyle :=
    { Theme.bodyText theme with
      sizeSub := pxToSub 13, lineHeightSub := pxToSub 17
      weight := if unread || isActive then 500 else 400
      color := if unread || isActive then pal.textStrong else pal.textPrimary }
  let starSt : TextStyle := { nameSt with weight := 400, color := pal.warning }
  let timeSt : TextStyle :=
    { Theme.mutedText theme with
      sizeSub := pxToSub 11, lineHeightSub := pxToSub 15, weight := 400
      color := if unread then pal.textSecondary else pal.textFaint }
  let nameChars : Nat := max 8 ((innerW - timeW - (if hasRealAvatar then 20 else 8)) / 7)
  let topLine :=
    WidgetNode.box
      (BoxStyle.row (pxToSub 4) |>.withAlign .center |>.withJustify .spaceBetween
        |>.withFixedSize (pxToSub innerW) (pxToSub 17))
      [ WidgetNode.box (BoxStyle.row (pxToSub 4) |>.withAlign .center)
          ([ measuredLabel (pxToSub 17)
              ((if c.isPinned then [unshapedRun starSt "★ "] else []) ++
                [unshapedRun nameSt (truncateChars c.displayName (if c.isPinned then nameChars - 2 else nameChars))]) ]
            ++ (if hasRealAvatar then [channelIcon c.lastChannel (channelTint theme c.lastChannel) 10] else []))
      , WidgetNode.box (BoxStyle.row 0 |>.withJustify .end_ |>.withFixedSize (pxToSub timeW) (pxToSub 15))
          [measuredLabel (pxToSub 15) [unshapedRun timeSt c.lastTimeLabel]] ]

  let prefixTxt :=
    if c.lastOutgoing then (if c.queuedCount > 0 then "Queued: " else "You: ") else ""
  let pillW : Nat := if unread then (if c.unreadLocal >= 10 then 24 else 18) else 0
  let prevSt : TextStyle :=
    { Theme.mutedText theme with
      sizeSub := pxToSub 12, lineHeightSub := pxToSub 16, weight := 400
      color := if unread then pal.textSecondary else pal.textMuted }
  let prefSt : TextStyle :=
    { prevSt with color := if c.queuedCount > 0 && c.lastOutgoing then pal.warning else pal.textFaint }
  let cleanBody := sanitizePreview c.lastBody
  let prevChars : Nat := max 8 ((innerW - pillW - 8) / 6)
  -- Orb-style calm translucent unread count pill (like Orb's Inbox `19` pill)
  let pillBg : Color := if theme.isDark then 0xFFFFFF1C else 0x00000014
  let pillFg : Color := if theme.isDark then 0xD4D7DCFF else 0x3C3F44FF
  let pill : List WidgetNode :=
    if unread then
      let pSt : TextStyle :=
        { Theme.telemetryNumberText theme with
          sizeSub := pxToSub 10, lineHeightSub := pxToSub 14, weight := 500, color := pillFg }
      [ WidgetNode.rrect
          (BoxStyle.row 0 |>.withAlign .center |>.withJustify .center
            |>.withFixedSize (pxToSub pillW) (pxToSub 16))
          pillBg (CornerRadii.uniform (pxToSub 8)) BorderStyle.none
          [measuredLabel (pxToSub 14) [unshapedRun pSt (if c.unreadLocal > 99 then "99" else toString c.unreadLocal)]] ]
    else []
  let botLine :=
    WidgetNode.box
      (BoxStyle.row (pxToSub 6) |>.withAlign .center |>.withJustify .spaceBetween
        |>.withFixedSize (pxToSub innerW) (pxToSub 16))
      ([ WidgetNode.box ({ BoxStyle.row 0 with clip := true, maxWidth := pxToSub (innerW - pillW - 6) })
          [measuredLabel (pxToSub 16)
            ((if prefixTxt.isEmpty then [] else [unshapedRun prefSt prefixTxt]) ++
              [unshapedRun prevSt (truncateChars cleanBody (prevChars - prefixTxt.length))])] ]
        ++ pill)

  WidgetNode.box
    (BoxStyle.col 0
      |>.withPadding (Edges.trbl (pxToSub 1) (pxToSub 8) (pxToSub 1) (pxToSub 8))
      |>.withFixedSize (pxToSub rosterW) (pxToSub 54))
    [ WidgetNode.rrect
        (BoxStyle.row (pxToSub 10)
          |>.withPadding (symPad (pxToSub 8) (pxToSub 8))
          |>.withAlign .center
          |>.withFixedSize (pxToSub (rosterW - 16)) (pxToSub 52))
        rowBg
        (CornerRadii.uniform (pxToSub 8))
        BorderStyle.none
        [ avatar
        , WidgetNode.box
            (BoxStyle.col (pxToSub 2) |>.withFixedSize (pxToSub innerW) (pxToSub 35))
            [topLine, botLine] ]
        (some (widRosterBase + c.id)) ]

private def filterTabPill (wid : Nat) (label : String) (active hovered : Bool) (theme : Theme) : WidgetNode :=
  let pal := theme.palette
  let bg : Color :=
    if active then (if theme.isDark then 0xFFFFFF1C else 0x00000014)
    else if hovered then (if theme.isDark then 0xFFFFFF0E else 0x0000000A)
    else 0x00000000
  let fg : Color := if active then pal.textStrong else if hovered then pal.textSecondary else pal.textMuted
  let st : TextStyle :=
    { Theme.bodyText theme with
      sizeSub := pxToSub 11, lineHeightSub := pxToSub 15, weight := if active then 600 else 500, color := fg }
  WidgetNode.rrect
    (BoxStyle.row 0 |>.withPadding (symPad (pxToSub 7) (pxToSub 3)) |>.withAlign .center |>.withJustify .center)
    bg
    (CornerRadii.uniform (pxToSub 7))
    BorderStyle.none
    [measuredLabel (pxToSub 15) [unshapedRun st label]]
    (some wid)

private def channelFilterPill (wid : Nat) (ch : Channel) (connected active hovered : Bool) (theme : Theme) : WidgetNode :=
  let pal := theme.palette
  let tint := channelTint theme ch
  let bg : Color :=
    if active then withAlpha tint (if theme.isDark then 0x2A else 0x1A)
    else if hovered then (if theme.isDark then 0xFFFFFF10 else 0x0000000A)
    else 0x00000000
  let bd : BorderStyle :=
    if active then BorderStyle.uniform (pxToSub 1) (withAlpha tint 0x66) else BorderStyle.none
  let icCol : Color := if active || hovered then tint else pal.textMuted
  -- ui-style: semantic dots only when abnormal (degraded/offline), zero green noise when healthy
  let alertDot : List WidgetNode :=
    if connected then []
    else [dotNode 4 (if ch == .sms then pal.warning else pal.danger)]
  WidgetNode.rrect
    (BoxStyle.row (pxToSub 4) |>.withPadding (symPad (pxToSub 10) (pxToSub 4)) |>.withAlign .center |>.withJustify .center)
    bg
    (CornerRadii.uniform (pxToSub 7))
    bd
    ([channelIcon ch icCol 14] ++ alertDot)
    (some wid)

/-- Orb-inspired frosted left pane: minimalist icon-only topbar (sidebar toggle + search on left,
refresh on right), calm Inbox filter strip, quiet 4-channel icon strip, scrollable frosted Messages
list with translucent scrollbar thumb, and minimal Razr footer. -/
private def buildFrostedInboxSidebar (st : RelayState) (theme : Theme) (texLookup : TexLookup)
    (atlasGen : Nat) (sbW logH : Nat) : WidgetNode :=
  let pal := theme.palette

  -- 1. Orb-style minimalist top bar (`38px`): left [panel-left, search], right [refresh]
  let topbar :=
    WidgetNode.box
      (BoxStyle.row (pxToSub 6)
        |>.withPadding (Edges.trbl (pxToSub 6) (pxToSub 12) (pxToSub 2) (pxToSub 12))
        |>.withAlign .center
        |>.withJustify .spaceBetween
        |>.withFixedSize (pxToSub sbW) (pxToSub 38))
      [ WidgetNode.box (BoxStyle.row (pxToSub 4) |>.withAlign .center)
          [ iconButton topbarToggleHitId "sidebar" 26 26 14 pal.textMuted pal.textStrong
              (st.hoveredHitId == some topbarToggleHitId)
          , iconButton widOpenPalette "search" 26 26 14 pal.textMuted pal.textStrong
              (st.hoveredHitId == some widOpenPalette) ]
      , iconButton widSyncNow "refresh" 26 26 13 pal.textMuted pal.textStrong
          (st.hoveredHitId == some widSyncNow) ]

  -- 2. Calm Inbox filter bar (`28px`): All / Unread / ★ + OTP (Arch removed to keep bar clean)
  let favCount := totalFavoritesCount st
  let inboxBar :=
    WidgetNode.box
      (BoxStyle.row (pxToSub 2)
        |>.withPadding (Edges.trbl (pxToSub 5) (pxToSub 10) (pxToSub 2) (pxToSub 10))
        |>.withAlign .center
        |>.withJustify .spaceBetween
        |>.withFixedSize (pxToSub sbW) (pxToSub 28))
      [ WidgetNode.box (BoxStyle.row (pxToSub 2) |>.withAlign .center)
          [ filterTabPill widSidebarFilterAll "All"
              (st.filter == .all) (st.hoveredHitId == some widSidebarFilterAll) theme
          , filterTabPill widSidebarFilterUnread "Unread"
              (st.filter == .unread) (st.hoveredHitId == some widSidebarFilterUnread) theme
          , filterTabPill widSidebarFilterFavs (if favCount > 0 then s!"★ {favCount}" else "★")
              (st.filter == .favorites) (st.hoveredHitId == some widSidebarFilterFavs) theme ]
      , WidgetNode.box (BoxStyle.row (pxToSub 2) |>.withAlign .center)
          [ filterTabPill widSidebarFilterAlerts "OTP"
              (st.filter == .alerts) (st.hoveredHitId == some widSidebarFilterAlerts) theme ] ]

  -- 3. Quiet 4-channel icon strip (`30px`) — re-clicking active channel clears filter
  let chanBar :=
    WidgetNode.box
      (BoxStyle.col 0 |>.withFixedSize (pxToSub sbW) (pxToSub 30))
      [ WidgetNode.box
          (BoxStyle.row (pxToSub 4)
            |>.withPadding (Edges.trbl (pxToSub 2) (pxToSub 10) (pxToSub 5) (pxToSub 10))
            |>.withAlign .center
            |>.withJustify .spaceBetween
            |>.withFixedSize (pxToSub sbW) (pxToSub 29))
          [ channelFilterPill widSidebarChanWa .whatsapp (isChannelConnected st .whatsapp)
              (st.channelFilter == .only .whatsapp) (st.hoveredHitId == some widSidebarChanWa) theme
          , channelFilterPill widSidebarChanSg .signal (isChannelConnected st .signal)
              (st.channelFilter == .only .signal) (st.hoveredHitId == some widSidebarChanSg) theme
          , channelFilterPill widSidebarChanTg .telegram (isChannelConnected st .telegram)
              (st.channelFilter == .only .telegram) (st.hoveredHitId == some widSidebarChanTg) theme
          , channelFilterPill widSidebarChanSms .sms st.mobileSmsConnected
              (st.channelFilter == .only .sms) (st.hoveredHitId == some widSidebarChanSms) theme ]
      , WidgetNode.rrect (BoxStyle.row 0 |>.withFixedSize (pxToSub sbW) (pxToSub 1))
          pal.borderSubtle CornerRadii.zero ]

  -- 4. Multi-select batch strip (only when 2+ conversations are selected)
  let selCount := st.selection.selected.length
  let batchH : Nat := if selCount > 1 then 34 else 0
  let batchStrip : List WidgetNode :=
    if selCount > 1 then
      let bSt : TextStyle :=
        { Theme.telemetryNumberText theme with
          sizeSub := pxToSub 11, lineHeightSub := pxToSub 15, weight := 600, color := pal.accent }
      [ WidgetNode.box
          (BoxStyle.col 0 |>.withFixedSize (pxToSub sbW) (pxToSub 34))
          [ WidgetNode.box
              (BoxStyle.row (pxToSub 4)
                |>.withPadding (symPad (pxToSub 8) (pxToSub 4))
                |>.withAlign .center
                |>.withJustify .spaceBetween
                |>.withFixedSize (pxToSub sbW) (pxToSub 33)
                |>.withBg (withAlpha pal.accent (if theme.isDark then 0x1A else 0x10)))
              [ labelNode 50 15 bSt s!"{selCount} sel"
              , WidgetNode.box
                  (BoxStyle.row (pxToSub 3) |>.withAlign .center)
                  [ pillButton widBatchRead 44 22 pal.elevatedSurface pal.border pal.textStrong "Read" false theme
                  , pillButton widBatchPin 38 22 pal.elevatedSurface pal.border pal.textStrong "Pin" false theme
                  , pillButton widBatchMerge 46 22
                      (if selCount == 2 then withAlpha pal.accent 0x26 else pal.elevatedSurface)
                      (if selCount == 2 then pal.accent else pal.border)
                      (if selCount == 2 then pal.accent else pal.textMuted)
                      "LIER" true theme
                  , pillButton widBatchArchive 44 22 pal.elevatedSurface pal.border pal.danger "Arch" false theme ] ]
          , WidgetNode.rrect (BoxStyle.row 0 |>.withFixedSize (pxToSub sbW) (pxToSub 1))
              pal.borderSubtle CornerRadii.zero ] ]
    else []

  -- 5. Bottom footer (`34px`): Razr Mobile SMS bridge status
  let footerH : Nat := 34
  let footHovered := st.hoveredHitId == some widSidebarFooter
  let footSt : TextStyle :=
    { Theme.mutedText theme with
      sizeSub := pxToSub 11, lineHeightSub := pxToSub 16, weight := 500
      color := if footHovered || st.showBridgeSheet then pal.textStrong else pal.textSecondary }
  let smsDot := if st.mobileSmsConnected then pal.success else pal.warning
  let footLabel :=
    if st.mobileSmsConnected then "Razr · Connected"
    else if st.pendingSmsCount > 0 then s!"Razr · Standby ({st.pendingSmsCount} queued)"
    else "Razr · Standby"
  let footer :=
    WidgetNode.box
      (BoxStyle.col 0 |>.withFixedSize (pxToSub sbW) (pxToSub footerH))
      [ WidgetNode.rrect (BoxStyle.row 0 |>.withFixedSize (pxToSub sbW) (pxToSub 1))
          pal.borderSubtle CornerRadii.zero
      , WidgetNode.rrect
          (BoxStyle.row (pxToSub 8)
            |>.withPadding (symPad (pxToSub 12) 0)
            |>.withAlign .center
            |>.withFixedSize (pxToSub sbW) (pxToSub 33))
          (if footHovered || st.showBridgeSheet then (if theme.isDark then 0xFFFFFF12 else 0x0000000C) else 0x00000000)
          CornerRadii.zero
          BorderStyle.none
          [ dotNode 6 smsDot
          , channelIcon .sms (channelTint theme .sms) 12
          , measuredLabel (pxToSub 16) [unshapedRun footSt footLabel] ]
          (some widSidebarFooter) ]

  -- 6. Scrollable Frosted Messages list (`54px` rows) + thin Orb-style scrollbar thumb
  let rowH : Nat := 54
  let listH : Nat := logH - min logH (38 + 28 + 30 + batchH + footerH)
  let allVis := visibleContacts st
  let totalH : Nat := allVis.length * rowH
  let maxScroll : Nat := if totalH > listH then totalH - listH else 0
  let scrollPx : Nat := min st.rosterScrollPx maxScroll
  let startIdx : Nat := scrollPx / rowH
  let visibleCap : Nat := max 1 (listH / rowH + 1)
  let vis := (allVis.drop startIdx).take visibleCap
  let needsScroll := totalH > listH && listH > 24
  let contentW : Nat := if needsScroll then sbW - 6 else sbW
  let rowsNodes : List WidgetNode :=
    if allVis.isEmpty then
      let emptySt : TextStyle :=
        { Theme.mutedText theme with
          sizeSub := pxToSub 12, lineHeightSub := pxToSub 16, color := pal.textMuted }
      [ WidgetNode.box
          (BoxStyle.col (pxToSub 6) |>.withPadding (symPad (pxToSub 16) (pxToSub 24))
            |>.withFixedSize (pxToSub contentW) (pxToSub 80))
          [labelNode (contentW - 32) 18 emptySt "No conversations in this filter"] ]
    else
      vis.map (buildRosterRow st theme texLookup atlasGen contentW)

  let listArea : WidgetNode :=
    if needsScroll then
      let trackH : Nat := listH - 8
      let thumbH : Nat := max 24 (min trackH ((trackH * listH) / max 1 totalH))
      let thumbTop : Nat :=
        if maxScroll == 0 then 0
        else ((trackH - thumbH) * scrollPx) / maxScroll
      let thumbCol : Color := if theme.isDark then 0xFFFFFF2A else 0x00000024
      WidgetNode.box
        (BoxStyle.row 0 |>.withFixedSize (pxToSub sbW) (pxToSub listH))
        [ WidgetNode.box
            ({ (BoxStyle.col 0 |>.withFixedSize (pxToSub contentW) (pxToSub listH)) with clip := true })
            rowsNodes
        , WidgetNode.box
            (BoxStyle.col 0
              |>.withPadding (Edges.trbl (pxToSub (4 + thumbTop)) (pxToSub 2) 0 (pxToSub 1))
              |>.withFixedSize (pxToSub 6) (pxToSub listH))
            [ WidgetNode.rrect
                (BoxStyle.row 0 |>.withFixedSize (pxToSub 3) (pxToSub thumbH))
                thumbCol
                (CornerRadii.uniform (pxToSub 2))
                BorderStyle.none ] ]
    else
      WidgetNode.box
        ({ (BoxStyle.col 0 |>.withFixedSize (pxToSub sbW) (pxToSub listH)) with clip := true })
        rowsNodes

  WidgetNode.box
    (BoxStyle.col 0 |>.withFixedSize (pxToSub sbW) (pxToSub logH) |>.withBg pal.sidebar)
    ([topbar, inboxBar, chanBar] ++ batchStrip ++ [listArea, footer])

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
- Message actions appear in the free gutter only while the row is hovered. -/
private def buildMessageBubble (st : RelayState) (theme : Theme) (texLookup : TexLookup) (atlasGen : Nat) (chatW : Nat)
    (contactName contactAvatarPath : String) (prev? next? : Option ChatMessage) (m : ChatMessage)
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
    st.hoveredHitId == some (widMsgHeartBase + m.id) ||
    st.hoveredHitId.any (fun id => id >= widMsgLinkBase && linkMessage id == m.id) ||
    st.hoveredHitId == some (widMsgMediaBase + m.id)
  let canCopy := !(messageCaption m).trimAscii.isEmpty
  let canRespond := m.delivery != .pending && m.delivery != .unconfirmed && m.delivery != .failed
  let actW : Nat := if !canRespond then 29 else if canCopy then 75 else 52
  let cardLimit := if m.isOutgoing then (colW - actW - 6) * 78 / 100 else colW - actW - 30 - 16
  let maxTextW := max 1 (cardLimit - 28)
  let mediaInfo? := texLookup m.mediaPath
  let docInfo? := if mediaInfo?.isSome then none else extractDocumentInfo m.body m.mediaPath
  let caption := messageCaption m
  let hideCaption := (mediaInfo?.isSome && caption.isEmpty) || docInfo?.isSome
  let (dispW, dispH) := match mediaInfo? with
    | none => (0, 0)
    | some src =>
      let w := max 1 (if m.mediaW > 0 then m.mediaW else src.w.toNat)
      let h := max 1 (if m.mediaH > 0 then m.mediaH else src.h.toNat)
      let width := max 1 (min maxTextW (min 280 (min w (210 * w / h))))
      (width, max 1 (min 210 (width * h / w)))
  let mediaNode : List WidgetNode :=
    match mediaInfo? with
    | some srcRect =>
      let imgWidget :=
        WidgetNode.rrect
          (BoxStyle.row 0 |>.withFixedSize (pxToSub dispW) (pxToSub dispH))
          0x00000000
          (CornerRadii.uniform (pxToSub 12))
          (BorderStyle.uniform (pxToSub 1) pal.borderSubtle)
          [ WidgetNode.mk none false false
              (BoxStyle.row 0 |>.withFixedSize (pxToSub dispW) (pxToSub dispH))
              (.image 0 srcRect (pxToSub 11) atlasGen)
              [] ]
          (some (widMsgMediaBase + m.id))
      [ WidgetNode.box (BoxStyle.row 0 |>.withPadding (Edges.trbl 0 0 (pxToSub (if hideCaption then 0 else 6)) 0))
          [imgWidget] ]
    | none =>
      match docInfo? with
      | some (fileName, ext) =>
        let ready := !m.mediaPath.isEmpty
        let extW : Nat := max 38 (ext.length * 8 + 14)
        let cardW : Nat := min 360 (max 210 (maxTextW - 12))
        let nameMaxChars : Nat := max 16 ((cardW - extW - 36) / 7)
        let extSt : TextStyle :=
          { Theme.telemetryNumberText theme with
            sizeSub := pxToSub 10, lineHeightSub := pxToSub 14, weight := 600
            color := if ready then pal.accent else pal.textMuted }
        let fnSt : TextStyle :=
          { Theme.bodyText theme with
            sizeSub := pxToSub 13, lineHeightSub := pxToSub 17, weight := 500, color := pal.textStrong }
        let subSt : TextStyle :=
          { Theme.mutedText theme with
            sizeSub := pxToSub 11, lineHeightSub := pxToSub 15, weight := 400
            color := if ready then pal.textMuted else pal.textFaint }
        let subTxt := if ready then "Click to open · Right-click to save" else "Document · syncing…"
        let docHovered := st.hoveredHitId == some (widMsgMediaBase + m.id)
        let docBg : Color :=
          if docHovered then (if theme.isDark then 0xFFFFFF12 else 0x0000000D)
          else (if theme.isDark then 0x00000028 else 0x00000008)
        [ WidgetNode.rrect
            (BoxStyle.row (pxToSub 10)
              |>.withPadding (symPad (pxToSub 10) (pxToSub 8))
              |>.withAlign .center
              |>.withFixedSize (pxToSub cardW) (pxToSub 48))
            docBg
            (CornerRadii.uniform (pxToSub 10))
            (BorderStyle.uniform (pxToSub 1) (if docHovered then pal.border else pal.borderSubtle))
            [ WidgetNode.rrect
                (BoxStyle.row 0 |>.withAlign .center |>.withJustify .center
                  |>.withFixedSize (pxToSub extW) (pxToSub 28))
                (if ready then withAlpha pal.accent (if theme.isDark then 0x22 else 0x14) else pal.elevatedSurface)
                (CornerRadii.uniform (pxToSub 7))
                (BorderStyle.uniform (pxToSub 1) (if ready then withAlpha pal.accent 0x48 else pal.borderSubtle))
                [measuredLabel (pxToSub 14) [unshapedRun extSt ext]]
            , WidgetNode.box (BoxStyle.col (pxToSub 2))
                [ measuredLabel (pxToSub 17) [unshapedRun fnSt (truncateChars fileName nameMaxChars)]
                , measuredLabel (pxToSub 15) [unshapedRun subSt subTxt] ] ]
            (if ready then some (widMsgMediaBase + m.id) else none) ]
      | none => []
  let mediaH : Nat :=
    match mediaInfo? with
    | some _ => dispH + (if hideCaption then 0 else 6)
    | none => if docInfo?.isSome then 48 else 0
  let captionW := if mediaInfo?.isSome then min maxTextW (max 180 dispW) else maxTextW
  let lines := if hideCaption || caption.isEmpty then #[]
    else messageLines caption captionW 60
  let lineH : Nat := 20
  let bodySt : TextStyle :=
    { Theme.bodyText theme with
      sizeSub := pxToSub 13, lineHeightSub := pxToSub lineH, weight := 400, color := pal.textPrimary }
  let linkSt : TextStyle :=
    { bodySt with color := pal.accent }
  let metaSt (col : Color) : TextStyle :=
    { Theme.mutedText theme with
      sizeSub := pxToSub 11, lineHeightSub := pxToSub 16, weight := 400, color := col }
  let textColList : List WidgetNode := lines.toList.zipIdx.map fun ((line, index, start), i) =>
    WidgetNode.text
      { BoxStyle.row 0 with
        minHeight := pxToSub lineH, maxHeight := pxToSub lineH
        maxWidth := pxToSub captionW, clip := true }
      (pxToSub lineH) [{ unshapedRun (if index.isSome then linkSt else bodySt) line with
          editorStart := some start }]
        (some ((index.map (linkHit m.id)).getD (textHit m.id i)))

  -- Compact quote: a 2px channel-tinted bar and one muted line (hide raw Signal UUIDs).
  let hasQuote := !m.replyToText.isEmpty
  let cleanQuoteSender :=
    let s := m.replyToSender.trimAscii.toString
    if s.isEmpty || (s.length >= 28 && (s.splitOn "-").length >= 4) then ""
    else s
  let cleanQuoteText := sanitizePreview m.replyToText
  let quoteLabel := if cleanQuoteSender.isEmpty then cleanQuoteText else s!"{cleanQuoteSender}: {cleanQuoteText}"
  let quoteNode : List WidgetNode :=
    if hasQuote then
      let qSt : TextStyle :=
        { Theme.mutedText theme with
          sizeSub := pxToSub 12, lineHeightSub := pxToSub 16, weight := 400, color := pal.textMuted }
      let quoteBarCol : Color :=
        if !m.isReadLocally && !m.isOutgoing then pal.textFaint
        else withAlpha (channelTint theme m.channel) 0xB0
      [ WidgetNode.box (BoxStyle.row (pxToSub 7) |>.withAlign .center |>.withPadding (Edges.trbl 0 0 (pxToSub 4) 0))
          [ WidgetNode.rrect (BoxStyle.row 0 |>.withFixedSize (pxToSub 2) (pxToSub 14))
              quoteBarCol (CornerRadii.uniform (pxToSub 1))
          , measuredLabel (pxToSub 16)
              [unshapedRun qSt (truncateChars quoteLabel ((maxTextW - 30) / 6))] ] ]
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
              (BoxStyle.row 0 |>.withPadding (symPad (pxToSub 6) (pxToSub 2)) |>.withAlign .center)
              (if rc.mine then withAlpha pal.accent (if theme.isDark then 0x22 else 0x14) else pal.elevatedSurface)
              (CornerRadii.uniform (pxToSub 9))
              (BorderStyle.uniform (pxToSub 1) (if rc.mine then withAlpha pal.accent 0x66 else pal.borderSubtle))
              [measuredLabel (pxToSub 14) [unshapedRun rSt (if rc.count > 1 then s!"{rc.emoji} {rc.count}" else rc.emoji)]]) ]
    else []
  let reactH : Nat := if hasReactions then 22 else 0

  -- Signal-style floating hover action pill (React + Reply + Copy) hugging the bubble
  let actions : WidgetNode :=
    if rowHovered && (canRespond || canCopy) then
      WidgetNode.rrect
        (BoxStyle.row (pxToSub 2) |>.withPadding (symPad (pxToSub 3) (pxToSub 2))
          |>.withAlign .center |>.withJustify .center
          |>.withFixedSize (pxToSub actW) (pxToSub 26))
        pal.elevatedSurface
        (CornerRadii.uniform (pxToSub 8))
        (BorderStyle.uniform (pxToSub 1) pal.borderSubtle)
        ((if canRespond then [vectorIconButton (widMsgHeartBase + m.id) reactSmilePaths 21 21 13 pal.textMuted pal.textStrong
            (st.hoveredHitId == some (widMsgHeartBase + m.id))
        , vectorIconButton (widMsgReplyBase + m.id) replyArrowPaths 21 21 13 pal.textMuted pal.textStrong
            (st.hoveredHitId == some (widMsgReplyBase + m.id))] else []) ++
          if canCopy then [iconButton (copyHit m.id) "copy" 21 21 13 pal.textMuted pal.textStrong
            (st.hoveredHitId == some (copyHit m.id))] else [])
    else
      WidgetNode.box (BoxStyle.row 0 |>.withFixedSize (pxToSub actW) (pxToSub 26)) []

  let statusTag : Option (String × Color) :=
    if m.isOutgoing then
      match m.delivery with
      | .pending => some ("Sending…", pal.textMuted)
      | .unconfirmed => some ("Not confirmed · check before retrying", pal.warning)
      | .sent => none
      | .sentMobile => some ("via Razr", pal.textMuted)
      | .queued => some ("Queued · sends when Razr connects", pal.warning)
      | .failed => some ("Failed", pal.danger)
    else none
  let chTag := m.channel.code

  let (content, contentH) : WidgetNode × Nat :=
    if m.isOutgoing then
      let (cardBg, bd, bw) : Color × Color × Nat :=
        match m.delivery with
        | .queued => (pal.elevatedSurface, withAlpha pal.warning 0xA0, 1)
        | .failed => (pal.elevatedSurface, withAlpha pal.danger 0xB0, 1)
        | _ =>
          ( withAlpha pal.accent (if theme.isDark then 0x22 else 0x16)
          , withAlpha pal.accent (if theme.isDark then 0x4A else 0x38)
          , 1 )
      let isPurePhoto := hideCaption && !hasQuote
      let outRadii : CornerRadii :=
        { topLeft := pxToSub 18, topRight := pxToSub 18, bottomRight := pxToSub 5, bottomLeft := pxToSub 18 }
      let card :=
        if isPurePhoto then
          WidgetNode.box (BoxStyle.col 0) mediaNode
        else
          WidgetNode.rrect
            (BoxStyle.col 0 |>.withPadding (symPad (pxToSub 14) (pxToSub 9)))
            cardBg
            outRadii
            (BorderStyle.uniform (pxToSub bw) bd)
            (quoteNode ++ mediaNode ++ textColList)
      let showMeta := runEnd || statusTag.isSome || m.edited
      let metaTxt :=
        String.intercalate " · " ([m.timeLabel, chTag] ++ (if m.edited then ["edited"] else [])
          ++ (statusTag.map (·.1)).toList |>.filter (!·.isEmpty))
      let metaCol := (statusTag.map (·.2)).getD pal.textFaint
      let metaNode : List WidgetNode :=
        if showMeta then
          [ WidgetNode.box (BoxStyle.row 0 |>.withPadding (Edges.trbl (pxToSub 3) (pxToSub 4) 0 0))
              [measuredLabel (pxToSub 16) [unshapedRun (metaSt metaCol) metaTxt]] ]
        else []
      let h := (if isPurePhoto then 0 else 18) + quoteH + mediaH + lines.size * lineH + reactH + (if showMeta then 19 else 0)
      (WidgetNode.box (BoxStyle.row (pxToSub 6) |>.withAlign .start |>.withJustify .end_
          |>.withFixedSize (pxToSub colW) (pxToSub h))
        [ actions
        , WidgetNode.box (BoxStyle.col 0 |>.withAlign .«end») ([card] ++ reactNode ++ metaNode) ], h)
    else
      let isGroupSender := !m.sender.isEmpty && m.sender != contactName
      -- Deterministic calm per-sender accent in group chats so consecutive speakers stand out cleanly
      let senderTint : Color :=
        let h := m.sender.toList.foldl (fun acc c => acc * 31 + c.toNat) 0
        if theme.isDark then
          match h % 6 with
          | 0 => 0x86AEE4FF
          | 1 => 0x6EC8A0FF
          | 2 => 0xE2B06BFF
          | 3 => 0xC49CE8FF
          | 4 => 0x68C3D4FF
          | _ => 0xE0929BFF
        else
          match h % 6 with
          | 0 => 0x245EC0FF
          | 1 => 0x127A54FF
          | 2 => 0xA4620AFF
          | 3 => 0x6E42B8FF
          | 4 => 0x0C6E85FF
          | _ => 0xB33E4BFF
      let headParts := (if isGroupSender then [truncateChars m.sender 28] else []) ++ [m.timeLabel, chTag]
      let headNode : List WidgetNode :=
        if runStart then
          let nameSt : TextStyle :=
            { Theme.bodyText theme with
              sizeSub := pxToSub 12, lineHeightSub := pxToSub 16, weight := 600
              color := if isGroupSender then senderTint else pal.textSecondary }
          [ WidgetNode.box (BoxStyle.row (pxToSub 6) |>.withAlign .center |>.withPadding (Edges.trbl 0 0 (pxToSub 4) 0))
              ((if isGroupSender then [measuredLabel (pxToSub 16) [unshapedRun nameSt (truncateChars m.sender 28)]] else [])
                ++ [measuredLabel (pxToSub 16)
                     [unshapedRun (metaSt pal.textFaint)
                       (String.intercalate " · " ((headParts.drop (if isGroupSender then 1 else 0)).filter (!·.isEmpty)))]]) ]
        else []
      let unread := !m.isReadLocally
      let inCardBg : Color := if theme.isDark then 0x1D1F22FF else 0xF3F3F0FF
      let inCardBd : Color :=
        if unread then withAlpha pal.accent (if theme.isDark then 0x60 else 0x48)
        else pal.borderSubtle
      let isPurePhoto := hideCaption && !hasQuote && !runStart
      let avColW : Nat := 30
      let inMaxW := cardLimit
      let inRadii : CornerRadii :=
        { topLeft := pxToSub 18, topRight := pxToSub 18, bottomRight := pxToSub 18, bottomLeft := pxToSub 5 }
      let inCard :=
        if isPurePhoto then
          WidgetNode.box (BoxStyle.col 0) mediaNode
        else
          WidgetNode.rrect
            ({ (BoxStyle.col 0 |>.withPadding (symPad (pxToSub 14) (pxToSub 9))) with
                 maxWidth := pxToSub inMaxW })
            inCardBg
            inRadii
            (BorderStyle.uniform (pxToSub 1) inCardBd)
            (headNode ++ quoteNode ++ mediaNode ++ textColList)
      let bubbleH := (if isPurePhoto then 0 else 18) + (if runStart then 20 else 0) + quoteH + mediaH + lines.size * lineH
      let senderAvatarPath : String :=
        if !isGroupSender then contactAvatarPath
        else (st.contacts.find? (fun c => !c.isGroup && c.displayName == m.sender)).map (·.avatarPath) |>.getD ""
      let avatarName : String := if isGroupSender then m.sender else contactName
      let avatarSlot : WidgetNode :=
        if runStart then
          WidgetNode.box
            (BoxStyle.col 0 |>.withPadding (Edges.trbl (pxToSub 2) 0 0 0)
              |>.withFixedSize (pxToSub avColW) (pxToSub (max 30 bubbleH)))
            [contactAvatar theme avatarName false senderAvatarPath texLookup atlasGen m.channel 28]
        else
          WidgetNode.box (BoxStyle.col 0 |>.withFixedSize (pxToSub avColW) (pxToSub bubbleH)) []
      let h := max (if runStart then 32 else 0) bubbleH + reactH
      (WidgetNode.box (BoxStyle.row (pxToSub 8) |>.withAlign .start |>.withFixedSize (pxToSub colW) (pxToSub h))
        [ avatarSlot
        , WidgetNode.box ({ (BoxStyle.col 0) with maxWidth := pxToSub inMaxW })
            ([inCard] ++ reactNode)
        , WidgetNode.box (BoxStyle.col 0 |>.withPadding (Edges.trbl (pxToSub 4) 0 0 0))
            [actions] ], h)

  let gapTop : Nat := if runStart then 12 else 4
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

def threadMessages (st : RelayState) : List ChatMessage :=
  (st.messages ++ st.localSends.map (·.message)).filter (·.contactId == st.activeContactId)

private def buildConversationPane (st : RelayState) (theme : Theme) (texLookup : TexLookup) (atlasGen : Nat) (chatW stageH : Nat)
    (nowMs : Nat := 0) : WidgetNode :=
  let pal := theme.palette
  let activeC := activeContact? st
  let titleTxt := activeC.map (·.displayName) |>.getD "Relay Unified Inbox"
  let isGroup := activeC.map (·.isGroup) |>.getD false
  let avatarPath := activeC.map (·.avatarPath) |>.getD ""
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
              ([ contactAvatar theme titleTxt isGroup avatarPath texLookup atlasGen (activeC.map (·.lastChannel) |>.getD .telegram) 24
               , measuredLabel (pxToSub 18) [unshapedRun titleSt (truncateChars titleTxt 32)] ]
               ++ (if isPinned then [icon "star" pal.warning 11] else [])
               ++ [channelIconsRow theme contactChs 13])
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
    let files := st.draftFiles.filter (·.contactId == st.activeContactId)
    let composerH : Nat := (if files.isEmpty then 0 else 44) + 10 + 42 + 30 + (if hasReply then 30 else 0)
    let timelineH : Nat := stageH - min stageH (35 + smsStripH + composerH)

    let contactName := activeC.map (·.displayName) |>.getD ""
    let contactAvatarPath := activeC.map (·.avatarPath) |>.getD ""
    let threadMsgs := (threadMessages st).toArray
    let builtAll : List (WidgetNode × Nat) := (List.range threadMsgs.size).map fun i =>
      buildMessageBubble st theme texLookup atlasGen chatW contactName contactAvatarPath
        (if i == 0 then none else threadMsgs[i - 1]?) threadMsgs[i + 1]? threadMsgs[i]!
    let budgetH : Nat := timelineH - min timelineH 12
    let fittingRev : List WidgetNode := Id.run do
      let mut skipped : Nat := 0
      let mut used : Nat := 0
      let mut acc : List WidgetNode := []
      for (node, h) in builtAll.reverse do
        if skipped + h <= st.threadScrollPx then
          skipped := skipped + h
        else if used + h <= budgetH || acc.isEmpty then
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

    let fileRow : List WidgetNode :=
      if files.isEmpty then [] else
      let chipW := min 216 ((colW - 12) / files.length)
      let chips := files.zipIdx.map fun (file, i) =>
        let name := (file.path.splitOn "/").getLast?.getD "File"
        let thumb := match texLookup file.preview with
          | some src => WidgetNode.mk none false false
              (BoxStyle.row 0 |>.withFixedSize (pxToSub 32) (pxToSub 32))
              (.image 0 src (pxToSub 6) atlasGen) []
          | none => icon "file" pal.textMuted 17
        let removeId := widRemoveFile + i
        WidgetNode.rrect
          (BoxStyle.row (pxToSub 4) |>.withAlign .center |>.withJustify .spaceBetween
            |>.withPadding (symPad (pxToSub 4) 0)
            |>.withFixedSize (pxToSub chipW) (pxToSub 40))
          pal.elevatedSurface (CornerRadii.uniform (pxToSub 9)) BorderStyle.none
          [thumb, measuredLabel (pxToSub 18) [unshapedRun (metaSt pal.textPrimary)
            (truncateChars name ((chipW - 72) / 8))],
           iconButton removeId "close" 20 20 10 pal.textMuted pal.textStrong (st.hoveredHitId == some removeId)]
      [WidgetNode.box (BoxStyle.row (pxToSub 6) |>.withAlign .center
        |>.withFixedSize (pxToSub colW) (pxToSub 44)) chips]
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
        (BoxStyle.row (pxToSub 6) |>.withAlign .center |>.withPadding (symPad (pxToSub 7) (pxToSub 2)))
        (if chHovered then withAlpha pal.textPrimary 0x12 else 0x00000000)
        (CornerRadii.uniform (pxToSub 6))
        BorderStyle.none
        [ channelIcon st.composerChannel chTint 12
        , measuredLabel (pxToSub 18) [unshapedRun (metaSt (if chHovered then pal.textStrong else pal.textSecondary)) s!"via {st.composerChannel.label}"]
        , WidgetNode.mk none false false (BoxStyle.row 0 |>.withFixedSize (pxToSub 10) (pxToSub 10))
            (.vectorIcon WidgetNode.downChevronPaths pal.textMuted) [] ]
        (some widCycleChannel)
    let hint : List WidgetNode :=
      if st.uploading == st.activeContactId then
        [measuredLabel (pxToSub 18) [unshapedRun (metaSt pal.textSecondary) "Sending attachments…"]]
      else if let some (_, err) := st.fileError.filter (fun e => e.1 == st.activeContactId) then
        [measuredLabel (pxToSub 18) [unshapedRun (metaSt pal.warning) (truncateChars err ((colW - 140) / 7))]]
      else if st.localSends.any (fun x => x.message.contactId == st.activeContactId &&
          (x.message.delivery == .failed || x.message.delivery == .unconfirmed)) then
        if st.composer.text.isEmpty && st.replyDraft.isNone && st.composer.imePreeditText.isEmpty then
          [pillButton widRestoreSend 128 23 pal.elevatedSurface pal.borderSubtle pal.warning "Restore draft" true theme]
        else [measuredLabel (pxToSub 18) [unshapedRun (metaSt pal.warning) "Clear draft to restore"]]
      else if smsOffline then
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
      LeanUI.Widgets.buildComposerWidget { theme with typo := { theme.typo with lineBase := pxToSub 18 } } (pxToSub chatW) (pxToSub composerH) buf
        (controls := some underRow) (focused := composerFocused)
        (hideCaret := st.composerHideCaret)
        (scrollbarOpacity := st.composerScrollbar.opacity true nowMs)

    let composerBar :=
      WidgetNode.box
        (BoxStyle.col 0 |>.withAlign .center |>.withFixedSize (pxToSub chatW) (pxToSub composerH))
        (replyChip ++ fileRow ++ [pillDock])

    WidgetNode.box
      (BoxStyle.col 0 |>.withFixedSize (pxToSub chatW) (pxToSub stageH))
      ([topbar] ++ smsStripNodes ++ [timelineBody, composerBar])

-- =============================================================================
-- 5. Unified 2-Pane Frosted Scene Composer & `AppShellFrameSpec` Compat
-- =============================================================================

def buildStageWidget (st : RelayState) (theme : Theme) (stageW stageH : Nat)
    (texLookup : TexLookup := fun _ => none) (atlasGen : Nat := 0) (nowMs : Nat := 0) : WidgetNode :=
  buildConversationPane st theme texLookup atlasGen stageW stageH nowMs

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

/-- LeanUI shifts shaped clusters by editorStart, in Unicode scalar offsets. -/
structure MessageSelection where
  mid : Nat
  source : String
  anchor : Nat
  tip : Nat
  deriving BEq, Inhabited

def MessageSelection.text (s : MessageSelection) : String :=
  ((s.source.drop (min s.anchor s.tip)).take (max s.anchor s.tip - min s.anchor s.tip)).toString

structure MessageLine where
  id : Nat
  start : Nat
  stop : Nat
  glyphs : List ShapedGlyph
  deriving Inhabited

/-- Keep the actual shaped advances for hit testing, including fallback fonts and ligatures. -/
private partial def collectLines (shaped : WidgetNode) (acc : Array MessageLine) : Array MessageLine := Id.run do
  if let some id := shaped.idOf then
    if id >= widMsgLinkBase then
      if let .text _ (r :: _) _ := shaped.payloadOf then
        if let some start := r.editorStart then
          if let some len := r.scalarLen then
            return acc.push ⟨id, start, start + len, r.glyphs⟩
  let mut out := acc
  for b in shaped.childrenOf do
    out := collectLines b out
  return out

def MessageLine.offset (l : MessageLine) (dx : Int) : Nat := Id.run do
  let mut x : Int := 0
  for g in l.glyphs do
    if dx < x + g.xAdvance / 2 then return g.cluster
    x := x + g.xAdvance
  return l.stop

def MessageLine.advance (l : MessageLine) (pos : Nat) : Int :=
  l.glyphs.foldl (fun x g => if g.cluster < pos then x + g.xAdvance else x) 0

/-- Compose Relay Desktop's 2-pane frosted layout:
- Left pane (`st.shellLayout.effectiveSidebarWidthPx`, default `304px`): frosted Wayland glass
  Messages list with top Inbox & Channel icon filter strips and Razr footer.
- Right pane: 100% opaque `pal.canvas` spacious conversation thread, plus floating
  `ContextMenu` and `Cmd+K` `CommandPalette` overlays. -/
def composeRelayScene {α : Type} (shape : TreeShaper α) (atlas0 : α)
    (devW devH scale120 : Nat) (st : RelayState)
    (texLookup : TexLookup := fun _ => none) (atlasGen : Nat := 0)
    (focus : FocusState := {}) (nowMs : Nat := 0)
    (lineRef : Option (IO.Ref (Array MessageLine)) := none) (selection : Option MessageSelection := none) :
    IO (α × Color × Scene × List (EntityId × Rect) × List EntityId) := do
  let theme := resolveTheme .operational (if st.isDark then .dark else .light) (frosted := true)
  let sc := max 1 scale120
  let logW : Nat := max 1 ((devW * 120) / sc)
  let logH : Nat := max 1 ((devH * 120) / sc)
  let sbLogW : Nat := st.shellLayout.effectiveSidebarWidthPx
  let sbDevW : Nat := st.shellLayout.effectiveSidebarWidthDev sc
  let stageLogW : Nat := max 1 (logW - min logW sbLogW)
  let stageDevW : Nat := devW - min devW sbDevW
  let pal := theme.palette
  let focus : FocusState :=
    if st.kitPalette.isOpen || st.kitContextMenu.isSome then {} else focus

  let mut atlas := atlas0
  -- 1. Opaque main-stage canvas behind right conversation pane (left pane stays frosted transparent)
  let mut scene : Scene :=
    if stageDevW > 0 then
      #[.quad ⟨(sbDevW : Int), 0, (stageDevW : Int), (devH : Int)⟩ (withAlpha pal.canvas 0xFF) 0 0 0]
    else #[]
  let mut hits : List (EntityId × Rect) := []
  let mut focusOrder : List EntityId := []

  -- 2. Frosted left Messages sidebar + `1px` vertical divider
  if st.shellLayout.sidebarVisible && sbLogW > 0 then
    let sbNode := buildFrostedInboxSidebar st theme texLookup atlasGen sbLogW logH
    let (ac1, sbOut) ← renderPlacedWidget shape atlas sc theme focus 0 0 sbLogW logH sbNode
    atlas := ac1
    let divW : Int := max 1 ((sc : Int) / 120)
    let divPrim : Prim := .quad ⟨max 0 ((sbDevW : Int) - divW), 0, divW, (devH : Int)⟩ pal.borderSubtle 0 0 0
    scene := scene ++ #[.clipPush ⟨0, 0, (sbDevW : Int), (devH : Int)⟩] ++ sbOut.prims ++ #[divPrim, .clipPop]
    hits := hits ++ sbOut.hitRegionsSub
    focusOrder := focusOrder ++ sbOut.focusableOrder

  -- 3. Right spacious Conversation Thread pane
  if stageDevW > 0 then
    let chatNode := buildConversationPane st theme texLookup atlasGen stageLogW logH nowMs
    let capture : TreeShaper α := fun ac scale node => do
      let (next, shaped) ← shape ac scale node
      if let some ref := lineRef then ref.set (collectLines shaped #[])
      return (next, shaped)
    let (ac2, stgOut) ← renderPlacedWidget capture atlas sc theme focus (sbLogW : Int) 0 stageLogW logH chatNode
    atlas := ac2
    scene := scene ++ #[.clipPush ⟨(sbDevW : Int), 0, (stageDevW : Int), (devH : Int)⟩] ++
      stgOut.prims ++ #[.clipPop]
    hits := hits ++ stgOut.hitRegionsSub
    focusOrder := focusOrder ++ stgOut.focusableOrder

    if let some sel := selection then
      if let some ref := lineRef then
        let dev := fun x : Int => x * sc / (120 * subPerPx)
        for line in ← ref.get do
          if linkMessage line.id != sel.mid then continue
          let some (_, r) := hits.find? (·.1 == line.id) | continue
          let left := line.advance (min sel.anchor sel.tip)
          let right := min r.w (line.advance (max sel.anchor sel.tip))
          if right > left then
            scene := scene.push (.quad ⟨dev (r.x + left), dev r.y, dev (right - left), dev r.h⟩
              (withAlpha pal.accent 0x58) 0 0 0)

  -- 4. Floating adaptive Dark/Light `ContextMenu` panels
  if let some cm := st.kitContextMenu then
    let panels := buildContextMenuPanels theme cm (logW : Int) (logH : Int)
    for (r, pNode) in panels do
      let (acM, mOut) ← renderPlacedWidget shape atlas sc theme focus
        r.x r.y r.w.toNat r.h.toNat pNode
      atlas := acM
      scene := scene ++ mOut.prims
      hits := hits ++ mOut.hitRegionsSub

  -- 5. Full-window `560px` `CommandPalette` modal overlay (`Cmd+K`)
  if st.kitPalette.isOpen then
    let items := st.kitPalette.filterItems (buildPaletteCatalog st theme)
    let palNode := buildCommandPaletteWidget theme logW logH st.kitPalette items
    let (acP, pOut) ← renderPlacedWidget shape atlas sc theme focus 0 0 logW logH palNode
    atlas := acP
    scene := scene ++ pOut.prims
    hits := pOut.hitRegionsSub
    -- Arrow selection lives in PaletteState. Rows stay clickable without taking IME focus.
    focusOrder := [widSearchInput]

  return (atlas, 0x00000000, scene, hits, focusOrder)

end RelayDesktop.Ui
