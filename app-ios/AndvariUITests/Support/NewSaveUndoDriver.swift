import XCTest

/// The undo of the logins autofill saved by itself at unlock, on the new screens: the undo press and the replaced line
/// of one login of the applied group, found by the login's username; the group's press that undoes every login; the
/// save queue's entries; an earlier version of a login found by the password it held; and what the group shows, for a
/// failure's message. The group's own lines are found by the helpers of NewSavePromptDriver.swift.
extension UITestCase {
    /// The root of the ids of the applied group's login whose username is [user], read off its line: it carries the
    /// group's mark and the login's place, which change as the group does. Nil while no line of the login stands.
    func newSaveUndoRoot(holding user: String) -> String? {
        let name = newSavePromptAppliedName(holding: user)
        guard name.exists else { return nil }
        let id = name.identifier
        guard id.hasSuffix(".name") else { return nil }
        return String(id.dropLast(".name".count))
    }

    /// The undo press of the applied group's login whose username is [user]; nil while no line of the login stands.
    func newSaveUndoPress(holding user: String) -> XCUIElement? {
        guard let root = newSaveUndoRoot(holding: user) else { return nil }
        return element(root + ".undo")
    }

    /// The line under the applied group's login whose username is [user] that names the login whose password the save
    /// replaced; nil while no line of the login stands.
    func newSaveUndoReplacedLine(holding user: String) -> XCUIElement? {
        guard let root = newSaveUndoRoot(holding: user) else { return nil }
        return element(root + ".replaced")
    }

    /// The applied group's press that undoes every login of it; its id carries the group's mark.
    var newSaveUndoAllPress: XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@",
            "vault.saves.applied.", ".undoAll"
        )).firstMatch
    }

    /// The entry files of the save queue, without the lines that say the queue's folder could not be read.
    func newSaveUndoQueueEntries() -> [String] {
        newSavePromptQueueFiles().filter { $0.hasPrefix("q-") && $0.hasSuffix(".json") }
    }

    /// What is on show, for a failure of a step of the applied group: the screen and the group as
    /// newSavePromptOnShow says them for the first of [users]; for every one of [users], its line, its undo press and
    /// whether the line of the login it replaced stands; and the press that undoes every login.
    func newSaveUndoOnShow(_ users: [String]) -> String {
        var parts = [newSavePromptOnShow(users.first)]
        for user in users.dropFirst() {
            let line = newSavePromptAppliedName(holding: user)
            parts.append(line.exists ? "the applied line of \(user) reads: " + line.label : "no applied line of \(user)")
        }
        for user in users {
            guard let root = newSaveUndoRoot(holding: user) else { continue }
            let undo = element(root + ".undo")
            parts.append(undo.exists ? "the undo press of \(user) stands, " + (undo.isEnabled ? "enabled" : "drawn off") : "no undo press of \(user)")
            parts.append("the line of the login \(user)'s save replaced " + (element(root + ".replaced").exists ? "stands" : "is not there"))
        }
        let all = newSaveUndoAllPress
        parts.append(all.exists ? "the press that undoes every login stands, " + (all.isEnabled ? "enabled" : "drawn off") : "no press that undoes every login")
        return parts.joined(separator: "; ")
    }

    /// On the page of the item [itemId] with its earlier versions open: each version's password shown by its press, in
    /// turn, the ask answered with [password] where it asks, until one reads [word]. Nothing is restored. False after a
    /// failure: no version holds a password, a password was not shown, or none holds [word].
    @discardableResult
    func newSaveUndoVersionHolds(_ word: String, itemId: String, answering password: String = Fixture.password, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let prefix = "vault.item.history."
        let marker = ".password.show."
        let shows = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@ AND identifier CONTAINS %@", prefix, marker))
        if !waitUntil(30, { shows.firstMatch.exists }) {
            dumpTree(app, as: "save-undo-no-version-password")
            XCTFail("no earlier version of the login offers a password to show within 30 s; \(newItemLifeOnShow(newHistoryEmpty))", file: file, line: line)
            return false
        }
        var ids: [String] = []
        for press in shows.allElementsBoundByIndex.prefix(12) where !ids.contains(press.identifier) {
            ids.append(press.identifier)
        }
        var looked: [String] = []
        for id in ids {
            guard id.hasSuffix(marker + itemId), let cut = id.range(of: marker) else { continue }
            let root = String(id[..<cut.lowerBound])
            let rev = String(root.dropFirst(prefix.count))
            guard !rev.isEmpty, rev.allSatisfy(\.isNumber) else { continue }
            let hide = element(root + ".password.hide." + itemId)
            pressNew(element(id), "the press that shows the password of the earlier version \(rev)", file: file, line: line)
            // The press asks unless a yes of the last 30 s still stands, so the ask is answered only where it comes.
            guard answerNewAsk(with: password, at: "the press that shows the password of the earlier version \(rev)", required: false, until: { hide.exists }, file: file, line: line) else {
                return false
            }
            if !waitUntil(15, { hide.exists }) {
                dumpTree(app, as: "save-undo-version-password-not-shown")
                XCTFail("the password of the earlier version \(rev) was not shown within 15 s of its press; \(newItemLifeOnShow())", file: file, line: line)
                return false
            }
            if element(root + ".password.value").label == word { return true }
            looked.append(rev)
        }
        dumpTree(app, as: "save-undo-no-version-holds-the-word")
        XCTFail("none of the earlier versions shown (\(looked.joined(separator: ", "))) holds the password the login held before the save; \(newItemLifeOnShow())", file: file, line: line)
        return false
    }
}
