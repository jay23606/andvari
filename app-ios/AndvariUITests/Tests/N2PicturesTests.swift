import LocalAuthentication
import XCTest

/// Pictures of the new screens around Settings, so their look can be judged: the first screen signed out, Settings from
/// top to bottom, the seeded login's editor with its Generate press, the lock screen with quick unlock on, by Face ID
/// and by Touch ID, a login's editor inside Settings' sheet and its question before leaving, and a login's page right
/// after Password health's offer saved a new password to it, each in dark and light, at the default text size and at
/// the largest accessibility size; and Settings' first section at the largest size in dark, named by the screen's
/// width. The editor inside Settings' sheet and the offer's page are of logins the tests add for themselves, so no
/// seeded login is checked or changed. A picture is kept as every step's own, and the test log names each one on a
/// line of its own. Each test starts the app itself in each look, so any one of them runs alone, and the test log ends
/// each test with how many starts it made.
final class N2PicturesTests: UITestCase {
    /// A look a picture is taken in: the end of the picture's name, and what the app is started with for it.
    private struct Look {
        let name: String
        let arguments: [String]
    }

    /// The system's own switch for the text size, at its largest.
    private static let largestText = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
    /// The app's own choice of look, which a release build reads too, then the text size.
    private static let looks = [
        Look(name: "dark-default", arguments: ["-appearance", "dark"]),
        Look(name: "dark-ax5", arguments: ["-appearance", "dark"] + N2PicturesTests.largestText),
        Look(name: "light-default", arguments: ["-appearance", "light"]),
        Look(name: "light-ax5", arguments: ["-appearance", "light"] + N2PicturesTests.largestText),
    ]
    /// English, as the demo's pictures are taken.
    private static let english = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]

    /// Settings' presses that open a page of their own: the password change, two-step sign-in, devices and recovery.
    private static let actionRowIds = [
        "vault.settings.passChange.open", "vault.settings.twoStep.open", "vault.settings.devices.open", "vault.settings.recovery.open",
    ]
    private static let forgetServerId = "vault.settings.server.forget.forget"
    private static let settingsSignOutId = "vault.settings.signOut"
    private static let lockSignOutId = "lock.signOut"
    /// Settings' first section: its title, then the presses of the Sharing page, Password health, the Trash and the
    /// import, the last only where something can be saved.
    private static let settingsTitleId = "vault.settings.title"
    private static let pagesRowIds = [
        "vault.settings.pages.sharing", "vault.settings.pages.health", "vault.settings.pages.trash", "vault.settings.pages.import",
    ]
    /// At most this many screenfuls of one screen are pictured.
    private static let screenfulLimit = 40
    /// Password health's offer for a login whose check was answered as one that did not work: its press that opens the
    /// login's page, and its press that saves a new password to the login. Each id ends with the login's id.
    private static let offerOpenPrefix = "vault.health.offer.bad.open."
    private static let offerNewPrefix = "vault.health.offer.bad.new."
    /// The login's page after the offer saved a new password to it: the line of the step that follows, and that line's
    /// Close, whose id ends with the login's id.
    private static let offerStepId = "vault.item.offerStep"
    private static let offerStepClosePrefix = "vault.item.offerStep.close."
    /// The username and the short password of every login these tests add, and what is typed after an editor's name.
    private static let ownUser = "n2-pictures"
    private static let ownPassword = "pw-n2p1"
    private static let typedName = " n2 draft"

    /// How many times this test started the app, the drivers' own starts it could tell included.
    private var launches = 0
    /// What the app was last started with.
    private var lookArguments: [String] = []
    /// Whether this test turned quick unlock on and has not turned it off again.
    private var quickUnlockLeftOn = false
    /// The id of the login this test added for Password health's offer, once added: each look after the first checks
    /// that login again, so a test adds one login however many looks it takes.
    private var ownLoginId: String?

    override func tearDown() {
        print("N2 pictures: launches \(launches) in \(name)")
        super.tearDown()
    }

    // MARK: - The pictures

    /// The first screen, signed out: one sign-out, then a new start in each look.
    func test01_FirstScreenSignedOut() {
        launch(Self.looks[0])
        reachNewFirstRun()
        lookDropped()
        for look in Self.looks {
            launch(look)
            picture("n2-first-" + look.name, settling: newFirstRunSignIn) {
                expectNewScreen(.firstRun, timeout: 60)
            }
        }
    }

    /// Settings from its top down to its Sign out, a picture per screenful, in each look. An action row, Forget this
    /// server and Sign out are each wholly on show in one of the pictures.
    func test02_SettingsTopToBottom() {
        for look in Self.looks {
            startAtVault(look)
            openNewSettings()
            let watched = Self.actionRowIds + [Self.forgetServerId, Self.settingsSignOutId]
            let seen = pictureScreenfuls("settings", look, downTo: Self.settingsSignOutId, settling: newSettingsLock, watching: watched)
            XCTAssertTrue(Self.actionRowIds.contains { seen.contains($0) }, "no action row of Settings was wholly on show in the pictures in the look \(look.name)")
            XCTAssertTrue(seen.contains(Self.forgetServerId), "Forget this server was not wholly on show in the pictures in the look \(look.name)")
            XCTAssertTrue(seen.contains(Self.settingsSignOutId), "Settings' Sign out was not wholly on show in the pictures in the look \(look.name)")
        }
    }

    /// The seeded login's editor with its Generate press brought on show, in each look.
    func test03_LoginEditorWithGenerate() {
        for look in Self.looks {
            startAtVault(look)
            guard let itemId = openNewEntry(named: Fixture.siteItem), let root = openNewItemEditor(itemId: itemId) else { return }
            let generate = element(root + ".generate")
            picture("n2-editor-" + look.name, settling: generate) {
                if !reachNewRow(generate) {
                    dumpTree(app, as: "n2-pictures-no-generate")
                    XCTFail("the editor's Generate press could not be brought on show in the look \(look.name); on show: \(newScreenOnShow())")
                }
            }
        }
    }

    /// The lock screen with quick unlock on, on a device with Face ID, from its top down to its Sign out, in each look.
    /// On a device without Face ID the test says so in its log and passes.
    func test04_LockScreenQuickUnlockFaceID() {
        guard runnerBiometry() == .faceID else {
            print("N2 pictures: no Face ID on this device")
            return
        }
        pictureLockScreens("lock-faceid")
    }

    /// The same on a device with Touch ID. The simulators that run the tests by default have Face ID; there the test
    /// says so in its log and passes.
    func test05_LockScreenQuickUnlockTouchID() {
        guard runnerBiometry() == .touchID else {
            print("N2 pictures: no Touch ID on this device")
            return
        }
        pictureLockScreens("lock-touchid")
    }

    /// Settings' first section, its title and the presses of its pages brought on show, at the largest text size in
    /// dark, on whatever device runs it; the picture's name ends with the screen's width in points.
    func test06_SettingsFirstSectionDarkLargestText() {
        startAtVault(Self.looks[1])
        openNewSettings()
        let rows = Self.pagesRowIds.map { element($0) }
        require(rows[0], "Settings' press of the Sharing page", timeout: 30)
        bringUp(rows[2])
        // The import's press stands right after the Trash's, so it is built by now where it stands at all.
        let withImport = waitUntil(3) { rows[3].exists }
        if withImport {
            bringUp(rows[3])
        } else {
            print("N2 pictures note: Settings shows no import press")
        }
        let width = Int(app.windows.firstMatch.frame.width.rounded())
        picture("n2-settings-first-dark-ax5-\(width)pt", settling: rows[0])
        if !wholeOnShow(element(Self.settingsTitleId)) {
            print("N2 pictures note: Settings' title is not wholly on show above its first section")
        }
        let ids = withImport ? Self.pagesRowIds : Array(Self.pagesRowIds.prefix(3))
        let notWhole = ids.filter { !wholeOnShow(element($0)) }
        XCTAssertTrue(notWhole.isEmpty, "Settings' first section does not fit the screen at this size; not wholly on show: \(notWhole.joined(separator: ", "))")
    }

    /// A login's editor inside Settings' sheet, over Settings, then its question before leaving, asked by its Cancel
    /// with a name typed, in each look. The login is one the test adds: Password health's offer for it opens its page
    /// inside the sheet, and the page's Edit opens the editor in the page's place. The question's yes leaves the editor
    /// with nothing saved, and the login's page comes back.
    func test07_EditorInSettingsSheetWithItsLeaveQuestion() {
        for look in Self.looks {
            startAtVault(look)
            guard let itemId = offerForOwnLogin("edit", look) else { return }
            pressNew(element(Self.offerOpenPrefix + itemId), "the offer's press that opens the login's page")
            expectNewScreen(.itemPage, timeout: 30)
            guard let root = openNewItemEditor(itemId: itemId) else {
                dumpTree(app, as: "n2-pictures-no-settings-editor")
                XCTFail("the Edit of the login's page inside Settings' sheet opened no editor of the login in the look \(look.name); \(newItemLifeOnShow())")
                return
            }
            let cancel = element(root + ".back")
            picture("n2-settings-editor-" + look.name, settling: cancel)
            enter(Self.typedName, into: element(root + ".name"), what: "the editor's name field")
            pressNew(cancel, "the editor's Cancel")
            let yes = element(root + ".leave.yes")
            let keep = element(root + ".leave.keep")
            picture("n2-settings-editor-leave-" + look.name, settling: yes) {
                if !waitUntil(15, { yes.exists && keep.exists }) {
                    dumpTree(app, as: "n2-pictures-no-leave-question")
                    XCTFail("the editor's question before leaving did not come within 15 s of its Cancel with a name typed in the look \(look.name); \(newItemLifeOnShow())")
                }
            }
            pressNew(yes, "the yes of the editor's question before leaving")
            if !waitUntil(30, { !cancel.exists && self.newItemBack.exists }) {
                dumpTree(app, as: "n2-pictures-editor-not-left")
                XCTFail("the login's page did not come back within 30 s of the yes of the editor's question before leaving in the look \(look.name); \(newItemLifeOnShow())")
            }
        }
    }

    /// A login's page inside Settings' sheet right after Password health's offer saved a new password to it, with the
    /// line of the step that follows and that line's Close, in each look. The login is one the test adds, so the new
    /// password is saved to no login any other test uses.
    func test08_LoginPageAfterTheOfferSavedANewPassword() {
        for look in Self.looks {
            startAtVault(look)
            guard let itemId = offerForOwnLogin("offer", look) else { return }
            pressNew(element(Self.offerNewPrefix + itemId), "the offer's press that makes a new password")
            let stepLine = element(Self.offerStepId)
            let close = element(Self.offerStepClosePrefix + itemId)
            picture("n2-offer-saved-" + look.name, settling: stepLine) {
                if !waitUntil(30, { self.currentNewScreen() == .itemPage && stepLine.exists && close.exists }) {
                    dumpTree(app, as: "n2-pictures-no-offer-step")
                    let editor = newEditorBack.exists ? "an editor stands, so the made password was not saved; " : ""
                    XCTFail("the login's page with the line of the step after the offer's save and that line's Close did not stand within 30 s of the offer's press in the look \(look.name); \(editor)\(newItemLifeOnShow(stepLine))")
                }
            }
        }
    }

    // MARK: - Starts

    /// A new start of the app in [look], in English, and the wait for any of the new screens. The drivers' own wait is
    /// not leaned on: where it starts the app again, it starts it without the look's arguments.
    private func launch(_ look: Look) {
        app.terminate()
        lookArguments = [UITestCase.newScreensArgument] + Self.english + look.arguments
        app.launchArguments = lookArguments
        app.launch()
        launches += 1
        if !waitUntil(60, { self.currentNewScreen() != nil }) {
            dumpTree(app, as: "n2-pictures-no-screen")
            XCTFail("none of the new screens came within 60 s of a start in the look \(look.name); on show: \(newScreenOnShow())")
        }
    }

    /// Whether the drivers' own wait started the app again since this test's last start, without the look's arguments;
    /// such a start is counted.
    @discardableResult
    private func lookDropped() -> Bool {
        if app.launchArguments == lookArguments { return false }
        launches += 1
        lookArguments = app.launchArguments
        return true
    }

    /// The open vault list in a process started in [look]. Where the drivers' wait started the app again on the way,
    /// without the look, the app is started in the look once more, once.
    private func startAtVault(_ look: Look) {
        launch(look)
        reachNewVault()
        if !lookDropped() { return }
        print("N2 pictures note: the app was started again without the look \(look.name) on the way to the vault; it is started in the look once more")
        launch(look)
        reachNewVault()
        if lookDropped() {
            XCTFail("the app was started again without the look \(look.name) on the way to the vault, twice; on show: \(newScreenOnShow())")
        }
    }

    /// The device's biometric as the test runner reads it, the way the app reads it: known once the policy was asked
    /// about, whatever the answer.
    private func runnerBiometry() -> LABiometryType {
        let context = LAContext()
        _ = context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: nil)
        return context.biometryType
    }

    // MARK: - Password health's offer

    /// From the open vault list in [look]: in the test's first look, a new login under a stamped name with a short
    /// password, its id read off its page; then Settings and its press of the health page, the login's own check press
    /// on the tab of the logins by when they were last checked, and the check answered as one that did not work, so the
    /// page offers the login a new password and its page. That tab lists the logins whose last check did not work first,
    /// newest first, so every later look finds the same login at the tab's top. The login's id, or nil after a failure.
    /// No seeded login is checked here.
    private func offerForOwnLogin(_ what: String, _ look: Look) -> String? {
        let itemId: String
        if let added = ownLoginId {
            itemId = added
        } else {
            let name = "N2 pictures \(what) \(Int(Date().timeIntervalSince1970))"
            guard addNewLogin(named: name, user: Self.ownUser, password: Self.ownPassword),
                  let id = openNewEntry(named: name)
            else { return nil }
            pressNew(newItemBack, "the way back of the new login's page")
            expectNewScreen(.vaultList, timeout: 30)
            ownLoginId = id
            itemId = id
        }
        openNewHealth()
        chooseNewHealthTab("checked", words: "Last checked")
        pressNew(element("vault.health.checked." + itemId + ".check"), "the new login's own check press on the health page")
        pressNew(element("vault.health.run.1." + itemId + ".answer.bad"), "the check's answer that the new login did not work")
        let offer = element(Self.offerOpenPrefix + itemId)
        if !waitUntil(30, { offer.exists }) {
            dumpTree(app, as: "n2-pictures-no-offer")
            XCTFail("the health page offered nothing for the new login within 30 s of the check's answer that it did not work, in the look \(look.name); \(newHealthOnShow())")
            return nil
        }
        return itemId
    }

    // MARK: - The lock screen

    /// The lock screen with quick unlock on, from its top down to its Sign out, in each look. It is locked by Settings'
    /// own Lock press every time, as a start asks for a face by itself and a lock from Settings does not: the first look
    /// opens the vault by its master password and turns quick unlock on, each later start opens it by a matching face.
    /// Quick unlock is off again at the end, and, where the test stops before that, once it has stopped.
    private func pictureLockScreens(_ screen: String) {
        XCTAssertTrue(Biometrics.setEnrolled(true), "the simulator's biometric could not be enrolled")
        addTeardownBlock {
            guard self.quickUnlockLeftOn else { return }
            print("N2 pictures note: quick unlock is turned off after a test that stopped with it on")
            self.turnOffNewQuickUnlock()
            self.lookDropped()
        }
        for (index, look) in Self.looks.enumerated() {
            if index == 0 {
                startAtVault(look)
                quickUnlockLeftOn = true
                turnOnNewQuickUnlock()
            } else {
                launch(look)
                expectNewScreen(.locked)
                expectNewLockQuick()
                openNewVaultByFace()
                openNewSettings()
            }
            lockNewFromSettings()
            expectNewLockQuick()
            let settled = waitUntil(20) { self.newLockQuick.exists && self.newLockQuick.isEnabled }
            XCTAssertTrue(settled, "the lock screen's quick unlock press did not stand enabled within 20 s in the look \(look.name); \(newQuickUnlockOnShow())")
            pictureScreenfuls(screen, look, downTo: Self.lockSignOutId, settling: newLockQuick)
        }
        turnOffNewQuickUnlock()
        lookDropped()
        quickUnlockLeftOn = false
    }

    // MARK: - Pictures, drags and what shows

    /// A picture named [name], taken once [body] has run and [mark] stands still, kept as every step's own, and a line
    /// in the test log that names it.
    private func picture(_ name: String, settling mark: XCUIElement? = nil, _ body: () -> Void = {}) {
        step(name) {
            body()
            if let mark {
                settle(mark)
            }
        }
        print("N2 pictures: " + name)
    }

    /// The screen on show, from its top, pictured down to the element [lastId], a picture per screenful: between two
    /// pictures one slow drag in the strip of padding at the leading edge of the screen's scroll view, as the drivers
    /// drag, moves the rows up by a little more than half of the part that shows, so the pictures overlap. Gives the
    /// ids of [watched] wholly on show in any of the pictures. Where two drags in a row leave the element where it was,
    /// not wholly on show, or it is not on show after the limit of screenfuls, the test fails.
    @discardableResult
    private func pictureScreenfuls(_ screen: String, _ look: Look, downTo lastId: String, settling mark: XCUIElement, watching watched: [String] = []) -> Set<String> {
        let last = element(lastId)
        var seen = Set<String>()
        var still = 0
        for number in 1...Self.screenfulLimit {
            picture("n2-\(screen)-\(number)-\(look.name)", settling: mark)
            for id in watched where wholeOnShow(element(id)) {
                seen.insert(id)
            }
            if wholeOnShow(last) { return seen }
            guard let part = shownPart(holding: last) else {
                dumpTree(app, as: "n2-pictures-no-part-" + screen)
                XCTFail("\(screen): no part of the screen to drag in could be measured after \(number) pictures in the look \(look.name); on show: \(newScreenOnShow())")
                return seen
            }
            let before = frameOnScreen(last)
            dragUp(part.height * 0.55, in: part)
            let after = frameOnScreen(last)
            if let before, let after, abs(after.minY - before.minY) < 1 {
                still += 1
            } else {
                still = 0
            }
            if still >= 2 {
                dumpTree(app, as: "n2-pictures-still-" + screen)
                XCTFail("\(screen): two drags in a row left \(lastId) where it was, not wholly on show, after \(number) pictures in the look \(look.name); on show: \(newScreenOnShow())")
                return seen
            }
        }
        dumpTree(app, as: "n2-pictures-too-long-" + screen)
        XCTFail("\(screen): \(lastId) was not wholly on show after \(Self.screenfulLimit) pictures in the look \(look.name); on show: \(newScreenOnShow())")
        return seen
    }

    /// [row] wholly on show by the fewest drags up that bring its bottom above the bottom of the part that shows, so
    /// what stands above it stays on show where there is room; one not built yet is looked for by drags of half that
    /// part. Six drags at most.
    private func bringUp(_ row: XCUIElement) {
        for _ in 0..<6 {
            if wholeOnShow(row) { return }
            guard let part = shownPart(holding: row) else { return }
            if let frame = frameOnScreen(row) {
                let below = frame.maxY - part.maxY + 16
                if below <= 0 { return }
                dragUp(below, in: part)
            } else {
                dragUp(part.height * 0.5, in: part)
            }
        }
    }

    /// One slow drag up by [move] points, 24 at least and 55 hundredths of [part] at most, in the strip of padding at
    /// [part]'s leading edge, where no control lies, from eight tenths of its height down, as the drivers drag. The
    /// finger stands still before it lifts, so the rows stop where it lets go.
    private func dragUp(_ move: CGFloat, in part: CGRect) {
        guard let whole = (try? app.snapshot())?.frame, whole.width >= 1, whole.height >= 1 else { return }
        let distance = min(part.height * 0.55, max(24, move))
        let strip = part.minX + 8
        let from = part.minY + part.height * 0.8
        let point = { (y: CGFloat) in
            self.app.coordinate(withNormalizedOffset: CGVector(dx: (strip - whole.minX) / whole.width, dy: (y - whole.minY) / whole.height))
        }
        point(from).press(forDuration: 0.1, thenDragTo: point(from - distance), withVelocity: .slow, thenHoldForDuration: 0.2)
    }

    /// The part of the scroll view holding [element] that shows, above the keyboard where one is up, as the drivers
    /// measure it; the window stands in where no scroll view holds the element.
    private func shownPart(holding element: XCUIElement) -> CGRect? {
        shownPartOfScrollView(holding: element, above: keyboardTop() ?? .greatestFiniteMagnitude)
    }

    private func frameOnScreen(_ element: XCUIElement) -> CGRect? {
        element.exists ? (try? element.snapshot())?.frame : nil
    }

    /// Whether [element] is wholly on show: hittable, with its frame inside the part that shows. One taller than that
    /// part counts where its middle lies inside it.
    private func wholeOnShow(_ element: XCUIElement) -> Bool {
        guard let rect = frameOnScreen(element), element.isHittable, let part = shownPart(holding: element) else { return false }
        if rect.height > part.height {
            return rect.midY >= part.minY && rect.midY <= part.maxY
        }
        return rect.minY >= part.minY - 1 && rect.maxY <= part.maxY + 1
    }

    /// Waits until [mark] stands still, the same frame at two looks 0.3 s apart, so a sheet's coming or a drag has
    /// ended before a picture; 15 looks at most. A mark that is not there is not waited for.
    private func settle(_ mark: XCUIElement) {
        var before = frameOnScreen(mark)
        for _ in 0..<15 {
            guard before != nil else { return }
            Thread.sleep(forTimeInterval: 0.3)
            let now = frameOnScreen(mark)
            if now == before { return }
            before = now
        }
    }
}
