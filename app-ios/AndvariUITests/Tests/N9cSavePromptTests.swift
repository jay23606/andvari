import XCTest

/// iOS's offer to save a login to andvari, and the system's list of logins on the app's own lock screen, on the new
/// engine's screens. The steps outside the app (Safari, the save sheet, the keyboard, Face ID) go through the same
/// helpers as the old screens' tests; the app's side is found by the new screens' ids. Each test brings the app's state
/// it needs itself, whatever the one before left. A step the simulator cannot do is a skip with the reason, never a pass.
final class N9cSavePromptTests: UITestCase {
    /// iOS 26.2 and later: a new login submitted in Safari is offered to andvari, and at its next unlock the app saves it
    /// by itself, lists it in the group of logins autofill saved as a new login, and the login then stands in the vault.
    func test01_ALoginSavedFromSafariIsAppliedAtUnlockAndStandsInTheVault() throws {
        if !systemAtLeast(26, 2) {
            try skip("The save request (SupportsSavePasswordCredentials) needs iOS 26.2; this simulator runs \(systemVersion.major).\(systemVersion.minor).")
        }
        // Drawn per run: a login an earlier run saved never stands for this one.
        // A stamp of fixed width: a name of an earlier run can then never contain the name of this one.
        let user = "saved" + newRunStamp()
        let sampleWord = "Saved-Passw0rd-1"
        step("provider-on-and-no-applied-group") {
            requireNewAutoFillProvider()
            if newSavePromptAppliedTitle.exists {
                closeNewSavePromptAppliedList()
            }
            XCTAssertFalse(newSavePromptAppliedName(holding: user).exists, "a line of the login drawn for this run stands before it was saved; \(newSavePromptOnShow(user))")
        }
        step("save-offered-and-taken") {
            let offered = submitLoginAndSaveWithSavePrompt(page: "signup.html", heading: "Sign up", user: user, word: sampleWord, wordField: "New password", submit: "Create account")
            XCTAssertTrue(offered, "iOS did not offer to save the new login to andvari; \(newFillingOnShow())")
        }
        let title = newSavePromptAppliedTitle
        let name = newSavePromptAppliedName(holding: user)
        step("saved-by-itself-at-unlock") {
            bringNewSavePromptAppBack()
            if !waitUntil(15, { title.exists && name.exists }) {
                dumpTree(app, as: "no-applied-save")
                XCTFail("the app did not list the login as saved by autofill within 15 s of the unlock; \(newSavePromptOnShow(user))")
                return
            }
            // The line's id ends with .name; the login's other rows share its root.
            let root = String(name.identifier.dropLast(".name".count))
            XCTAssertFalse(element(root + ".replaced").exists, "the applied line says the save replaced a login's password, not that it added a new one; \(newSavePromptOnShow(user))")
            XCTAssertTrue(element(root + ".undo").exists, "the applied line of the login has no undo press of its own; \(newSavePromptOnShow(user))")
        }
        step("in-the-vault") {
            closeNewSavePromptAppliedList(user)
            XCTAssertFalse(name.exists, "the applied line of the login still stands after the group was closed; \(newSavePromptOnShow(user))")
            searchNewVault(for: user)
            let entry = newSavePromptVaultEntry(holding: user)
            if !waitUntil(30, { entry.exists }) {
                dumpTree(app, as: "saved-login-not-listed")
                XCTFail("the saved login is not in the vault list searched for its username; \(newItemLifeOnShow(entry))")
                return
            }
            clearField(newVaultSearchField)
        }
    }

    /// AutoFill in an app that has no website: the lock screen's password field. The key above the keyboard opens the
    /// provider's list with every login, and choosing one, then its confirm (an app names no website, so every pick is a
    /// login of another site), puts its password in the field.
    func test02_TheLockScreensPasswordFieldIsFilledFromTheProvidersList() {
        step("provider-on") {
            requireNewAutoFillProvider()
        }
        let field = newLockPasswordField
        let quick = newLockQuick
        step("lock-screen") {
            pressNew(newVaultLock, "the vault list's Lock press")
            expectNewScreen(.locked)
            // With quick unlock on, the screen asks for a face by itself; its press is drawn off while that prompt is
            // awaited, and the system's sheet only offers Cancel once a face has failed. Wait for that prompt first, so
            // the test does not type under it.
            _ = waitUntil(6) { (quick.exists && !quick.isEnabled) || self.faceIDCancel != nil }
            let refused = refuseFaceID(until: { self.faceIDCancel == nil && (!quick.exists || quick.isEnabled) && self.safelyHittable(field) })
            XCTAssertTrue(refused, "the Face ID prompt is still up, or the lock screen's password field cannot be tapped; \(newQuickUnlockOnShow())")
        }
        var before: String?
        step("field-focused") {
            before = field.value as? String
            field.tap()
            if !waitUntil(10, { self.hasKeyboardFocus(field) }) {
                dumpTree(app, as: "lock-field-no-keyboard")
                XCTFail("the lock screen's password field did not take the keyboard within 10 s; on show: \(newScreenOnShow())")
                return
            }
            dumpTree(app, as: "app-field-focused")
        }
        step("passwords-key") {
            let key = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS[c] 'Passwords' OR label CONTAINS[c] 'AutoFill'")).firstMatch
            if !waitUntil(10, { key.exists }) {
                dumpTree(app, as: "no-passwords-key")
                XCTFail("the Passwords key above the keyboard did not appear within 10 s; keyboard \(app.keyboards.firstMatch.exists ? "up" : "not up"); on show: \(newScreenOnShow())")
                return
            }
            key.tap()
            // With two providers on, iOS asks which one's list to open.
            chooseAndvariProvider(in: app)
        }
        step("list-after-face-id") {
            let seeded = "No Address"
            let row = { [self] in [app, springboard].map { self.labelled(seeded, in: $0) }.first { $0.exists } }
            let shown = matchFaceUntil(25) { row() != nil }
            dumpTree(app, as: "app-list")
            XCTAssertTrue(shown, "andvari's list of logins did not appear over the app; on show: \(newScreenOnShow())")
            row()?.tap()
        }
        step("other-site-confirmed") {
            // An app names no website, so every pick from the list is a login of another site: the list asks before it
            // fills (the shared code's confirm, its yes FILL_OTHER_SITE_FILL "Fill anyway"), and only that yes fills.
            let yes = { [self] in [app, springboard].map { $0.alerts.buttons["Fill anyway"].firstMatch }.first { $0.exists } }
            if !waitUntil(10, { yes() != nil }) {
                dumpTree(app, as: "no-other-site-confirm")
                XCTFail("the list did not ask before filling a login of another site within 10 s; on show: \(newScreenOnShow())")
                return
            }
            yes()?.tap()
        }
        step("field-filled") {
            let filled = waitUntil(10) {
                let value = (field.value as? String) ?? ""
                return !value.isEmpty && value != before && value != field.placeholderValue
            }
            XCTAssertTrue(filled, "the lock screen's password field was not filled: it reads \(String(describing: field.value)), as before the list \(String(describing: before)); on show: \(newScreenOnShow())")
        }
        step("opened-again") {
            // Leave the vault open, as the tests after this one expect to find it.
            typeNewUnlock()
            expectNewScreen(.vaultList, timeout: 60)
            settleOnNewVaultList()
        }
    }
}
