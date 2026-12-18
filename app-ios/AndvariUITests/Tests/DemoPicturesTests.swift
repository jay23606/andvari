import XCTest

/// Pictures of the new engine's screens drawn over the made-up demo vault, for the app's product page. Each test starts
/// a new process of a Debug build with the new screens' argument and one of the demo arguments, in English, and takes
/// its pictures through `step`. No server is used: nothing is signed in to and no address is typed; the passwords
/// typed are the made-up engine's own: on the recovery kit's page, where the made-up kit asks for one, a wrong one in
/// the panel that asks before Settings' switch goes off, and the demo vault's own in the ask before its one-time code
/// is shown or copied.
///
/// The first check of every launch is hostile to its own setup: it proves the made-up vault is on show before any
/// picture is taken. A build that links the release framework hands out no demo and starts as it always does, so these
/// tests fail at that check instead of taking pictures of something else.
///
/// The file's name does not begin with N and the file of parts names no class of it, so the three parts of the UI-test
/// workflow never run it; the workflow's job of pictures runs this class alone, on a large phone.
final class DemoPicturesTests: UITestCase {
    /// The launch argument of a Debug build that draws over the demo vault, signed in and open.
    private static let demoVaultArgument = "-AndvariDemoVault"
    /// The launch argument of a Debug build that draws over the made-up first run, signed out.
    private static let demoFirstRunArgument = "-AndvariDemoFirstRun"
    /// The launch argument that, beside the demo vault's, builds it with quick unlock off and its question asked in front.
    private static let demoQuickQuestionArgument = "-AndvariDemoQuickQuestion"
    /// The launch argument that, beside the demo vault's, has its pretend server end the session before anything is
    /// drawn: the app opens on the lock screen with the line of that end.
    private static let demoSessionEndedArgument = "-AndvariDemoSessionEnded"
    /// The launch argument of a Debug build that draws over the made-up first run with one notice on its first screen.
    private static let demoFirstRunNoticeArgument = "-AndvariDemoFirstRunNotice"
    /// The launch argument that, beside the demo vault's, stands the demo's own clock (still on the demo's day) 26 s on,
    /// so a one-time code of a 30 s period has 4 s left.
    private static let demoCodeNearZeroArgument = "-AndvariDemoCodeNearZero"
    /// A card only the demo vault holds: its entry in the list proves the demo is on show.
    private static let demoCard = "Everyday Visa"
    /// The demo's login that carries a one-time code.
    private static let demoCodeLogin = "GitHub"
    /// The demo's login that carries a passkey.
    private static let demoPasskeyLogin = "Google"
    /// The demo's shared vault.
    private static let demoSharedVault = "Home"
    /// The personal vault's id in the made-up vault content.
    private static let demoPersonalVaultId = "00000000-0000-4000-8000-000000000001"
    /// The one-time code's value on an item's page.
    private static let codeValueId = "vault.item.code.value"
    /// The passkey's row on an item's page.
    private static let passkeyRowId = "vault.item.passkey"
    /// The backup press of Settings' section Vault backup, and the title of the export page it opens.
    private static let backupPressId = "vault.settings.backup.backup"
    private static let exportTitleId = "vault.export.title"
    /// The two answers of the quick-unlock question in front of the vault's list.
    private static let quickFrontYesId = "vault.quickFront.yes"
    private static let quickFrontNoId = "vault.quickFront.no"
    /// The system's own switch for the text size, at its largest.
    private static let largestTextArguments = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
    /// The system's switch for the text size, at the first of the accessibility sizes.
    private static let firstAccessibilityTextArguments = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityM"]
    /// The app's own choice of look, set to light for this process whatever the system's look is.
    private static let lightArguments = ["-appearance", "light"]
    /// A member's Remove press in the menu of the member's entry, followed by the model's number of the member; once
    /// pressed, its question stands over the page as an alert, with its yes, its cancel and its move of everything at
    /// that id and ".yes", ".cancel" or ".moveEverything".
    private static let memberRemovePrefix = "vault.sharing.members.remove."
    /// A member's entry on the members page, followed by the model's number of the member. An entry with a menu of the
    /// member's presses is a button; this account's own is not.
    private static let memberEntryPrefix = "vault.sharing.members.list."
    /// The launch argument of a Debug build that draws over a recovery kit just made in Settings, signed in, its page on
    /// show over the open vault.
    private static let demoKitArgument = "-AndvariDemoKitInSettings"
    /// The made-up engine's made-up entry word: the one master password of every account its scenes make, the kit's
    /// included. Test data of the made-up engine; it opens nothing real.
    private static let sceneEntryWord = "correct horse battery staple"
    /// The parts of the kit's page over the open vault: its title (the reveal's and the check's); the press on from the
    /// kit to its check; the check's fields, one per group to type, each this prefix and its place from 0; the check's
    /// confirm press; its line of wrong tries; after three wrong entries, the line that no kit was made, the field of
    /// the master password and its press; above a new kit, its notice.
    private static let kitTitleId = "vault.kit.title"
    private static let kitSavedNextId = "vault.kit.savedNext"
    private static let kitGroupFieldPrefix = "vault.kit.group"
    private static let kitConfirmId = "vault.kit.confirm"
    private static let kitTriesId = "vault.kit.tries"
    private static let kitNotMadeId = "vault.kit.notMade"
    private static let kitRetryFieldId = "vault.kit.password"
    private static let kitRetryId = "vault.kit.retry"
    private static let kitVoidId = "vault.kit.void"
    /// The kit's groups on its page: one row of cells, each a group with its number above it.
    private static let kitGroupsId = "vault.kit.groups"
    /// The number of groups of a kit the made-up engine makes.
    private static let kitGroupCount = 11
    /// Made-up groups typed into the kit's check, one per field. Each holds a 0 or a 1, which no group the made-up
    /// engine makes holds, so no typing of them is right by accident; the kit's own groups are never read off the page.
    private static let kitWrongGroups = ["0000", "1111", "0101"]
    /// The press that shows a card's hidden number, followed by the item's id: it stands while the number is hidden.
    private static let cardNumberShowPrefix = "vault.item.cardNumber.show."
    /// The parts of the question before Settings' ask switch goes off: the switch that asks for the master password
    /// before a secret is shown; the field of the panel that asks for it, the panel's confirm press and its line after a
    /// wrong answer; after five wrong answers, the lock screen's line that says why it locked.
    private static let askSwitchId = "vault.settings.ask.switch"
    private static let askFieldId = "ask.password"
    private static let askConfirmId = "ask.confirm"
    private static let askSaidId = "ask.said"
    private static let lockAskLockedId = "lock.askLocked"
    /// The lock screen's title, which names the account and its server.
    private static let lockTitleId = "lock.title"
    /// The account of the demo vault and the address of its server, the made-up engine's own.
    private static let demoEmail = "jordan@example.com"
    private static let demoOrigin = "https://vault.andvaripass.com"
    /// The account of the made-up kit's scene.
    private static let demoKitEmail = "ada@example.com"
    /// The kit page's line of its account and line of its server's address.
    private static let kitEmailId = "vault.kit.email"
    private static let kitOriginId = "vault.kit.server.origin"
    /// The username of the demo's login with a one-time code, and that login's username and hidden password on its page:
    /// the password's label and its value, which is the mask while hidden.
    private static let demoCodeLoginUsername = "jordan-example"
    private static let usernameValueId = "vault.item.username.value"
    private static let passwordLabelId = "vault.item.password"
    private static let passwordValueId = "vault.item.password.value"
    /// The hidden password's eye and copy presses, each followed by the item's id.
    private static let passwordShowPrefix = "vault.item.password.show."
    private static let passwordCopyPrefix = "vault.item.password.copy."
    /// The demo vault's own made-up master password, which answers its ask: test data of the made-up engine; it opens
    /// nothing real.
    private static let demoMasterWord = "a made-up master password for the demo"
    /// The one-time code's hidden field (its label's id), its Show press and its copy press (each followed by the
    /// item's id), the line under it once a copy was written, and its Hide press while shown.
    private static let codeLabelId = "vault.item.code"
    private static let codeShowPrefix = "vault.item.code.show."
    private static let codeCopyPrefix = "vault.item.code.copy."
    private static let codeCopiedId = "vault.item.code.copy.said"
    private static let codeHidePrefix = "vault.item.code.hide."

    /// An ask for the master password that comes up while a picture's wait looks for something else, and that nobody
    /// answers, fails that test once the watch's looks, one every 5 s, have found it standing for 40 s (about 50 s after
    /// it came up at most), naming the test and the screen, so the job of pictures never waits on under it.
    override var askLeftStandingLimit: TimeInterval? { 40 }

    /// A new process of the app, on the new screens, over the demo that [demoArgument] names, in English, with the
    /// arguments [extra] after the others.
    private func launchDemo(_ demoArgument: String, adding extra: [String] = []) {
        app.terminate()
        var arguments = [UITestCase.newScreensArgument, demoArgument, "-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        arguments.append(contentsOf: extra)
        app.launchArguments = arguments
        app.launch()
    }

    /// A new process over the demo vault, with the arguments [extra] added, and the proof that it is the demo: the vault
    /// list stands and lists the demo's card. Where the card is not built yet the list is dragged to it, then back to its
    /// top, a bounded number of times. False, with the test failed, where the demo is not on show.
    private func launchOverDemoVault(adding extra: [String] = [], file: StaticString = #filePath, line: UInt = #line) -> Bool {
        launchDemo(Self.demoVaultArgument, adding: extra)
        if !waitUntil(60, { self.currentNewScreen() == .vaultList }) {
            dumpTree(app, as: "demo-vault-no-list")
            XCTFail("the demo vault is not on show: no vault list came within 60 s of a launch with \(Self.demoVaultArgument), so this build does not draw over the demo (only a Debug build that links the debug framework does); on show: \(newScreenOnShow())", file: file, line: line)
            return false
        }
        let card = newVaultEntry(named: Self.demoCard)
        var dragged = false
        if !waitUntil(10, { card.exists }) {
            dragged = true
            _ = reachNewEntry(card)
        }
        if !card.exists {
            dumpTree(app, as: "demo-vault-not-the-demo")
            XCTFail("the demo vault is not on show: the vault list stands but does not list the demo's card, so it is drawn over another vault; on show: \(newScreenOnShow())", file: file, line: line)
            return false
        }
        if dragged {
            for _ in 0..<6 {
                app.swipeDown()
            }
            Thread.sleep(forTimeInterval: 1)
        }
        return true
    }

    /// The first screen, signed out. A launch over the demo vault comes first and must show the demo's card: the first
    /// run of a build that links the release framework looks the same, so only that launch can tell the two apart. Then
    /// a new process over the made-up first run must show the first screen and no vault list.
    func test01_FirstRun() {
        guard launchOverDemoVault() else { return }
        launchDemo(Self.demoFirstRunArgument)
        if !waitUntil(60, { self.currentNewScreen() == .firstRun }) {
            dumpTree(app, as: "demo-no-first-run")
            XCTFail("the made-up first run is not on show: its first screen did not come within 60 s of a launch with \(Self.demoFirstRunArgument); on show: \(newScreenOnShow())")
            return
        }
        if newVaultSearchField.exists {
            dumpTree(app, as: "demo-first-run-with-list")
            XCTFail("the made-up first run is not on show alone: a vault list stands beside its first screen")
            return
        }
        step("1-first-run") {
            expectNewScreen(.firstRun, timeout: 10)
        }
    }

    /// The vault list of the personal vault.
    func test02_VaultList() {
        guard launchOverDemoVault() else { return }
        step("2-vault-list") {
            chooseNewListVault(id: Self.demoPersonalVaultId, "the personal vault")
            if !waitUntil(30, { self.newVaultEntry(named: Self.demoCodeLogin).exists }) {
                dumpTree(app, as: "demo-personal-list")
                XCTFail("the list of the personal vault does not list the demo's login with a one-time code within 30 s; on show: \(newScreenOnShow())")
            }
        }
    }

    /// The page of the login with a one-time code, its code on show.
    func test03_LoginOneTimeCode() {
        pictureDemoCodePage(adding: [], as: "3-github-one-time-code")
    }

    /// The health page.
    func test04_PasswordHealth() {
        guard launchOverDemoVault() else { return }
        step("4-password-health") {
            openNewHealth()
        }
    }

    /// The members of the shared vault. The picture waits until the page has come to rest: the vault row's Members
    /// press, drawn while the page still moves, lands over a line of text otherwise.
    func test05_SharedVaultMembers() {
        guard launchOverDemoVault() else { return }
        var root: String?
        XCTContext.runActivity(named: "5-open-home-members") { _ in
            openNewSharing()
            root = openNewMembersPage(ofVaultNamed: Self.demoSharedVault)
            if root == nil {
                XCTFail("the members page of the demo's shared vault did not open; on show: \(newScreenOnShow())")
            }
        }
        guard let root = root else { return }
        let rested = waitUntilAtRest(element(root + ".members"), element(newMembersTitleId))
        step(rested ? "5-home-members" : "5-home-members-not-at-rest") {}
    }

    /// Whether [press] and [title] both stand still within the rig's usual bound: each frame within a point of itself
    /// at two looks one poll apart. An element missing at a look does not stand.
    private func waitUntilAtRest(_ press: XCUIElement, _ title: XCUIElement) -> Bool {
        var seenPress: CGRect?
        var seenTitle: CGRect?
        return waitUntil(20) {
            let pressFrame = (try? press.snapshot())?.frame
            let titleFrame = (try? title.snapshot())?.frame
            let beforePress = seenPress
            let beforeTitle = seenTitle
            seenPress = pressFrame
            seenTitle = titleFrame
            guard let pressFrame, let titleFrame, let beforePress, let beforeTitle else { return false }
            return self.sameWithinAPoint(beforePress, pressFrame) && self.sameWithinAPoint(beforeTitle, titleFrame)
        }
    }

    /// Two frames are the same where every edge differs by less than a point (the rig's own rest measure).
    private func sameWithinAPoint(_ a: CGRect, _ b: CGRect) -> Bool {
        let edges: [(CGFloat, CGFloat)] = [(a.minX, b.minX), (a.maxX, b.maxX), (a.minY, b.minY), (a.maxY, b.maxY)]
        return edges.allSatisfy { abs($0.0 - $0.1) < 1 }
    }

    /// The page of the login with a passkey, its passkey's row on show.
    func test06_LoginPasskey() {
        guard launchOverDemoVault() else { return }
        step("6-google-passkey") {
            guard openNewEntry(named: Self.demoPasskeyLogin) != nil else {
                XCTFail("the page of the demo's login with a passkey did not open; on show: \(newScreenOnShow())")
                return
            }
            let passkey = element(Self.passkeyRowId)
            reachNewRow(passkey)
            if !waitUntil(30, { passkey.exists }) {
                dumpTree(app, as: "demo-no-passkey")
                XCTFail("the login's page shows no passkey within 30 s of its opening; on show: \(newScreenOnShow())")
            }
        }
    }

    /// The page that makes a backup file, opened by Settings' backup press.
    func test07_ExportBackup() {
        guard launchOverDemoVault() else { return }
        step("7-export-backup") {
            openNewSettingsPage()
            let press = element(Self.backupPressId)
            if !expectNewFeatureRow(press, "the backup press of Settings") { return }
            pressNew(press, "the backup press of Settings")
            let title = element(Self.exportTitleId)
            if !waitUntil(30, { title.exists }) {
                dumpTree(app, as: "demo-no-export")
                XCTFail("the page that makes a backup file did not come within 30 s of the backup press of Settings; on show: \(newFeatureOnShow(title))")
            }
        }
    }

    /// The quick-unlock question in front of the vault's list, as after the vault's first opening on a phone, then the
    /// list without it once Not now is pressed. No face is enrolled and Turn on is never pressed.
    func test08_QuickUnlockQuestion() {
        guard launchOverDemoVault(adding: [Self.demoQuickQuestionArgument]) else { return }
        let yes = element(Self.quickFrontYesId)
        let no = element(Self.quickFrontNoId)
        step("8-quick-unlock-question") {
            if !waitUntil(30, { yes.exists && no.exists }) {
                dumpTree(app, as: "demo-no-quick-question")
                XCTFail("the quick-unlock question does not stand in front of the list within 30 s of a launch with \(Self.demoQuickQuestionArgument); on show: \(newScreenOnShow())")
            }
        }
        step("8-quick-unlock-question-not-now") {
            pressNew(no, "Not now of the quick-unlock question")
            if !waitUntil(30, { !yes.exists && !no.exists }) {
                dumpTree(app, as: "demo-quick-question-stays")
                XCTFail("the quick-unlock question still stands 30 s after its Not now was pressed; on show: \(newScreenOnShow())")
                return
            }
            let card = newVaultEntry(named: Self.demoCard)
            if !waitUntil(10, { card.exists }) {
                _ = reachNewEntry(card)
            }
            if !card.exists {
                dumpTree(app, as: "demo-quick-question-no-card")
                XCTFail("the list no longer lists the demo's card after the quick-unlock question went; on show: \(newScreenOnShow())")
            }
        }
    }

    /// The question before a member's removal, drawn in place of the first Remove press on the members page of the
    /// shared vault, then its cancel. Nothing is removed: the yes is never pressed.
    func test09_MemberRemovalQuestion() {
        pictureMemberRemovalQuestion(adding: [], as: "9-member-removal-question")
    }

    /// The vault list of the personal vault, as the second picture shows it, at the largest text size.
    func test10_VaultListLargestText() {
        guard launchOverDemoVault(adding: Self.largestTextArguments) else { return }
        XCTContext.runActivity(named: "10-choose-the-personal-vault") { _ in
            chooseNewListVault(id: Self.demoPersonalVaultId, "the personal vault")
        }
        let listed = waitUntil(30, { self.newVaultEntry(named: Self.demoCodeLogin).exists })
        if !listed {
            dumpTree(app, as: "demo-personal-list-largest-text")
        }
        step(listed ? "10-vault-list-largest-text" : "10-vault-list-largest-text-not-there") {}
    }

    /// The question before a member's removal, as the ninth picture shows it, at the largest text size. Nothing is
    /// removed: the yes is never pressed.
    func test11_MemberRemovalQuestionLargestText() {
        pictureMemberRemovalQuestion(adding: Self.largestTextArguments, as: "11-member-removal-question-largest-text")
    }

    /// The quick-unlock question in front of the vault's list, as the eighth picture shows it, at the largest text size.
    /// No face is enrolled, and neither Turn on nor Not now is pressed.
    func test12_QuickUnlockQuestionLargestText() {
        guard launchOverDemoVault(adding: [Self.demoQuickQuestionArgument] + Self.largestTextArguments) else { return }
        let yes = element(Self.quickFrontYesId)
        let no = element(Self.quickFrontNoId)
        let asked = waitUntil(30, { yes.exists && no.exists })
        if !asked {
            dumpTree(app, as: "demo-no-quick-question-largest-text")
        }
        step(asked ? "12-quick-unlock-question-largest-text" : "12-quick-unlock-question-largest-text-not-there") {}
    }

    /// The account's deletion opened inside Settings, its address field empty. The page is then filled with made-up
    /// values and pictured again; the deleting press is never pressed. Nothing is deleted.
    func test13_AccountDeletionPage() {
        guard launchOverDemoVault() else { return }
        XCTContext.runActivity(named: "13-open-settings") { _ in
            openNewSettingsPage()
        }
        let open = newDeletionOpen
        let field = newDeletionEmailField
        if !waitUntil(10, { open.exists }) {
            reachNewRow(open)
        }
        var opened = false
        if open.exists {
            pressNew(open, "Settings' press that opens the deletion")
            opened = waitUntil(30, { field.exists })
        }
        if !opened {
            dumpTree(app, as: "demo-no-deletion")
        }
        step(opened ? "13-account-deletion-empty" : "13-account-deletion-empty-not-there") {}
        if opened {
            step("13-account-deletion-filled") {
                fillNewDeletion(email: Fixture.throwawayEmail, password: Fixture.throwawayPassword)
            }
        }
    }

    /// The page of a recovery kit just made in Settings, over the open vault, as the made-up scene starts it.
    func test14_KitShown() {
        guard launchOverKit(for: "14-kit-shown") else { return }
        step("14-kit-shown") {}
    }

    /// The kit's check, reached by the press on from the kit, before anything is typed.
    func test15_KitCheckEmpty() {
        let picture = "15-kit-check-empty"
        guard walkKit(wrong: 0, for: picture) else { return }
        step(picture) {
            _ = reachNewRow(element(Self.kitTitleId))
        }
    }

    /// The kit's check after one wrong entry of made-up groups, with its line of wrong tries.
    func test16_KitCheckOneWrongEntry() {
        pictureKitCheckAfterOneWrongEntry(adding: [], as: "16-kit-check-one-wrong")
    }

    /// The kit's page after three wrong entries of made-up groups: no kit was made, and the master password is asked for.
    func test17_KitThreeWrongEntries() {
        let picture = "17-kit-three-wrong"
        guard walkKit(wrong: 3, for: picture) else { return }
        step(picture) {
            _ = reachNewRow(element(Self.kitNotMadeId))
        }
    }

    /// The new kit made with the made-up entry word after three wrong entries, with its notice above it.
    func test18_NewKitAfterThreeWrongEntries() {
        pictureNewKitAfterThreeWrongEntries(adding: [], as: "18-kit-new-after-three-wrong")
    }

    /// The page of the demo's card as it opens, its number hidden. The number is never shown.
    func test19_CardPage() {
        pictureDemoCardPage(adding: [], as: "19-everyday-visa-card")
    }

    /// The kit's check after one wrong entry, as the sixteenth picture shows it, at the largest text size.
    func test20_KitCheckOneWrongEntryLargestText() {
        pictureKitCheckAfterOneWrongEntry(adding: Self.largestTextArguments, as: "20-kit-check-one-wrong-largest-text")
    }

    /// The new kit after three wrong entries, as the eighteenth picture shows it, at the largest text size.
    func test21_NewKitAfterThreeWrongEntriesLargestText() {
        pictureNewKitAfterThreeWrongEntries(adding: Self.largestTextArguments, as: "21-kit-new-after-three-wrong-largest-text")
    }

    /// The page of the demo's card, as the nineteenth picture shows it, at the largest text size. The number is never
    /// shown.
    func test22_CardPageLargestText() {
        pictureDemoCardPage(adding: Self.largestTextArguments, as: "22-everyday-visa-card-largest-text")
    }

    /// The vault list of the personal vault, as the second picture shows it, in light.
    func test23_VaultListLight() {
        guard launchOverDemoVault(adding: Self.lightArguments) else { return }
        XCTContext.runActivity(named: "23-choose-the-personal-vault") { _ in
            chooseNewListVault(id: Self.demoPersonalVaultId, "the personal vault")
        }
        let listed = waitUntil(30, { self.newVaultEntry(named: Self.demoCodeLogin).exists })
        if !listed {
            dumpTree(app, as: "demo-personal-list-light")
        }
        step(listed ? "23-vault-list-light" : "23-vault-list-light-not-there") {}
    }

    /// The question before a member's removal, as the ninth picture shows it, in light. Nothing is removed: the yes is
    /// never pressed.
    func test24_MemberRemovalQuestionLight() {
        pictureMemberRemovalQuestion(adding: Self.lightArguments, as: "24-member-removal-question-light")
    }

    /// The kit's check before anything is typed, as the fifteenth picture shows it, in light.
    func test25_KitCheckEmptyLight() {
        let picture = "25-kit-check-empty-light"
        guard walkKit(adding: Self.lightArguments, wrong: 0, for: picture) else { return }
        step(picture) {
            _ = reachNewRow(element(Self.kitTitleId))
        }
    }

    /// The new kit after three wrong entries, as the eighteenth picture shows it, in light.
    func test26_NewKitAfterThreeWrongEntriesLight() {
        pictureNewKitAfterThreeWrongEntries(adding: Self.lightArguments, as: "26-kit-new-after-three-wrong-light")
    }

    /// The page of the demo's card, as the nineteenth picture shows it, in light. The number is never shown.
    func test27_CardPageLight() {
        pictureDemoCardPage(adding: Self.lightArguments, as: "27-everyday-visa-card-light")
    }

    /// Settings' switch that asks for the master password, then the panel that asks for it before the switch goes off,
    /// empty, with a wrong answer typed, after that answer, and the lock screen after five wrong answers.
    func test28_AskBeforeTurningTheSwitchOff() {
        pictureAskPanel(adding: [], number: "28", suffix: "", all: true)
    }

    /// The panel that asks for the master password before the switch goes off, empty and after a wrong answer, and the
    /// lock screen after five wrong answers, at the largest text size.
    /// After the last picture, the lock screen's title is heard with the account and the address whole.
    func test29_AskBeforeTurningTheSwitchOffLargestText() {
        pictureAskPanel(adding: Self.largestTextArguments, number: "29", suffix: "-largest-text", all: false) {
            self.expectLockTitleIdsWhole()
        }
    }

    /// The panel that asks for the master password before the switch goes off, empty and after a wrong answer, and the
    /// lock screen after five wrong answers, in light.
    func test30_AskBeforeTurningTheSwitchOffLight() {
        pictureAskPanel(adding: Self.lightArguments, number: "30", suffix: "-light", all: false)
    }

    /// The sign-in page reached from the first screen with the choice of a password, its password field empty with its
    /// eye beside it.
    func test31_SignInPasswordField() {
        guard launchOverDemoVault() else { return }
        launchDemo(Self.demoFirstRunArgument)
        if !waitUntil(60, { self.currentNewScreen() == .firstRun }) {
            dumpTree(app, as: "demo-no-first-run-for-sign-in")
            XCTFail("the made-up first run is not on show: its first screen did not come within 60 s of a launch with \(Self.demoFirstRunArgument); on show: \(newScreenOnShow())")
            return
        }
        pressNew(newFirstRunSignIn, "the first screen's sign-in press")
        pressNew(newSignInChoicePasswordPress, "the choice to sign in with a password")
        // The choice of a password opens the choice of the server first; the made-up first run offers the public one.
        pressNew(element("signInServer.public"), "the server choice's public instance")
        let field = newSignInPasswordField
        let shown = waitUntil(30, { field.exists })
        if !shown {
            dumpTree(app, as: "demo-no-sign-in-field")
        }
        step(shown ? "31-sign-in-password-field" : "31-sign-in-password-field-not-there") {}
    }

    /// The page of a recovery kit just made in Settings, as the fourteenth picture shows it, at the largest text size.
    func test32_KitShownLargestText() {
        guard launchOverKit(adding: Self.largestTextArguments, for: "32-kit-shown-largest-text") else { return }
        step("32-kit-shown-largest-text") {}
    }

    /// The page of a recovery kit just made in Settings, as the fourteenth picture shows it, at the largest text size
    /// and in light.
    func test33_KitShownLargestTextLight() {
        guard launchOverKit(adding: Self.largestTextArguments + Self.lightArguments, for: "33-kit-shown-largest-text-light") else { return }
        step("33-kit-shown-largest-text-light") {}
    }

    /// The page of the login with a one-time code, as the third picture shows it, at the largest text size.
    func test34_LoginOneTimeCodeLargestText() {
        pictureDemoCodePage(adding: Self.largestTextArguments, as: "34-login-one-time-code-largest-text")
    }

    /// The page of a recovery kit at the largest text size, where its account and its server's address wrap over lines:
    /// each is heard exactly as it is, with no mark that lets the drawn line break and no character added. No picture.
    func test35_KitIdsWholeLargestText() {
        guard launchOverKit(adding: Self.largestTextArguments, for: "35-kit-ids-whole-largest-text") else { return }
        expectIdHeardWhole(element(Self.kitEmailId), Self.demoKitEmail, "the kit's account")
        expectIdHeardWhole(element(Self.kitOriginId), Self.demoOrigin, "the address of the kit's server")
    }

    /// The page of the login with a one-time code at the largest text size: its username is heard exactly as it is, and
    /// its hidden password's mask stands on one line, heard as the words for a hidden value, never as dots or marks. One
    /// line is told by height: the mask's value is less than 1.6 times as tall as its label, which is one line in a
    /// smaller style, where two lines of the mask would be about 2.4 times as tall. Its eye and copy presses stay
    /// pressable. No picture.
    func test36_ItemIdsAndMaskLargestText() {
        guard launchOverDemoVault(adding: Self.largestTextArguments) else { return }
        guard let itemId = openNewEntry(named: Self.demoCodeLogin) else {
            XCTFail("the page of the demo's login with a one-time code did not open; on show: \(newScreenOnShow())")
            return
        }
        expectIdHeardWhole(element(Self.usernameValueId), Self.demoCodeLoginUsername, "the login's username")
        let label = element(Self.passwordLabelId)
        let mask = element(Self.passwordValueId)
        if !waitUntil(10, { mask.exists && label.exists }) {
            reachNewRow(mask)
        }
        if !waitUntil(20, { mask.exists && label.exists }) {
            dumpTree(app, as: "demo-no-hidden-password")
            XCTFail("the login's page shows no hidden password with its label; on show: \(newScreenOnShow())")
            return
        }
        let heard = mask.label
        XCTAssertFalse(Self.holdsInvisibleMark(heard), "the hidden password is heard with a mark that is drawn as nothing: \(Self.scalars(heard))")
        XCTAssertFalse(heard.contains("•"), "the hidden password is heard as dots, not as the words for a hidden value: \(heard)")
        let maskHeight = mask.frame.height
        let labelHeight = label.frame.height
        XCTAssertGreaterThan(labelHeight, 0, "the hidden password's label has no height")
        XCTAssertLessThan(maskHeight, labelHeight * 1.6, "the hidden password's mask stands on more than one line: \(maskHeight) points tall beside its one-line label of \(labelHeight)")
        // Beside the mask or on their own line under it, the eye and the copy stay where a finger can press them.
        let eye = element(Self.passwordShowPrefix + itemId)
        let copy = element(Self.passwordCopyPrefix + itemId)
        reachNewRow(copy)
        if !waitUntil(20, { eye.exists && copy.exists }) {
            dumpTree(app, as: "demo-no-password-presses")
            XCTFail("the hidden password's eye and copy presses do not stand; on show: \(newScreenOnShow())")
            return
        }
        XCTAssertTrue(eye.isHittable, "the hidden password's eye cannot be pressed at the largest text size")
        XCTAssertTrue(copy.isHittable, "the hidden password's copy press cannot be pressed at the largest text size")
    }

    /// The kit's groups at the first accessibility text size: the grid has fewer groups to a row, each whole.
    func test37_KitGroupsFirstAccessibilityText() {
        pictureKitGroups(adding: Self.firstAccessibilityTextArguments, as: "37-kit-groups-ax1")
    }

    /// The kit's groups at the first accessibility text size, in light.
    func test38_KitGroupsFirstAccessibilityTextLight() {
        pictureKitGroups(adding: Self.firstAccessibilityTextArguments + Self.lightArguments, as: "38-kit-groups-ax1-light")
    }

    /// The kit's groups at the largest text size.
    func test39_KitGroupsLargestText() {
        pictureKitGroups(adding: Self.largestTextArguments, as: "39-kit-groups-largest-text")
    }

    /// The kit's groups at the largest text size, in light.
    func test40_KitGroupsLargestTextLight() {
        pictureKitGroups(adding: Self.largestTextArguments + Self.lightArguments, as: "40-kit-groups-largest-text-light")
    }

    /// The kit's groups at the first accessibility text size stand whole, inside the width, in reading order, and none
    /// shrinks on its own. No picture.
    func test41_KitGroupsWholeFirstAccessibilityText() {
        expectKitGroupsWhole(adding: Self.firstAccessibilityTextArguments, for: "41-kit-groups-whole-ax1")
    }

    /// The kit's groups at the largest text size stand whole, inside the width, in reading order, and none shrinks on
    /// its own. No picture.
    func test42_KitGroupsWholeLargestText() {
        expectKitGroupsWhole(adding: Self.largestTextArguments, for: "42-kit-groups-whole-largest-text")
    }

    /// The page of the login with a one-time code, as the third picture shows it, in the light look.
    func test43_LoginOneTimeCodeLight() {
        pictureDemoCodePage(adding: Self.lightArguments, as: "43-login-one-time-code-light")
    }

    /// The page of the login with a one-time code at the largest text size, in the light look.
    func test44_LoginOneTimeCodeLargestTextLight() {
        pictureDemoCodePage(adding: Self.largestTextArguments + Self.lightArguments, as: "44-login-one-time-code-largest-text-light")
    }

    /// The page of the login with a one-time code, pictured while its code has two to five seconds left: the ring
    /// nearly empty. The demo's clock stands still on the demo's day, so its code never runs down by itself: the launch
    /// stands that clock 26 s on, and the code has 4 s left from the first look.
    func test45_LoginOneTimeCodeNearZero() {
        guard launchOverDemoVault(adding: [Self.demoCodeNearZeroArgument]) else { return }
        step("45-login-one-time-code-near-zero") {
            guard openNewEntry(named: Self.demoCodeLogin) != nil else {
                XCTFail("the page of the demo's login with a one-time code did not open; on show: \(newScreenOnShow())")
                return
            }
            guard showNewItemCode(answering: Self.demoMasterWord) else { return }
            let code = element(Self.codeValueId)
            let near = waitUntil(45) {
                guard let left = self.codeSecondsLeft(code) else { return false }
                return (2...5).contains(left)
            }
            if !near {
                dumpTree(app, as: "demo-code-not-near-zero")
                XCTFail("the one-time code's row did not say two to five seconds left within 45 s; it said \(String(describing: codeSecondsLeft(code)))")
            }
        }
    }

    /// The one-time code's row at the largest text size, once shown by its Show press: its code, its seconds left, its
    /// Hide press and its copy press all stand inside the window, and both presses can be pressed. No picture.
    func test46_LoginOneTimeCodeWholeLargestText() {
        guard launchOverDemoVault(adding: Self.largestTextArguments) else { return }
        step("46-login-one-time-code-whole-largest-text") {
            guard openNewEntry(named: Self.demoCodeLogin) != nil else {
                XCTFail("the page of the demo's login with a one-time code did not open; on show: \(newScreenOnShow())")
                return
            }
            guard showNewItemCode(answering: Self.demoMasterWord) else { return }
            let code = element(Self.codeValueId)
            reachNewRow(code)
            let copy = code.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "vault.item.code.copy.")).firstMatch
            let hide = code.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", Self.codeHidePrefix)).firstMatch
            let seconds = code.staticTexts.matching(NSPredicate(format: "label MATCHES %@", #"^\d+\s*[^\d\s].*"#)).firstMatch
            let digits = code.staticTexts.matching(NSPredicate(format: "label MATCHES %@", #"^\d( \d){5}$"#)).firstMatch
            XCTAssertTrue(waitUntil(20) { copy.exists && hide.exists && seconds.exists && digits.exists }, "the code's row lacks its code, its seconds left, its Hide press or its copy press; on show: \(newScreenOnShow())")
            let window = app.windows.firstMatch.frame
            for (part, what) in [(digits, "the code"), (seconds, "the seconds left"), (hide, "the Hide press"), (copy, "the copy press")] where part.exists {
                let frame = part.frame
                XCTAssertTrue(frame.minX >= window.minX - 0.5 && frame.maxX <= window.maxX + 0.5, "\(what) stands outside the window's width: \(frame) in \(window)")
            }
            XCTAssertTrue(hide.isHittable, "the Hide press cannot be pressed at the largest text size")
            XCTAssertTrue(copy.isHittable, "the copy press cannot be pressed at the largest text size")
        }
    }

    // MARK: - The one-time code behind the ask, beside the password row

    /// The hidden one-time code, in the four looks: one field row under its label, its mask on one line (never as dots
    /// to a screen reader) with its Show and copy presses, the password row standing on the same page.
    func test78_CodeHidden() {
        pictureInFourLooks("78-code-hidden") { extra in
            guard let itemId = self.openDemoCodePage(adding: extra) else { return nil }
            return self.element(Self.codeShowPrefix + itemId)
        } check: { _, largest in
            self.expectDemoCodeHidden(largest: largest)
        }
    }

    /// The shown one-time code with its ring mid-count, in the four looks: shown by its Show press (the ask answered),
    /// then waited for until it has between 8 and 22 seconds left, shown again where its period ended meanwhile; its
    /// Hide press and its copy press in the row, the password row on the same page.
    func test79_CodeShownMidCount() {
        pictureInFourLooks("79-code-shown-mid-count") { extra in
            guard self.openDemoCodePage(adding: extra) != nil else { return nil }
            guard self.showNewItemCode(answering: Self.demoMasterWord) else { return nil }
            let code = self.element(Self.codeValueId)
            var mid = false
            for _ in 0..<3 where !mid {
                mid = self.waitUntil(25) {
                    guard let left = self.codeSecondsLeft(code) else { return false }
                    return (8...22).contains(left)
                }
                if !mid && !self.newElement(beginningWith: Self.codeHidePrefix).exists {
                    guard self.showNewItemCode(answering: Self.demoMasterWord) else { return nil }
                }
            }
            XCTAssertTrue(mid, "the shown code never had between 8 and 22 seconds left; it said \(String(describing: self.codeSecondsLeft(code)))")
            return self.newElement(beginningWith: Self.codeHidePrefix)
        } check: { _, _ in
            XCTAssertTrue(self.element(Self.passwordValueId).exists, "the password row does not stand on the page beside the shown code")
        }
    }

    /// The one-time code after its period, in the four looks: shown by its Show press (the ask answered), then left until
    /// its period ends; the row is back to hidden in place, its Show press stands again, and nothing asks.
    func test80_CodeBackToHiddenAfterThePeriod() {
        pictureInFourLooks("80-code-back-to-hidden") { extra in
            guard let itemId = self.openDemoCodePage(adding: extra) else { return nil }
            guard self.showNewItemCode(answering: Self.demoMasterWord) else { return nil }
            let show = self.element(Self.codeShowPrefix + itemId)
            let asked = self.newAskField
            let back = self.waitUntil(40) { show.exists || asked.exists }
            XCTAssertTrue(back, "the shown code did not go back to hidden within 40 s; on show: \(self.newScreenOnShow())")
            XCTAssertFalse(asked.exists, "an ask came by itself when the code's period ended")
            return show
        } check: { _, largest in
            XCTAssertFalse(self.newAskField.exists, "an ask stands after the code's period ended")
            self.expectDemoCodeHidden(largest: largest)
        }
    }

    /// The hidden one-time code just copied, in the four looks: its copy pressed, the ask answered, and the line of the
    /// copy under the row while the code stays hidden; the password row on the same page.
    func test81_CodeCopied() {
        pictureInFourLooks("81-code-copied") { extra in
            guard let itemId = self.openDemoCodePage(adding: extra) else { return nil }
            let copy = self.element(Self.codeCopyPrefix + itemId)
            let said = self.element(Self.codeCopiedId)
            self.pressNew(copy, "the hidden code's copy press")
            guard self.answerNewAsk(with: Self.demoMasterWord, at: "the code's copy", required: true, until: { said.exists }) else { return nil }
            if !self.waitUntil(10, { said.exists }) { return nil }
            XCTAssertGreaterThanOrEqual(said.frame.minY, copy.frame.maxY - 0.5, "the line of the copy does not stand under the code's row: \(said.frame) under \(copy.frame)")
            return said
        } check: { _, _ in
            XCTAssertTrue(self.newElement(beginningWith: Self.codeShowPrefix).exists, "the copy showed the code: its Show press is gone")
        }
    }

    /// A new process over the demo vault with the arguments [extra] added, the page of its login with a one-time code
    /// opened and its code's row brought where it shows, under the password row; the item's id, or nil with the test
    /// failed.
    private func openDemoCodePage(adding extra: [String]) -> String? {
        guard launchOverDemoVault(adding: extra) else { return nil }
        guard let itemId = openNewEntry(named: Self.demoCodeLogin) else {
            XCTFail("the page of the demo's login with a one-time code did not open; on show: \(newScreenOnShow())")
            return nil
        }
        reachNewRow(element(Self.codeLabelId))
        return itemId
    }

    /// The code's row as hidden: its label over the mask, which is heard as words, never as dots, and stands on one line
    /// (less than 1.6 times as tall as its one-line label, as the password's mask is checked) at the largest text size
    /// too; its Show press stands and no digit of a code is drawn; the password row stands on the same page.
    private func expectDemoCodeHidden(largest: Bool) {
        let label = element(Self.codeLabelId)
        let mask = element(Self.codeValueId)
        XCTAssertTrue(waitUntil(10) { label.exists && mask.exists }, "the hidden code has no label over its mask; on show: \(newScreenOnShow())")
        XCTAssertFalse(mask.label.contains("•"), "the hidden code is heard as dots, not as the words for a hidden value: \(mask.label)")
        XCTAssertFalse(mask.label.contains(where: \.isNumber), "the hidden code's row holds a digit: \(mask.label)")
        if largest && label.frame.height > 0 {
            XCTAssertLessThan(mask.frame.height, label.frame.height * 1.6, "the hidden code's mask stands on more than one line: \(mask.frame.height) points tall beside its label of \(label.frame.height)")
        }
        XCTAssertTrue(newElement(beginningWith: Self.codeShowPrefix).exists, "the hidden code has no Show press")
        XCTAssertTrue(element(Self.passwordValueId).exists, "the password row does not stand on the page beside the code")
    }

    /// The website row of the login with a one-time code: its address, the press that opens it and its copy at the far
    /// right, at the default text size.
    func test47_WebsiteRow() {
        pictureDemoWebsiteRow(adding: [], as: "47-website-row")
    }

    /// The same website row at the largest text size.
    func test48_WebsiteRowLargestText() {
        pictureDemoWebsiteRow(adding: Self.largestTextArguments, as: "48-website-row-largest-text")
    }

    /// The same website row in the light look.
    func test49_WebsiteRowLight() {
        pictureDemoWebsiteRow(adding: Self.lightArguments, as: "49-website-row-light")
    }

    /// The same website row at the largest text size, in the light look.
    func test50_WebsiteRowLargestTextLight() {
        pictureDemoWebsiteRow(adding: Self.largestTextArguments + Self.lightArguments, as: "50-website-row-largest-text-light")
    }

    /// Settings' account ID as a field row with its copy press, at the default text size.
    func test51_AccountIdField() {
        pictureDemoAccountId(adding: [], as: "51-account-id-field")
    }

    /// The same account ID at the largest text size.
    func test52_AccountIdFieldLargestText() {
        pictureDemoAccountId(adding: Self.largestTextArguments, as: "52-account-id-field-largest-text")
    }

    /// The same account ID in the light look.
    func test53_AccountIdFieldLight() {
        pictureDemoAccountId(adding: Self.lightArguments, as: "53-account-id-field-light")
    }

    /// The same account ID at the largest text size, in the light look.
    func test54_AccountIdFieldLargestTextLight() {
        pictureDemoAccountId(adding: Self.largestTextArguments + Self.lightArguments, as: "54-account-id-field-largest-text-light")
    }

    /// Over the demo vault with the arguments [extra] added: the page of the login with a one-time code, its website row
    /// brought to where it shows and checked (an open press to the left of its copy, no line that it is not opened), and
    /// pictured as [picture].
    private func pictureDemoWebsiteRow(adding extra: [String], as picture: String) {
        guard launchOverDemoVault(adding: extra) else { return }
        step(picture) {
            guard openNewEntry(named: Self.demoCodeLogin) != nil else {
                XCTFail("the page of the demo's login with a one-time code did not open; on show: \(newScreenOnShow())")
                return
            }
            expectNewWebsiteRow(opens: true)
        }
    }

    /// The account ID just copied: the press's check and the line of the copy, at the default text size.
    func test65_AccountIdCopied() {
        pictureDemoAccountId(adding: [], as: "65-account-id-copied", copied: true)
    }

    /// The account ID just copied, at the largest text size.
    func test66_AccountIdCopiedLargestText() {
        pictureDemoAccountId(adding: Self.largestTextArguments, as: "66-account-id-copied-largest-text", copied: true)
    }

    /// The menu of a member of the shared vault, opened by the entry's own activation (a tap), in the four looks: the
    /// system's dialog titled with the person, the member's presses in the list's order (Remove marked destructive) and
    /// the system's Cancel. Something stands over the page after the tap, the member's Remove (a losing press, which a
    /// screen reader reaches only through this dialog) stands in it, and a text of the person's own words that the page
    /// did not hold before the tap titles it.
    func test67_MemberMenu() {
        pictureInFourLooks("67-member-menu") { extra in
            guard let member = self.openDemoMemberWithAMenu(adding: extra, for: "67-member-menu") else { return nil }
            let removeId = Self.memberRemovePrefix + String(member.identifier.dropFirst(Self.memberEntryPrefix.count))
            let title = member.label.components(separatedBy: ", ").first ?? ""
            let titled = self.app.staticTexts.matching(NSPredicate(format: "label == %@", title))
            let titledBefore = titled.count
            let onPage = self.newHittableButtons(words: "Remove").count
            XCTAssertEqual(onPage, 0, "the members page holds a Remove of its own before the menu opens")
            self.pressNew(member, "the first member's entry with a menu on the shared vault's members page")
            guard let remove = self.newOverButton(removeId, words: "Remove", "the Remove press in the member's menu", anywhere: onPage == 0) else { return nil }
            XCTAssertTrue(self.newSomethingOver, "no dialog stands over the page after the entry's activation; on show: \(self.newScreenOnShow())")
            XCTAssertFalse(title.isEmpty, "the member's entry has no words to title its menu: \(member.label)")
            XCTAssertGreaterThan(titled.count, titledBefore, "the member's menu is not titled with the person (\(title)): no new text of those words came with it; on show: \(self.newScreenOnShow())")
            return remove
        } check: { _, _ in }
    }

    /// Password health's check run with its login's password just copied, default text, dark: the copy press's check and
    /// the line of the copy stand at the tap, drawn by the copy's own sign, not at the next change elsewhere. The line of
    /// the copy must stand within 3 s of the tap, under the copy press, and the press's words must change.
    func test75_HealthRunCopied() {
        guard launchOverDemoVault() else { return }
        var root: String?
        XCTContext.runActivity(named: "75-open-health-run") { _ in
            openNewHealth()
            root = startNewHealthCheckOfNeverChecked()
        }
        guard let root else {
            step("75-health-run-copied-not-there") {}
            return
        }
        let copy = element(root + ".copy")
        let said = element(root + ".copy.said")
        if !waitUntil(10, { copy.exists }) {
            _ = reachNewRow(copy)
        }
        guard copy.exists else {
            dumpTree(app, as: "demo-no-health-run-copy")
            XCTFail("the check run's login offers no copy of its password; \(newHealthOnShow())")
            step("75-health-run-copied-not-there") {}
            return
        }
        let before = copy.label
        pressNew(copy, "the check run's copy of the login's password")
        // The copy asks for the demo vault's master password unless a yes of the last 30 s still stands: within 3 s of
        // the tap the ask or the line must come, and where the ask came, the line within 3 s of its answer.
        guard answerNewAsk(with: Self.demoMasterWord, at: "the check run's copy of the login's password", required: false, timeout: 3, until: { said.exists }) else { return }
        let shown = waitUntil(3) { said.exists }
        XCTAssertTrue(shown, "the line of the copy did not stand within 3 s of the tap; \(newHealthOnShow())")
        if shown {
            XCTAssertGreaterThanOrEqual(said.frame.minY, copy.frame.maxY - 0.5, "the line of the copy does not stand under the copy press: \(said.frame) under \(copy.frame)")
            XCTAssertNotEqual(copy.label, before, "the copy press's words did not change at the copy: \(copy.label)")
        }
        step(shown ? "75-health-run-copied" : "75-health-run-copied-not-there") {}
    }

    /// The same member's presses opened by a long press on the entry, as the system's context menu, default text, dark.
    /// No dialog may stand after the long press: the picture is of the context menu, never of the tap's dialog.
    func test68_MemberContextMenu() {
        guard let member = openDemoMemberWithAMenu(adding: [], for: "68-member-context-menu") else {
            step("68-member-context-menu-not-there") {}
            return
        }
        let removeId = Self.memberRemovePrefix + String(member.identifier.dropFirst(Self.memberEntryPrefix.count))
        let onPage = newHittableButtons(words: "Remove").count
        member.press(forDuration: 1.2)
        let remove = newOverButton(removeId, words: "Remove", "the Remove press in the member's context menu", anywhere: onPage == 0)
        XCTAssertFalse(app.sheets.firstMatch.exists || app.alerts.firstMatch.exists, "a dialog stands after the long press, where the context menu should; on show: \(newScreenOnShow())")
        step(remove != nil ? "68-member-context-menu" : "68-member-context-menu-not-there") {}
    }

    /// Settings' Appearance in the four looks: Auto, Light and Dark as one segmented control, the kept choice selected;
    /// at the largest text size, where the words do not fit a segment, the three choice rows with the kept one checked.
    func test69_AppearanceSegmented() {
        pictureInFourLooks("69-appearance") { extra in
            guard self.launchOverDemoVault(adding: extra) else { return nil }
            self.openNewSettings()
            return self.demoSegmentsOrRows(Self.appearanceId, rows: Self.appearanceRows, what: "Settings' Appearance")
        } check: { proof, _ in
            // The light looks keep Light as the app's own choice, the others Auto: one of them is chosen, never two.
            self.expectDemoSegmentsChosen(proof, rows: Self.appearanceRows, chosen: nil, what: "Settings' Appearance")
        }
    }

    /// Password health with each of its tabs chosen, in the four looks: the tabs as one segmented control (or, where the
    /// words do not fit, as rows) under the checks, and only the chosen tab's part under them.
    func test70_HealthTabs() {
        for (n, (part, words)) in Self.healthTabs.enumerated() {
            pictureInFourLooks("\(70 + n)-health-tab-\(part)") { extra in
                guard self.launchOverDemoVault(adding: extra) else { return nil }
                self.openNewHealth()
                if n > 0 {
                    self.chooseNewHealthTab(part, words: words)
                }
                return self.demoSegmentsOrRows(self.newHealthTabsId, rows: Self.healthTabs.map { self.newHealthTabsId + "." + $0.0 }, what: "the health page's tabs")
            } check: { proof, _ in
                self.expectDemoSegmentsChosen(proof, rows: Self.healthTabs.map { self.newHealthTabsId + "." + $0.0 }, chosen: n, what: "the health page's tabs")
                // No part draws a title of its own under the tabs: the chosen segment names it.
                let titles = ["vault.health.passwords.title", "vault.health.duplicates.title", "vault.health.checked.title"]
                XCTAssertEqual(titles.filter { self.element($0).exists }, [], "a part draws a title under the tabs")
                // No other tab's part stands: none of the rows only that part draws is there. (The chosen part's own rows
                // may lie below the screen, where the list does not build them, so they are not looked for: the page is
                // not scrolled before its picture.)
                let partRows = ["vault.health.password.", "vault.health.duplicate.", "vault.health.checked.line"]
                let others = partRows.indices.filter { at in
                    at != n && self.app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", partRows[at])).firstMatch.exists
                }
                XCTAssertEqual(others, [], "the health page shows another tab's part beside its chosen one")
            }
        }
    }

    /// The new login's vault choice, with the demo's two vaults and then with a third made first on the page of shared
    /// vaults, in the four looks: never segmented, each vault a choice row with its owner line.
    func test73_NewLoginVaultChoiceAsRows() {
        for (count, made) in [(2, false), (3, true)] {
            pictureInFourLooks("\(count == 2 ? 73 : 74)-new-login-vault-choice-\(count)-vaults") { extra in
                guard self.launchOverDemoVault(adding: extra) else { return nil }
                if made {
                    self.openNewSharing()
                    self.createNewSharedVault(named: Self.demoThirdVault)
                    self.leaveNewSharing()
                }
                guard let root = self.openNewLoginForm() else { return nil }
                let label = self.element(root + ".into.label")
                _ = self.reachNewRow(label)
                return label
            } check: { label, _ in
                let root = String(label.identifier.dropLast(".into.label".count))
                let choices = self.app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", root + ".into.")).allElementsBoundByIndex.filter { $0.identifier != root + ".into.label" && $0.identifier != root + ".into.sees" }
                XCTAssertEqual(choices.count, count, "the new login offers \(count) vaults as rows: \(choices.map(\.identifier))")
                XCTAssertFalse(self.app.segmentedControls.firstMatch.exists, "a segmented control stands on the new login's page")
            }
        }
    }

    // MARK: - Pages shown as sheets

    /// Settings in its sheet over the demo's vault list, the list frozen under it, in the four looks.
    func test82_SettingsSheet() {
        pictureInFourLooks("82-settings-sheet") { extra in
            guard self.launchOverDemoVault(adding: extra) else { return nil }
            self.openNewSettingsPage()
            return self.newSettingsBack
        } check: { done, _ in
            self.listUnderTheSheetIsOutOfReach("the sheet of Settings")
            XCTAssertTrue(done.isHittable, "the Done of the sheet of Settings cannot be tapped")
        }
    }

    /// The editor of the demo's login with a one-time code in its sheet over the login's page, the page frozen under it
    /// with its values hidden, in the four looks.
    func test83_EditorSheet() {
        pictureInFourLooks("83-editor-sheet") { extra in
            guard self.launchOverDemoVault(adding: extra) else { return nil }
            guard let itemId = self.openNewEntry(named: Self.demoCodeLogin) else { return nil }
            guard let root = self.openNewItemEditor(itemId: itemId) else { return nil }
            return self.element(root + ".back")
        } check: { cancel, _ in
            self.itemPageUnderTheSheetIsOutOfReach()
            XCTAssertTrue(cancel.isHittable, "the Cancel of the editor's sheet cannot be tapped")
        }
    }

    /// A new login's editor in its sheet over the demo's vault list, the list frozen under it, in the four looks.
    func test84_NewItemSheet() {
        pictureInFourLooks("84-new-item-sheet") { extra in
            guard self.launchOverDemoVault(adding: extra) else { return nil }
            guard let root = self.openNewLoginForm() else { return nil }
            return self.element(root + ".back")
        } check: { cancel, _ in
            self.listUnderTheSheetIsOutOfReach("the new login's sheet")
            XCTAssertTrue(cancel.isHittable, "the Cancel of the new login's sheet cannot be tapped")
        }
    }

    /// The rows of the vault list's bar, by their ids, each of which the frozen list under a sheet keeps out of reach:
    /// its search, its New, its Settings press and its Lock press.
    private static let vaultListRows = ["vault.search", "vault.new", "vault.settings", "vault.lock"]
    /// The presses of a page's bar that the accessibility tree still lists under a sheet, though the frozen page hides
    /// them as it hides the rest: New of the vault list, which is drawn as the system's menu, and the way back of an
    /// item's page. Each is held to be out of reach of a tap and, where it is listed, disabled; every other row of a
    /// page under a sheet is held to be out of the tree.
    private static let barPressesListedUnderASheet = ["vault.new", "vault.item.back"]

    /// The vault list under the sheet of [what] is frozen: none of its rows is in reach of a tap, and none is in the
    /// accessibility tree but New, which is disabled where it is listed, and the search field the system draws in the
    /// list's bar. That field, found by its type, stays drawn under the sheet on purpose and holds nothing there, so it
    /// is held to be out of reach of a tap only. No item of the list is in the tree. Where the field or New is listed,
    /// the tree is kept once, before any check, so that their types and flags can be read.
    private func listUnderTheSheetIsOutOfReach(_ what: String, file: StaticString = #filePath, line: UInt = #line) {
        let field = newVaultSearchField
        if field.exists || element("vault.new").exists {
            dumpTree(app, as: "demo-listed-under-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
        }
        XCTAssertFalse(field.exists && field.isHittable, "the vault list's search field, found by its type, is in reach of a tap under \(what); on show: \(newScreenOnShow())", file: file, line: line)
        rowsUnderTheSheetAreOutOfReach(Self.vaultListRows, of: "the vault list", under: what, file: file, line: line)
        XCTAssertFalse(newVaultItem.exists, "an item of the vault list is in the accessibility tree under \(what); on show: \(newScreenOnShow())", file: file, line: line)
    }

    /// The item's page under the editor's sheet is frozen: its way back, which the accessibility tree still lists
    /// under a sheet, is out of reach of a tap and disabled where it is listed. Where it is listed, the tree is kept
    /// once, before the check, so that its type and flags can be read.
    private func itemPageUnderTheSheetIsOutOfReach(file: StaticString = #filePath, line: UInt = #line) {
        if newItemBack.exists {
            dumpTree(app, as: "demo-listed-under-the-editor")
        }
        rowsUnderTheSheetAreOutOfReach(["vault.item.back"], of: "the item's page", under: "the editor's sheet", file: file, line: line)
    }

    /// The rows [ids] of [page] under the sheet of [what]: none is in reach of a tap, and none is in the accessibility
    /// tree but a press of [barPressesListedUnderASheet], which is disabled where it is listed.
    private func rowsUnderTheSheetAreOutOfReach(_ ids: [String], of page: String, under what: String, file: StaticString = #filePath, line: UInt = #line) {
        for id in ids {
            let row = element(id)
            if Self.barPressesListedUnderASheet.contains(id) {
                if let listed = try? row.snapshot(), listed.isEnabled {
                    XCTFail("\(id) of \(page) is in the accessibility tree under \(what), and enabled; on show: \(newScreenOnShow())", file: file, line: line)
                }
            } else {
                XCTAssertFalse(row.exists, "\(id) of \(page) is in the accessibility tree under \(what); on show: \(newScreenOnShow())", file: file, line: line)
            }
            XCTAssertFalse(row.exists && row.isHittable, "\(id) of \(page) can be tapped under \(what); on show: \(newScreenOnShow())", file: file, line: line)
        }
    }

    // MARK: - The search in the bar, the pull to sync and the sync mark

    /// The demo's vault list with its search field in the bar, at rest: Sync now first of the bar's trailing presses and
    /// no sync mark, in the four looks.
    func test85_VaultBarSearch() {
        pictureInFourLooks("85-vault-bar-search") { extra in
            guard self.launchOverDemoVault(adding: extra) else { return nil }
            return self.newVaultSearchField
        } check: { search, _ in
            XCTAssertTrue(search.isHittable, "the vault list's search field in the bar cannot be tapped")
            XCTAssertTrue(self.newSyncNowPress.exists, "Sync now does not stand in the vault list's bar at rest")
            XCTAssertFalse(self.element(Self.syncMarkId).exists, "the sync mark stands in the vault list's bar at rest")
        }
    }

    /// The demo's vault list pulled down to sync, the pull's spinner running at the top of its rows, in the four looks.
    /// The demo's pretend server holds every sync (`-AndvariDemoSyncHeld`, which only tests 86 and 87 pass), so the
    /// sync is still running when the picture is taken.
    func test86_PulledDownSync() {
        pictureInFourLooks("86-pulled-down-sync") { extra in
            guard self.launchOverDemoVault(adding: [Self.demoSyncHeldArgument] + extra) else { return nil }
            self.pullTheDemoListDown()
            return self.element(Self.syncMarkId)
        } check: { _, _ in
            XCTAssertTrue(self.app.scrollViews.firstMatch.activityIndicators.firstMatch.exists, "no spinner of the pull runs on the vault list")
            XCTAssertFalse(self.newSyncNowPress.exists, "Sync now stands in the bar while the pull's sync runs")
        }
    }

    /// The sync mark standing in the demo's vault list's bar, first of its trailing items in Sync now's place, while a
    /// sync runs, in the four looks. The demo's pretend server holds every sync (`-AndvariDemoSyncHeld`), and Sync now,
    /// where it stands, starts one.
    func test87_SyncMarkInTheBar() {
        pictureInFourLooks("87-sync-mark-in-bar") { extra in
            guard self.launchOverDemoVault(adding: [Self.demoSyncHeldArgument] + extra) else { return nil }
            let press = self.newSyncNowPress
            if self.waitUntil(10, { press.exists && press.isHittable }) {
                self.pressNew(press, "the vault list's Sync now")
            }
            return self.element(Self.syncMarkId)
        } check: { mark, _ in
            XCTAssertFalse(self.newSyncNowPress.exists, "Sync now stands in the bar beside the sync mark")
            XCTAssertFalse(mark.label.isEmpty, "the sync mark has no words for a screen reader")
        }
    }

    /// The Debug launch argument that starts the demo with its pretend server holding every sync, and the id of the
    /// sync mark in the vault list's bar.
    private static let demoSyncHeldArgument = "-AndvariDemoSyncHeld"
    private static let syncMarkId = "vault.syncing"

    /// The demo's vault list pulled down from near the top of its rows, as a person pulls it to sync: slowly, and
    /// held at its end before the finger lifts, as a quick drag let go at once may end before the list's refresh
    /// starts. A pull whose spinner does not run on the list within 10 s fails the test with the tree, naming the
    /// list's frame and what is on show, so that a pull the gesture missed is told from one the list did not take.
    private func pullTheDemoListDown() {
        let list = app.scrollViews.firstMatch
        let from = list.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.15))
        let to = list.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.85))
        from.press(forDuration: 0.1, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 1.0)
        let spinner = list.activityIndicators.firstMatch
        if !waitUntil(10, { spinner.exists }) {
            dumpTree(app, as: "demo-pull-no-spinner")
            let frame = (try? list.snapshot()).map { "at \($0.frame)" } ?? "with no frame to read"
            XCTFail("no spinner of the pull ran on the vault list within 10 s of a slow pull held at its end; the list's scroll view stands \(frame); on show: \(newScreenOnShow())")
        }
    }

    /// Settings' Appearance: its segmented choice's id, and its three choices' own rows (Auto, Light, Dark).
    private static let appearanceId = "vault.settings.appearance"
    private static let appearanceRows = ["vault.settings.appearance.auto", "vault.settings.appearance.light", "vault.settings.appearance.dark"]
    /// The health page's tabs: each one's part, as its row's id ends, and its words.
    private static let healthTabs = [("passwords", "Passwords"), ("duplicates", "Duplicates"), ("checked", "Last checked")]
    /// The shared vault test 74 makes in the demo, so the new login offers three vaults.
    private static let demoThirdVault = "Travel"

    /// A segmented choice of id [id], or, where its words did not fit a segment, its choices' own [rows]: whichever
    /// stands, brought where it shows. Nil where neither stands within 30 s.
    private func demoSegmentsOrRows(_ id: String, rows: [String], what: String) -> XCUIElement? {
        let control = app.segmentedControls[id]
        let first = element(rows[0])
        if !waitUntil(30, { control.exists || first.exists }) {
            XCTFail("\(what) stood neither as a segmented control nor as rows within 30 s; on show: \(newScreenOnShow())")
            return nil
        }
        let proof = control.exists ? control : first
        _ = reachNewRow(proof)
        return proof
    }

    /// One choice of a segmented choice (or of its [rows]) is selected, and no other: the one at [chosen] where it is
    /// given. Where the rows stand, a print says the words did not fit, so the round tells which look fell back.
    private func expectDemoSegmentsChosen(_ proof: XCUIElement, rows: [String], chosen: Int?, what: String) {
        let selected: [Int]
        if proof.elementType == .segmentedControl {
            let segments = proof.buttons.allElementsBoundByIndex
            XCTAssertEqual(segments.count, rows.count, "\(what): \(rows.count) segments: \(segments.map(\.label))")
            selected = segments.indices.filter { segments[$0].isSelected }
        } else {
            print("expectDemoSegmentsChosen: \(what) drawn as rows: the words did not fit a segment")
            selected = rows.indices.filter { element(rows[$0]).isSelected }
        }
        XCTAssertEqual(selected.count, 1, "\(what): one choice alone selected: \(selected)")
        if let chosen {
            XCTAssertEqual(selected, [chosen], "\(what): the choice at \(chosen) selected")
        }
    }

    /// Over the demo vault with the arguments [extra] added: Settings, its account ID brought to where it shows and
    /// checked (one field row with its copy press), where [copied] its copy pressed and confirmed, and pictured as
    /// [picture] (within the copy's 3.5 s where [copied]).
    private func pictureDemoAccountId(adding extra: [String], as picture: String, copied: Bool = false) {
        guard launchOverDemoVault(adding: extra) else { return }
        step(picture) {
            openNewSettingsPage()
            expectNewAccountIdField()
            if copied {
                copyNewAccountId()
            }
        }
    }

    /// The seconds the one-time code's row says it has left, read off its spoken words of the time left (the words
    /// begin with the number); nil where the row says none.
    private func codeSecondsLeft(_ code: XCUIElement) -> Int? {
        for label in code.staticTexts.allElementsBoundByIndex.map(\.label) where label.range(of: #"^\d+\s*[^\d\s]"#, options: .regularExpression) != nil {
            return Int(String(label.prefix { $0.isNumber }))
        }
        return nil
    }

    /// Over the made-up kit with the arguments [extra] added: its groups brought to where they show, pictured as
    /// [picture]. Where they do not come, the picture is taken of what stands under [picture] with "-not-there" at its end.
    private func pictureKitGroups(adding extra: [String], as picture: String) {
        guard launchOverKit(adding: extra, for: picture) else { return }
        let groups = element(Self.kitGroupsId)
        reachNewRow(groups)
        let shown = waitUntil(20, { groups.exists })
        if !shown {
            dumpTree(app, as: "demo-no-kit-groups")
        }
        step(shown ? picture : picture + "-not-there") {}
    }

    /// Over the made-up kit with the arguments [extra] added: each of its groups stands as one text, the whole group,
    /// inside the window's width and over no other group; in reading order, each is to the right of the one before on
    /// the same row or below it; and each is at least 85 percent as tall as the tallest, so no group shrank on its own
    /// while the others kept their size. A group broken over two lines would be about twice as tall as the others. The
    /// groups are the row's texts of three characters or more; the numbers above them have one or two.
    private func expectKitGroupsWhole(adding extra: [String], for what: String) {
        guard launchOverKit(adding: extra, for: what) else { return }
        let grid = element(Self.kitGroupsId)
        reachNewRow(grid)
        if !waitUntil(20, { grid.exists }) {
            dumpTree(app, as: "demo-no-kit-groups")
            XCTFail("\(what): the kit's groups do not stand on its page; on show: \(newScreenOnShow())")
            return
        }
        let frames = grid.staticTexts.allElementsBoundByIndex.filter { $0.label.count >= 3 }.map { $0.frame }
        XCTAssertEqual(frames.count, Self.kitGroupCount, "\(what): the kit's page does not show each group as one text")
        let window = app.windows.firstMatch.frame
        let tallest = frames.map { $0.height }.max() ?? 0
        for (i, frame) in frames.enumerated() {
            XCTAssertGreaterThanOrEqual(frame.minX, window.minX - 1, "\(what): group \(i + 1) begins left of the window: \(frame)")
            XCTAssertLessThanOrEqual(frame.maxX, window.maxX + 1, "\(what): group \(i + 1) ends right of the window: \(frame)")
            XCTAssertGreaterThanOrEqual(frame.height, tallest * 0.85 - 1, "\(what): group \(i + 1) shrank on its own: \(frame.height) points tall beside \(tallest)")
            for j in 0..<i {
                XCTAssertFalse(frame.insetBy(dx: 1, dy: 1).intersects(frames[j].insetBy(dx: 1, dy: 1)), "\(what): group \(i + 1) lies over group \(j + 1)")
            }
            if i > 0 {
                let before = frames[i - 1]
                let sameRow = abs(frame.minY - before.minY) < 2 && frame.minX > before.maxX - 1
                let below = frame.minY >= before.maxY - 1
                XCTAssertTrue(sameRow || below, "\(what): group \(i + 1) is neither right of group \(i) on its row nor below it: \(frame) after \(before)")
            }
        }
    }

    /// [shown], reached on its page, is heard exactly as [id]: with no mark that lets the drawn line break or keeps a
    /// mask whole, and no hyphen or other character added.
    private func expectIdHeardWhole(_ shown: XCUIElement, _ id: String, _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        if !waitUntil(10, { shown.exists }) {
            reachNewRow(shown)
        }
        if !waitUntil(20, { shown.exists }) {
            dumpTree(app, as: "demo-no-id-line")
            XCTFail("\(what) does not stand on its page; on show: \(newScreenOnShow())", file: file, line: line)
            return
        }
        let heard = shown.label
        XCTAssertFalse(Self.holdsInvisibleMark(heard), "\(what) is heard with a mark that is drawn as nothing: \(Self.scalars(heard))", file: file, line: line)
        XCTAssertEqual(heard, id, "\(what) is heard exactly as it is, with no character added", file: file, line: line)
    }

    /// On the lock screen after five wrong answers at the largest text size: its title names the demo's account and its
    /// server's address, each whole, and holds no mark that is drawn as nothing. The title's other words are not read.
    private func expectLockTitleIdsWhole() {
        let title = element(Self.lockTitleId)
        if !waitUntil(10, { title.exists }) {
            reachNewRow(title)
        }
        if !title.exists {
            dumpTree(app, as: "demo-no-lock-title")
            XCTFail("the lock screen shows no title; on show: \(newScreenOnShow())")
            return
        }
        let heard = title.label
        XCTAssertFalse(Self.holdsInvisibleMark(heard), "the lock screen's title is heard with a mark that is drawn as nothing: \(Self.scalars(heard))")
        XCTAssertTrue(heard.contains(Self.demoEmail), "the lock screen's title does not hold the account whole: \(heard)")
        XCTAssertTrue(heard.contains(Self.demoOrigin), "the lock screen's title does not hold the server's address whole: \(heard)")
    }

    /// Whether [text] holds a zero-width space or a word joiner: the marks that let an id's drawn line break, or keep a
    /// mask whole, which only the drawing may hold.
    private static func holdsInvisibleMark(_ text: String) -> Bool {
        text.unicodeScalars.contains { $0.value == 0x200B || $0.value == 0x2060 }
    }

    /// [text]'s characters as their code points, so a mark drawn as nothing shows in a failure.
    private static func scalars(_ text: String) -> String {
        text.unicodeScalars.map { String(format: "U+%04X", $0.value) }.joined(separator: " ")
    }

    /// Over the demo vault with the arguments [extra] added: the members page of the shared vault, as the fifth picture
    /// opens it; the first member's entry with a menu, a tap on it, and its menu's Remove pressed; and the question that
    /// stands over the page as an alert (the person, the warning, Remove, Move everything and Cancel), pictured as
    /// [picture]; then the alert's Cancel. Where the entry, the press or the alert does not come, the picture is taken of
    /// what stands under [picture] with "-not-there" at its end, and the case goes on green. The yes is never pressed.
    private func pictureMemberRemovalQuestion(adding extra: [String], as picture: String) {
        guard let member = openDemoMemberWithAMenu(adding: extra, for: picture) else {
            step(picture + "-not-there") {}
            return
        }
        // The entry's id ends with the member's number, as the ids of its presses and of the question its Remove asks do.
        let removeId = Self.memberRemovePrefix + String(member.identifier.dropFirst(Self.memberEntryPrefix.count))
        let onPage = newHittableButtons(words: "Remove").count
        pressNew(member, "the first member's entry with a menu on the shared vault's members page")
        guard let remove = newOverButton(removeId, words: "Remove", "the Remove press in the member's menu", anywhere: onPage == 0, required: false) else {
            dumpTree(app, as: "demo-no-member-remove")
            step(picture + "-not-there") {}
            return
        }
        remove.tap()
        let alert = app.alerts.firstMatch
        let asked = waitUntil(30, { alert.exists })
        if !asked {
            dumpTree(app, as: "demo-no-member-removal-question")
        }
        step(asked ? picture : picture + "-not-there") {}
        if !asked { return }
        // At the largest text sizes the system lets an alert of three actions scroll, and its Cancel stands last, below
        // the part that shows. The alert is scrolled from its words, never from an action, and the drag ends above the
        // alert (a slide that ends on an action chooses it, and the yes is never pressed), until its Cancel can be pressed.
        let cancel = alert.buttons[removeId + ".cancel"]
        for _ in 0..<4 where !(cancel.exists && cancel.isHittable) {
            guard let words = alert.staticTexts.allElementsBoundByIndex.first(where: { $0.isHittable }) else { break }
            words.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
                .press(forDuration: 0.1, thenDragTo: alert.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: -0.1)))
        }
        pressNewOver(removeId + ".cancel", words: "Cancel", "Cancel of the question before a member's removal")
        if !waitUntil(30, { !alert.exists }) {
            dumpTree(app, as: "demo-member-removal-question-stays")
            XCTFail("the question before a member's removal still stood 30 s after its Cancel; on show: \(newScreenOnShow())")
        }
    }

    /// Over the demo vault with the arguments [extra] added: the members page of the shared vault, as the fifth picture
    /// opens it, and its first member's entry that has a menu (a button), brought where it can be tapped. Nil where the
    /// page or such an entry does not come within 10 s, the tree saved under [picture]'s name.
    private func openDemoMemberWithAMenu(adding extra: [String], for picture: String) -> XCUIElement? {
        guard launchOverDemoVault(adding: extra) else { return nil }
        var root: String?
        XCTContext.runActivity(named: picture + "-open-home-members") { _ in
            openNewSharing()
            root = openNewMembersPage(ofVaultNamed: Self.demoSharedVault)
            if root == nil {
                XCTFail("the members page of the demo's shared vault did not open; on show: \(newScreenOnShow())")
            }
        }
        guard root != nil else { return nil }
        let member = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", Self.memberEntryPrefix)).firstMatch
        if !waitUntil(10, { member.exists }) {
            reachNewRow(member)
        }
        if !member.exists {
            dumpTree(app, as: "demo-no-member-menu-" + picture)
            return nil
        }
        _ = reachNewEntry(member)
        return member
    }

    /// A new process over the made-up kit just made in Settings, with the arguments [extra] added, and the proof that its
    /// page is on show over the open vault: the reveal's press on to the check stands, so the kit is drawn. False, with
    /// the test failed in a message that names [picture], where the page does not come.
    private func launchOverKit(adding extra: [String] = [], for picture: String) -> Bool {
        launchDemo(Self.demoKitArgument, adding: extra)
        let next = element(Self.kitSavedNextId)
        if !waitUntil(60, { next.exists }) {
            dumpTree(app, as: "demo-no-kit")
            XCTFail("\(picture): the made-up kit is not on show: no press on to its check came within 60 s of a launch with \(Self.demoKitArgument), so this build does not draw over the made-up kit (only a Debug build that links the debug framework does); on show: \(newScreenOnShow())")
            return false
        }
        return true
    }

    /// Over the made-up kit with the arguments [extra] added: its check reached by the press on from the kit, then
    /// [wrong] wrong entries made there, each in an activity of its own; nothing is pictured. False, with the test failed
    /// in a message that names [picture], where a page does not come.
    private func walkKit(adding extra: [String] = [], wrong: Int, for picture: String) -> Bool {
        guard launchOverKit(adding: extra, for: picture) else { return false }
        var reached = false
        XCTContext.runActivity(named: picture + "-on-to-check") { _ in
            pressNew(element(Self.kitSavedNextId), "\(picture): the kit's press on to its check")
            let first = element(Self.kitGroupFieldPrefix + "0")
            let confirm = element(Self.kitConfirmId)
            reached = waitUntil(30, { first.exists && confirm.exists })
            if !reached {
                dumpTree(app, as: "demo-no-kit-check")
                XCTFail("\(picture): the kit's check did not come within 30 s of its press on from the kit (no first field and no confirm press); on show: \(newScreenOnShow())")
            }
        }
        var made = 0
        while reached && made < wrong {
            made += 1
            let number = made
            XCTContext.runActivity(named: picture + "-wrong-entry-\(number)") { _ in
                reached = enterWrongKitGroups(number, for: picture)
            }
        }
        return reached
    }

    /// On the kit's check: the made-up wrong groups typed, one per field, and the confirm pressed once, as wrong entry
    /// [number] of three. After the first and the second the line of wrong tries stands with words other than before;
    /// after the third the line that no kit was made and the field of the master password stand. False, with the test
    /// failed in a message that names [picture], where that does not come.
    private func enterWrongKitGroups(_ number: Int, for picture: String) -> Bool {
        for (i, group) in Self.kitWrongGroups.enumerated() {
            let field = element(Self.kitGroupFieldPrefix + String(i))
            if !waitUntil(20, { field.exists }) {
                dumpTree(app, as: "demo-no-kit-field")
                XCTFail("\(picture): field \(i + 1) of the kit's check did not stand within 20 s at wrong entry \(number); on show: \(newScreenOnShow())")
                return false
            }
            reachNewRow(field)
            clearField(field)
            enter(group, into: field, what: "\(picture): field \(i + 1) of the kit's check")
        }
        let tries = element(Self.kitTriesId)
        let before: String? = tries.exists ? tries.label : nil
        pressNew(element(Self.kitConfirmId), "\(picture): the confirm press of the kit's check")
        let notMade = element(Self.kitNotMadeId)
        let retryField = element(Self.kitRetryFieldId)
        let answered = number < 3
            ? waitUntil(30, { tries.exists && tries.label != before })
            : waitUntil(30, { notMade.exists && retryField.exists })
        if !answered {
            dumpTree(app, as: "demo-kit-wrong-entry-\(number)-no-answer")
            let wanted = number < 3 ? "its line of wrong tries did not change" : "no line that no kit was made and no field of the master password came"
            XCTFail("\(picture): at wrong entry \(number) of the kit's check, \(wanted) within 30 s of its confirm press; on show: \(newScreenOnShow())")
            return false
        }
        return true
    }

    /// Over the made-up kit with the arguments [extra] added: the check reached and one wrong entry made, then the
    /// page with its line of wrong tries pictured as [picture].
    private func pictureKitCheckAfterOneWrongEntry(adding extra: [String], as picture: String) {
        guard walkKit(adding: extra, wrong: 1, for: picture) else { return }
        step(picture) {
            _ = reachNewRow(element(Self.kitTriesId))
        }
    }

    /// Over the made-up kit with the arguments [extra] added: three wrong entries made on the check, then the made-up
    /// entry word typed into the field of the master password and its press pressed, and the new kit's page with its
    /// notice above it pictured as [picture].
    private func pictureNewKitAfterThreeWrongEntries(adding extra: [String], as picture: String) {
        guard walkKit(adding: extra, wrong: 3, for: picture) else { return }
        step(picture) {
            let field = element(Self.kitRetryFieldId)
            reachNewRow(field)
            enter(Self.sceneEntryWord, into: field, what: "\(picture): the field of the master password on the kit's page")
            pressNew(element(Self.kitRetryId), "\(picture): the press that makes the kit again")
            let notice = element(Self.kitVoidId)
            let next = element(Self.kitSavedNextId)
            if !waitUntil(30, { notice.exists && next.exists }) {
                dumpTree(app, as: "demo-no-new-kit")
                XCTFail("\(picture): no new kit with its notice came within 30 s of the press that makes the kit again; on show: \(newScreenOnShow())")
                return
            }
            reachNewRow(notice)
        }
    }

    /// Over the demo vault with the arguments [extra] added: the page of the demo's login with a one-time code opened
    /// from the vault list, its hidden code shown by its Show press (the ask answered), and pictured as [picture] with
    /// its code on show.
    private func pictureDemoCodePage(adding extra: [String], as picture: String) {
        guard launchOverDemoVault(adding: extra) else { return }
        step(picture) {
            guard openNewEntry(named: Self.demoCodeLogin) != nil else {
                XCTFail("the page of the demo's login with a one-time code did not open; on show: \(newScreenOnShow())")
                return
            }
            guard showNewItemCode(answering: Self.demoMasterWord) else { return }
            let code = element(Self.codeValueId)
            if !waitUntil(30, { code.exists }) {
                dumpTree(app, as: "demo-no-code")
                XCTFail("the login's page shows no one-time code within 30 s of its opening; on show: \(newScreenOnShow())")
            }
        }
    }

    /// Over the demo vault with the arguments [extra] added: the demo's card opened from the vault list as
    /// `openNewEntry(named:)` opens an item (the list searched for its name, its entry pressed, the item's page waited
    /// for), and the page pictured as [picture] as it opens, its number hidden: the press that shows the number stands.
    /// `openNewEntry(named:)` itself is not used: it reads the item's id off the press of a password, which a card's page
    /// does not draw. The number is never shown.
    private func pictureDemoCardPage(adding extra: [String], as picture: String) {
        guard launchOverDemoVault(adding: extra) else { return }
        step(picture) {
            if !newVaultListShows(Self.demoCard, listed: true) {
                XCTFail("\(picture): the vault list, searched for the demo's card, did not list it within 30 s; on show: \(newScreenOnShow())")
                return
            }
            let entry = newVaultEntry(named: Self.demoCard)
            _ = reachNewEntry(entry)
            pressNew(entry, "\(picture): the vault list's entry of the demo's card")
            expectNewScreen(.itemPage, timeout: 30)
            let show = newElement(beginningWith: Self.cardNumberShowPrefix)
            if !waitUntil(30, { show.exists }) {
                dumpTree(app, as: "demo-no-hidden-card-number")
                XCTFail("\(picture): the card's page drew no hidden number with its press to show it within 30 s of its opening; on show: \(newScreenOnShow())")
            }
        }
    }

    /// Over the demo vault with the arguments [extra] added: Settings opened, its switch that asks for the master
    /// password pressed to turn it off, and the panel that asks for the password first pictured empty; then the made-up
    /// engine's entry word, which is not the demo's master password, typed and confirmed, and the panel pictured with
    /// its line after a wrong answer; then four more wrong answers, and the lock screen pictured with its line that says
    /// why it locked. Where [all] is true, the switch is pictured before its press and the panel once more with the
    /// wrong answer typed in. Each picture's name is [number], its own words and [suffix]. Where a part does not come,
    /// the picture is taken of what stands under that name with "-not-there" at its end, and the case ends there. The
    /// switch is never turned off: no right answer is typed. Where the lock screen came, [afterLock] runs after its
    /// picture.
    private func pictureAskPanel(adding extra: [String], number: String, suffix: String, all: Bool, afterLock: (() -> Void)? = nil) {
        guard launchOverDemoVault(adding: extra) else { return }
        XCTContext.runActivity(named: number + "-open-settings") { _ in
            openNewSettingsPage()
        }
        let askSwitch = element(Self.askSwitchId)
        if !waitUntil(10, { askSwitch.exists }) {
            reachNewRow(askSwitch)
        }
        let switchPicture = number + "-settings-ask-switch" + suffix
        if !askSwitch.exists {
            dumpTree(app, as: "demo-no-ask-switch")
            step(switchPicture + "-not-there") {}
            return
        }
        if all {
            step(switchPicture) {
                _ = reachNewRow(askSwitch)
            }
        }
        let field = element(Self.askFieldId)
        let confirm = element(Self.askConfirmId)
        // From the switch's press on, the ask stands on purpose, pictured and answered wrong until the vault locks: the
        // watch for an ask nobody answers holds off until this case ends.
        holdAskWatch()
        defer { releaseAskWatch() }
        pressNew(askSwitch, "\(number): the switch of Settings that asks for the master password")
        let asked = waitUntil(30, { field.exists && confirm.exists })
        if !asked {
            dumpTree(app, as: "demo-no-ask-panel")
        }
        let emptyPicture = number + "-ask-panel-empty" + suffix
        step(asked ? emptyPicture : emptyPicture + "-not-there") {}
        if !asked { return }
        enter(Self.sceneEntryWord, into: field, what: "\(number): the field of the panel that asks for the master password")
        if all {
            step(number + "-ask-panel-typed" + suffix) {}
        }
        pressNew(confirm, "\(number): the confirm press of the panel that asks for the master password")
        let said = element(Self.askSaidId)
        let answered = waitUntil(30, { said.exists })
        if !answered {
            dumpTree(app, as: "demo-no-ask-wrong-answer")
        }
        let wrongPicture = number + "-ask-panel-wrong" + suffix
        step(answered ? wrongPicture : wrongPicture + "-not-there") {}
        if !answered { return }
        var made = 1
        while made < 5 {
            made += 1
            let wrong = made
            XCTContext.runActivity(named: number + "-wrong-answer-\(wrong)") { _ in
                enter(Self.sceneEntryWord, into: field, what: "\(number): the field of the panel that asks for the master password at wrong answer \(wrong)")
                pressNew(confirm, "\(number): the confirm press of the panel that asks for the master password at wrong answer \(wrong)")
            }
        }
        let locked = element(Self.lockAskLockedId)
        let lockField = newLockPasswordField
        let shut = waitUntil(30, { locked.exists && lockField.exists })
        if !shut {
            dumpTree(app, as: "demo-no-lock-after-wrong-answers")
        }
        let lockPicture = number + "-locked-after-wrong-answers" + suffix
        step(shut ? lockPicture : lockPicture + "-not-there") {}
        if shut {
            afterLock?()
        }
    }

    // MARK: - The four looks

    /// The four looks a picture of a new row is taken in, each with the end of its picture's name: dark at the default
    /// text size, then at the largest, then light at the default, then light at the largest.
    private static let fourLooks: [(String, [String], Bool)] = [
        ("", [], false),
        ("-largest-text", DemoPicturesTests.largestTextArguments, true),
        ("-light", DemoPicturesTests.lightArguments, false),
        ("-largest-text-light", DemoPicturesTests.largestTextArguments + DemoPicturesTests.lightArguments, true),
    ]

    /// For each of the four looks: [reach] the screen in a new process over the demo with the look's arguments, giving
    /// the element that proves the screen is on show (nil where it was not reached); then that element waited for,
    /// [check] run on it with whether the look is at the largest text size, and the screen pictured as [picture] with the
    /// look's end. Where the element does not come within 30 s, the test fails and the picture's name ends with
    /// "-not-there".
    private func pictureInFourLooks(_ picture: String, reach: ([String]) -> XCUIElement?, check: (XCUIElement, Bool) -> Void) {
        for (suffix, extra, largest) in Self.fourLooks {
            let name = picture + suffix
            let proof = reach(extra)
            let there = proof.map { element in waitUntil(30) { element.exists } } ?? false
            if !there {
                dumpTree(app, as: "demo-" + name + "-missing")
                XCTFail("\(name): the screen was not reached, or what proves it did not come within 30 s; on show: \(newScreenOnShow())")
            }
            step(there ? name : name + "-not-there") {
                if there, let proof {
                    check(proof, largest)
                }
            }
        }
    }

    // MARK: - The app's mark and the empty diamond

    /// The first screen with the full mark over its choices (compact at the largest text size), in the four looks.
    func test55_FirstScreenMark() {
        pictureInFourLooks("55-first-screen-mark") { extra in
            self.launchDemo(Self.demoFirstRunArgument, adding: extra)
            return self.element("firstRun.mark")
        } check: { mark, largest in
            self.expectNewBrandMark(mark, full: !largest)
        }
    }

    /// The sign-in page with the compact mark at its top, in the four looks.
    func test56_SignInMark() {
        pictureInFourLooks("56-sign-in-mark") { extra in
            self.launchDemo(Self.demoFirstRunArgument, adding: extra)
            guard self.waitUntil(60, { self.currentNewScreen() == .firstRun }) else { return nil }
            self.pressNew(self.newFirstRunSignIn, "the first screen's sign-in press")
            self.pressNew(self.newSignInChoicePasswordPress, "the choice to sign in with a password")
            // The choice of a password opens the choice of the server first; the made-up first run offers the public one.
            self.pressNew(self.element("signInServer.public"), "the server choice's public instance")
            return self.element("signIn.mark")
        } check: { mark, _ in
            self.expectNewBrandMark(mark, full: false)
        }
    }

    /// The lock screen with the full mark over the account's line (compact at the largest text size), in the four looks.
    func test57_LockScreenMark() {
        pictureInFourLooks("57-lock-screen-mark") { extra in
            guard self.launchOverDemoVault(adding: extra) else { return nil }
            self.pressNew(self.newVaultLock, "the vault list's Lock press")
            return self.element("lock.mark")
        } check: { mark, largest in
            self.expectNewBrandMark(mark, full: !largest)
        }
    }

    /// The vault list searched for a name no item has: the diamond over the line that nothing matches, centred, in the
    /// four looks.
    func test58_EmptySearchDiamond() {
        pictureInFourLooks("58-empty-search-diamond") { extra in
            guard self.launchOverDemoVault(adding: extra) else { return nil }
            self.searchNewVault(for: "Zz no such item")
            return self.element("vault.empty")
        } check: { line, _ in
            self.expectNewEmptyLine(line)
        }
    }

    /// The demo's Trash, which holds nothing: the diamond over its line, centred, in the four looks.
    func test59_EmptyTrashDiamond() {
        pictureInFourLooks("59-empty-trash-diamond") { extra in
            guard self.launchOverDemoVault(adding: extra) else { return nil }
            self.openNewTrash()
            return self.element("vault.trash.empty")
        } check: { line, _ in
            self.expectNewEmptyLine(line)
        }
    }

    /// The first screen with one notice showing (a recovery that stopped): the notice above the full mark (compact at
    /// the largest text size), in the four looks.
    func test76_FirstScreenNoticeAboveMark() {
        pictureInFourLooks("76-first-screen-notice-above-mark") { extra in
            self.launchDemo(Self.demoFirstRunNoticeArgument, adding: extra)
            return self.element("firstRun.notice")
        } check: { notice, largest in
            let mark = self.element("firstRun.mark")
            self.expectNewOrder([notice, mark], ["the first screen's notice", "the app's mark"])
            if mark.exists {
                self.expectNewBrandMark(mark, full: !largest)
            }
        }
    }

    /// The lock screen after the server ended the session: the line of that end above the mark, and the mark directly
    /// over the title, in the four looks.
    func test77_LockScreenEndLineAboveMark() {
        pictureInFourLooks("77-lock-screen-end-line-above-mark") { extra in
            self.launchDemo(Self.demoVaultArgument, adding: [Self.demoSessionEndedArgument] + extra)
            return self.element("lock.end")
        } check: { end, largest in
            let mark = self.element("lock.mark")
            let title = self.element(Self.lockTitleId)
            self.expectNewOrder([end, mark, title], ["the line of the session's end", "the app's mark", "the lock screen's title"])
            if mark.exists {
                self.expectNewBrandMark(mark, full: !largest)
            }
        }
    }

    // MARK: - Entries that say more, and the item page's head

    /// The vault list of every vault: a login, a card, a note and a shared vault's items, each tile by its kind, the
    /// kind heard as the entry's value, and a shared vault's name at the right of its items, in the four looks.
    func test60_VaultListKinds() {
        pictureInFourLooks("60-vault-list-kinds") { extra in
            guard self.launchOverDemoVault(adding: extra) else { return nil }
            return self.newVaultEntry(named: Self.demoCard)
        } check: { _, _ in
            // Each entry is brought to where it shows first: the list builds only the entries near the screen.
            for (name, kind) in [(Self.demoCodeLogin, "Login"), (Self.demoCard, "Card"), (Self.demoNote, "Secure note")] {
                let entry = self.newVaultEntry(named: name)
                _ = self.reachNewEntry(entry)
                self.expectNewEntryKind(entry, kind)
            }
            // The shared vault's name stands at the right as the entry's own mark, heard last, not in its second line.
            let shared = self.newVaultEntry(named: Self.demoSharedLogin)
            _ = self.reachNewEntry(shared)
            self.require(shared, "the shared vault's item \(Self.demoSharedLogin)")
            XCTAssertTrue(shared.label.hasSuffix(", " + Self.demoSharedVault), "the shared vault's item does not carry the vault's name as its mark: \(shared.label)")
        }
    }

    /// A login's page with its head: the login's tile and its kind and vault line, in the four looks.
    func test61_ItemHeadLogin() {
        pictureInFourLooks("61-item-head-login") { extra in
            guard self.launchOverDemoVault(adding: extra) else { return nil }
            guard self.openNewEntry(named: Self.demoCodeLogin) != nil else { return nil }
            return self.element(Self.itemHeadId)
        } check: { head, largest in
            self.expectNewItemHead(head, largest: largest)
        }
    }

    /// The card's page with its head, in the four looks.
    func test62_ItemHeadCard() {
        pictureInFourLooks("62-item-head-card") { extra in
            guard self.launchOverDemoVault(adding: extra) else { return nil }
            guard self.openDemoItemFromTheList(named: Self.demoCard) else { return nil }
            return self.element(Self.itemHeadId)
        } check: { head, largest in
            self.expectNewItemHead(head, largest: largest)
        }
    }

    /// A note's page with its head, in the four looks.
    func test63_ItemHeadNote() {
        pictureInFourLooks("63-item-head-note") { extra in
            guard self.launchOverDemoVault(adding: extra) else { return nil }
            guard self.openDemoItemFromTheList(named: Self.demoNote) else { return nil }
            return self.element(Self.itemHeadId)
        } check: { head, largest in
            self.expectNewItemHead(head, largest: largest)
        }
    }

    /// The vault list with a login whose save waits to be sent, in the four looks. The demo starts with its pretend
    /// server answering nothing (`-AndvariDemoOffline`, which only this test passes: the demo vault and every other
    /// picture stay as they are), a login is added to the personal vault, and back on the list its entry shows the
    /// waiting symbol, heard after the login's username.
    func test64_VaultListWaitingItem() {
        pictureInFourLooks("64-vault-list-waiting") { extra in
            guard self.launchOverDemoVault(adding: [Self.demoOfflineArgument] + extra) else { return nil }
            guard self.addNewLogin(named: Self.demoWaitingLogin, user: Self.demoWaitingUser, password: "Wt7-demo-Kq2m") else { return nil }
            // The list builds its entries only near the part that shows, and the login stands well down the list, under
            // the lines of a vault that waits to send: it is brought on screen before it is looked for.
            let entry = self.newVaultEntry(named: Self.demoWaitingLogin)
            _ = self.reachNewEntry(entry)
            return entry
        } check: { entry, _ in
            _ = self.reachNewEntry(entry)
            // A login of the personal vault has no mark, so the one part after its username is the waiting symbol's words.
            let parts = entry.label.components(separatedBy: ", ")
            XCTAssertEqual(parts.count, 3, "the added login's entry is not heard as its name, its username and the words that it waits to be sent: \(entry.label)")
            XCTAssertEqual(parts.first, Self.demoWaitingLogin, "the added login's entry does not begin with its name: \(entry.label)")
            XCTAssertEqual(parts.dropFirst().first, Self.demoWaitingUser, "the added login's second line is not its username: \(entry.label)")
            XCTAssertFalse((parts.last ?? "").isEmpty, "the added login's waiting symbol has no words: \(entry.label)")
        }
    }

    /// The Debug launch argument that starts the demo with its pretend server answering nothing, and the login that
    /// test 64 adds while it does.
    private static let demoOfflineArgument = "-AndvariDemoOffline"
    private static let demoWaitingLogin = "Library"
    private static let demoWaitingUser = "alex.reader"

    /// A note of the demo's personal vault, and a login of its shared vault.
    private static let demoNote = "Home Wi-Fi"
    private static let demoSharedLogin = "Netflix"
    /// The line of an item page's head (it keeps the id of the kind line it replaced).
    private static let itemHeadId = "vault.item.kind"

    /// From the demo's vault list: the item named [name] found by the list's search, its entry pressed, and its page
    /// waited for. `openNewEntry(named:)` is not used: it reads the item's id off a password's press, which a card's or a
    /// note's page does not draw.
    private func openDemoItemFromTheList(named name: String) -> Bool {
        if !newVaultListShows(name, listed: true) {
            XCTFail("the vault list, searched for \(name), did not list it within 30 s; on show: \(newScreenOnShow())")
            return false
        }
        let entry = newVaultEntry(named: name)
        _ = reachNewEntry(entry)
        pressNew(entry, "the vault list's entry of \(name)")
        expectNewScreen(.itemPage, timeout: 30)
        return true
    }
}
