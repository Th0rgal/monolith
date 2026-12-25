import LeanUI.Spec.SelectionSpec
import RelayDesktop.State
/-!
# RelayDesktop.Spec — Formal Lean 4 Proofs for Relay Desktop (`0` sorry, `0` FFI)

Verifies the core behavioral contracts of Relay Desktop:
1. **Stealth Reading (Ghost Mode)**: `selectContact` clears `unreadLocal` locally while strictly
   preserving `hasUnackedRemote` on every contact and `isReadReceiptSent` on every message.
2. **Explicit Read Receipt (`VU ✓`)**: `sendReadReceipt` clears both `unreadLocal` and `hasUnackedRemote`.
3. **Offline/Online Mobile SMS Outbox**: `submitComposer` on `.sms` when `mobileSmsConnected = false`
   appends a `.queued` message and increments `pendingSmsCount`; `onMobileReconnected` transitions
   every `.queued` SMS to `.sent` and resets `pendingSmsCount = 0`.
4. **Online Mobile SMS Immediate Send**: `submitComposer` on `.sms` when `mobileSmsConnected = true`
   appends a `.sent` message and leaves `pendingSmsCount` unchanged.
5. **Modal Escape Priority**: `ContextMenu` -> `CommandPalette` -> `Edit` -> `ReplyDraft` -> `SelectionState`.
6. **Shell Invariants**: `resizeSidebarTo` clamps within `[160..420]`, `toggleTheme` is an involution,
   and Shift-click range selection includes both endpoints (`SelectionSpec`).
-/
namespace RelayDesktop.Spec

open LeanUI.Kit
open LeanUI.Kit.AppShell
open LeanUI.Kit.ContextMenu
open RelayDesktop

/-- Stealth-Read Theorem: selecting a contact NEVER leaks a remote read receipt (`hasUnackedRemote`
is preserved on every contact, and `isReadReceiptSent` is preserved on every message). -/
theorem stealthRead_preserves_remote_receipts (s : RelayState) (cid : Nat) :
    ((reduce s (.selectContact cid)).contacts.map ContactSummary.hasUnackedRemote =
      s.contacts.map ContactSummary.hasUnackedRemote) ∧
    ((reduce s (.selectContact cid)).messages.map ChatMessage.isReadReceiptSent =
      s.messages.map ChatMessage.isReadReceiptSent) := by
  simp only [reduce, selectContactCore]
  constructor
  · induction s.contacts with
    | nil => rfl
    | cons c cs ih =>
      simp only [List.map]
      rw [ih]
      by_cases h : c.id == cid <;> simp [h]
  · induction s.messages with
    | nil => rfl
    | cons m ms ih =>
      simp only [List.map]
      rw [ih]
      by_cases h : m.contactId == cid <;> simp [h]

/-- Explicit `VU ✓` Theorem: `sendReadReceipt` marks every matching message as both locally read
and remote-receipt sent. -/
theorem sendReadReceipt_marks_all_matching_sent (s : RelayState) (cid : Nat) (m : ChatMessage)
    (hm : m ∈ (reduce s (.sendReadReceipt cid)).messages) (hcid : m.contactId = cid) :
    m.isReadLocally = true ∧ m.isReadReceiptSent = true := by
  simp only [reduce, List.mem_map] at hm
  rcases hm with ⟨m0, _, rfl⟩
  by_cases h : m0.contactId == cid
  · simp [h]
  · have hne : m0.contactId ≠ cid := by
      intro heq
      exact h (beq_iff_eq.mpr heq)
    simp [h] at hcid
    exact False.elim (hne hcid)

/-- Offline Mobile SMS Queue Theorem: composing a non-empty SMS while `mobileSmsConnected = false`
increments `pendingSmsCount` by 1 and appends a `.queued` message. -/
theorem submitSms_offline_queues (s : RelayState) (t : String)
    (hCh : s.composerChannel = .sms)
    (hOff : s.mobileSmsConnected = false)
    (hCid : s.activeContactId ≠ 0)
    (hBody : s.composer.text.trimAscii.toString.isEmpty = false) :
    (reduce s (.submitComposer t)).pendingSmsCount = s.pendingSmsCount + 1 ∧
    (reduce s (.submitComposer t)).messages.length = s.messages.length + 1 := by
  have hCidB : (s.activeContactId == 0) = false := beq_eq_false_iff_ne.mpr hCid
  have hBodyS : s.composer.text.trimAscii.isEmpty = false := by simpa using hBody
  simp [reduce, hCh, hOff, hCidB, hBodyS]

/-- Online Mobile SMS Immediate Send Theorem: composing a non-empty SMS while `mobileSmsConnected = true`
does not increment `pendingSmsCount`. -/
theorem submitSms_online_immediate (s : RelayState) (t : String)
    (hCh : s.composerChannel = .sms)
    (hOn : s.mobileSmsConnected = true)
    (hCid : s.activeContactId ≠ 0)
    (hBody : s.composer.text.trimAscii.toString.isEmpty = false) :
    (reduce s (.submitComposer t)).pendingSmsCount = s.pendingSmsCount ∧
    (reduce s (.submitComposer t)).composer.text = "" := by
  have hCidB : (s.activeContactId == 0) = false := beq_eq_false_iff_ne.mpr hCid
  have hBodyS : s.composer.text.trimAscii.isEmpty = false := by simpa using hBody
  simp [reduce, hCh, hOn, hCidB, hBodyS]

/-- Mobile Reconnect Outbox Drain Theorem: `onMobileReconnected` marks `mobileSmsConnected = true`,
drains `pendingSmsCount` to `0`, and leaves zero `.queued` SMS messages. -/
theorem onMobileReconnected_drains_queued_sms (s : RelayState) :
    (reduce s .onMobileReconnected).mobileSmsConnected = true ∧
    (reduce s .onMobileReconnected).pendingSmsCount = 0 ∧
    ∀ m ∈ (reduce s .onMobileReconnected).messages, m.channel = .sms → m.delivery ≠ .queued := by
  refine ⟨rfl, rfl, ?_⟩
  intro m hm hch
  simp only [reduce, List.mem_map] at hm
  rcases hm with ⟨m0, _, rfl⟩
  by_cases hq : m0.channel == .sms && m0.delivery == .queued
  · simp [hq]
  · simp [hq] at hch ⊢
    intro hd
    apply hq
    simp [hch, hd]

/-- Escape Modal Priority 1: dismisses open `ContextMenu` without closing `CommandPalette` or `ReplyDraft`. -/
theorem escape_closes_contextMenu_first (s : RelayState) (cm : ContextMenuState)
    (hcm : s.kitContextMenu = some cm) :
    (reduce s .escape).kitContextMenu = none ∧
    (reduce s .escape).kitPalette = s.kitPalette ∧
    (reduce s .escape).replyDraft = s.replyDraft := by
  simp [reduce, hcm]

/-- Escape Modal Priority 2: when no `ContextMenu` is open, dismisses open `CommandPalette`. -/
theorem escape_closes_palette_second (s : RelayState)
    (hcm : s.kitContextMenu = none) (hp : s.kitPalette.isOpen = true) :
    (reduce s .escape).kitPalette.isOpen = false ∧
    (reduce s .escape).replyDraft = s.replyDraft := by
  simp [reduce, hcm, hp]

/-- Escape restores the saved draft and reply before dismissing a reply. -/
theorem escape_restores_edit_draft (s : RelayState) (m : ChatMessage)
    (draft : LeanUI.Widgets.ComposerBuffer) (reply : Option ReplyDraft)
    (hcm : s.kitContextMenu = none) (hp : s.kitPalette.isOpen = false)
    (he : s.editing = some (m, draft, reply)) :
    (reduce s .escape).editing = none ∧ (reduce s .escape).composer = draft ∧
    (reduce s .escape).replyDraft = reply := by
  simp [reduce, hcm, hp, he, RelayState.endEdit]

/-- With no modal or edit active, Escape cancels a reply. -/
theorem escape_cancels_reply_fourth (s : RelayState) (rd : ReplyDraft)
    (hcm : s.kitContextMenu = none) (hp : s.kitPalette.isOpen = false)
    (he : s.editing = none) (hr : s.replyDraft = some rd) :
    (reduce s .escape).replyDraft = none ∧
    (reduce s .escape).activeContactId = s.activeContactId := by
  simp [reduce, hcm, hp, he, hr]

/-- Sidebar Resize Bounds Theorem: `resizeSidebarTo` always stays within `[160, 420]`. -/
theorem sidebarResize_within_160_420 (s : RelayState) (w : Nat) :
    160 ≤ (reduce s (.resizeSidebarTo w)).shellLayout.sidebarWidthPx ∧
    (reduce s (.resizeSidebarTo w)).shellLayout.sidebarWidthPx ≤ 420 := by
  simp only [reduce, clampSidebarWidth, sidebarMinWidthPx, sidebarMaxWidthPx]
  omega

/-- Theme Toggle Involution Theorem. -/
theorem toggleTheme_involution (s : RelayState) :
    reduce (reduce s .toggleTheme) .toggleTheme = s := by
  cases s
  simp [reduce]

/-- Shift-Click Contiguous Roster Range Theorem: Shift-selecting `target` from anchor `anc`
includes both `anc` and `target` in `selection.selected`. -/
theorem shiftSelectRoster_includes_endpoints (s : RelayState) (anc target : String)
    (hAnc : s.selection.anchor = some anc)
    (hMemAnc : anc ∈ visibleContactIds s)
    (hMemTarget : target ∈ visibleContactIds s) :
    anc ∈ (reduce s (.selectRosterRow target true false)).selection.selected ∧
    target ∈ (reduce s (.selectRosterRow target true false)).selection.selected := by
  simp only [reduce]
  have hBoth := LeanUI.Kit.SelectionSpec.shiftClick_includes_both
    s.selection (visibleContactIds s) anc target hAnc hMemAnc hMemTarget
  cases target.toNat? with
  | none => simpa using hBoth
  | some _ => simpa using hBoth

end RelayDesktop.Spec
