import XCTest

/// The members of a shared vault, the page of the account's people and the keyboard of the login editor's hidden field,
/// on the new engine's screens (a Debug build started with the new screens' argument). Each test starts the app anew,
/// reaches the open vault list by its own way, makes what it works on under names of its own for each run, and ends on
/// the vault list. The shared vault the first test makes stays on the server.
final class N8MembersAndEditorTests: UITestCase {
    /// A shared vault made here lists one member, this account, with no press to change that member's role, and offers
    /// the press that opens the account's contacts. Another account may already be a contact of this one (a class that
    /// runs before this one has a second account share a vault with it), so the test counts: in a vault whose only
    /// member is this account the contacts offer every contact once, as many as the page of the account's people,
    /// opened from the page of shared vaults, lists. Once the vault is made, no keyboard stays up over the page.
    func test01_ANewSharedVaultListsItsMakerAndOffersTheAccountsPeople() {
        let stamp = newRunStamp()
        let vault = "Members Vault " + stamp
        var vaultRoot = ""
        var offered: Set<String>?
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("shared-vault-created") {
            openNewSharing()
            createNewSharedVault(named: vault)
            // A done create empties the name field, and the keyboard it raised goes away by itself.
            let keyboard = app.keyboards.firstMatch
            let gone = waitUntil(5) { !keyboard.exists }
            let top = keyboardTop().map { "\($0)" } ?? "not measured"
            XCTAssertTrue(gone, "a keyboard still stood 5 s after the new shared vault \(vault) was made, its top at \(top); \(newFeatureOnShow())")
        }
        step("members-open") {
            guard let root = openNewMembersPage(ofVaultNamed: vault) else { return }
            vaultRoot = root
        }
        if vaultRoot.isEmpty { return }
        step("one-member-this-account") {
            let first = newElement(beginningWith: newMembersLinePrefix)
            if !expectNewMembersRow(first, "the first member entry of the new shared vault") { return }
            XCTAssertFalse(first.label.isEmpty, "the first member entry of the new shared vault is empty; \(newMembersOnShow(first))")
            let entries = idsOnShow(beginningWith: newMembersLinePrefix, endingWith: "")
            XCTAssertEqual(entries.count, 1, "the new shared vault lists more than one member: \(entries.sorted()); \(newMembersOnShow(first))")
            // This account's entry has no menu, so it is no button and offers no change of role, where another member's
            // entry opens its presses while the list can be managed; the press that opens the contacts below says that it
            // can.
            let add = element(newMembersAddPress)
            if !expectNewMembersRow(add, "the press that opens the contacts to add a member") { return }
            XCTAssertNotEqual(first.elementType, .button, "the only member of the new shared vault opens a menu of presses, so it is not this account; \(newMembersOnShow(first))")
            let role = newElement(beginningWith: newMembersRolePrefix)
            XCTAssertFalse(role.exists, "the only member of the new shared vault is offered a change of role, so it is not this account; \(newMembersOnShow(role))")
            // The entry says the person and their role ("You, owner"); a deleted member's line would stand between them.
            XCTAssertEqual(first.label.components(separatedBy: ", ").count, 2, "the only member of the new shared vault is marked deleted, or says more than who they are and their role: \(first.label); \(newMembersOnShow(first))")
        }
        step("contacts-offered") {
            if !openNewMembersContacts() { return }
            // The contacts come from the account's state; where there are some, wait for the first before counting.
            _ = waitUntil(10) { !self.idsOnShow(beginningWith: self.newMembersAddPress + ".", endingWith: "").isEmpty }
            offered = idsOnShow(beginningWith: newMembersAddPress + ".", endingWith: "")
        }
        step("members-closed") {
            closeNewMembersPage()
        }
        step("people-open") {
            openNewPeoplePage()
        }
        step("people-list-as-many-as-offered") {
            let close = element(newPeopleClose)
            if !expectNewMembersRow(close, "the way out of the page of people") { return }
            let title = element(newPeopleTitle)
            if !title.exists {
                XCTFail("the way out of the page of people stands with no title of that page; \(newMembersOnShow(title))")
                return
            }
            guard let offered else {
                XCTFail("the contacts of the new shared vault were never read, so the page of people has nothing to be held against; \(newMembersOnShow(title))")
                return
            }
            var people = Set<String>()
            let same = waitUntil(15) {
                people = self.idsOnShow(beginningWith: self.newPeoplePersonPrefix, endingWith: "").filter { $0.contains(".line.") }
                return people.count == offered.count
            }
            XCTAssertTrue(same, "the page of people lists \(people.count) people (\(people.sorted())), and the contacts of a shared vault whose only member is this account offered \(offered.count) (\(offered.sorted())); \(newMembersOnShow(title))")
        }
        step("people-closed") {
            closeNewPeoplePage()
        }
        step("back-to-list") {
            leaveNewSharing()
            expectNewScreen(.vaultList, timeout: 30)
        }
    }

    /// A password typed into a new login's hidden field a key at a time keeps the keyboard on that field after every
    /// key, and the field holds every key typed; the form is left without a save, and no login of that name is listed.
    func test02_APasswordTypedKeyByKeyKeepsTheKeyboardOnItsField() {
        let stamp = newRunStamp()
        let name = "Keys Editor " + stamp
        let typedWord = "Kb7-" + stamp
        var root = ""
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("new-login-form") {
            guard let opened = openNewLoginForm() else { return }
            root = opened
            enter(name, into: element(root + ".name"), what: "the new login's name field")
        }
        if root.isEmpty { return }
        let field = element(root + ".password")
        var kept = 0
        step("typed-key-by-key") {
            if !focusNewHiddenField(field, "the new login's password field") { return }
            kept = typeNewKeyByKey(typedWord, into: field, "the new login's password field")
            XCTAssertEqual(kept, typedWord.count, "the new login's password field let go of the keyboard after \(kept) of \(typedWord.count) keys; \(newItemLifeOnShow(field))")
        }
        step("holds-every-key") {
            if kept != typedWord.count { return }
            XCTAssertTrue(app.keyboards.firstMatch.exists, "no keyboard stands after the last key typed into the new login's password field; \(newItemLifeOnShow(field))")
            XCTAssertTrue(hasKeyboardFocus(field), "the new login's password field does not hold the keyboard after its last key; \(newItemLifeOnShow(field))")
            guard let shown = revealNewHiddenField(root + ".password", "the new login's password field") else { return }
            XCTAssertEqual(shown, typedWord, "the new login's password field, shown, does not hold every key typed; \(newItemLifeOnShow(field))")
        }
        step("left-unsaved") {
            leaveNewEditor()
            if !waitUntil(30, { self.currentNewScreen() == .vaultList }) {
                dumpTree(app, as: "no-list-after-leaving-the-form")
                XCTFail("the vault list did not come within 30 s of leaving the new login's form; \(newItemLifeOnShow())")
                return
            }
            XCTAssertTrue(newVaultListShows(name, listed: false), "the login left unsaved stands in the vault list; \(newItemLifeOnShow(newVaultEntry(named: name)))")
        }
    }

    /// The distinct ids on show that begin with [prefix] and, where [suffix] is not empty, end with it.
    private func idsOnShow(beginningWith prefix: String, endingWith suffix: String) -> Set<String> {
        let found = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", prefix))
        return Set(found.allElementsBoundByIndex.map(\.identifier).filter { suffix.isEmpty || $0.hasSuffix(suffix) })
    }
}
