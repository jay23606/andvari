import XCTest

// The driver of the field rows that hold more than one press: a website's open and copy presses, a website that is not
// opened, and Settings' account ID as a field. The shared driver of the new screens is NewScreensDriver.swift; this file
// only adds to it.

extension UITestCase {
    /// The [n]th website row of the item page on show: the field row itself (its label carries the row's id).
    func newWebsiteRow(_ n: Int = 0) -> XCUIElement {
        element("vault.item.address.\(n)")
    }

    /// The [n]th website row's value, its copy press, its open press and its line that the site is not opened. The two
    /// presses' ids end with the item's id, so they are found by the part before it; the line a copy leaves ends with
    /// ".said" under the same part, so the copy press is the one that does not.
    func newWebsiteValue(_ n: Int = 0) -> XCUIElement { element("vault.item.address.\(n).value") }
    func newWebsiteCopy(_ n: Int = 0) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND NOT (identifier ENDSWITH %@)",
            "vault.item.address.\(n).copy.", ".said"
        )).firstMatch
    }
    func newWebsiteOpen(_ n: Int = 0) -> XCUIElement { newElement(beginningWith: "vault.item.address.\(n).open.") }
    func newWebsiteRefused(_ n: Int = 0) -> XCUIElement { element("vault.item.address.\(n).refused") }

    /// On an item's page: its [n]th website row holds a copy press and, where [opens], an open press to the copy's left
    /// and no line that the site is not opened; where not, no open press and that line under the row. Each press stands
    /// at the top of the row, level with its label, to the right of the value and inside the window, and the copy is the
    /// one at the far right. The open press is never pressed: it would leave the app.
    func expectNewWebsiteRow(_ n: Int = 0, opens: Bool, file: StaticString = #filePath, line: UInt = #line) {
        let row = newWebsiteRow(n)
        let value = newWebsiteValue(n)
        let copy = newWebsiteCopy(n)
        let open = newWebsiteOpen(n)
        let refused = newWebsiteRefused(n)
        // The page's rows are built near the screen only, so the value is brought there before anything is required.
        _ = reachNewRow(value)
        require(row, "the item's website row \(n)", file: file, line: line)
        require(value, "the website row's value", file: file, line: line)
        require(copy, "the website row's copy press", file: file, line: line)
        guard row.exists && value.exists && copy.exists else { return }
        let window = app.windows.firstMatch.frame
        let presses = opens ? [("copy", copy), ("open", open)] : [("copy", copy)]
        if opens {
            require(open, "the website row's open press", file: file, line: line)
            XCTAssertFalse(refused.exists, "a website that opens says it is not opened", file: file, line: line)
            if open.exists {
                XCTAssertLessThanOrEqual(open.frame.maxX, copy.frame.minX + 0.5, "the copy press is not at the far right of the website row: open \(open.frame), copy \(copy.frame)", file: file, line: line)
            }
        } else {
            XCTAssertFalse(open.exists, "a website that is not opened has an open press", file: file, line: line)
        }
        for (what, press) in presses where press.exists {
            XCTAssertTrue(window.contains(press.frame), "the website's \(what) press stands outside the window: \(press.frame) in \(window)", file: file, line: line)
            XCTAssertGreaterThanOrEqual(press.frame.minX, value.frame.maxX - 0.5, "the website's \(what) press does not stand to the right of the value: press \(press.frame), value \(value.frame)", file: file, line: line)
            XCTAssertEqual(press.frame.minY, row.frame.minY, accuracy: 8, "the website's \(what) press does not stand at the top of its row, level with the label: press \(press.frame), label \(row.frame)", file: file, line: line)
        }
        if !opens {
            _ = reachNewRow(refused)
            require(refused, "the line that the website is not opened", file: file, line: line)
            if refused.exists {
                XCTAssertGreaterThanOrEqual(refused.frame.minY, value.frame.maxY - 0.5, "the line that the website is not opened does not stand under its row: line \(refused.frame), value \(value.frame)", file: file, line: line)
            }
        }
    }

    /// From the open vault list: a new login named [name] with the username [user], the password [password] and the
    /// website [site], typed into a new login's editor and saved, back on the vault list. It opens the editor and saves
    /// as `addNewLogin(named:user:password:)` does, and types the website into the editor's address field as well.
    @discardableResult
    func addNewLogin(named name: String, user: String, password: String, site: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        pressNew(element("vault.add"), "the vault list's Add press", file: file, line: line)
        pressNew(element("vault.add.login"), "the Add's choice of a login", file: file, line: line)
        expectNewScreen(.itemEditor, file: file, line: line)
        let nameField = app.textFields.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@", "vault.item.new.", ".name")).firstMatch
        require(nameField, "the new login's name field", file: file, line: line)
        if !nameField.exists { return false }
        let root = String(nameField.identifier.dropLast(".name".count))
        let userField = element(root + ".username")
        let passwordField = element(root + ".password")
        let siteField = element(root + ".address")
        let save = element(root + ".save")
        if !waitUntil(20, { userField.exists && passwordField.exists && siteField.exists && save.exists }) {
            dumpTree(app, as: "new-login-site-fields-missing")
            XCTFail("the new login's username, password and website fields and its save press did not all stand within 20 s; \(newItemLifeOnShow())", file: file, line: line)
            return false
        }
        enter(name, into: nameField, what: "the new login's name field", file: file, line: line)
        enter(user, into: userField, what: "the new login's username field", file: file, line: line)
        _ = reachNewRow(passwordField)
        enter(password, into: passwordField, what: "the new login's password field", file: file, line: line)
        _ = reachNewRow(siteField)
        enter(site, into: siteField, what: "the new login's website field", file: file, line: line)
        _ = reachNewRow(save)
        pressNew(save, "the new login's save press", file: file, line: line)
        let said = element(root + ".said")
        let closed = waitUntil(30) { self.currentNewScreen() == .vaultList || said.exists }
        if said.exists {
            dumpTree(app, as: "new-login-site-not-saved")
            XCTFail("the new login with a website was not saved; \(newItemLifeOnShow(said))", file: file, line: line)
            return false
        }
        if !closed {
            dumpTree(app, as: "new-login-site-editor-stayed")
            XCTFail("the new login's editor did not close within 30 s of its save; \(newItemLifeOnShow())", file: file, line: line)
            return false
        }
        return true
    }

    /// Settings' account ID as one field row: its label, its value and its copy press, the press inside the window.
    func expectNewAccountIdField(file: StaticString = #filePath, line: UInt = #line) {
        let label = element("vault.settings.accountId")
        let value = element("vault.settings.accountId.value")
        let copy = element("vault.settings.accountId.copy")
        require(label, "Settings' account ID label", timeout: 30, file: file, line: line)
        _ = reachNewRow(value)
        require(value, "Settings' account ID value", file: file, line: line)
        require(copy, "Settings' account ID copy press", file: file, line: line)
        let window = app.windows.firstMatch.frame
        XCTAssertTrue(window.contains(copy.frame), "the account ID's copy press stands outside the window: \(copy.frame) in \(window)", file: file, line: line)
        XCTAssertFalse(element("vault.settings.accountId.title").exists, "the account ID still has a title row of its own", file: file, line: line)
    }

    /// On Settings: the account ID's copy pressed, and the copy confirmed as an item field's is. The line of the copy
    /// (the press's id and ".said") stands directly under the field within 3 s, and the press reads other words than
    /// before (the copied word, with the check). The line stands 3.5 s, so a picture taken as this ends shows it.
    func copyNewAccountId(file: StaticString = #filePath, line: UInt = #line) {
        let value = element("vault.settings.accountId.value")
        let copy = element("vault.settings.accountId.copy")
        let said = element("vault.settings.accountId.copy.said")
        _ = reachNewRow(value)
        require(copy, "Settings' account ID copy press", file: file, line: line)
        guard copy.exists else { return }
        XCTAssertFalse(said.exists, "the line of a copy stands before the account ID was copied", file: file, line: line)
        let before = copy.label
        pressNew(copy, "the account ID's copy press", file: file, line: line)
        if !waitUntil(3, { said.exists }) {
            dumpTree(app, as: "account-id-copy-not-said")
            XCTFail("no line of the copy stood within 3 s of the account ID's copy press", file: file, line: line)
            return
        }
        XCTAssertGreaterThanOrEqual(said.frame.minY, value.frame.maxY - 0.5, "the line of the copy does not stand under the account ID: line \(said.frame), value \(value.frame)", file: file, line: line)
        XCTAssertNotEqual(copy.label, before, "the account ID's copy press does not say it was copied: it still reads \(before)", file: file, line: line)
    }
}
