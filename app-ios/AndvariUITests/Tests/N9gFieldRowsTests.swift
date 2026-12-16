import XCTest

/// Field rows with more than one press on the new engine's screens (a Debug build started with the new screens'
/// argument), against the test server: a website row with its open and copy presses, a website that is not opened, and
/// Settings' account ID as a field with its copy. Each test starts the app anew and reaches the open vault list by its
/// own way. A login a test adds has a name of its own for each run.
final class N9gFieldRowsTests: UITestCase {
    /// The system's switch for the text size, at its largest.
    private static let largestTextArguments = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
    /// The app's own choice of look, set to light for this process whatever the system's look is.
    private static let lightArguments = ["-appearance", "light"]

    /// The seeded site login's website row offers an open press to the left of its copy. A login whose website carries a
    /// name before its host offers no open press, and the line under its row says it is not opened. Both pages are
    /// checked in the look the process starts with at the default text size, then in a new process each at the largest
    /// text size, in the light look, and at both.
    func test01_AWebsiteOpensBesideItsCopyAndOneWithANameBeforeItsHostSaysItIsNotOpened() {
        let stamp = newRunStamp()
        let name = "Fields Refused " + stamp
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("site-opens") {
            guard openNewEntry(named: Fixture.siteItem) != nil else { return }
            expectNewWebsiteRow(opens: true)
            pressNew(newItemBack, "the item page's way back")
            expectNewScreen(.vaultList)
        }
        step("login-added") {
            addNewLogin(named: name, user: "tom", password: "Rf7-" + stamp + "-qT2m", site: "https://tom@example.com/sign-in")
            XCTAssertTrue(newVaultListShows(name, listed: true), "the new login is not in the vault list; \(newItemLifeOnShow(newVaultEntry(named: name)))")
        }
        step("refused") {
            guard openNewEntry(named: name) != nil else { return }
            expectNewWebsiteRow(opens: false)
        }
        let looks: [(String, [String])] = [
            ("largest-text", Self.largestTextArguments),
            ("light", Self.lightArguments),
            ("largest-text-light", Self.largestTextArguments + Self.lightArguments),
        ]
        for (look, extra) in looks {
            // As launchNewScreens() starts the app, with the look's arguments after its own.
            app.terminate()
            app.launchArguments = [UITestCase.newScreensArgument] + extra
            app.launch()
            step("vault-" + look) {
                reachNewVault()
            }
            step("site-opens-" + look) {
                guard openNewEntry(named: Fixture.siteItem) != nil else { return }
                expectNewWebsiteRow(opens: true)
                pressNew(newItemBack, "the item page's way back")
                expectNewScreen(.vaultList)
            }
            step("refused-" + look) {
                guard openNewEntry(named: name) != nil else { return }
                expectNewWebsiteRow(opens: false)
            }
        }
    }

    /// Settings shows the account ID as one field row, with its copy press beside it and no title row of its own; a copy
    /// of it is confirmed as an item field's is, with the press's copied word and the line of the copy under the field.
    func test02_SettingsShowsTheAccountIdAsOneFieldWithItsCopy() {
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("account-id") {
            openNewSettings()
            expectNewAccountIdField()
        }
        step("account-id-copied") {
            copyNewAccountId()
        }
    }
}
