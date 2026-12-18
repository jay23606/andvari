import XCTest

/// iOS's own offer to keep a password just typed (the Passwords app's) does not come after andvari takes one: after a
/// fresh sign-in, after the master password typed to turn two-step sign-in off, after a new login is saved and after that
/// login is saved again with a new password typed into its editor, and after a backup export is saved with a passphrase.
/// Every wait of these tests answers the system's alerts, that offer among them, so a wait would hide it: from the moment
/// each case counts from, the offer is looked for every 0.3 s for 8 s, with nothing in between that waits. An offer seen
/// fails the case, saying after what and after how many seconds it came, and is then answered so that the case goes on
/// and leaves the account as it found it; where none came, a line that starts with N9j: says so in the test log.
///
/// Nor does the bar over the keyboard offer a stored password or a one-time code over a field that takes a secret (the
/// lock screen's master password, a new login's password in its editor, the app's own ask for the master password and
/// the export's passphrase). Each field is given the keyboard and the bar is read for a few seconds; a line that starts
/// with N9j: says what it held, and a picture of the screen is kept under the field's name. And a username that is not
/// an email is saved exactly as it was typed. Each test starts the app anew and ends on the vault list.
final class N9jNoPasswordOfferTests: UITestCase {
    /// How long each case looks for the offer, from the moment it counts from.
    private let watchSeconds: TimeInterval = 8

    /// The key of a two-step setup whose Verify was pressed and whose turning off has not ended: the account all tests
    /// share must not be left asking for a code, so the end of the test turns it off where the test could not.
    private var twoStepKeyLeftOn: String?

    override func tearDown() {
        if let key = twoStepKeyLeftOn {
            twoStepKeyLeftOn = nil
            restoreNewTwoStepOff(key: key)
        }
        super.tearDown()
    }

    /// No offer after a fresh sign-in (not an unlock), counted from the moment the sign-in screen goes.
    func test01_NoOfferToKeepAPasswordAfterAFreshSignIn() {
        launchNewScreens()
        step("first-screen") {
            // Signed out where the app is signed in, so that the way to the vault list goes through the sign-in.
            reachNewFirstRun()
        }
        step("signed-in") {
            var watched = false
            reachNewVault(afterSignIn: {
                watched = true
                self.watchForOffer(after: "a fresh sign-in", since: Date())
            })
            XCTAssertTrue(watched, "the way to the vault list met no sign-in screen, so no fresh sign-in was watched; on show: \(newScreenOnShow())")
        }
    }

    /// No offer after the master password is typed to turn two-step sign-in off, counted from the Turn off press. Two-step
    /// sign-in is set up and turned on first, and it is off again at the end.
    func test02_NoOfferToKeepAPasswordAfterTwoStepIsTurnedOff() {
        var key = ""
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("two-step-on") {
            openNewSettingsPage()
            if !openNewTwoStepCard() { return }
            guard let shown = startNewTwoStep() else { return }
            key = shown
            twoStepKeyLeftOn = key
            if !confirmNewTwoStep(key: key) { return }
        }
        if key.isEmpty { return }
        step("turned-off") {
            if turnTwoStepOffWatched(key: key) {
                twoStepKeyLeftOn = nil
            }
            XCTAssertTrue(newTwoStepTurnOnField.exists, "two-step sign-in did not turn off; \(newFeatureOnShow(newTwoStepTurnOn))")
        }
        step("back-to-list") {
            if !expectNewFeatureRow(newTwoStepClose, "the two-step card's Close press") { return }
            pressNew(newTwoStepClose, "the two-step card's Close press")
            if !waitUntil(30, { self.newTwoStepOpen.exists && !self.newTwoStepState.exists }) {
                dumpTree(app, as: "two-step-card-not-closed")
                XCTFail("the two-step card did not close within 30 s of its Close press; \(newFeatureOnShow(newTwoStepState))")
                return
            }
            leaveNewSettingsPage()
        }
    }

    /// No offer after a new login is saved, counted from its Save press, nor after that login is saved again with a new
    /// password typed into its editor, counted from the editor's Save press.
    func test03_NoOfferToKeepAPasswordAfterALoginIsSavedNewAndWithANewPassword() {
        // Drawn at the test's start, so that a retry of the test on the same instance gets a name of its own.
        let stamp = newRunStamp()
        let name = "No Offer " + stamp
        let first = "Nf5-" + stamp + "-gT2k"
        let changed = "Ch8-" + stamp + "-wZ4r"
        var itemId = ""
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("new-login-saved") {
            saveNewLoginWatched(named: name, user: "nora", typed: first)
            XCTAssertTrue(newVaultListShows(name, listed: true), "the new login is not in the vault list; \(newItemLifeOnShow(newVaultEntry(named: name)))")
        }
        step("edited-login-saved") {
            guard let opened = openNewEntry(named: name) else { return }
            itemId = opened
            guard let root = openNewItemEditor(itemId: itemId) else { return }
            // The editor's field of a password the login holds stands empty; a password typed there replaces it.
            let field = element(root + ".password")
            reachNewRow(field)
            clearField(field)
            enter(changed, into: field, what: "the editor's password field")
            pressNew(element(root + ".save"), "the editor's save press")
            watchForOffer(after: "the save press of a login whose password was changed in its editor", since: Date())
            let said = element(root + ".said")
            let closed = waitUntil(30) { self.currentNewScreen() == .itemPage || said.exists }
            if said.exists {
                dumpTree(app, as: "edit-not-saved")
                XCTFail("the editor's save was not done; \(newItemLifeOnShow(said))")
                return
            }
            XCTAssertTrue(closed, "the item's page did not come back within 30 s of the editor's save; \(newItemLifeOnShow())")
        }
        if itemId.isEmpty { return }
        step("new-password-kept") {
            guard let shown = revealNewItemPassword(itemId: itemId) else { return }
            XCTAssertEqual(shown, changed, "the login's page does not show the password typed into its editor; \(newItemLifeOnShow())")
            pressNew(newItemBack, "the item page's way back")
            expectNewScreen(.vaultList, timeout: 30)
        }
    }

    /// No offer after a backup export is saved with a passphrase: counted from the export's Save press, through the
    /// system's sheet to save the file (cancelled, as the file is not what the case is about) until 8 s after that sheet
    /// went; then again for 8 s from the press that closes the export, as its passphrase fields leave the screen.
    func test04_NoOfferToKeepAPasswordAfterABackupIsSavedWithAPassphrase() {
        let phrase = "Bk6-" + newRunStamp() + "-wQ3n-Zr8d"
        let phraseField = element("vault.export.passphrase")
        var savedAt = Date()
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("export-open") {
            openNewSettingsPage()
            pressNew(element("vault.settings.backup.backup"), "the Settings press that exports a backup")
            // Every export asks for the master password as it opens.
            if !answerNewAsk(with: Fixture.password, at: "the export's opening", required: true, until: { false }) { return }
            expectNewFeatureRow(phraseField, "the export's passphrase field")
        }
        step("saved") {
            let again = element("vault.export.passphrase.again")
            reachNewRow(phraseField)
            clearField(phraseField)
            enter(phrase, into: phraseField, what: "the export's passphrase field")
            reachNewRow(again)
            clearField(again)
            enter(phrase, into: again, what: "the export's second passphrase field")
            pressNew(element("vault.export.save"), "the export's Save press")
            savedAt = Date()
            watchThroughFileSheet(since: savedAt)
        }
        step("export-closed") {
            // The press's own waits answer the system's alerts before its tap: one look first, with nothing that waits.
            offerUp(after: "the export's Save press", since: savedAt)
            pressNew(element("vault.export.cancel"), "the export's Cancel press")
            watchForOffer(after: "the press that closed the export with its passphrase fields", since: Date())
            if !waitUntil(30, { !phraseField.exists }) {
                dumpTree(app, as: "export-not-closed")
                XCTFail("the export still stood 30 s after its Cancel press; \(exportOnShow())")
                return
            }
            leaveNewSettingsPage()
        }
    }

    /// The bar over the keyboard of the master password offers no stored password and no one-time code: the lock
    /// screen's password field, the vault locked by the Lock press of Settings. The vault is then opened again with the
    /// master password.
    func test05_TheKeyboardBarOverTheMasterPasswordOffersNoPasswordAndNoCode() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("lock-screen-keys") {
            openNewSettingsPage()
            lockNewFromSettings()
            // A field under the system's Face ID sheet never takes the keyboard: the lock screen is let settle first.
            waitUntil(20) { self.newLockIsLive }
            readKeyboardBar(over: newLockPasswordField, "the lock screen's master password", picture: "lock-password")
        }
        step("vault-again") {
            reachNewVault()
        }
    }

    /// The bar over the keyboard of a login's password in its editor offers no stored password and no one-time code: the
    /// password field of a new login's editor, with nothing typed. The editor is then left unsaved.
    func test06_TheKeyboardBarOverALoginsPasswordInItsEditorOffersNoPasswordAndNoCode() {
        var root = ""
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("editor-keys") {
            guard let opened = openNewLoginForm() else { return }
            root = opened
            readKeyboardBar(over: element(root + ".password"), "a new login's password in its editor", picture: "editor-password")
        }
        if root.isEmpty { return }
        step("back-to-list") {
            leaveNewEditor()
            expectNewScreen(.vaultList, timeout: 30)
        }
    }

    /// The bar over the keyboard offers no stored password and no one-time code over the app's own ask for the master
    /// password, which every export opens with, nor over the export's passphrase. The export is then closed unsaved.
    func test07_TheKeyboardBarOverTheAskAndTheExportPassphraseOffersNoPasswordAndNoCode() {
        let phraseField = element("vault.export.passphrase")
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("ask-keys") {
            openNewSettingsPage()
            pressNew(element("vault.settings.backup.backup"), "the Settings press that exports a backup")
            // The ask stands on purpose while its field has the keyboard; the next step answers it.
            holdAskWatch()
            defer { releaseAskWatch() }
            readKeyboardBar(over: newAskField, "the app's own ask for the master password", picture: "ask-password")
        }
        step("export-keys") {
            if !answerNewAsk(with: Fixture.password, at: "the export's opening", required: true, until: { false }) { return }
            if !expectNewFeatureRow(phraseField, "the export's passphrase field") { return }
            readKeyboardBar(over: phraseField, "the export's passphrase", picture: "export-passphrase")
        }
        step("export-closed") {
            pressNew(element("vault.export.cancel"), "the export's Cancel press")
            if !waitUntil(30, { !phraseField.exists }) {
                dumpTree(app, as: "export-not-closed")
                XCTFail("the export still stood 30 s after its Cancel press; \(exportOnShow())")
                return
            }
            leaveNewSettingsPage()
        }
    }

    /// A username that is not an email keeps what was typed: a new login saved with the username rowan-k, its Save press
    /// watched for the offer as a new login's is above, shows exactly that username on its page, with no correction,
    /// capital or suggestion put in its place.
    func test08_AUsernameThatIsNotAnEmailIsSavedAsTyped() {
        // Drawn at the test's start, so that a retry of the test on the same instance gets a name of its own.
        let stamp = newRunStamp()
        let name = "Plain Username " + stamp
        let user = "rowan-k"
        let typed = "Rk7-" + stamp + "-pW3s"
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("new-login-saved") {
            saveNewLoginWatched(named: name, user: user, typed: typed)
            XCTAssertTrue(newVaultListShows(name, listed: true), "the new login is not in the vault list; \(newItemLifeOnShow(newVaultEntry(named: name)))")
        }
        step("username-kept") {
            if openNewEntry(named: name) == nil { return }
            let shown = element("vault.item.username.value")
            require(shown, "the login page's username")
            XCTAssertEqual(shown.label, user, "the login's page does not show the username exactly as it was typed; \(newItemLifeOnShow())")
            pressNew(newItemBack, "the item page's way back")
            expectNewScreen(.vaultList, timeout: 30)
        }
    }

    // MARK: - The watch

    /// One look for iOS's offer to keep a password, in the places systemSavePromptUp looks, with nothing that waits. Where
    /// it is up, the case fails, saying after [what] and how long after [start] it was seen, and the offer is answered so
    /// that the case goes on. True when it was up.
    @discardableResult
    private func offerUp(after what: String, since start: Date) -> Bool {
        guard systemSavePromptUp else { return false }
        let took = String(format: "%.1f", Date().timeIntervalSince(start))
        // The failure is kept and the case goes on, so that what the case changed is put back by its own steps.
        let before = continueAfterFailure
        continueAfterFailure = true
        XCTFail("iOS offered to keep a password \(took) s after \(what)")
        answerSystemAlerts()
        continueAfterFailure = before
        return true
    }

    /// The offer looked for every 0.3 s from [start] until [watchSeconds] later, with nothing that waits: every wait of
    /// these tests answers the system's alerts, and would answer the offer unseen. Where none came, one line that starts
    /// with N9j: says so in the test log.
    private func watchForOffer(after what: String, since start: Date) {
        let end = start.addingTimeInterval(watchSeconds)
        while true {
            if offerUp(after: what, since: start) { return }
            if Date() >= end { break }
            Thread.sleep(forTimeInterval: 0.3)
        }
        print("N9j: no offer to keep a password within \(Int(watchSeconds)) s after \(what)")
    }

    /// The typing of turnNewTwoStepOff and its Turn off press, the offer then watched for from the press before the end
    /// of Turn off is waited for. Tried twice at most, each time with a code of its own; true once two-step sign-in is off.
    private func turnTwoStepOffWatched(key: String) -> Bool {
        let field = newTwoStepOffPasswordField
        let codeField = newTwoStepOffCodeField
        let press = newTwoStepTurnOff
        for attempt in 1...2 {
            if !waitUntil(30, { field.exists && codeField.exists && press.exists }) {
                dumpTree(app, as: "no-two-step-turn-off")
                XCTFail("the two-step card's password field, code field and Turn off press did not all stand within 30 s; \(newFeatureOnShow(press))")
                return false
            }
            reachNewRow(field)
            clearField(field)
            enter(Fixture.password, into: field, what: "the two-step card's password field of Turn off")
            reachNewRow(codeField)
            clearField(codeField)
            // The code is made only now, at the start of a fresh step, so that the slow typing does not make it too old.
            Thread.sleep(forTimeInterval: Double(Authenticator.secondsLeft + 1))
            guard let code = Authenticator.code(base32: key) else {
                XCTFail("no code can be made from the setup's key \(key); \(newFeatureOnShow())")
                return false
            }
            enter(code, into: codeField, what: "the two-step card's code field of Turn off")
            pressNew(press, "the two-step card's Turn off press")
            watchForOffer(after: "the two-step Turn off press with the master password typed", since: Date())
            if waitUntil(60, { self.newTwoStepTurnOnField.exists }) { return true }
            print("feature: two-step sign-in was still on 60 s after Turn off, try \(attempt) of 2; \(newFeatureOnShow(newTwoStepSaid))")
        }
        dumpTree(app, as: "two-step-not-off")
        XCTFail("two-step sign-in did not turn off at two codes in turn; \(newFeatureOnShow(newTwoStepSaid))")
        return false
    }

    /// The typing of addNewLogin into a new login's editor and its Save press, the offer then watched for from the press
    /// before the editor's close is waited for.
    private func saveNewLoginWatched(named name: String, user: String, typed: String) {
        pressNewInMenu(of: element("vault.new"), "vault.new.login", words: "New login", "the New menu's New login")
        expectNewScreen(.itemEditor)
        let nameField = app.textFields.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@", "vault.item.new.", ".name")).firstMatch
        require(nameField, "the new login's name field")
        // Every id of the editor carries its number: the other fields and the save are found under the name's root.
        let root = String(nameField.identifier.dropLast(".name".count))
        let userField = element(root + ".username")
        let field = element(root + ".password")
        let save = element(root + ".save")
        if !waitUntil(20, { userField.exists && field.exists && save.exists }) {
            dumpTree(app, as: "new-login-fields-missing")
            XCTFail("the new login's username field, password field and save press did not all stand within 20 s; \(newItemLifeOnShow())")
            return
        }
        enter(name, into: nameField, what: "the new login's name field")
        enter(user, into: userField, what: "the new login's username field")
        reachNewRow(field)
        enter(typed, into: field, what: "the new login's password field")
        pressNew(save, "the new login's save press")
        watchForOffer(after: "the save press of a new login", since: Date())
        let said = element(root + ".said")
        let closed = waitUntil(30) { self.currentNewScreen() == .vaultList || said.exists }
        if said.exists {
            dumpTree(app, as: "new-login-not-saved")
            XCTFail("the new login was not saved; \(newItemLifeOnShow(said))")
            return
        }
        XCTAssertTrue(closed, "the new login's editor did not close within 30 s of its save; \(newItemLifeOnShow())")
    }

    /// The Cancel or Close of a sheet of the system's, such as the one that saves a file: every press of the app's own
    /// rows and of its ask carries an id of its own, and none of those is taken.
    private var systemSheetCancel: XCUIElement {
        app.buttons.matching(NSPredicate(format: "label IN {'Cancel', 'Close'} AND NOT (identifier BEGINSWITH 'vault.') AND NOT (identifier BEGINSWITH 'ask.')")).firstMatch
    }

    /// From the export's Save press [start]: the offer looked for every 0.3 s with nothing that waits, while the file is
    /// made and the system's sheet to save it comes. That sheet is cancelled where it stands, and the looks go on until
    /// [watchSeconds] after it has gone, for at most 150 s in all. A sheet that never came, or never went, fails the case.
    private func watchThroughFileSheet(since start: Date) {
        let deadline = start.addingTimeInterval(150)
        var seen = false
        var goneAt: Date?
        while true {
            if offerUp(after: "the export's Save press", since: start) { return }
            let now = Date()
            let cancel = systemSheetCancel
            if cancel.exists {
                seen = true
                goneAt = nil
                if safelyHittable(cancel) { tapWhereItIs(cancel, in: app) }
            } else if seen && goneAt == nil {
                goneAt = now
            }
            if let goneAt, now >= goneAt.addingTimeInterval(watchSeconds) {
                print("N9j: no offer to keep a password from the export's Save press to \(Int(watchSeconds)) s after the system's sheet to save the file went")
                return
            }
            if now >= deadline {
                dumpTree(app, as: "export-file-sheet")
                let what = seen ? "the system's sheet to save the file still stood" : "no system sheet to save the file came"
                XCTFail("\(what) 150 s after the export's Save press; \(exportOnShow())")
                return
            }
            Thread.sleep(forTimeInterval: 0.3)
        }
    }

    /// What the export's page says, for a failure: its error line, where one stands.
    private func exportOnShow() -> String {
        let error = element("vault.export.error")
        if error.exists { return "the export says: " + error.label }
        return "the export draws no error line; on show: " + newScreenOnShow()
    }

    // MARK: - The bar over the keyboard

    /// How long the bar over the keyboard is read once its field has the keyboard: the system fills the bar a moment
    /// after the keyboard comes.
    private let barSeconds: TimeInterval = 3

    /// [field] given the keyboard, and the bar over the keyboard read for [barSeconds]. A line that starts with N9j: says
    /// what the bar held over [what], a picture of the screen with the keyboard is kept as keyboard-bar-[picture], and the
    /// case fails where the bar offers a stored password or a one-time code; that failure is kept and the case goes on,
    /// so that the screen is left by the case's own steps. Where no bar is found the case does not fail: the line says
    /// so, and the trees are kept to show where the bar lives.
    private func readKeyboardBar(over field: XCUIElement, _ what: String, picture: String) {
        if !focusNewHiddenField(field, what) { return }
        // The keyboard takes a moment to come; where it never comes, the bar is still looked for.
        waitUntil(10) { self.app.keyboards.firstMatch.exists }
        let held = keyboardBarLabels()
        shot("keyboard-bar-" + picture)
        guard let seen = held else {
            print("N9j: keyboard bar over \(what): not found")
            dumpTree(app, as: "keyboard-bar-" + picture)
            dumpTree(springboard, as: "keyboard-bar-" + picture + "-springboard")
            return
        }
        print("N9j: keyboard bar over \(what): " + (seen.isEmpty ? "none" : seen.joined(separator: " | ")))
        var offers: [String] = []
        let passwords = seen.filter { offersStoredPassword($0) }
        if !passwords.isEmpty { offers.append("a stored password (" + passwords.joined(separator: " | ") + ")") }
        let codes = seen.filter { offersCode($0) }
        if !codes.isEmpty { offers.append("a one-time code (" + codes.joined(separator: " | ") + ")") }
        if offers.isEmpty { return }
        let before = continueAfterFailure
        continueAfterFailure = true
        XCTFail("the bar over the keyboard of \(what) offers " + offers.joined(separator: " and "))
        continueAfterFailure = before
    }

    /// The labels of every element inside the bar over the keyboard (the SystemInputAssistantView keyboardTop measures),
    /// read every 0.5 s for [barSeconds], each one kept once in the order it was first read; nil where no read found the
    /// bar.
    private func keyboardBarLabels() -> [String]? {
        let bar = app.otherElements.matching(identifier: "SystemInputAssistantView").firstMatch
        let end = Date().addingTimeInterval(barSeconds)
        var found = false
        var seen: [String] = []
        while true {
            if bar.exists, let snapshot = try? bar.snapshot() {
                found = true
                for label in barLabels(inside: snapshot) where !seen.contains(label) {
                    seen.append(label)
                }
            }
            if Date() >= end { break }
            Thread.sleep(forTimeInterval: 0.5)
        }
        return found ? seen : nil
    }

    /// The labels of the elements inside [snapshot], not its own, in the order they stand, each with its spaces and line
    /// breaks made single spaces; the empty ones are left out. At most 500 elements are read.
    private func barLabels(inside snapshot: XCUIElementSnapshot) -> [String] {
        var labels: [String] = []
        var pending: [XCUIElementSnapshot] = snapshot.children.reversed()
        var visited = 0
        while let next = pending.popLast(), visited < 500 {
            visited += 1
            let label = next.label.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
            if !label.isEmpty { labels.append(label) }
            pending.append(contentsOf: next.children.reversed())
        }
        return labels
    }

    /// A label of the bar that offers a stored password: one that names a password, the Passwords app or AutoFill.
    private func offersStoredPassword(_ label: String) -> Bool {
        let lower = label.lowercased()
        return lower.contains("password") || lower.contains("autofill") || lower.contains("keychain")
    }

    /// A label of the bar that offers a one-time code: one of 4 to 8 digits, spaces aside, or with a word of 4 to 8
    /// digits in it, or one that names a code from Messages.
    private func offersCode(_ label: String) -> Bool {
        if label.lowercased().contains("messages") { return true }
        if isCodeWord(label.filter { !$0.isWhitespace }) { return true }
        return label.split(separator: " ").contains { isCodeWord($0) }
    }

    /// 4 to 8 digits and nothing else.
    private func isCodeWord<Text: StringProtocol>(_ text: Text) -> Bool {
        (4...8).contains(text.count) && text.allSatisfy { $0.isASCII && $0.isNumber }
    }
}
