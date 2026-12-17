import XCTest

/// The everyday app on the new engine's screens (a Debug build started with the new screens' argument), beside the old
/// screens' own tests. The tests run in name order and each one starts the app anew and proves its own way to where it
/// begins (the open vault, or the first screen), whatever the one before left.
final class N1AppFlowTests: UITestCase {
    /// The Lock press of the vault list locks the vault, and the master password opens it again.
    func test01_TheLockPressLocksTheVaultAndThePasswordOpensItAgain() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("locked") {
            pressNew(newVaultLock, "the vault list's Lock press")
            expectNewScreen(.locked)
        }
        step("unlocked-again") {
            typeNewUnlock()
            expectNewScreen(.vaultList, timeout: 60)
            settleOnNewVaultList()
        }
    }

    /// Leaving the app for the home screen locks the vault: the same process comes back at the lock screen, and the
    /// master password opens it again.
    func test02_LeavingTheAppLocksTheVaultAndThePasswordOpensItAgain() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("home-screen") {
            let pressed = Date()
            XCUIDevice.shared.press(.home)
            // The process has left the foreground and stays away at least as long as the old screens' test keeps it
            // away. Whether iOS then suspends it or, as the simulator may, keeps it running in the background is not
            // asked: the lock comes with the move to the background, and the same process is brought back below.
            let away = waitUntil(45) {
                let state = self.app.state
                return (state == .runningBackground || state == .runningBackgroundSuspended) && Date().timeIntervalSince(pressed) >= 2
            }
            XCTAssertTrue(away, "the app did not stay in the background for 2 s within 45 s of the home press (state \(app.state.rawValue))")
        }
        step("locked-on-return") {
            bringNewScreensBack()
            expectNewScreen(.locked)
        }
        step("unlocked-again") {
            typeNewUnlock()
            expectNewScreen(.vaultList, timeout: 60)
            settleOnNewVaultList()
        }
    }

    /// From the first screen, with no account on the new screens: the sign-in asks for the server, the Trust Gate shows
    /// the typed origin where this device does not trust the server yet, the sign-in names that server, and the account
    /// opens on the vault list with every item the account was given.
    func test03_FromTheFirstScreenTheServerAndTheSignInOpenTheVaultWithEveryItem() {
        launchNewScreens()
        step("first-screen") {
            reachNewFirstRun()
            app.terminate()
            launchNewScreens()
            expectNewScreen(.firstRun)
        }
        step("server-typed") {
            pressNew(newFirstRunSignIn, "the first screen's sign-in press")
            expectNewScreen(.signInChoice)
            pressNew(newSignInChoicePasswordPress, "the sign-in's choice of email and password")
            expectNewScreen(.serverAddress)
            clearField(newServerAddressField)
            enter(Fixture.serverOrigin, into: newServerAddressField, what: "the server's address field")
        }
        step("trust-gate") {
            pressNew(newServerConnect, "the server's Connect press")
            // A device that signed in to this server before keeps its trust after a sign-out, and is not asked again.
            let asked = waitUntil(60) { self.currentNewScreen() == .trustGate || self.currentNewScreen() == .signIn }
            XCTAssertTrue(asked, "neither the Trust Gate nor the sign-in came after Connect; on show: \(newScreenOnShow())")
            if currentNewScreen() == .trustGate {
                expectNewTrustGateOrigin()
                pressNew(newTrustGateConfirm, "the Trust Gate's confirm press")
            }
        }
        step("sign-in-names-the-server") {
            expectNewScreen(.signIn)
            require(newSignInOrigin, "the sign-in's origin")
            XCTAssertEqual(withoutBreakMarks(newSignInOrigin.label), Fixture.serverOrigin, "the sign-in must name the server that was chosen")
        }
        step("credentials-typed") {
            clearField(newSignInEmailField)
            enter(Fixture.email, into: newSignInEmailField, what: "the sign-in's email field")
            clearField(newSignInPasswordField)
            enter(Fixture.password, into: newSignInPasswordField, what: "the sign-in's password field")
        }
        step("vault-list") {
            newSignInPasswordField.typeText("\n")
            expectNewScreen(.vaultList, timeout: 60)
            settleOnNewVaultList()
        }
        step("every-item") {
            for name in Fixture.seededNames {
                let entry = newVaultEntry(named: name)
                if !reachNewEntry(entry) {
                    dumpTree(app, as: "no-entry-" + String(name.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
                    XCTFail("the item \(name) is not in the vault list; on show: \(newScreenOnShow())")
                }
            }
        }
    }

    /// After a relaunch the vault is locked; a wrong master password is answered and refused in place, and the right one
    /// opens the vault.
    func test04_AWrongMasterPasswordIsRefusedAndTheRightOneOpensTheVault() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("locked-after-relaunch") {
            app.terminate()
            launchNewScreens()
            expectNewScreen(.locked)
        }
        step("wrong-password-refused") {
            let field = newLockPasswordField
            if !waitUntil(10, { !self.newSaidLine.exists }) {
                dumpTree(app, as: "said-before-the-wrong-password")
                XCTFail("an answer was already said on the lock screen before any password was typed")
            }
            clearField(field)
            enter("not the password\n", into: field, what: "the lock screen's password field")
            // The engine's answer is said above the screen, and the field is emptied at every answer.
            let answered = waitUntil(30) {
                if self.newSaidLine.exists { return true }
                let typed = (field.value as? String) ?? ""
                return typed.isEmpty || typed == field.placeholderValue
            }
            XCTAssertTrue(answered, "the wrong password had no answer within 30 s; on show: \(newScreenOnShow())")
            XCTAssertEqual(currentNewScreen(), .locked, "a wrong password must not open the vault")
        }
        step("unlocked") {
            typeNewUnlock()
            expectNewScreen(.vaultList, timeout: 60)
            settleOnNewVaultList()
        }
    }

    /// An item's page: its username, its password hidden until the press that shows it, its one-time code hidden until
    /// its own Show press and then shown with the seconds it has left, and its way back to the list.
    func test05_AnItemsPageShowsItsUsernameRevealsItsPasswordAndRunsItsCode() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        let valueLine = element("vault.item.password.value")
        step("detail") {
            let entry = newVaultEntry(named: Fixture.siteItem)
            if !reachNewEntry(entry) {
                XCTFail("the item \(Fixture.siteItem) is not in the vault list; on show: \(newScreenOnShow())")
            }
            pressNew(entry, "the vault list's entry of \(Fixture.siteItem)")
            expectNewScreen(.itemPage)
            let username = element("vault.item.username.value")
            require(username, "the username's value")
            XCTAssertEqual(username.label, Fixture.siteUser)
            require(valueLine, "the password's value")
            XCTAssertNotEqual(valueLine.label, Fixture.sitePassword, "the password is shown before its press")
            require(newElement(beginningWith: "vault.item.password.show."), "the press that shows the password")
        }
        step("password-revealed") {
            let hide = newElement(beginningWith: "vault.item.password.hide.")
            pressNew(newElement(beginningWith: "vault.item.password.show."), "the press that shows the password")
            // The press asks unless a yes of the last 30 s still stands, so the ask is answered only where it comes.
            guard answerNewAsk(with: Fixture.password, at: "the press that shows the password", required: false, until: { hide.exists }) else { return }
            XCTAssertTrue(waitUntil(10) { valueLine.label == Fixture.sitePassword }, "the shown password is the item's")
            require(newElement(beginningWith: "vault.item.password.hide."), "the press that hides the password again")
        }
        step("one-time-code") {
            // The code stands hidden until its Show press, which asks; once shown, one row: the code heard as its six
            // digits one at a time, the seconds it has left heard in words inside the same row, and the row's own copy
            // press. No line of seconds and no copy press stand apart from it.
            guard showNewItemCode(answering: Fixture.password) else { return }
            let code = element("vault.item.code.value")
            require(code, "the one-time code")
            reachNewRow(code)
            let copy = code.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "vault.item.code.copy.")).firstMatch
            var labels: [String] = []
            var digits = ""
            var left = ""
            let running = waitUntil(10) {
                labels = code.staticTexts.allElementsBoundByIndex.map(\.label)
                digits = labels.first { $0.range(of: #"^\d( \d){5}$"#, options: .regularExpression) != nil } ?? ""
                left = labels.first { $0.range(of: #"^\d+\s*[^\d\s]"#, options: .regularExpression) != nil } ?? ""
                return !digits.isEmpty && !left.isEmpty && copy.exists
            }
            XCTAssertTrue(running, "a six-digit code with its seconds left and its copy press in one row; the row read \(labels), copy press \(copy.exists)")
            XCTAssertFalse(element("vault.item.code.left").exists, "the seconds left stand inside the code's row, not on a line of their own")
            XCTAssertFalse(left.hasSuffix("s") && left.dropLast().allSatisfy(\.isNumber), "the seconds left are heard in words, not as the drawn \(left)")
        }
        step("back-to-list") {
            pressNew(newItemBack, "the item page's way back")
            expectNewScreen(.vaultList)
            require(newVaultEntry(named: Fixture.siteItem), "the item in the list again")
        }
    }

    /// The vault list's search narrows the list to the items that match.
    func test06_SearchNarrowsTheVaultList() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("search") {
            reachNewRow(newVaultSearchField)
            enter("Plain", into: newVaultSearchField, what: "the vault list's search field")
            let narrowed = waitUntil(10) {
                self.newVaultEntry(named: Fixture.httpItem).exists && !self.newVaultEntry(named: Fixture.siteItem).exists
            }
            XCTAssertTrue(narrowed, "only the matching login stays listed; on show: \(newScreenOnShow())")
        }
    }

    /// Signing out from Settings leads to the first screen, and a relaunch stays there.
    func test07_SigningOutLeadsToTheFirstScreenAndARelaunchStaysThere() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("signed-out") {
            signOutOfNewVault()
        }
        step("still-signed-out-after-relaunch") {
            app.terminate()
            launchNewScreens()
            expectNewScreen(.firstRun)
        }
    }

    /// A login added after signing in to an account made elsewhere is saved and stands in the vault list.
    func test08_ALoginAddedAfterSigningInStandsInTheList() {
        // A name of its own for each run, so that an item an earlier run left on the server never passes for this one.
        let name = "Added Here " + String(Int(Date().timeIntervalSince1970) % 1_000_000)
        var root = ""
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("editor") {
            pressNewInMenu(of: element("vault.new"), "vault.new.login", words: "New login", "the New menu's New login")
            expectNewScreen(.itemEditor)
            let nameField = app.textFields.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@", "vault.item.new.", ".name")).firstMatch
            require(nameField, "the new login's name field")
            // Every id of the editor carries its number: the other fields and the save are found under the name's root.
            root = String(nameField.identifier.dropLast(".name".count))
            enter(name, into: nameField, what: "the new login's name field")
            enter("erin", into: element(root + ".username"), what: "the new login's username field")
        }
        step("saved") {
            pressNew(element(root + ".save"), "the editor's save press")
            let said = element(root + ".said")
            let closed = waitUntil(30) { self.currentNewScreen() == .vaultList || said.exists }
            if said.exists {
                dumpTree(app, as: "new-login-not-saved")
                XCTFail("the new login was not saved; the editor says: \(said.label)")
                return
            }
            XCTAssertTrue(closed, "the editor did not close within 30 s of the save; on show: \(newScreenOnShow())")
            let entry = newVaultEntry(named: name)
            if !reachNewEntry(entry) {
                dumpTree(app, as: "new-login-not-listed")
                XCTFail("the new login is not in the vault list; on show: \(newScreenOnShow())")
            }
        }
    }
}
