import XCTest

/// An item's editor opened from a page inside Settings takes that page's place in Settings' own sheet, against the
/// seeded server (no demo vault): its Cancel and its Save stand in the sheet's bar, where Settings' Done stood, and Done
/// is gone while the editor stands. Each test adds logins of its own, under stamped names with a short password, and
/// answers their checks on the health page as ones that did not work, so the page offers a new password or the
/// login's page; no seeded login is ever checked here. A swipe down of the editor's sheet is its Cancel and asks before
/// anything typed is left; the offer's new password is saved to the login with no editor, and the login's page then
/// stands with the step that follows until that step's Close; a lock while the editor stands leaves nothing of it. Each
/// check that held writes a line that starts with "N2 sheet:" to the test log, and each picture a line that starts with
/// "N2 pictures:".
final class N2SettingsEditorTests: UITestCase {
    /// Settings' press of the health page.
    private static let healthPage = "vault.settings.pages.health"
    /// The words of the health page's tab of the logins by when they were last checked, as its driver chooses it.
    private static let checkedTab = "Last checked"
    /// The health page's offer for a login that did not work: a new password saved to the login, or the login's page.
    /// Each press's id ends with the login's id.
    private static let offerNew = "vault.health.offer.bad.new."
    private static let offerOpen = "vault.health.offer.bad.open."
    /// The login's page after the offer saved a new password to it: the line of the step that follows, and that line's
    /// Close, whose id ends with the login's id.
    private static let offerStep = "vault.item.offerStep"
    private static let offerStepClose = "vault.item.offerStep.close."
    /// The username and the short password of every login these tests add.
    private static let user = "n2-sheet"
    private static let shortWord = "pw-n2a1"
    /// What is typed into an editor's name field, beside the name it holds.
    private static let typed = " n2 draft"
    /// The looks of the pictures: dark and light, at the default text size and at the largest accessibility size.
    private static let looks: [(name: String, arguments: [String])] = [
        ("dark-default", ["-appearance", "dark"]),
        ("light-default", ["-appearance", "light"]),
        ("dark-ax5", ["-appearance", "dark", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]),
        ("light-ax5", ["-appearance", "light", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]),
    ]

    /// A login added by a test: its name and its id.
    private struct OwnLogin {
        let name: String
        let id: String
    }

    /// An editor standing in Settings' sheet: its login, where Settings' bar stood before it came, and the root of its
    /// ids.
    private struct Road {
        let login: OwnLogin
        let bar: CGRect
        let root: String
    }

    /// How many logins this test has added, for their names.
    private var added = 0

    // MARK: - The editor through the login's page

    /// The editor that the login's page opens inside Settings stands in Settings' sheet, with Cancel and Save in its bar
    /// and no Done of Settings. A swipe down with a name typed asks, and the sheet stays; the question's no keeps the
    /// editor with what was typed; a second swipe and the question's yes leave it for the login's page, in the same
    /// sheet, with the vault list never on show in between.
    func test01_TheEditorFromTheLoginsPageStandsInSettingsSheetAndASwipeAsks() {
        var found: Road?
        launchNewScreens()
        step("01-vault") {
            reachNewVault()
        }
        step("01-editor-in-settings") {
            found = editorThroughThePage("edit")
            guard let road = found else { return }
            editorInSettingsSheet(road)
            held("edit road editor in the same sheet")
        }
        step("01-swipe-asks") {
            guard let road = found else { return }
            enter(Self.typed, into: element(road.root + ".name"), what: "the editor's name field")
            swipeSheetDown(by: element(road.root + ".back"), "the editor's sheet")
            questionStands(road, "after a swipe down with a name typed")
            held("edit road swipe asks")
        }
        step("01-keep-editing") {
            guard let road = found else { return }
            leaveQuestionKeeps(road.root, "after a swipe down with a name typed")
            let name = nameIn(road.root)
            XCTAssertTrue(name.contains(Self.typed), "what was typed went with the question's no; the name field reads \(name)")
            held("edit road keep stays in the editor")
        }
        step("01-leave-onto-the-page") {
            guard let road = found else { return }
            swipeSheetDown(by: element(road.root + ".back"), "the editor's sheet")
            let yes = element(road.root + ".leave.yes")
            if !waitUntil(15, { yes.exists }) {
                dumpTree(app, as: "n2-sheet-no-second-question")
                XCTFail("no question before leaving came after the second swipe down; \(newItemLifeOnShow())")
                return
            }
            pressNew(yes, "the yes of the editor's question before leaving")
            var listShowed = false
            let landed = waitUntil(30) {
                if self.newVaultSearchField.exists { listShowed = true }
                return !self.element(road.root + ".back").exists && self.newItemBack.exists
            }
            if !landed {
                dumpTree(app, as: "n2-sheet-no-page-after-leaving")
                XCTFail("the login's page did not come within 30 s of the question's yes; \(newItemLifeOnShow())")
                return
            }
            XCTAssertFalse(listShowed || newVaultSearchField.exists, "the vault list showed between the editor and the login's page")
            XCTAssertTrue(atBarHeight(newItemBack, road.bar), "the login's page is not in Settings' sheet: its way back stands at \(middleOf(newItemBack)), Settings' bar at \(road.bar.midY)")
            held("edit road leave onto the page in the same sheet")
        }
    }

    // MARK: - The offer's new password

    /// The offer of a new password for a login that did not work saves a made password to the login with no editor:
    /// after its press no editor comes within 15 s, and the login's page stands with the line of the step that follows
    /// and that line's Close. The Close takes the line away where it stands, and the login's page stays.
    func test02_TheOffersNewPasswordIsSavedWithNoEditor() {
        launchNewScreens()
        step("02-vault") {
            reachNewVault()
        }
        step("02-offer-saved") {
            guard let login = addOwnLogin("offer") else { return }
            openNewSettings()
            openHealthInSettings()
            checkBad(login.id)
            if offerSavedWithNoEditor(login.id) {
                held("offer saved without an editor")
                if offerStepClosedInPlace(login.id) {
                    held("offer step closed with the login's page kept")
                }
            }
        }
    }

    // MARK: - A lock with the editor up

    /// With the editor standing in Settings' sheet and a name typed, leaving the app locks it: the same process comes
    /// back at the lock screen with no sheet, the master password opens the vault list with no sheet and no editor, and
    /// the login's editor opened again holds nothing of what was typed.
    func test03_ALockWithTheEditorUpLeavesNothingOfIt() {
        var found: Road?
        launchNewScreens()
        step("03-vault") {
            reachNewVault()
        }
        step("03-editor-typed") {
            found = editorThroughThePage("lock")
            guard let road = found else { return }
            editorInSettingsSheet(road)
            enter(Self.typed, into: element(road.root + ".name"), what: "the editor's name field")
            let name = nameIn(road.root)
            XCTAssertTrue(name.contains(Self.typed), "the typed text is not in the editor's name field, which reads \(name)")
            held("lock road editor typed in the same sheet")
        }
        step("03-left-locked") {
            guard let road = found else { return }
            let pressed = Date()
            XCUIDevice.shared.press(.home)
            // The process leaves the foreground and stays away at least 2 s; the same process is brought back below.
            let away = waitUntil(45) {
                let state = self.app.state
                return (state == .runningBackground || state == .runningBackgroundSuspended) && Date().timeIntervalSince(pressed) >= 2
            }
            XCTAssertTrue(away, "the app did not stay in the background for 2 s within 45 s of the home press (state \(app.state.rawValue))")
            bringNewScreensBack()
            expectNewScreen(.locked)
            XCTAssertFalse(newSettingsBack.exists || newSettingsTitle.exists || newHealthTitle.exists, "a page of Settings' sheet stands over the lock screen")
            XCTAssertFalse(newEditorBack.exists || element(road.root + ".name").exists, "the editor stands over the lock screen")
            held("lock shows no sheet")
        }
        step("03-unlocked") {
            typeNewUnlock()
            expectNewScreen(.vaultList, timeout: 60)
            let cameBack = waitUntil(3) { self.newEditorBack.exists || self.newSettingsBack.exists || self.newSettingsTitle.exists }
            XCTAssertFalse(cameBack, "the editor or Settings came back after the master password; \(newItemLifeOnShow())")
            XCTAssertTrue(waitUntil(15, { self.safelyHittable(self.newVaultSettingsPress) }), "the vault list is not in reach after the master password; \(newScreenOnShow())")
            held("unlock shows no sheet and no editor")
        }
        step("03-typed-gone") {
            guard let road = found else { return }
            settleOnNewVaultList()
            guard let id = openNewEntry(named: road.login.name) else { return }
            XCTAssertEqual(id, road.login.id, "the login found again by its name is another one")
            guard let root = openNewItemEditor(itemId: id) else {
                XCTFail("the login's Edit opened no editor of the login; \(newItemLifeOnShow())")
                return
            }
            let name = nameIn(root)
            XCTAssertFalse(name.contains(Self.typed), "what was typed before the lock came back: the name field reads \(name)")
            held("lock left no typed text")
        }
    }

    // MARK: - Pictures

    /// Pictures in dark and light, at the default text size and at the largest accessibility size, each look in a
    /// process of its own: the login's page after the offer saved a new password to it, with the line of the step that
    /// follows; the editor that the second login's page opens inside Settings; and its question before leaving after a
    /// swipe down with a name typed. Two new logins per look, one for each offer. The number of launches goes to the test
    /// log last.
    func test04_PicturesInDarkAndLightAtTheDefaultAndTheLargestTextSize() {
        var launches = 0
        for look in Self.looks {
            step("04-" + look.name) {
                launches += 1
                picturesInLook(look.name, look.arguments)
            }
        }
        print("N2 launches: \(launches)")
    }

    /// The pictures of one look: a new process in [arguments], two new logins, and, in one visit of Settings, the first
    /// login's offer of a new password and that login's page with its step, then, by that page's way back to Settings
    /// and Settings' press of the health page again, the second login's page and its editor.
    private func picturesInLook(_ look: String, _ arguments: [String], file: StaticString = #filePath, line: UInt = #line) {
        guard launchInLook(arguments, file: file, line: line),
              let saved = addOwnLogin("pic", file: file, line: line),
              let edited = addOwnLogin("pic", file: file, line: line)
        else { return }
        openNewSettings(file: file, line: line)
        guard let bar = frameOf(newSettingsBack, "Settings' Done", file: file, line: line) else { return }
        openHealthInSettings(file: file, line: line)
        checkBad(saved.id, file: file, line: line)
        guard offerSavedWithNoEditor(saved.id, look: look, file: file, line: line),
              lookKept(arguments, file: file, line: line)
        else { return }
        picture("offer-step", look)
        XCTAssertFalse(waitUntil(10, { self.newEditorBack.exists }), "an editor came after the offer's save; \(newItemLifeOnShow())", file: file, line: line)
        healthAgainByTheLoginsBack(file: file, line: line)
        checkBad(edited.id, file: file, line: line)
        guard let road = editorFromOffer(edited, bar: bar, file: file, line: line) else { return }
        editorInSettingsSheet(road, file: file, line: line)
        picture("edit", look)
        enter(Self.typed, into: element(road.root + ".name"), what: "the editor's name field", file: file, line: line)
        swipeSheetDown(by: element(road.root + ".back"), "the editor's sheet", file: file, line: line)
        questionStands(road, "after a swipe down with a name typed", file: file, line: line)
        picture("leave", look)
    }

    /// A new process on the new screens in [arguments], and the open vault list reached in it; false, with the test
    /// failed, where it is not. The first screen is waited for here, as the drivers' own wait starts the app again
    /// without these arguments where none comes.
    private func launchInLook(_ arguments: [String], file: StaticString = #filePath, line: UInt = #line) -> Bool {
        app.terminate()
        app.launchArguments = [UITestCase.newScreensArgument] + arguments
        app.launch()
        if !waitUntil(60, { self.currentNewScreen() != nil }) {
            dumpTree(app, as: "n2-sheet-no-screen-in-look")
            XCTFail("none of the new screens came within 60 s of a launch with \(arguments); on show: \(newScreenOnShow())", file: file, line: line)
            return false
        }
        reachNewVault(file: file, line: line)
        return lookKept(arguments, file: file, line: line)
    }

    /// Whether the process on show still runs with [arguments]; where a driver started it again without them, the test
    /// fails, as a picture would show another look.
    private func lookKept(_ arguments: [String], file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let wanted = [UITestCase.newScreensArgument] + arguments
        if app.launchArguments == wanted { return true }
        XCTFail("the app was started again without the look's arguments (it runs with \(app.launchArguments)), so a picture would show another look", file: file, line: line)
        return false
    }

    /// A picture of what is on show, named for its state and its look, and its name in the test log. What came last
    /// (a question, a line) is given a second to end its animation first.
    private func picture(_ state: String, _ look: String) {
        let name = "n2-sheet-\(state)-\(look)"
        Thread.sleep(forTimeInterval: 1)
        shot(name)
        print("N2 pictures: \(name)")
    }

    // MARK: - Roads

    /// From the open vault list: a new login under a stamped name, with the short password, its id read off its page,
    /// and the vault list on show again; nil after a failure.
    private func addOwnLogin(_ what: String, file: StaticString = #filePath, line: UInt = #line) -> OwnLogin? {
        added += 1
        let number = added < 10 ? "0\(added)" : "\(added)"
        let stamp = Int(Date().timeIntervalSince1970)
        let name = "N2 sheet \(what) \(number) \(stamp)"
        guard addNewLogin(named: name, user: Self.user, password: Self.shortWord, file: file, line: line) else { return nil }
        guard let id = openNewEntry(named: name, file: file, line: line) else { return nil }
        pressNew(newItemBack, "the way back of the new login's page", file: file, line: line)
        expectNewScreen(.vaultList, timeout: 30, file: file, line: line)
        return OwnLogin(name: name, id: id)
    }

    /// In Settings: the health page, by Settings' own press of it.
    private func openHealthInSettings(file: StaticString = #filePath, line: UInt = #line) {
        pressNew(element(Self.healthPage), "Settings' press of the health page", file: file, line: line)
        if !waitUntil(30, { self.newHealthTitle.exists }) {
            dumpTree(app, as: "n2-sheet-no-health")
            XCTFail("the health page did not come within 30 s of Settings' press of it; \(newHealthOnShow())", file: file, line: line)
        }
    }

    /// From the login's page that the offer's save opened inside Settings' sheet: its way back, which leads to Settings,
    /// as the offer let the health page go, then Settings' press of the health page again.
    private func healthAgainByTheLoginsBack(file: StaticString = #filePath, line: UInt = #line) {
        pressNew(newItemBack, "the way back of the login's page", file: file, line: line)
        if !waitUntil(30, { !self.newItemBack.exists && self.newSettingsTitle.exists }) {
            dumpTree(app, as: "n2-sheet-no-settings-after-the-logins-back")
            XCTFail("Settings did not stand within 30 s of the way back of the login's page; \(newItemLifeOnShow())", file: file, line: line)
            return
        }
        openHealthInSettings(file: file, line: line)
    }

    /// On the health page: its tab of the logins by when they were last checked, the check of the login [id] by that
    /// login's own press, and the check answered as one that did not work, so the page offers that login a new password
    /// and its page.
    private func checkBad(_ id: String, file: StaticString = #filePath, line: UInt = #line) {
        chooseNewHealthTab("checked", words: Self.checkedTab, file: file, line: line)
        pressNew(element("vault.health.checked." + id + ".check"), "the login's own check press", file: file, line: line)
        pressNew(element("vault.health.run.1." + id + ".answer.bad"), "the check's answer that the login did not work", file: file, line: line)
    }

    /// The road to an editor in Settings' sheet: a new login, checked as one that did not work, its page opened by the
    /// health page's offer, and the page's Edit; nil after a failure.
    private func editorThroughThePage(_ what: String, file: StaticString = #filePath, line: UInt = #line) -> Road? {
        guard let login = addOwnLogin(what, file: file, line: line) else { return nil }
        openNewSettings(file: file, line: line)
        guard let bar = frameOf(newSettingsBack, "Settings' Done", file: file, line: line) else { return nil }
        openHealthInSettings(file: file, line: line)
        checkBad(login.id, file: file, line: line)
        return editorFromOffer(login, bar: bar, file: file, line: line)
    }

    /// From the health page's offer for [login]: its press that opens the login's page, which stands inside Settings'
    /// sheet, and the page's Edit; nil after a failure.
    private func editorFromOffer(_ login: OwnLogin, bar: CGRect, file: StaticString = #filePath, line: UInt = #line) -> Road? {
        pressNew(element(Self.offerOpen + login.id), "the offer's press that opens the login's page", file: file, line: line)
        expectNewScreen(.itemPage, timeout: 30, file: file, line: line)
        guard let root = openNewItemEditor(itemId: login.id, file: file, line: line) else {
            XCTFail("the login's Edit opened no editor of the login; \(newItemLifeOnShow())", file: file, line: line)
            return nil
        }
        return Road(login: login, bar: bar, root: root)
    }

    /// The health page's offer of a new password for the login [id]: its press saves a made password to the login with
    /// no editor, and the login's page stands with the line of the step that follows and that line's Close. False, with
    /// the test failed, where an editor came within 15 s of the press, or that page with the line and its Close did not
    /// stand 15 s after that. A tree saved at a failure carries [look] in its name, where one is given.
    private func offerSavedWithNoEditor(_ id: String, look: String? = nil, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let tail = look.map { "-" + $0 } ?? ""
        pressNew(element(Self.offerNew + id), "the offer's press that makes a new password", file: file, line: line)
        if waitUntil(15, { self.newEditorBack.exists }) {
            dumpTree(app, as: "n2-sheet-offer-opened-an-editor" + tail)
            XCTFail("an editor came within 15 s of the offer's press, so the made password was not saved; \(newItemLifeOnShow())", file: file, line: line)
            return false
        }
        let stepLine = element(Self.offerStep)
        let close = element(Self.offerStepClose + id)
        let stands = waitUntil(15) { self.currentNewScreen() == .itemPage && stepLine.exists && close.exists }
        if !stands {
            dumpTree(app, as: "n2-sheet-no-offer-step" + tail)
            XCTFail("the login's page with the line of the step after the offer's save and that line's Close did not stand within 15 s; \(newItemLifeOnShow(stepLine))", file: file, line: line)
        }
        return stands
    }

    /// On the login's page after the offer's save: the Close of the step's line, for the login [id], takes the line away
    /// where it stands, and the login's page stays. False, with the test failed, where the line still stood 15 s after
    /// the Close, or the login's page went within 3 s of the line going.
    private func offerStepClosedInPlace(_ id: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let stepLine = element(Self.offerStep)
        pressNew(element(Self.offerStepClose + id), "the Close of the step after the offer's save", file: file, line: line)
        if !waitUntil(15, { !stepLine.exists }) {
            dumpTree(app, as: "n2-sheet-offer-step-not-closed")
            XCTFail("the line of the step after the offer's save still stood 15 s after its Close; \(newItemLifeOnShow(stepLine))", file: file, line: line)
            return false
        }
        if waitUntil(3, { self.currentNewScreen() != .itemPage }) {
            dumpTree(app, as: "n2-sheet-offer-step-close-left-the-page")
            XCTFail("the login's page went with the Close of the step after the offer's save; \(newItemLifeOnShow())", file: file, line: line)
            return false
        }
        return true
    }

    // MARK: - Checks

    /// The editor of [road] stands in Settings' sheet, where the page it came from stood: its Cancel and its Save in the
    /// sheet's bar, within 3 pt of the middle of Settings' bar, Cancel before Save, no way back of the login's page, and
    /// no Done of Settings while it stands.
    private func editorInSettingsSheet(_ road: Road, file: StaticString = #filePath, line: UInt = #line) {
        let cancel = element(road.root + ".back")
        let save = element(road.root + ".save")
        guard let cancelFrame = frameOf(cancel, "the editor's Cancel", file: file, line: line),
              let saveFrame = frameOf(save, "the editor's Save", file: file, line: line)
        else { return }
        XCTAssertTrue(atBarHeight(cancel, road.bar), "the editor's Cancel is not in Settings' bar: its middle stands at \(middleOf(cancel)), the bar's at \(road.bar.midY)", file: file, line: line)
        XCTAssertTrue(atBarHeight(save, road.bar), "the editor's Save is not in Settings' bar: its middle stands at \(middleOf(save)), the bar's at \(road.bar.midY)", file: file, line: line)
        XCTAssertLessThan(cancelFrame.midX, saveFrame.midX, "the editor's Cancel does not stand before its Save", file: file, line: line)
        XCTAssertTrue(waitUntil(10, { !self.newSettingsBack.exists }), "Settings' Done stands while the editor does", file: file, line: line)
        XCTAssertTrue(waitUntil(10, { !self.newItemBack.exists }), "the way back of the login's page stands while the editor does", file: file, line: line)
        XCTAssertEqual(currentNewScreen(), .itemEditor, "the editor is not on show; \(newItemLifeOnShow())", file: file, line: line)
    }

    /// The question before leaving stands in the editor of [road], [when], and the editor stays in Settings' sheet: its
    /// Cancel is still there, at the height of Settings' bar.
    private func questionStands(_ road: Road, _ when: String, file: StaticString = #filePath, line: UInt = #line) {
        let keep = element(road.root + ".leave.keep")
        if !waitUntil(15, { keep.exists }) {
            dumpTree(app, as: "n2-sheet-no-leave-question")
            XCTFail("no question before leaving came \(when); \(newItemLifeOnShow())", file: file, line: line)
            return
        }
        let cancel = element(road.root + ".back")
        XCTAssertTrue(cancel.exists, "the editor closed \(when) while its question stood", file: file, line: line)
        XCTAssertTrue(atBarHeight(cancel, road.bar), "the editor's sheet moved \(when): its Cancel stands at \(middleOf(cancel)), Settings' bar at \(road.bar.midY)", file: file, line: line)
    }

    /// Whether [item] stands at the height of [bar], within 3 pt of its middle, once a sheet has had 10 s to settle.
    private func atBarHeight(_ item: XCUIElement, _ bar: CGRect) -> Bool {
        waitUntil(10) {
            guard item.exists, let frame = (try? item.snapshot())?.frame else { return false }
            return abs(frame.midY - bar.midY) <= 3
        }
    }

    /// The middle height of [item], in the window's points, for a failure's message.
    private func middleOf(_ item: XCUIElement) -> String {
        guard item.exists, let frame = (try? item.snapshot())?.frame else { return "nowhere, as it is not there" }
        return "\(frame.midY)"
    }

    /// What the name field of the editor of the id root [root] holds.
    private func nameIn(_ root: String) -> String {
        element(root + ".name").value as? String ?? ""
    }

    /// One line in the test log for a check that held, written only while the test has had no failure.
    private func held(_ what: String) {
        if (testRun?.totalFailureCount ?? 0) == 0 {
            print("N2 sheet: \(what) ok")
        }
    }

    // MARK: - The sheet tests' helpers, copied

    /// Where [item] stands now, in the window's points; nil, with the test failed, where it is not there.
    private func frameOf(_ item: XCUIElement, _ what: String, file: StaticString = #filePath, line: UInt = #line) -> CGRect? {
        if !waitUntil(20, { item.exists }) {
            dumpTree(app, as: "sheet-no-frame")
            XCTFail("\(what) is not there, so where it stands cannot be read; \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        return (try? item.snapshot())?.frame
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
