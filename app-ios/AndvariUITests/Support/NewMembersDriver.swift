import XCTest

/// The new screens' members page of a shared vault, the page of the account's people, and a hidden field of an item's
/// editor typed into a key at a time. Every row is found by the id the shared code gives it: the members page's rows
/// under "vault.sharing.members.", the people page's under "vault.people.", the editor's under its own number.
extension UITestCase {
    var newMembersTitleId: String { "vault.sharing.members.title" }
    /// A member's entry's id is this and the model's number of the member (a later row of the same person adds a full
    /// stop and its place); its label is the person, then a deleted member's line, then their role. An entry with
    /// presses of its own (its menu) is a button that opens them; this account's own entry has none.
    var newMembersLinePrefix: String { "vault.sharing.members.list." }
    /// The press that opens the contacts; each contact offered then is a press of this id, a dot and a number.
    var newMembersAddPress: String { "vault.sharing.members.add" }
    /// A member's press to change their role, followed by the model's number of the member.
    var newMembersRolePrefix: String { "vault.sharing.members.role." }
    var newMembersCloseId: String { "vault.sharing.members.close" }
    /// The press of the page of shared vaults that opens the page of the account's people.
    var newPeopleOpenPress: String { "vault.sharing.people" }
    var newPeopleTitle: String { "vault.people.title" }
    var newPeopleClose: String { "vault.people.close" }
    /// A person's rows on the page of people: this, the person's id made safe, then the row's part.
    var newPeoplePersonPrefix: String { "vault.people.person." }

    /// What is on show, for a failure on the members page or the page of people: what a vault's features say, then
    /// which of these pages stands and the rows of theirs that stand, each with what it reads.
    func newMembersOnShow(_ waited: XCUIElement? = nil) -> String {
        var parts = [newFeatureOnShow(waited)]
        let title = element(newMembersTitleId)
        if title.exists { parts.append("the members page stands, titled: " + title.label) }
        let lines = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", newMembersLinePrefix))
        for (n, line) in lines.allElementsBoundByIndex.prefix(3).enumerated() {
            parts.append("member entry \(n) (\(line.identifier)) reads: " + line.label)
        }
        let role = newElement(beginningWith: newMembersRolePrefix)
        if role.exists { parts.append("a press to change a member's role stands: " + role.identifier) }
        if element(newMembersAddPress).exists { parts.append("the press that opens the contacts stands") }
        let someone = newElement(beginningWith: newMembersAddPress + ".")
        if someone.exists { parts.append("a contact to add stands: " + someone.label) }
        if element(newPeopleTitle).exists { parts.append("the page of people stands") }
        let person = newElement(beginningWith: newPeoplePersonPrefix)
        if person.exists { parts.append("a person's row stands: " + person.identifier + " reading " + person.label) }
        if element(newPeopleOpenPress).exists { parts.append("the press that opens the page of people stands") }
        return parts.joined(separator: "; ")
    }

    /// [row] stands within [timeout] seconds; else the test fails, saying what the members page or the page of people
    /// showed, and false comes back.
    @discardableResult
    func expectNewMembersRow(_ row: XCUIElement, _ what: String, timeout: TimeInterval = 30, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        if waitUntil(timeout, { row.exists }) { return true }
        dumpTree(app, as: "missing-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
        XCTFail("\(what) did not stand within \(Int(timeout)) s; \(newMembersOnShow(row))", file: file, line: line)
        return false
    }

    /// On the page of shared vaults: the row of the vault named [name], its Members press, and the members page, told by
    /// its title. The root of the vault row's ids comes back, or nil where the test failed.
    func openNewMembersPage(ofVaultNamed name: String, file: StaticString = #filePath, line: UInt = #line) -> String? {
        // The vault's one entry: its name, then its role line.
        let row = app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND identifier CONTAINS %@ AND label BEGINSWITH %@",
            "vault.sharing.vault.", ".name.", name + ", "
        )).firstMatch
        if !expectNewMembersRow(row, "the row of the shared vault \(name)", file: file, line: line) { return nil }
        let root = row.identifier.components(separatedBy: ".name.").first ?? ""
        let press = element(root + ".members")
        if !expectNewMembersRow(press, "the Members press of the shared vault \(name)", file: file, line: line) { return nil }
        pressNew(press, "the Members press of the shared vault \(name)", file: file, line: line)
        if !expectNewMembersRow(element(newMembersTitleId), "the title of the members page", file: file, line: line) { return nil }
        return root
    }

    /// On the members page: the press that opens the contacts, and the contacts open in its place, the members page still
    /// standing. False where the test failed.
    @discardableResult
    func openNewMembersContacts(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let add = element(newMembersAddPress)
        if !expectNewMembersRow(add, "the press that opens the contacts to add a member", file: file, line: line) { return false }
        pressNew(add, "the press that opens the contacts to add a member", file: file, line: line)
        if !waitUntil(30, { !add.exists }) {
            dumpTree(app, as: "contacts-not-open")
            XCTFail("the press that opens the contacts still stood 30 s after it was pressed; \(newMembersOnShow(add))", file: file, line: line)
            return false
        }
        let title = element(newMembersTitleId)
        if !title.exists {
            dumpTree(app, as: "members-left-at-contacts")
            XCTFail("the members page went when the contacts were opened; \(newMembersOnShow(title))", file: file, line: line)
            return false
        }
        return true
    }

    /// On the members page: its way out, and the page gone.
    func closeNewMembersPage(file: StaticString = #filePath, line: UInt = #line) {
        let close = element(newMembersCloseId)
        if !expectNewMembersRow(close, "the way out of the members page", file: file, line: line) { return }
        pressNew(close, "the way out of the members page", file: file, line: line)
        let title = element(newMembersTitleId)
        if !waitUntil(30, { !title.exists }) {
            dumpTree(app, as: "members-not-closed")
            XCTFail("the members page still stood 30 s after its way out was pressed; \(newMembersOnShow(title))", file: file, line: line)
        }
    }

    /// From the page of shared vaults: the press that opens the page of people, and that page, told by its title.
    /// Contacts opened under a members page may still be open once that page is closed; the page of people then stands
    /// in the Sharing page's place, with no press to open it, and is closed first so that it is opened by its press.
    func openNewPeoplePage(file: StaticString = #filePath, line: UInt = #line) {
        let open = element(newPeopleOpenPress)
        let title = element(newPeopleTitle)
        if !waitUntil(30, { open.exists || title.exists }) {
            dumpTree(app, as: "no-people-press")
            XCTFail("neither the press that opens the page of people nor that page stood within 30 s; \(newMembersOnShow(open))", file: file, line: line)
            return
        }
        if title.exists && !open.exists {
            print("members: the page of people stood with no press to open it after the members page was closed; it is closed and opened by its press")
            if !closeNewPeoplePage(file: file, line: line) { return }
            if !expectNewMembersRow(open, "the press that opens the page of people", file: file, line: line) { return }
        }
        pressNew(open, "the press that opens the page of people", file: file, line: line)
        expectNewMembersRow(title, "the title of the page of people", file: file, line: line)
    }

    /// On the page of people: its way out, and the page of shared vaults back in its place. False where the test failed.
    @discardableResult
    func closeNewPeoplePage(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let close = element(newPeopleClose)
        if !expectNewMembersRow(close, "the way out of the page of people", file: file, line: line) { return false }
        pressNew(close, "the way out of the page of people", file: file, line: line)
        let title = element(newPeopleTitle)
        if !waitUntil(30, { !title.exists && self.newSharingTitle.exists }) {
            dumpTree(app, as: "people-not-closed")
            XCTFail("the page of shared vaults did not come back within 30 s of the way out of the page of people; \(newMembersOnShow(title))", file: file, line: line)
            return false
        }
        return true
    }

    /// From the open vault list: the Add press, its choice of a login, and the new login's form with its name field,
    /// its password field and that field's show press. The root of the form's ids comes back, or nil where the test
    /// failed. Nothing is typed.
    func openNewLoginForm(file: StaticString = #filePath, line: UInt = #line) -> String? {
        if !expectNewVaultListFor("the Add press", file: file, line: line) { return nil }
        pressNew(element("vault.add"), "the vault list's Add press", file: file, line: line)
        pressNew(element("vault.add.login"), "the Add's choice of a login", file: file, line: line)
        expectNewScreen(.itemEditor, file: file, line: line)
        let nameField = app.textFields.matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@", "vault.item.new.", ".name"
        )).firstMatch
        if !waitUntil(20, { nameField.exists }) {
            dumpTree(app, as: "no-new-login-name")
            XCTFail("the new login's name field did not stand within 20 s; \(newItemLifeOnShow(nameField))", file: file, line: line)
            return nil
        }
        let root = String(nameField.identifier.dropLast(".name".count))
        let hidden = element(root + ".password")
        let eye = element(root + ".password.eye")
        if !waitUntil(20, { hidden.exists && eye.exists }) {
            dumpTree(app, as: "no-new-login-password")
            XCTFail("the new login's password field and its show press did not both stand within 20 s; \(newItemLifeOnShow(hidden))", file: file, line: line)
            return nil
        }
        return root
    }

    /// How many marks a hidden field shows, one per key it holds; none where it shows only its empty look.
    func newHiddenMarks(_ field: XCUIElement) -> Int {
        guard field.exists, let value = field.value as? String, value != field.placeholderValue else { return 0 }
        return value.count
    }

    /// The keyboard given to [field], tapped up to three times, each time waited for. False where it never took it.
    func focusNewHiddenField(_ field: XCUIElement, _ what: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        if !waitUntil(20, { field.exists }) {
            dumpTree(app, as: "no-hidden-field")
            XCTFail("\(what) did not stand within 20 s; \(newItemLifeOnShow(field))", file: file, line: line)
            return false
        }
        if !reachNewRow(field) {
            print("keyByKey: \(what) could not be brought where it can be tapped; it is tapped as it stands")
        }
        for _ in 0..<3 where !hasKeyboardFocus(field) {
            field.tap()
            _ = waitUntil(5) { self.hasKeyboardFocus(field) }
        }
        if !hasKeyboardFocus(field) {
            dumpTree(app, as: "hidden-field-no-keyboard")
            XCTFail("\(what) did not take the keyboard after three taps; \(newItemLifeOnShow(field))", file: file, line: line)
            return false
        }
        return true
    }

    /// [text] typed into [field] one key at a time, each key only while the field holds the keyboard; after each key the
    /// field's marks are waited for to count every key so far, so that the next key comes after the field took this one.
    /// How many keys were typed comes back: fewer than [text] has where the field let go of the keyboard.
    func typeNewKeyByKey(_ text: String, into field: XCUIElement, _ what: String) -> Int {
        var typed = 0
        for character in text {
            guard hasKeyboardFocus(field) else { break }
            field.typeText(String(character))
            typed += 1
            let wanted = typed
            if !waitUntil(3, { self.newHiddenMarks(field) == wanted }) {
                print("keyByKey: \(what) showed \(newHiddenMarks(field)) marks after \(wanted) keys")
            }
        }
        if typed < text.count {
            dumpTree(app, as: "hidden-field-let-go")
        }
        return typed
    }

    /// The hidden field of the id [id] shown by its own show press: the text it then holds comes back, or nil where it
    /// showed only marks or nothing within 15 s.
    func revealNewHiddenField(_ id: String, _ what: String, file: StaticString = #filePath, line: UInt = #line) -> String? {
        let eye = element(id + ".eye")
        if !waitUntil(20, { eye.exists }) {
            dumpTree(app, as: "no-show-press")
            XCTFail("the show press of \(what) did not stand within 20 s; \(newItemLifeOnShow(eye))", file: file, line: line)
            return nil
        }
        pressNew(eye, "the show press of \(what)", file: file, line: line)
        let field = element(id)
        var read = ""
        let shown = waitUntil(15) {
            read = field.exists ? ((field.value as? String) ?? "") : ""
            return !read.isEmpty && read != field.placeholderValue && !read.allSatisfy { $0 == "•" }
        }
        if !shown {
            dumpTree(app, as: "hidden-field-not-shown")
            XCTFail("\(what) showed no text within 15 s of its show press (it read \(read.count) characters, only marks or its empty look); \(newItemLifeOnShow(field))", file: file, line: line)
            return nil
        }
        return read
    }
}
