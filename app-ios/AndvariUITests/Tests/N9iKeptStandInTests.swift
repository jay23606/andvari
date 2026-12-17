import XCTest

/// A stored login of the demo vault, edited: its password is kept as it is, so the editor reads nothing of it and the
/// field starts empty, drawn with the fixed stand-in (the eight bullets every hidden secret shows) while it stays empty,
/// and VoiceOver hears the kept hint as its value, never the bullets. A typed character replaces the stand-in, and
/// emptying the field brings it back. A save with nothing typed keeps the stored password, read back on the item's page
/// through its Show press and the ask.
final class N9iKeptStandInTests: UITestCase {
    /// The launch argument of a Debug build that draws over the demo vault, signed in and open.
    private static let demoVaultArgument = "-AndvariDemoVault"
    /// The demo's login whose stored password is edited here.
    private static let demoLogin = "GitHub"
    /// The demo vault's own made-up master password, which answers its ask: test data of the made-up engine; it opens
    /// nothing real.
    private static let demoMasterWord = "a made-up master password for the demo"
    /// The fixed stand-in of a hidden secret: eight bullets.
    private static let standIn = String(repeating: "\u{2022}", count: 8)

    /// A new process over the demo vault, in English; false, with the test failed, where its list does not come.
    private func launchOverDemoVault() -> Bool {
        app.terminate()
        app.launchArguments = [UITestCase.newScreensArgument, Self.demoVaultArgument, "-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        if !waitUntil(60, { self.currentNewScreen() == .vaultList }) {
            dumpTree(app, as: "kept-no-demo-list")
            XCTFail("no vault list came within 60 s of a launch over the demo vault (only a Debug build draws over it); on show: \(newScreenOnShow())")
            return false
        }
        return true
    }

    /// On the page of [itemId]: the stored password shown by its Show press, the ask answered where it asks, and what
    /// the page shows then; nil, with the test failed, otherwise.
    private func storedPassword(itemId: String, _ what: String) -> String? {
        let show = element("vault.item.password.show." + itemId)
        let hide = element("vault.item.password.hide." + itemId)
        let value = element("vault.item.password.value")
        if !waitUntil(30, { show.exists || hide.exists }) {
            dumpTree(app, as: "kept-no-show-press")
            XCTFail("the item's page drew no press that shows its password within 30 s, \(what); \(newItemLifeOnShow())")
            return nil
        }
        if hide.exists {
            pressNew(hide, "the press that hides the item's password, \(what)")
            if !waitUntil(15, { show.exists }) {
                XCTFail("the press that shows the item's password did not come back, \(what); \(newItemLifeOnShow())")
                return nil
            }
        }
        pressNew(show, "the press that shows the item's password, \(what)")
        guard answerNewAsk(with: Self.demoMasterWord, at: "the password's Show press, \(what)", required: false, until: { hide.exists }) else { return nil }
        if !waitUntil(15, { hide.exists && value.exists }) {
            dumpTree(app, as: "kept-password-not-shown")
            XCTFail("the item's password was not shown within 15 s of its Show press, \(what); \(newItemLifeOnShow())")
            return nil
        }
        return value.label
    }

    func test01_AKeptPasswordShowsTheStandInAndASaveWithNothingTypedKeepsIt() {
        guard launchOverDemoVault() else { return }
        var itemId: String?
        var before: String?
        step("page") {
            itemId = openNewEntry(named: Self.demoLogin)
            if let id = itemId {
                before = storedPassword(itemId: id, "before the edit")
            }
        }
        guard let itemId = itemId, let stored = before else { return }
        XCTAssertFalse(stored.isEmpty, "the demo login shows no stored password before the edit")
        XCTAssertNotEqual(stored, Self.standIn, "the page shows the stand-in, not the stored password, after the answered ask")
        var root: String?
        step("editor") {
            root = openNewItemEditor(itemId: itemId)
        }
        guard let root = root else { return }
        let field = element(root + ".password")
        var hint = ""
        step("stand-in") {
            if !waitUntil(10, { field.exists }) {
                reachNewRow(field)
            }
            require(field, "the editor's password field")
            XCTAssertEqual(field.placeholderValue, Self.standIn, "the kept password's empty field does not draw the eight bullets")
            hint = (field.value as? String) ?? ""
            XCTAssertFalse(hint.isEmpty, "VoiceOver hears no value on the kept password's empty field")
            XCTAssertFalse(hint.contains("\u{2022}"), "VoiceOver hears the bullets on the kept password's empty field: [\(hint)]")
        }
        step("typed") {
            field.tap()
            field.typeText("x")
            let replaced = waitUntil(10) { ((field.value as? String) ?? "") != hint }
            XCTAssertTrue(replaced, "a typed character did not replace the stand-in: VoiceOver still hears the kept hint")
        }
        step("emptied") {
            field.typeText(XCUIKeyboardKey.delete.rawValue)
            let back = waitUntil(10) { ((field.value as? String) ?? "") == hint }
            XCTAssertTrue(back, "emptying the field did not bring the stand-in back: VoiceOver hears [\((field.value as? String) ?? "")]")
            XCTAssertEqual(field.placeholderValue, Self.standIn, "the emptied field does not draw the eight bullets")
        }
        step("saved") {
            guard saveNewItemEditor(root: root) else { return }
            let after = storedPassword(itemId: itemId, "after a save with nothing typed")
            XCTAssertEqual(after, stored, "a save with nothing typed in the kept password did not keep the stored password")
        }
    }
}
