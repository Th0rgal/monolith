import RelayDesktop.State

open RelayDesktop

private def groupDraft (text : String) : RelayState :=
  reduce { activeContactId := 1, contacts := [{ id := 1, displayName := "Team", isGroup := true }],
           mentionContact := 1, mentionMembers := [("Alice Smith", "alice_s"), ("Bob", "bob42")] }
    (.setComposerText text)

#guard (groupDraft "@").mentionMatches.length == 2
#guard (groupDraft "a@b").mentionMatches.isEmpty
#guard (groupDraft "Hi @SMI").mentionMatches.length == 1
#guard ((groupDraft "Hi @SMI").pickMention 0).composer.text == "Hi @alice_s "
#guard ({ groupDraft "@" with composerChannel := .sms } : RelayState).mentionMatches.isEmpty
#guard ({ groupDraft "@" with mentionContact := 2 } : RelayState).mentionMatches.isEmpty
#guard (({ groupDraft "👋 @alxx, hi" with composer := { (groupDraft "👋 @alxx, hi").composer with
  cursorOffset := 5 } } : RelayState).pickMention 0).composer.text == "👋 @alice_s, hi"

private def signalDraft : RelayState :=
  { groupDraft "Salut @" with composerChannel := .signal, mentionChannel := .signal, mentionIds := [("alice_s", "id-A"), ("bob42", "id-B")] }

#guard signalDraft.mentionMatches.length == 2
#guard ({ signalDraft with mentionChannel := .telegram } : RelayState).mentionMatches.isEmpty
#guard ({ signalDraft with contacts := [{ id := 1, displayName := "DM" }] } : RelayState).mentionMatches.isEmpty
private def tagged := signalDraft.pickMention 1
#guard tagged.composer.text == "Salut @bob42 "
#guard tagged.tags == [⟨6, "bob42", "id-B", .signal⟩]
#guard (reduce tagged (.setComposerText "👋 Salut @bob42 ")).tags == [⟨8, "bob42", "id-B", .signal⟩]
#guard (reduce tagged (.setComposerText "Salut @rob42 ")).tags.isEmpty
#guard ((reduce tagged (.appendComposerText "@ali")).pickMention 0).tags.length == 2
#guard (reduce tagged (.setComposerText "Salut @bob423 ")).tags.isEmpty
#guard (reduce tagged (.setComposerText "Salut name@bob42 ")).tags.isEmpty
#guard (reduce tagged (.setComposerText "Salut @bob42!")).tags == tagged.tags
#guard ((reduce (reduce tagged (.selectContact 2)) (.selectContact 1))).tags == tagged.tags
