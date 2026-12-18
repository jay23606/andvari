import XCTest

/// Settings, an item's editor and a new item's editor are drawn in a sheet over the page they were opened from, over the
/// made-up demo vault (a Debug build started with `-AndvariDemoVault`; no server). The page under a sheet is frozen: it
/// is in no reach of a tap, and none of its rows is found in the accessibility tree while the sheet stands but the few
/// presses of its bar that the tree still lists there, disabled. A sheet's way out stands in its bar where the system
/// puts its role (Done on Settings, Cancel on an editor, with Save beside it), and a swipe down of the sheet runs that
/// same way out: Settings closes, and an editor asks before anything is left, as its Cancel does, and stays while the
/// question stands. A page opened inside Settings stays in its sheet. A lock while a sheet stands leaves the lock screen
/// alone, with no sheet and no page under it.
final class SheetPagesTests: UITestCase {
    private static let demoVaultArgument = "-AndvariDemoVault"
    /// A login of the demo vault with a password, whose page `openNewEntry(named:)` opens.
    private static let demoLogin = "GitHub"
    /// The rows of the vault list that stand under a sheet opened over it, each of which a frozen page keeps out of reach.
    private static let vaultListRows = ["vault.search", "vault.new", "vault.settings", "vault.lock"]
    /// The presses of a page's bar that the accessibility tree still lists under a sheet, though the frozen page hides
    /// them as it hides the rest: New of the vault list, which is drawn as the system's menu, and the way back of an
    /// item's page. Each is held to be out of reach of a tap and, where it is listed, disabled; every other part of a
    /// page under a sheet is held to be out of the tree.
    private static let barPressesListedUnderASheet = ["vault.new", "vault.item.back"]
    /// Settings' card of this device's links and its press that starts a link, and the page of a link it opens.
    private static let devicesOpen = "vault.settings.devices.open"
    private static let devicesAdd = "vault.settings.devices.add"
    private static let deviceLinkBack = "vault.deviceLink.back"
    /// The way back of an item's page.
    private static let itemBack = "vault.item.back"

    // MARK: - Settings

    /// Settings opens as a sheet over the vault list: its Done stands in the sheet's bar, lower than the bar of the list
    /// under it, and no row of the list is in reach of a tap while the sheet stands, nor in the accessibility tree but
    /// for the bar presses the tree still lists there, disabled.
    func test01_SettingsOpensAsASheetOverTheVaultListWhichIsOutOfReach() {
        guard launchOverDemoVault() else { return }
        let rootBar = frameOf(newVaultSettingsPress, "the vault list's Settings press in its bar")
        step("01-settings-sheet") {
            openNewSettingsPage()
            require(newSettingsBack, "the Done of Settings in its sheet's bar")
            XCTAssertTrue(safelyHittable(newSettingsBack), "the Done of Settings cannot be tapped; \(newFeatureOnShow())")
            listUnderTheSheetIsOutOfReach("Settings")
            if let rootBar, let done = frameOf(newSettingsBack, "the Done of Settings") {
                XCTAssertGreaterThan(done.minY, rootBar.minY + 4, "the bar of Settings stands where the vault list's bar stood, not in a sheet over it: \(done) against \(rootBar)")
            }
        }
    }

    /// Done in the sheet's bar closes Settings, and the vault list is in reach again.
    func test02_DoneInTheBarClosesSettings() {
        guard launchOverDemoVault() else { return }
        openNewSettingsPage()
        step("02-settings-done") {
            pressNew(newSettingsBack, "the Done of Settings")
            settingsClosed("its Done")
        }
    }

    /// A swipe down of the sheet runs Settings' Done: Settings closes, and the vault list is in reach again.
    func test03_ASwipeDownClosesSettings() {
        guard launchOverDemoVault() else { return }
        openNewSettingsPage()
        step("03-settings-swipe-down") {
            swipeSheetDown(by: newSettingsBack, "the sheet of Settings")
            settingsClosed("a swipe down of its sheet")
        }
    }

    /// A page opened inside Settings (a link of this device, from its card) stands in the same sheet: its way back is the
    /// system's, in the sheet's bar where Settings' Done stood, the vault list stays out of reach, and its way back
    /// brings Settings back in the same sheet, whose Done then closes it.
    func test04_APageOpenedInsideSettingsStaysInItsSheet() {
        guard launchOverDemoVault() else { return }
        openNewSettingsPage()
        guard let done = frameOf(newSettingsBack, "the Done of Settings") else { return }
        step("04-settings-inner-page") {
            let card = element(Self.devicesOpen)
            if waitUntil(10, { card.exists }) {
                pressNew(card, "the press that opens the card of this device's links")
            }
            pressNew(element(Self.devicesAdd), "the press of Settings that starts a link of a device")
            let back = element(Self.deviceLinkBack)
            require(back, "the way back of the page of a device's link")
            XCTAssertFalse(newSettingsBack.exists, "the Done of Settings still stands over the page opened inside it")
            listUnderTheSheetIsOutOfReach("the page opened inside Settings")
            if let inner = frameOf(back, "the way back of the page opened inside Settings") {
                XCTAssertEqual(inner.midY, done.midY, accuracy: 3, "the page opened inside Settings has its bar elsewhere than the sheet's bar: \(inner) against \(done)")
            }
            pressNew(back, "the way back of the page opened inside Settings")
        }
        step("04-settings-again") {
            require(newSettingsBack, "the Done of Settings, back in its sheet")
            listUnderTheSheetIsOutOfReach("Settings, back from the page opened inside it")
            pressNew(newSettingsBack, "the Done of Settings")
            settingsClosed("its Done, after a page opened inside it")
        }
    }

    // MARK: - An item's editor

    /// The editor of an item is a sheet over the item's page. Its Cancel asks before leaving whatever is typed, and the
    /// question's no keeps the sheet; a swipe down asks the same, and the no keeps it again; Cancel and the question's
    /// yes then close it onto the item's page.
    func test05_TheEditorsCancelAndASwipeDownAskAndTheNoKeepsTheSheet() {
        guard launchOverDemoVault() else { return }
        guard let root = openDemoLoginEditor() else { return }
        step("05-editor-cancel-asks") {
            itemPageUnderTheSheetIsOutOfReach()
            pressNew(element(root + ".back"), "the editor's Cancel")
            leaveQuestionKeeps(root, "after the editor's Cancel with nothing typed")
        }
        step("05-editor-typed-cancel-asks") {
            enter(" typed", into: nameField(root), what: "the editor's name field")
            pressNew(element(root + ".back"), "the editor's Cancel")
            leaveQuestionKeeps(root, "after the editor's Cancel with a name typed")
        }
        step("05-editor-typed-swipe-asks") {
            swipeSheetDown(by: element(root + ".back"), "the editor's sheet")
            leaveQuestionKeeps(root, "after a swipe down of the editor's sheet with a name typed")
        }
        step("05-editor-left") {
            pressNew(element(root + ".back"), "the editor's Cancel")
            pressNew(element(root + ".leave.yes"), "the yes of the editor's question before leaving")
            editorClosed(root, onto: .itemPage)
        }
    }

    /// Save in the editor's bar saves what was typed and closes the sheet onto the item's page.
    func test06_SaveInTheBarSavesAndClosesTheEditor() {
        guard launchOverDemoVault() else { return }
        guard let root = openDemoLoginEditor() else { return }
        step("06-editor-save") {
            enter(" saved", into: nameField(root), what: "the editor's name field")
            if saveNewItemEditor(root: root) {
                editorClosed(root, onto: .itemPage)
            }
        }
    }

    // MARK: - A new item

    /// A new login's editor is a sheet over the vault list, out of reach under it. Its Cancel asks, and the no keeps the
    /// sheet; with a name typed, a swipe down asks the same, and the yes closes it onto the vault list.
    func test07_ANewItemsCancelAndASwipeDownAskAndTheNoKeepsTheSheet() {
        guard launchOverDemoVault() else { return }
        guard let root = openNewLoginForm() else { return }
        step("07-new-item-cancel-asks") {
            listUnderTheSheetIsOutOfReach("the new login's editor")
            pressNew(element(root + ".back"), "the new login's Cancel")
            leaveQuestionKeeps(root, "after the new login's Cancel with nothing typed")
        }
        step("07-new-item-typed-swipe-asks") {
            enter("Sheet test", into: nameField(root), what: "the new login's name field")
            swipeSheetDown(by: element(root + ".back"), "the new login's sheet")
            leaveQuestionKeeps(root, "after a swipe down of the new login's sheet with a name typed")
        }
        step("07-new-item-left") {
            swipeSheetDown(by: element(root + ".back"), "the new login's sheet")
            pressNew(element(root + ".leave.yes"), "the yes of the new login's question before leaving")
            editorClosed(root, onto: .vaultList)
        }
    }

    /// Save in a new login's bar adds it and closes the sheet onto the vault list.
    func test08_SaveInTheBarAddsANewItemAndClosesItsSheet() {
        guard launchOverDemoVault() else { return }
        step("08-new-item-save") {
            if addNewLogin(named: "Sheet saved", user: "sheet.user", password: "Sh7-Pq4") {
                XCTAssertFalse(newEditorBack.exists, "the new login's sheet still stands after its save")
                XCTAssertTrue(newVaultListShows("Sheet saved", listed: true), "the vault list does not list the login its sheet saved")
            }
        }
    }

    // MARK: - A lock, and the app going away

    /// A lock while Settings' sheet stands shows the lock screen alone: no sheet over it, nothing of Settings and nothing
    /// of the vault list under it.
    func test09_ALockWhileASheetStandsShowsTheLockScreenWithNoSheetAndNoBase() {
        guard launchOverDemoVault() else { return }
        openNewSettingsPage()
        step("09-locked-from-the-sheet") {
            lockNewFromSettings()
            XCTAssertTrue(waitUntil(15, { self.safelyHittable(self.newLockPasswordField) }), "the lock screen's password field is out of reach: a sheet still stands over it; \(newScreenOnShow())")
            XCTAssertFalse(newSettingsTitle.exists, "the title of Settings stands over the lock screen")
            XCTAssertFalse(newSettingsBack.exists, "the Done of Settings stands over the lock screen")
            for id in Self.vaultListRows {
                XCTAssertFalse(element(id).exists, "\(id) of the vault list is drawn on the lock screen")
            }
        }
    }

    /// The privacy cover stands over a sheet as over the root: with Settings' sheet up, the app switcher is opened from
    /// inside the app, its picture is taken, and a tap of the app's card brings the app back to the same sheet over the
    /// same frozen list. The switcher opened so leaves the app inactive, not in the background, and an inactive leave is
    /// the one that keeps the sheet: it does not lock the open vault, so Settings and its sheet stay under the cover. A
    /// trip to the background, as a Home press makes, locks the open vault at once, and the lock ends the sheet. The
    /// cover itself is hidden from accessibility, so the pictures show it.
    func test10_ThePrivacyCoverStandsOverTheSheet() {
        guard launchOverDemoVault() else { return }
        openNewSettingsPage()
        step("10-away-with-the-sheet") {
            // The app switcher, as a person opens it from inside the app: from the bottom edge up to the middle, held.
            let bottom = springboard.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.998))
            let middle = springboard.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.55))
            bottom.press(forDuration: 0.1, thenDragTo: middle, withVelocity: .slow, thenHoldForDuration: 1.0)
            appStaysInFront("with the app switcher open over it")
        }
        step("10-back-to-the-sheet") {
            appStaysInFront("before a tap of its card in the app switcher")
            // Back as a person comes back from the app switcher: a tap of the app's card, which stands in its middle.
            springboard.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            if !waitUntil(15, { self.app.state == .runningForeground }) {
                dumpTree(springboard, as: "sheet-app-not-back")
                XCTFail("the app is not in front within 15 s of a tap of its card (state \(app.state.rawValue)); \(newScreenOnShow())")
            }
            dismissLeftoverSystemSheets()
            require(newSettingsBack, "the Done of Settings, back in its sheet")
            if !waitUntil(20, { self.safelyHittable(self.newSettingsBack) }) {
                dumpTree(app, as: "sheet-done-out-of-reach-after-the-return")
                dumpTree(springboard, as: "sheet-system-after-the-return")
                XCTFail("the Done of Settings is not in reach within 20 s of a tap of the app's card: the app switcher still stands, or something covers the sheet; \(newFeatureOnShow())")
            }
            listUnderTheSheetIsOutOfReach("Settings, after the app came back")
        }
    }

    // MARK: - Helpers

    /// A new process over the demo vault, in English, and its list on show; false, with the test failed, where it is not.
    private func launchOverDemoVault(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        app.terminate()
        app.launchArguments = [UITestCase.newScreensArgument, Self.demoVaultArgument, "-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        if !waitUntil(60, { self.currentNewScreen() == .vaultList }) {
            dumpTree(app, as: "sheet-demo-no-list")
            XCTFail("no vault list came within 60 s of a launch over the demo vault; on show: \(newScreenOnShow())", file: file, line: line)
            return false
        }
        return true
    }

    /// The demo login's page, then its editor by the page's Edit; the root of the editor's ids, or nil after a failure.
    private func openDemoLoginEditor(file: StaticString = #filePath, line: UInt = #line) -> String? {
        guard let itemId = openNewEntry(named: Self.demoLogin, file: file, line: line) else {
            XCTFail("the demo login's page did not open; on show: \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        return openNewItemEditor(itemId: itemId, file: file, line: line)
    }

    /// The name field of the editor of the id root [root].
    private func nameField(_ root: String) -> XCUIElement {
        element(root + ".name")
    }

    /// Where [item] stands now, in the window's points; nil, with the test failed, where it is not there.
    private func frameOf(_ item: XCUIElement, _ what: String, file: StaticString = #filePath, line: UInt = #line) -> CGRect? {
        if !waitUntil(20, { item.exists }) {
            dumpTree(app, as: "sheet-no-frame")
            XCTFail("\(what) is not there, so where it stands cannot be read; \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        return (try? item.snapshot())?.frame
    }

    /// No row of the vault list is in reach of a tap while [what] stands, and none is in the accessibility tree but a bar
    /// press the tree still lists under a sheet, which is disabled there.
    private func listUnderTheSheetIsOutOfReach(_ what: String, file: StaticString = #filePath, line: UInt = #line) {
        pageUnderTheSheetIsOutOfReach(Self.vaultListRows, of: "the vault list", under: what, file: file, line: line)
        XCTAssertFalse(newVaultItem.exists, "an item of the vault list is in the accessibility tree under \(what)", file: file, line: line)
    }

    /// The item's page under the editor's sheet is out of reach of a tap: its way back, a bar press the tree still lists
    /// under a sheet, is disabled where it is listed.
    private func itemPageUnderTheSheetIsOutOfReach(file: StaticString = #filePath, line: UInt = #line) {
        pageUnderTheSheetIsOutOfReach([Self.itemBack], of: "the item's page", under: "the editor", file: file, line: line)
    }

    /// The rows [ids] of [page] under the sheet of [what]: none is in reach of a tap, and none is in the accessibility
    /// tree but a press of [barPressesListedUnderASheet], which is disabled where it is listed. Where one of those is
    /// listed, the tree is kept once, before any check, so that its type and flags can be read.
    private func pageUnderTheSheetIsOutOfReach(_ ids: [String], of page: String, under what: String, file: StaticString = #filePath, line: UInt = #line) {
        let barPresses = ids.filter { Self.barPressesListedUnderASheet.contains($0) }
        if barPresses.contains(where: { element($0).exists }) {
            dumpTree(app, as: "sheet-bar-press-listed-under-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
        }
        for id in ids {
            let row = element(id)
            if barPresses.contains(id) {
                if let listed = try? row.snapshot(), listed.isEnabled {
                    XCTFail("\(id) of \(page) is in the accessibility tree under \(what), and enabled; \(newScreenOnShow())", file: file, line: line)
                }
            } else {
                XCTAssertFalse(row.exists, "\(id) of \(page) is in the accessibility tree under \(what)", file: file, line: line)
            }
            XCTAssertFalse(row.exists && row.isHittable, "\(id) of \(page) can be tapped under \(what)", file: file, line: line)
        }
    }

    /// The app is in front [when]: the app switcher opened from inside the app leaves it inactive, which reads as in
    /// front. In the background it is not, and there the open vault locks and the lock ends the sheet, so the test fails
    /// here, naming the state, rather than later at a missing sheet.
    private func appStaysInFront(_ when: String, file: StaticString = #filePath, line: UInt = #line) {
        let state = app.state
        if state != .runningForeground {
            dumpTree(springboard, as: "sheet-app-not-in-front")
            XCTFail("the app is not in front \(when) (state \(state.rawValue)): it went to the background, whose lock ends the sheet, or its process ended; \(newScreenOnShow())", file: file, line: line)
        }
    }

    /// The question before leaving stands in the editor of the id root [root], [when]; its no closes it and the editor
    /// stays in its sheet with its Cancel.
    private func leaveQuestionKeeps(_ root: String, _ when: String, file: StaticString = #filePath, line: UInt = #line) {
        let keep = element(root + ".leave.keep")
        if !waitUntil(15, { keep.exists }) {
            dumpTree(app, as: "sheet-no-leave-question")
            XCTFail("no question before leaving came \(when); \(newItemLifeOnShow())", file: file, line: line)
            return
        }
        XCTAssertTrue(element(root + ".back").exists, "the editor closed \(when) while its question stood", file: file, line: line)
        pressNew(keep, "the no of the editor's question before leaving", file: file, line: line)
        XCTAssertTrue(waitUntil(15, { !keep.exists }), "the question before leaving stayed after its no", file: file, line: line)
        XCTAssertTrue(element(root + ".back").exists, "the editor closed with the no of its question \(when)", file: file, line: line)
        XCTAssertEqual(currentNewScreen(), .itemEditor, "the editor's sheet is not on show after the no of its question \(when)", file: file, line: line)
    }

    /// The editor of the id root [root] went, its sheet with it, and [screen] stands in reach.
    private func editorClosed(_ root: String, onto screen: NewScreen, file: StaticString = #filePath, line: UInt = #line) {
        if !waitUntil(30, { !self.element(root + ".back").exists && self.currentNewScreen() == screen }) {
            dumpTree(app, as: "sheet-editor-stayed")
            XCTFail("the editor's sheet did not close onto \(screen.rawValue) within 30 s; \(newItemLifeOnShow())", file: file, line: line)
        }
    }

    /// Settings went, its sheet with it, after [how], and the vault list is in reach again.
    private func settingsClosed(_ how: String, file: StaticString = #filePath, line: UInt = #line) {
        if !waitUntil(30, { !self.newSettingsTitle.exists && self.currentNewScreen() == .vaultList }) {
            dumpTree(app, as: "sheet-settings-stayed")
            XCTFail("Settings did not close within 30 s of \(how); \(newFeatureOnShow())", file: file, line: line)
            return
        }
        XCTAssertTrue(waitUntil(15, { self.safelyHittable(self.newVaultSettingsPress) }), "the vault list is not in reach after Settings closed by \(how)", file: file, line: line)
    }

    /// A swipe down of the sheet on show, as a person pulls a sheet down by its bar: from the bar's middle, at the height
    /// of [inBar] (an element of the sheet's bar), down to near the bottom of the window, fast.
    private func swipeSheetDown(by inBar: XCUIElement, _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        guard let bar = frameOf(inBar, "the bar of \(what)", file: file, line: line),
              let window = (try? app.windows.firstMatch.snapshot())?.frame
        else { return }
        let origin = app.coordinate(withNormalizedOffset: .zero)
        let from = origin.withOffset(CGVector(dx: window.midX, dy: bar.midY))
        let to = origin.withOffset(CGVector(dx: window.midX, dy: window.minY + window.height * 0.85))
        from.press(forDuration: 0.05, thenDragTo: to, withVelocity: .fast, thenHoldForDuration: 0)
    }
}
