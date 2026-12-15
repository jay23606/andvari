import XCTest

/// A vault's features on the new engine's screens (a Debug build started with the new screens' argument): a login copied
/// and a login moved into a shared vault made for the test, and the setup of two-step sign-in, whose key stays the same
/// across a trip away from Settings, turned on with a code made from that key and turned off again. Each test starts the
/// app anew, reaches the open vault list by its own way, makes what it works on under names of its own for each run, and
/// ends on the vault list.
final class N5VaultFeatureTests: UITestCase {
    /// The key of a two-step setup whose confirm was pressed and whose turning off has not ended: the account all tests
    /// share must not be left asking for a code, so the end of the test turns it off where the test could not.
    private var twoStepKeyLeftOn: String?

    override func tearDown() {
        if let key = twoStepKeyLeftOn {
            twoStepKeyLeftOn = nil
            restoreNewTwoStepOff(key: key)
        }
        super.tearDown()
    }

    /// A login copied into a shared vault stays in the personal vault and stands in the shared vault as well; a login
    /// moved there leaves the personal vault and stands in the shared vault, where the personal vault is offered as a
    /// place to go and its own vault is not.
    func test01_ACopiedLoginStaysAndAMovedLoginLeavesForASharedVault() {
        let stamp = newRunStamp()
        let vault = "Feature Vault " + stamp
        let copied = "Feature Copy " + stamp
        let moved = "Feature Move " + stamp
        let copiedTyped = "Cp3-" + stamp + "-vR8n"
        let movedTyped = "Mv6-" + stamp + "-tH2d"
        var sharedId = ""
        var personalId = ""
        var originalId = ""
        launchNewScreens()
        step("vault") {
            reachNewVault()
            chooseNewListAllVaults()
        }
        step("shared-vault-created") {
            openNewSharing()
            createNewSharedVault(named: vault)
            leaveNewSharing()
        }
        step("logins-added") {
            addNewLogin(named: copied, user: "cora", password: copiedTyped)
            XCTAssertTrue(newVaultListShows(copied, listed: true), "the login to copy is not in the vault list; \(newFeatureOnShow(newVaultEntry(named: copied)))")
            addNewLogin(named: moved, user: "mo", password: movedTyped)
            XCTAssertTrue(newVaultListShows(moved, listed: true), "the login to move is not in the vault list; \(newFeatureOnShow(newVaultEntry(named: moved)))")
        }
        step("copied") {
            guard let opened = openNewEntry(named: copied) else { return }
            originalId = opened
            guard let target = copyOrMoveNewItem(itemId: originalId, toVaultNamed: vault, move: false) else { return }
            sharedId = target
            // A copy done closes the choices and keeps the item's page.
            leaveNewItemPage()
        }
        if sharedId.isEmpty || originalId.isEmpty { return }
        step("copy-in-the-shared-vault") {
            chooseNewListVault(id: sharedId, "the shared vault made for the test")
            guard let copyId = openNewEntry(named: copied) else { return }
            XCTAssertNotEqual(copyId, originalId, "the shared vault's list shows the original login, not a copy of it; \(newFeatureOnShow())")
            // From an item of the shared vault, the personal vault is a place to go: its id is read off the choices.
            openNewMoveChoices(itemId: copyId)
            guard let found = newPersonalMoveTarget() else { return }
            personalId = found
            closeNewMoveChoices()
            leaveNewItemPage()
        }
        if personalId.isEmpty { return }
        step("both-in-the-personal-vault-before-the-move") {
            chooseNewListVault(id: personalId, "the personal vault")
            XCTAssertTrue(newVaultListShows(copied, listed: true), "the copied login does not stand in the personal vault after its copy; \(newFeatureOnShow(newVaultEntry(named: copied)))")
            XCTAssertTrue(newVaultListShows(moved, listed: true), "the login to move does not stand in the personal vault before its move; \(newFeatureOnShow(newVaultEntry(named: moved)))")
        }
        step("moved") {
            guard let movedId = openNewEntry(named: moved) else { return }
            guard let target = copyOrMoveNewItem(itemId: movedId, toVaultNamed: vault, move: true) else { return }
            XCTAssertEqual(target, sharedId, "the move offered the shared vault under another id than the copy did; \(newFeatureOnShow())")
            // A move done lets the item's page go: the vault list stands again.
            if !waitUntil(30, { self.currentNewScreen() == .vaultList }) {
                dumpTree(app, as: "no-list-after-move")
                XCTFail("the vault list did not come within 30 s of the move; \(newFeatureOnShow())")
            }
        }
        step("personal-vault-after-the-move") {
            chooseNewListVault(id: personalId, "the personal vault")
            XCTAssertTrue(newVaultListShows(copied, listed: true), "the copied login left the personal vault; \(newFeatureOnShow(newVaultEntry(named: copied)))")
            XCTAssertTrue(newVaultListShows(moved, listed: false), "the moved login still stands in the personal vault; \(newFeatureOnShow(newVaultEntry(named: moved)))")
        }
        step("shared-vault-after-the-move") {
            chooseNewListVault(id: sharedId, "the shared vault made for the test")
            XCTAssertTrue(newVaultListShows(copied, listed: true), "the copy does not stand in the shared vault; \(newFeatureOnShow(newVaultEntry(named: copied)))")
            XCTAssertTrue(newVaultListShows(moved, listed: true), "the moved login does not stand in the shared vault; \(newFeatureOnShow(newVaultEntry(named: moved)))")
        }
        step("moved-login-offers-the-personal-vault") {
            guard let movedId = openNewEntry(named: moved) else { return }
            openNewMoveChoices(itemId: movedId)
            let personal = element("vault.item.move.to." + personalId + ".name")
            XCTAssertTrue(waitUntil(20) { personal.exists }, "the moved login does not offer the personal vault as a place to go; \(newFeatureOnShow(personal))")
            let own = element("vault.item.move.to." + sharedId + ".name")
            XCTAssertFalse(own.exists, "the moved login offers its own vault as a place to go; \(newFeatureOnShow(own))")
            closeNewMoveChoices()
            leaveNewItemPage()
        }
        step("back-to-every-vault") {
            chooseNewListAllVaults()
            expectNewScreen(.vaultList, timeout: 30)
        }
    }

    /// Two-step sign-in, set up from Settings with the account's password: the key the setup shows stands the same
    /// after Settings is left for the vault list and opened again, and the same once more after the app was left, locked
    /// with that and opened again with the password; a code made from that key turns two-step sign-in on; a later code
    /// with the password turns it off again, as it was found.
    func test02_ATwoStepSetupKeepsItsKeyAcrossATripAwayAndTurnsOnThenOff() {
        var key = ""
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("setup-started") {
            openNewSettingsPage()
            if !openNewTwoStepCard() { return }
            guard let shown = startNewTwoStep() else { return }
            key = shown
        }
        if key.isEmpty { return }
        step("away-from-settings") {
            leaveNewSettingsPage()
            let keyRow = newTwoStepKey
            XCTAssertFalse(keyRow.exists, "the setup's key still stands after Settings was left; \(newFeatureOnShow(keyRow))")
        }
        step("back-with-the-same-key") {
            openNewSettingsPage()
            guard let again = readNewTwoStepKey(afterATrip: true) else { return }
            XCTAssertEqual(again, key, "the setup's key changed across the trip away from Settings; \(newFeatureOnShow(newTwoStepKey))")
        }
        step("away-from-the-app") {
            let pressed = Date()
            XCUIDevice.shared.press(.home)
            // The app leaves the foreground with the setup under way and stays away at least 2 s, as the first class's
            // test of the lock keeps it away: the vault locks with the move to the background.
            let away = waitUntil(45) {
                let state = self.app.state
                return (state == .runningBackground || state == .runningBackgroundSuspended) && Date().timeIntervalSince(pressed) >= 2
            }
            XCTAssertTrue(away, "the app did not stay in the background for 2 s within 45 s of the home press (state \(app.state.rawValue))")
        }
        step("unlocked-again-with-the-same-key") {
            if !bringNewScreensBack() { return }
            // The lock screen takes the password; from wherever the unlock lands, the road goes to the vault's list,
            // then to Settings and the card, and the key is read anew.
            reachNewVault()
            openNewSettingsPage()
            guard let afterLock = readNewTwoStepKey(afterATrip: true) else { return }
            XCTAssertEqual(afterLock, key, "the setup's key changed across the app's lock and unlock; \(newFeatureOnShow(newTwoStepKey))")
        }
        step("confirmed-with-the-authenticator-code") {
            twoStepKeyLeftOn = key
            if !confirmNewTwoStep(key: key) { return }
            XCTAssertTrue(newTwoStepTurnOff.exists, "two-step sign-in did not turn on; \(newFeatureOnShow(newTwoStepTurnOff))")
            XCTAssertTrue(newTwoStepState.exists, "the card does not say whether two-step sign-in is on; \(newFeatureOnShow(newTwoStepState))")
        }
        step("turned-off-with-a-later-code") {
            if turnNewTwoStepOff(key: key) {
                twoStepKeyLeftOn = nil
            }
            XCTAssertTrue(newTwoStepTurnOn.exists && newTwoStepTurnOnField.exists, "two-step sign-in did not turn off; \(newFeatureOnShow(newTwoStepTurnOn))")
        }
        step("back-to-list") {
            if !expectNewFeatureRow(newTwoStepClose, "the two-step card's Close press") { return }
            // The master password typed for Turn off can bring iOS's offer to keep it over the card; the waits answer it.
            // The card must then close.
            pressNew(newTwoStepClose, "the two-step card's Close press")
            if !waitUntil(30, { self.newTwoStepOpen.exists && !self.newTwoStepState.exists }) {
                dumpTree(app, as: "two-step-card-not-closed")
                XCTFail("the two-step card did not close within 30 s of its Close press; \(newFeatureOnShow(newTwoStepState))")
                return
            }
            leaveNewSettingsPage()
        }
    }
}
