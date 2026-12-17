import XCTest

/// The new screens' twins of the helpers the save tests use (SystemDriver.swift): the save queue's files in the App
/// Group the app under test is entitled to, a login submitted in Safari and saved to andvari, the app brought back to its
/// open vault so that it takes the save, and the vault list's group of the logins autofill saved by itself, found by its
/// ids. Each failure says what was on show: the new screen, which of the groups of saves stand, and the queue's files.
extension UITestCase {
    /// The App Group the app and its AutoFill extension share (IosHostChoices.APP_GROUP).
    var newSavePromptAppGroup: String { "group.com.andvaripass.app" }

    /// The save queue's folder inside that group's container: the app's own folder in it, then its saves.
    var newSavePromptQueueFolder: String { "ovh/saves" }

    /// The title of the group of the logins autofill saved by itself at unlock.
    var newSavePromptAppliedTitle: XCUIElement { element("vault.saves.applied.title") }

    /// The title of the group of the logins to check before they are saved.
    var newSavePromptPendingTitle: XCUIElement { element("vault.saves.pending.title") }

    /// The line that says a save, a discard or an undo of the list was not done.
    var newSavePromptSaid: XCUIElement { element("vault.saves.pending.said") }

    /// The applied group's line of the login whose username is [user]. Its id carries the list's mark and the login's
    /// place, which the test does not know: it is told by the id's start and end, and by the username in its label.
    func newSavePromptAppliedName(holding user: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@ AND label CONTAINS %@",
            "vault.saves.applied.", ".name", user
        )).firstMatch
    }

    /// The pending group's line of the login whose username is [user], for a failure's message.
    func newSavePromptPendingName(holding user: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@ AND label CONTAINS %@",
            "vault.saves.pending.", ".name", user
        )).firstMatch
    }

    /// The press that closes the applied group; its id carries the list's mark.
    var newSavePromptAppliedDone: XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@",
            "vault.saves.applied.", ".done"
        )).firstMatch
    }

    /// The vault list's entry whose label holds [user]: an entry's label is its name, then its second line, which for a
    /// login is its username.
    func newSavePromptVaultEntry(holding user: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND label CONTAINS %@",
            "vault.items.", user
        )).firstMatch
    }

    /// What is on show, for a failure of a save step: the screen, which of the groups of saves stand, the lines of the
    /// login [user] in them, the line said about the list, and the save queue's files.
    func newSavePromptOnShow(_ user: String? = nil) -> String {
        var parts = ["on show: " + newScreenOnShow()]
        parts.append("the applied group's title " + (newSavePromptAppliedTitle.exists ? "stands" : "is not there"))
        parts.append("the pending group's title " + (newSavePromptPendingTitle.exists ? "stands" : "is not there"))
        if let user {
            let applied = newSavePromptAppliedName(holding: user)
            let pending = newSavePromptPendingName(holding: user)
            parts.append(applied.exists ? "the applied line of the login reads: " + applied.label : "no applied line of the login")
            parts.append(pending.exists ? "the pending line of the login reads: " + pending.label : "no pending line of the login")
        }
        if newSavePromptSaid.exists {
            parts.append("the line said about the list reads: " + newSavePromptSaid.label)
        }
        parts.append("the save queue holds: " + newSavePromptQueueFiles().joined(separator: ", "))
        return parts.joined(separator: "; ")
    }

    /// Twin of saveQueueFiles: the entry files of the save queue (`q-<id>.json`) in the app's App Group, read from the
    /// simulator's disk; the runner is a simulator process and the containers are plain directories there. Diagnostics
    /// only; nothing is changed.
    func newSavePromptQueueFiles() -> [String] {
        let fm = FileManager.default
        // The runner's home is <device>/data/Containers/Data/Application/<id>; the groups are in …/Containers/Shared/AppGroup.
        let containers = URL(fileURLWithPath: NSHomeDirectory()).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let groups = containers.appendingPathComponent("Shared/AppGroup", isDirectory: true)
        guard let dirs = try? fm.contentsOfDirectory(at: groups, includingPropertiesForKeys: nil) else { return ["(no App Group directory at \(groups.path))"] }
        for dir in dirs {
            let meta = NSDictionary(contentsOf: dir.appendingPathComponent(".com.apple.mobile_container_manager.metadata.plist"))
            guard (meta?["MCMMetadataIdentifier"] as? String) == newSavePromptAppGroup else { continue }
            let saves = dir.appendingPathComponent(newSavePromptQueueFolder, isDirectory: true)
            let names = (try? fm.contentsOfDirectory(atPath: saves.path)) ?? []
            return names.filter { $0.hasPrefix("q-") && $0.hasSuffix(".json") }.sorted()
        }
        return ["(the App Group's container was not found)"]
    }

    /// Twin of submitLoginAndSaveToAndvari: submit a login on the test site and answer iOS's offer to save it with
    /// andvari; the queue's files before and after are kept in the test's activities. False when no offer came.
    func submitLoginAndSaveWithSavePrompt(page: String, heading: String, user: String, word: String, wordField: String, submit: String) -> Bool {
        let before = newSavePromptQueueFiles()
        openInSafari(Fixture.siteOrigin + "/" + page, heading: heading)
        typeInPage(user, field: webField("Username"), heading: heading)
        typeInPage(word, field: safari.webViews.secureTextFields[wordField], heading: heading)
        let keyboardDone = safari.buttons.matching(NSPredicate(format: "label == 'Done'")).firstMatch
        if keyboardDone.exists { tapWhereItIs(keyboardDone, in: safari) }
        safari.webViews.buttons[submit].firstMatch.tap()
        // A new login: "Save Password?" with a button per provider. A changed one: "Update Password?", which goes
        // to the provider that holds the login.
        let save = safari.alerts.buttons["andvari"]
        let update = safari.alerts["Update Password?"].buttons["Update"]
        if !waitUntil(12, { save.exists || update.exists }) {
            dumpEverything("no-save-offer")
            return false
        }
        shot("save-offer")
        if save.exists { save.tap() } else { update.tap() }
        // The AutoFill extension runs for Safari, and the next save starts by ending Safari: an extension still
        // sealing this login then dies before it writes, and the save is lost (round 88, N9d test02's first try: the
        // queue still empty 4 s after the press, Safari ended 0.04 s later, the app at its unlock listing only the
        // second login). So this waits for the queue to hold an entry it did not hold before, up to 30 s; a save
        // that never lands is named in the activities and the caller's own checks fail on what is missing.
        // Only entry names count: when the App Group cannot be read the reader returns a sentence, never a new entry.
        let isEntry = { (name: String) in name.hasPrefix("q-") && name.hasSuffix(".json") }
        // After the choice iOS can ask once more: a second "Save Password?" with andvari's icon and its own Not Now and
        // Save. The login goes to the extension only once that Save is pressed: on one simulator run the alert stood
        // unanswered for the whole 30 s and the queue stayed empty, while on the next try no second alert came and the
        // entry landed about 4 s after the choice. A person presses that Save; so does this, once, and the wait goes on.
        // The choice's own alert has no Save: a press labelled Save in an alert is this second one.
        let confirm = safari.alerts.buttons.matching(NSPredicate(format: "label == 'Save'")).firstMatch
        var confirmed = false
        var after = newSavePromptQueueFiles()
        let landed = waitUntil(30, {
            after = self.newSavePromptQueueFiles()
            if after.contains(where: { isEntry($0) && !before.contains($0) }) { return true }
            if !confirmed && self.safelyHittable(confirm) {
                confirmed = true
                self.shot("save-confirm")
                self.tapWhereItIs(confirm, in: self.safari)
            }
            return false
        })
        XCTContext.runActivity(named: "save queue before \(user): \(before.joined(separator: ", ")); after: \(after.joined(separator: ", "))\(confirmed ? "; iOS asked again and its Save was pressed" : "")\(landed ? "" : "; NO new entry within 30 s of the press")") { _ in }
        if !landed {
            // What Safari shows then: the extension's page saying the login was not kept, an offer still standing.
            dumpTree(safari, as: "save-never-landed")
        }
        return true
    }

    /// The app in front again and at its open vault, which is where it takes what the queue holds: the process that
    /// left, activated, or a new one on the new screens where iOS ended it; then the lock screen opened by a face or
    /// the master password.
    func bringNewSavePromptAppBack(file: StaticString = #filePath, line: UInt = #line) {
        app.activate()
        if !waitUntil(15, { self.app.state == .runningForeground }) {
            launchNewScreens()
        }
        dismissLeftoverSystemSheets()
        reachNewVaultByAnyWay(file: file, line: line)
    }

    /// Close the applied group by its own press and wait for its title to go; a group that stays fails the test.
    func closeNewSavePromptAppliedList(_ user: String? = nil, file: StaticString = #filePath, line: UInt = #line) {
        let title = newSavePromptAppliedTitle
        pressNew(newSavePromptAppliedDone, "the applied group's closing press", file: file, line: line)
        if !waitUntil(15, { !title.exists }) {
            dumpTree(app, as: "applied-saves-stayed")
            XCTFail("the applied group still stands 15 s after its closing press; \(newSavePromptOnShow(user))", file: file, line: line)
        }
    }
}
