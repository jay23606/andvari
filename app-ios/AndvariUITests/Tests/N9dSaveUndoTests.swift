import XCTest

/// The logins autofill saved by itself at unlock, on the new engine's screens: their group stays through a lock and a
/// new process until it is closed, and its undo presses take a save back in the vault. The steps outside the app (Safari
/// and the save sheet) go through the same helpers as the old screens' tests; the app's side is found by the new
/// screens' ids. Each test brings the app's state it needs itself and draws its own usernames and passwords for each
/// run, so nothing an earlier run left can stand for this one. A step the simulator cannot do is a skip with the reason.
final class N9dSaveUndoTests: UITestCase {
    /// Six digits of the time, the same width at every run, so that no run's value is the beginning of another run's.
    private let stamp = String(format: "%06ld", Int(Date().timeIntervalSince1970) % 1_000_000)

    /// iOS 26.2 and later: a changed password saved from Safari is applied at the next unlock and listed with a line
    /// that says it replaced a login's password; the group stands again after a lock and after a new process; the login
    /// holds the new password and an earlier version holds the one before; the login's undo press takes the group's line
    /// away and puts the password from before back in the login.
    func test01_AChangedPasswordSavedFromSafariOutlivesALockAndARelaunchAndItsUndoPutsTheOldOneBack() throws {
        // The heaviest test here: three launches of the app and a lock, each followed by an unlock; a walk through the
        // app's settings; a save through Safari's sheet; and the login's page opened three times, each by a search and
        // with the password's ask answered. Every wait in it ends on what it waits for, yet on a slow simulator its
        // steps alone come close to the ten minutes XCTest allows by default, so it is given fifteen.
        executionTimeAllowance = 900
        if !systemAtLeast(26, 2) {
            try skip("The save request (SupportsSavePasswordCredentials) needs iOS 26.2; this simulator runs \(systemVersion.major).\(systemVersion.minor).")
        }
        let user = Fixture.secondUser
        let changed = "Changed-" + stamp + "-Pw0B"
        let title = newSavePromptAppliedTitle
        let name = newSavePromptAppliedName(holding: user)
        var before = ""
        step("provider-on-and-no-applied-group") {
            requireNewAutoFillProvider()
            if title.exists {
                closeNewSavePromptAppliedList(user)
            }
            XCTAssertFalse(name.exists, "a line of the login stands in the applied group before it was saved; \(newSaveUndoOnShow([user]))")
        }
        step("password-before-the-save") {
            guard let itemId = openNewEntry(named: Fixture.secondItem) else { return }
            guard let read = revealNewItemPassword(itemId: itemId) else { return }
            before = read
            XCTAssertFalse(before.isEmpty, "the login's page shows no password before the save; \(newItemLifeOnShow())")
            XCTAssertNotEqual(before, changed, "the login already holds the password drawn for this run; \(newItemLifeOnShow())")
            pressNew(newItemBack, "the item page's way back")
            expectNewScreen(.vaultList, timeout: 30)
            clearField(newVaultSearchField)
        }
        if before.isEmpty { return }
        step("changed-password-saved-from-safari") {
            let offered = submitLoginAndSaveWithSavePrompt(page: "login.html", heading: "Sign in", user: user, word: changed, wordField: "Password", submit: "Sign in")
            XCTAssertTrue(offered, "iOS did not offer to update \(user)'s password in andvari; \(newFillingOnShow())")
        }
        step("applied-at-unlock-and-listed") {
            bringNewSavePromptAppBack()
            if !waitUntil(15, { title.exists && name.exists }) {
                dumpTree(app, as: "changed-password-not-applied")
                XCTFail("the app did not list the changed password as saved by autofill within 15 s of the unlock; \(newSaveUndoOnShow([user]))")
                return
            }
            let replaced = newSaveUndoReplacedLine(holding: user)
            XCTAssertTrue(replaced?.exists ?? false, "the applied line of the login does not say which login's password it replaced; \(newSaveUndoOnShow([user]))")
            let undo = newSaveUndoPress(holding: user)
            XCTAssertTrue(undo?.exists ?? false, "the applied line of the login has no undo press of its own; \(newSaveUndoOnShow([user]))")
        }
        step("group-survives-a-lock") {
            pressNew(newVaultLock, "the vault list's Lock press")
            expectNewScreen(.locked)
            reachNewVaultByAnyWay()
            if !waitUntil(15, { title.exists && name.exists }) {
                dumpTree(app, as: "applied-gone-after-lock")
                XCTFail("the applied line of the login was gone after a lock and an unlock; \(newSaveUndoOnShow([user]))")
            }
        }
        step("group-survives-a-relaunch") {
            relaunchNewAndUnlock()
            if !waitUntil(15, { title.exists && name.exists }) {
                dumpTree(app, as: "applied-gone-after-relaunch")
                XCTFail("the applied line of the login was gone after a new process was opened; \(newSaveUndoOnShow([user]))")
            }
        }
        step("new-and-earlier-password-in-the-login") {
            guard let itemId = openNewEntry(named: Fixture.secondItem) else { return }
            guard let shown = revealNewItemPassword(itemId: itemId) else { return }
            XCTAssertEqual(shown, changed, "the login does not hold the saved password; \(newItemLifeOnShow())")
            if !newHistoryLabel.exists {
                openNewItemHistory(itemId: itemId)
            }
            if !newSaveUndoVersionHolds(before, itemId: itemId) { return }
            pressNew(newItemBack, "the item page's way back")
            expectNewScreen(.vaultList, timeout: 30)
            clearField(newVaultSearchField)
            if !waitUntil(15, { title.exists && name.exists }) {
                dumpTree(app, as: "applied-gone-after-the-login")
                XCTFail("the applied line of the login was not on the vault list after the login's page was left; \(newSaveUndoOnShow([user]))")
            }
        }
        step("undone") {
            guard let undo = newSaveUndoPress(holding: user) else {
                dumpTree(app, as: "no-applied-line-to-undo")
                XCTFail("no applied line of the login stands to be undone; \(newSaveUndoOnShow([user]))")
                return
            }
            pressNew(undo, "the undo press of the login's applied line")
            if !waitUntil(15, { !name.exists && !title.exists }) {
                dumpTree(app, as: "applied-after-undo")
                XCTFail("the applied group still stands 15 s after the login's undo press; \(newSaveUndoOnShow([user]))")
                return
            }
            XCTAssertFalse(newSavePromptSaid.exists, "a line says the undo was not done; \(newSaveUndoOnShow([user]))")
        }
        step("everything-as-it-was") {
            guard let itemId = openNewEntry(named: Fixture.secondItem) else { return }
            // The page's password is read from the engine at the press that shows it; a read made while the undo was
            // still being taken in is made again, a bounded number of times.
            var again = ""
            for _ in 0..<4 {
                guard let read = revealNewItemPassword(itemId: itemId) else { break }
                again = read
                if again == before { break }
            }
            XCTAssertEqual(again, before, "the undo did not put back the password the login held before the save, the page shows \(again); \(newItemLifeOnShow())")
            pressNew(newItemBack, "the item page's way back")
            expectNewScreen(.vaultList, timeout: 30)
            clearField(newVaultSearchField)
        }
    }

    /// iOS 26.2 and later: two new logins saved from Safari before the app is next unlocked both arrive: each is queued
    /// under its own entry, both are listed in the applied group at the unlock and both stand in the vault; the group's
    /// press that undoes every login takes the group away and both logins out of the vault.
    func test02_TwoLoginsSavedBeforeOneUnlockBothArriveAndBothAreUndone() throws {
        if !systemAtLeast(26, 2) {
            try skip("The save request (SupportsSavePasswordCredentials) needs iOS 26.2; this simulator runs \(systemVersion.major).\(systemVersion.minor).")
        }
        let first = "dora" + stamp
        let second = "emil" + stamp
        let title = newSavePromptAppliedTitle
        let firstLine = newSavePromptAppliedName(holding: first)
        let secondLine = newSavePromptAppliedName(holding: second)
        step("provider-on-and-no-applied-group") {
            requireNewAutoFillProvider()
            if title.exists {
                closeNewSavePromptAppliedList(first)
            }
            XCTAssertFalse(firstLine.exists || secondLine.exists, "a line of a login drawn for this run stands before it was saved; \(newSaveUndoOnShow([first, second]))")
        }
        // The app read and emptied the queue at the unlock just made, so after two saves it holds two entries.
        var afterFirst: [String] = []
        var afterSecond: [String] = []
        step("two-saves-from-safari") {
            XCTAssertTrue(submitLoginAndSaveWithSavePrompt(page: "login.html", heading: "Sign in", user: first, word: "Dora-Passw0rd-1", wordField: "Password", submit: "Sign in"), "iOS did not offer to save \(first)'s login to andvari; \(newFillingOnShow())")
            afterFirst = newSaveUndoQueueEntries()
            XCTAssertTrue(submitLoginAndSaveWithSavePrompt(page: "login.html", heading: "Sign in", user: second, word: "Emil-Passw0rd-2", wordField: "Password", submit: "Sign in"), "iOS did not offer to save \(second)'s login to andvari; \(newFillingOnShow())")
            afterSecond = newSaveUndoQueueEntries()
        }
        // (The skip that stood here blamed one id shared by every save; the core now mints each entry's id, so a save
        // missing from the queue is a lost save and fails below, never a skip.)
        step("both-applied-at-unlock") {
            bringNewSavePromptAppBack()
            if !waitUntil(15, { title.exists && firstLine.exists && secondLine.exists }) {
                dumpTree(app, as: "not-both-applied")
                XCTFail("the app does not list both saves as saved by autofill within 15 s of the unlock; the queue after the first save: \(afterFirst.joined(separator: ", ")), after the second: \(afterSecond.joined(separator: ", ")); \(newSaveUndoOnShow([first, second]))")
            }
        }
        step("both-in-the-vault") {
            for user in [first, second] {
                searchNewVault(for: user)
                let entry = newSavePromptVaultEntry(holding: user)
                if !waitUntil(30, { entry.exists }) {
                    dumpTree(app, as: "saved-login-not-in-the-vault")
                    XCTFail("\(user)'s login is not in the vault list searched for its username; \(newItemLifeOnShow(entry))")
                }
            }
            clearField(newVaultSearchField)
            if !waitUntil(15, { title.exists && firstLine.exists && secondLine.exists }) {
                dumpTree(app, as: "applied-gone-after-search")
                XCTFail("the applied lines of the two logins were not on the vault list once its search was emptied; \(newSaveUndoOnShow([first, second]))")
            }
        }
        step("undo-all") {
            pressNew(newSaveUndoAllPress, "the applied group's press that undoes every login")
            if !waitUntil(15, { !firstLine.exists && !secondLine.exists && !title.exists }) {
                dumpTree(app, as: "applied-after-undo-all")
                XCTFail("the applied group still stands 15 s after its press that undoes every login; \(newSaveUndoOnShow([first, second]))")
                return
            }
            XCTAssertFalse(newSavePromptSaid.exists, "a line says the undo of every login was not done; \(newSaveUndoOnShow([first, second]))")
        }
        step("both-logins-gone") {
            let empty = newVaultEmptyLine
            for user in [first, second] {
                searchNewVault(for: user)
                let entry = newSavePromptVaultEntry(holding: user)
                if !waitUntil(30, { empty.exists && !entry.exists }) {
                    dumpTree(app, as: "undone-login-still-listed")
                    XCTFail("\(user)'s login still stands in the vault list searched for its username after the undo of every login; \(newItemLifeOnShow(entry))")
                }
            }
            clearField(newVaultSearchField)
        }
    }
}
