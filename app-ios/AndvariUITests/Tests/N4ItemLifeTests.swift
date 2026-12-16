import XCTest

/// An item's life on the new engine's screens (a Debug build started with the new screens' argument): the Trash, where a
/// deleted login waits to be restored or deleted for good, and the earlier versions of a login, one of which can be
/// restored. Each test starts the app anew, reaches the open vault list by its own way, adds the login it works on under
/// a name of its own for each run, and ends on the vault list.
final class N4ItemLifeTests: UITestCase {
    /// A deleted login leaves the list and stands in the Trash; restored there, it stands in the list again; deleted
    /// again and deleted for good in the Trash, it stands neither in the Trash nor in the list.
    func test01_ADeletedLoginIsRestoredFromTheTrashThenDeletedForGood() {
        // Drawn at the test's start, so that a retry of the test on the same instance gets a name of its own.
        let stamp = newRunStamp()
        let name = "Life Trash " + stamp
        let typed = "Tr9-" + stamp + "-wK4p"
        var itemId = ""
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("login-added") {
            addNewLogin(named: name, user: "tom", password: typed)
            XCTAssertTrue(newVaultListShows(name, listed: true), "the new login is not in the vault list; \(newItemLifeOnShow(newVaultEntry(named: name)))")
        }
        step("deleted") {
            guard let opened = openNewEntry(named: name) else { return }
            itemId = opened
            deleteNewItemOnShow(itemId: itemId)
            XCTAssertTrue(newVaultListShows(name, listed: false), "the deleted login still stands in the vault list; \(newItemLifeOnShow(newVaultEntry(named: name)))")
        }
        if itemId.isEmpty { return }
        step("in-the-trash") {
            openNewTrash()
            expectNewTrashRow(of: itemId, named: name, "the deleted login")
        }
        step("restored") {
            restoreNewFromTrash(itemId: itemId)
            leaveNewTrash()
            XCTAssertTrue(newVaultListShows(name, listed: true), "the restored login is not back in the vault list; \(newItemLifeOnShow(newVaultEntry(named: name)))")
        }
        step("deleted-again") {
            // The item's id is read off its page again, so the steps after this one act on the item as it now stands.
            guard let opened = openNewEntry(named: name) else { return }
            itemId = opened
            deleteNewItemOnShow(itemId: itemId)
            XCTAssertTrue(newVaultListShows(name, listed: false), "the login deleted again still stands in the vault list; \(newItemLifeOnShow(newVaultEntry(named: name)))")
        }
        step("deleted-for-good") {
            openNewTrash()
            expectNewTrashRow(of: itemId, named: name, "the login deleted again")
            purgeNewFromTrash(itemId: itemId)
            leaveNewTrash()
            XCTAssertTrue(newVaultListShows(name, listed: false), "the login deleted for good stands in the vault list; \(newItemLifeOnShow(newVaultEntry(named: name)))")
        }
        step("not-in-the-trash") {
            openNewTrash()
            // The page is read anew at its open and comes with the rows it was read with, so the row is looked for once
            // the page stands.
            let row = newTrashEntry(of: itemId)
            XCTAssertFalse(row.exists, "the login deleted for good stands in the Trash again; \(newItemLifeOnShow(row))")
            leaveNewTrash()
        }
    }

    /// A login's password typed at its making is shown on its page; a password the editor generates replaces it; the
    /// earlier version that holds the first password, restored, brings the first password back to the page.
    func test02_AnEarlierVersionRestoresTheFirstPassword() {
        // Drawn at the test's start, so that a retry of the test on the same instance gets a name of its own.
        let stamp = newRunStamp()
        let name = "Life History " + stamp
        let typed = "Hy4-" + stamp + "-qM7z"
        var itemId = ""
        var first = ""
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("login-added") {
            addNewLogin(named: name, user: "hana", password: typed)
            XCTAssertTrue(newVaultListShows(name, listed: true), "the new login is not in the vault list; \(newItemLifeOnShow(newVaultEntry(named: name)))")
        }
        step("first-shown") {
            guard let opened = openNewEntry(named: name) else { return }
            itemId = opened
            guard let read = revealNewItemPassword(itemId: itemId) else { return }
            first = read
            XCTAssertEqual(first, typed, "the page does not show the password typed at the login's making; \(newItemLifeOnShow())")
        }
        if itemId.isEmpty || first.isEmpty { return }
        step("generated-and-saved") {
            guard let root = openNewItemEditor(itemId: itemId) else { return }
            if !generateNewPasswordInEditor(root: root) { return }
            if !saveNewItemEditor(root: root) { return }
            guard let second = revealNewItemPassword(itemId: itemId) else { return }
            XCTAssertFalse(second.isEmpty, "the page shows no password after the generated one was saved; \(newItemLifeOnShow())")
            XCTAssertNotEqual(second, first, "the page still shows the first password after a generated one was saved; \(newItemLifeOnShow())")
        }
        step("first-restored") {
            openNewItemHistory(itemId: itemId)
            if !restoreNewVersion(holding: first, itemId: itemId) { return }
            // The page's password is read from the engine at the press that shows it; a read made while the restore was
            // still being taken in is made again, a bounded number of times.
            var again = ""
            for _ in 0..<4 {
                guard let read = revealNewItemPassword(itemId: itemId) else { break }
                again = read
                if again == first { break }
            }
            XCTAssertEqual(again, first, "the page does not show the first password after the version that held it was restored; \(newItemLifeOnShow())")
        }
        step("back-to-list") {
            pressNew(newItemBack, "the item page's way back")
            expectNewScreen(.vaultList, timeout: 30)
        }
    }
}
