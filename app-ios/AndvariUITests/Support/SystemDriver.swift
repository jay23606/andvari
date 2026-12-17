import CryptoKit
import XCTest

/// The screen, in the coordinates every element's frame uses: read once.
enum Screen {
    static let bounds = XCUIApplication(bundleIdentifier: "com.apple.springboard").frame
}

/// How Safari's page menu (the way to andvari's popup) is reached while a page field has the keyboard.
enum PopupReach {
    /// Close the keyboard with its Done first. That takes the focus from the field while the page keeps it.
    case keyboardDone
    /// Leave the keyboard up: the menu as it is, or Safari's bar brought back by a tap on its shrunk address.
    case addressBar
}

/// iOS itself: Settings, Safari, and the pieces of the keyboard that belong to AutoFill.
extension UITestCase {
    var settingsApp: XCUIApplication { XCUIApplication(bundleIdentifier: "com.apple.Preferences") }
    var safari: XCUIApplication { XCUIApplication(bundleIdentifier: "com.apple.mobilesafari") }

    /// Whether [element] can be tapped, false for one caught mid-change (isHittable fails the test for such an element
    /// instead of answering). It is asked only of an element that stands still on screen: round 92 caught Settings'
    /// "andvari, Off" row with a frame on screen but mid-change, and isHittable failed N9a ("Activation point invalid").
    func safelyHittable(_ element: XCUIElement) -> Bool {
        guard steadyOnScreen(element) else { return false }
        return element.isHittable
    }

    /// Whether [element] is on screen with the same frame in two snapshots a quarter of a second apart: not sliding,
    /// fading or being laid out, as another app's rows and bars are for a moment after they appear.
    func steadyOnScreen(_ element: XCUIElement) -> Bool {
        guard onScreen(element), let first = (try? element.snapshot())?.frame else { return false }
        Thread.sleep(forTimeInterval: 0.25)
        guard onScreen(element), let second = (try? element.snapshot())?.frame else { return false }
        return first == second
    }

    /// Whether [element] is there with a frame on screen, from one snapshot. Unlike `frame` or `isHittable`, a snapshot
    /// of an element that went away throws a Swift error instead of failing the test: an element that flickers (the
    /// popup's unlock button while its own prompt is on its way) reads as not there.
    func onScreen(_ element: XCUIElement) -> Bool {
        guard element.exists, let snapshot = try? element.snapshot() else { return false }
        let frame = snapshot.frame
        return frame.width >= 1 && frame.height >= 1 && frame.intersects(Screen.bounds)
    }

    /// "26.2" as (26, 2).
    var systemVersion: (major: Int, minor: Int) {
        let version = ProcessInfo.processInfo.operatingSystemVersion
        return (version.majorVersion, version.minorVersion)
    }

    func systemAtLeast(_ major: Int, _ minor: Int) -> Bool {
        let now = systemVersion
        return now.major > major || (now.major == major && now.minor >= minor)
    }

    /// The first element of [application] whose label is exactly [label], whatever its type.
    func labelled(_ label: String, in application: XCUIApplication) -> XCUIElement {
        application.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label)).firstMatch
    }

    /// The first element of [application] whose label contains [text], whatever its type.
    func containing(_ text: String, in application: XCUIApplication) -> XCUIElement {
        application.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS[c] %@", text)).firstMatch
    }

    /// Scroll a list until the element can be tapped, then tap it. False when it never shows.
    @discardableResult
    func scrollToAndTap(_ element: XCUIElement, in application: XCUIApplication, swipes: Int = 8) -> Bool {
        for _ in 0..<swipes {
            if self.safelyHittable(element) {
                element.tap()
                return true
            }
            application.swipeUp()
            Thread.sleep(forTimeInterval: 0.4)
        }
        if self.safelyHittable(element) {
            element.tap()
            return true
        }
        return false
    }

    /// From the unlock screen to the vault with a face when Face ID is on, with the password otherwise.
    func reachVaultAnyWay() {
        switch waitForScreen() {
        case .unlock:
            // The prompt comes up by itself when Face ID is on, once each time the screen opens; give the button a
            // moment to show which it is.
            Thread.sleep(forTimeInterval: 1)
            let faceButton = element("unlock.biometric")
            if faceButton.exists {
                // While a prompt is up the screen is busy and the button is disabled. A button that stays enabled
                // means the screen's own offer was used up (an earlier test, an app already open): ask again.
                var enabledSince: Date?
                let unlocked = matchFaceUntil(25) {
                    if self.currentScreen() == .vault { return true }
                    if faceButton.exists && faceButton.isEnabled && self.faceIDCancel == nil {
                        if let since = enabledSince, Date().timeIntervalSince(since) > 3 {
                            enabledSince = nil
                            self.tapWhereItIs(faceButton, in: self.app)
                        } else if enabledSince == nil {
                            enabledSince = Date()
                        }
                    } else {
                        enabledSince = nil
                    }
                    return false
                }
                if !unlocked {
                    dismissBiometricPrompt()
                    typeUnlock()
                }
            } else {
                typeUnlock()
            }
            expectScreen(.vault, timeout: 60)
            settleOnVaultList()
        default:
            reachVault()
        }
    }

    /// The Cancel of the system's Face ID sheet, wherever iOS draws it (over SpringBoard, or in the app's window).
    var faceIDCancel: XCUIElement? {
        let id = "com.apple.localauthentication.ax.authentication.button.cancel"
        for application in [springboard, app] {
            let button = application.buttons.matching(identifier: id).firstMatch
            if button.exists { return button }
            let alert = application.alerts.matching(NSPredicate(format: "label == 'Face Not Recognized'")).firstMatch
            if alert.exists && alert.buttons["Cancel"].exists { return alert.buttons["Cancel"] }
        }
        return nil
    }

    /// The system's Face ID sheet, when a face did not match: give up on it.
    func dismissBiometricPrompt() {
        var cancel: XCUIElement?
        if waitUntil(5, { cancel = self.faceIDCancel; return cancel != nil }), let cancel {
            tapWhereItIs(cancel, in: springboard)
            Thread.sleep(forTimeInterval: 1)
        }
    }

    /// The prompt an unlock screen raises by itself, given up on: a face that does not match, then Cancel, again until
    /// [done]. A face shown before the prompt is listening changes nothing, so this keeps trying for a while.
    @discardableResult
    func refuseFaceID(until done: () -> Bool, timeout: TimeInterval = 20) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if done() { return true }
            if let cancel = faceIDCancel {
                tapWhereItIs(cancel, in: springboard)
                Thread.sleep(forTimeInterval: 1)
                continue
            }
            Biometrics.noMatch()
            Thread.sleep(forTimeInterval: 1.5)
        }
        return done()
    }

    /// Flip a Settings-style switch row: the row's label takes a tap without changing anything, its inner control does.
    func flip(_ toggle: XCUIElement) {
        let inner = toggle.switches.firstMatch
        if inner.exists {
            inner.tap()
        } else {
            toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
        }
    }

    /// The app signed in, Face ID on, and unlocked once since: what both extensions need before they can fill.
    func prepareAppForFilling() {
        XCTAssertTrue(Biometrics.setEnrolled(true), "the simulator's Face ID could not be enrolled")
        launchApp()
        reachVaultAnyWay()
        openSettings()
        if !isOn(quickUnlockSwitch) {
            setQuickUnlockSwitch(true)
            matchFace(for: 8)
            XCTAssertTrue(isOn(quickUnlockSwitch), "Face ID did not turn on in the app")
        }
        element("settings.done").tap()
        require(vaultRow(Fixture.siteItem), "the vault list")
    }

    /// A new app process, unlocked: the system's suggestions are rebuilt from the vault it shows.
    func relaunchAndUnlock() {
        launchApp()
        reachVaultAnyWay()
        // The identity store is written off the main thread.
        Thread.sleep(forTimeInterval: 3)
    }

    // MARK: - Settings

    /// Settings > General > AutoFill & Passwords, the screen with one switch per provider. False when the
    /// simulator's Settings has no such screen.
    func openAutoFillSettings() -> Bool {
        let settings = settingsApp
        settings.terminate()
        settings.launch()
        _ = waitUntil(15) { settings.staticTexts["General"].exists || settings.buttons["General"].exists || settings.cells["General"].exists }
        shot("settings-root")
        dumpTree(settings, as: "settings-root")
        guard scrollToAndTap(labelled("General", in: settings), in: settings) else { return false }
        Thread.sleep(forTimeInterval: 1)
        shot("settings-general")
        dumpTree(settings, as: "settings-general")
        for title in ["AutoFill & Passwords", "Autofill & Passwords", "Passwords"] {
            let row = labelled(title, in: settings)
            if scrollToAndTap(row, in: settings, swipes: 4) {
                Thread.sleep(forTimeInterval: 1.5)
                shot("settings-autofill")
                dumpTree(settings, as: "settings-autofill")
                return true
            }
        }
        return false
    }

    /// Settings > Apps > Safari > Extensions > andvari > Allow Extension, as a person turns it on. Each screen on the
    /// way is a step of [test]'s, with its screenshot. True when the switch is on at the end.
    @discardableResult
    func enableSafariExtension() -> Bool {
        let settings = settingsApp
        step("settings-apps") {
            settings.terminate()
            settings.launch()
            XCTAssertTrue(scrollToAndTap(labelled("Apps", in: settings), in: settings), "Settings has no Apps row")
            Thread.sleep(forTimeInterval: 1.5)
            dumpTree(settings, as: "settings-apps")
        }
        step("safari-settings") {
            // As in allowExtensionOnEveryWebsite: wait for the search field and then for the Safari row it leaves.
            let search = settings.searchFields.firstMatch
            _ = waitUntil(8) { search.exists }
            let row = settings.cells.matching(NSPredicate(format: "label BEGINSWITH 'Safari'")).firstMatch
            if search.exists {
                search.tap()
                search.typeText("Safari")
                _ = waitUntil(8) { row.exists }
            }
            let fallback = labelled("Safari", in: settings)
            XCTAssertTrue(scrollToAndTap(row.exists ? row : fallback, in: settings, swipes: 12), "Settings > Apps has no Safari row")
            Thread.sleep(forTimeInterval: 1.5)
            dumpTree(settings, as: "settings-safari")
        }
        step("extensions") {
            XCTAssertTrue(scrollToAndTap(labelled("Extensions", in: settings), in: settings, swipes: 10), "Safari's settings have no Extensions row")
            Thread.sleep(forTimeInterval: 1.5)
            dumpTree(settings, as: "settings-extensions")
        }
        step("andvari-extension") {
            let row = settings.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH[c] 'andvari'")).firstMatch
            let allow = settings.switches.matching(NSPredicate(format: "label CONTAINS[c] 'Allow Extension'")).firstMatch
            // A tap while the Extensions screen is still sliding in opens nothing: tap again until it opens.
            for _ in 0..<3 where !allow.exists {
                XCTAssertTrue(scrollToAndTap(row, in: settings, swipes: 4), "andvari is not listed under Safari's extensions")
                _ = waitUntil(4) { allow.exists }
            }
            dumpTree(settings, as: "settings-andvari-extension")
        }
        var on = false
        step("allowed") {
            let allow = settings.switches.matching(NSPredicate(format: "label CONTAINS[c] 'Allow Extension'")).firstMatch
            require(allow, "the Allow Extension switch")
            // A tap that lands while the screen is still sliding in changes nothing: look, and try again. Settings can
            // take several seconds to report the switch on (its row and the switch inside it each carry a value), and a
            // second flip before then turns it off again, so each flip waits long for either to read on.
            let reads = { self.isOn(allow) || self.isOn(allow.switches.firstMatch) }
            for _ in 0..<3 where !reads() {
                Thread.sleep(forTimeInterval: 1.5)
                flip(allow)
                _ = waitUntil(12) { reads() }
            }
            on = reads()
            XCTAssertTrue(on, "the extension did not turn on")
            dumpTree(settings, as: "settings-andvari-extension-on")
        }
        settings.terminate()
        SystemState.extensionEnabled = on
        return on
    }

    /// The Safari extension turned on, once per run, whichever test needs it first.
    func requireSafariExtension() {
        if SystemState.extensionEnabled { return }
        XCTAssertTrue(enableSafariExtension(), "the Safari extension could not be turned on")
    }

    /// Settings > Apps > Safari > Extensions > andvari > Other Websites: Allow, as a person lets the extension run on
    /// every website (what the popup asks for when a payment provider's frame is one Safari keeps it out of). Each
    /// screen on the way is a step of [test]'s. True when the row reads Allow at the end.
    @discardableResult
    func allowExtensionOnEveryWebsite() -> Bool {
        if SystemState.everyWebsiteAllowed { return true }
        let settings = settingsApp
        let other = settings.cells["Other Websites"]
        step("settings-andvari-websites") {
            settings.terminate()
            settings.launch()
            XCTAssertTrue(scrollToAndTap(labelled("Apps", in: settings), in: settings), "Settings has no Apps row")
            // The list of apps fills in after the page opens: wait for its search field, then for the Safari row the
            // search leaves, instead of a fixed pause (round 91 read the page before its rows came: "no Safari row").
            let search = settings.searchFields.firstMatch
            _ = waitUntil(8) { search.exists }
            let row = settings.cells.matching(NSPredicate(format: "label BEGINSWITH 'Safari'")).firstMatch
            if search.exists {
                search.tap()
                search.typeText("Safari")
                _ = waitUntil(8) { row.exists }
            }
            XCTAssertTrue(scrollToAndTap(row.exists ? row : labelled("Safari", in: settings), in: settings, swipes: 12), "Settings > Apps has no Safari row")
            Thread.sleep(forTimeInterval: 1.5)
            XCTAssertTrue(scrollToAndTap(labelled("Extensions", in: settings), in: settings, swipes: 10), "Safari's settings have no Extensions row")
            Thread.sleep(forTimeInterval: 1.5)
            let entry = settings.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH[c] 'andvari'")).firstMatch
            // A tap while the Extensions screen is still sliding in opens nothing: tap again until it opens.
            for _ in 0..<3 where !other.exists {
                XCTAssertTrue(scrollToAndTap(entry, in: settings, swipes: 4), "andvari is not listed under Safari's extensions")
                _ = waitUntil(4) { other.exists }
            }
            dumpTree(settings, as: "settings-andvari-websites")
        }
        var allowed = false
        step("every-website-allowed") {
            XCTAssertTrue(scrollToAndTap(other, in: settings, swipes: 6), "andvari's settings have no Other Websites row")
            Thread.sleep(forTimeInterval: 1.5)
            dumpTree(settings, as: "settings-other-websites")
            XCTAssertTrue(scrollToAndTap(labelled("Allow", in: settings), in: settings, swipes: 4), "Other Websites offers no Allow")
            Thread.sleep(forTimeInterval: 1)
            // iOS may ask to confirm a permission this wide.
            let confirm = settings.alerts.buttons.matching(NSPredicate(format: "label == 'Allow' OR label == 'OK'")).firstMatch
            if confirm.exists { confirm.tap() }
            settings.navigationBars.buttons.firstMatch.tap()
            allowed = waitUntil(8) { other.exists && other.label.hasSuffix("Allow") }
            dumpTree(settings, as: "settings-every-website-allowed")
            XCTAssertTrue(allowed, "Other Websites does not read Allow: \(other.exists ? other.label : "no row")")
        }
        settings.terminate()
        SystemState.everyWebsiteAllowed = allowed
        return allowed
    }

    /// Bring the app forward and unlock it: the app applies what the extensions queued at an unlock.
    func applySavesNow() {
        bringAppForward()
        reachVaultAnyWay()
    }

    /// Dismiss the "Saved … from AutoFill" list if one is up, so a test counts only its own saves.
    func dismissSavedList() {
        let header = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Saved ' AND label ENDSWITH ' from AutoFill'")).firstMatch
        guard header.exists else { return }
        let done = app.cells.containing(.button, identifier: "Done").buttons["Done"].firstMatch
        if done.exists {
            done.tap()
        } else {
            app.buttons["Done"].firstMatch.tap()
        }
        _ = waitUntil(8) { !header.exists }
    }

    /// The provider switch for andvari on the AutoFill screen.
    var autoFillProviderSwitch: XCUIElement {
        settingsApp.switches.matching(NSPredicate(format: "label CONTAINS[c] 'andvari'")).firstMatch
    }

    // MARK: - Safari

    /// Open [url] in a fresh Safari and wait for the page's heading. A Safari that has just started sometimes comes
    /// up on its start page and drops the address it was opened with, or leaves a load pending; so it is started
    /// first, the address is typed when opening it did not take, and Safari is started again every other try. The
    /// simulator also has spells of several minutes in which every TLS connection to the test site fails ("bad
    /// certificate format" in its log, after a stall of about 20 s) and then passes again; so the tries go on for up to
    /// nine minutes before the test is told, with Safari's tree.
    func openInSafari(_ url: String, heading: String) {
        let browser = safari
        openInSafari(url, until: { browser.webViews.staticTexts[heading].exists })
    }

    /// As openInSafari(_:heading:), for a page known by a line that contains [text].
    func openInSafari(_ url: String, containing text: String) {
        let line = safari.webViews.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
        openInSafari(url, until: { line.exists })
    }

    private func openInSafari(_ url: String, until shown: @escaping () -> Bool) {
        let browser = safari
        let deadline = Date().addingTimeInterval(9 * 60)
        var attempt = 0
        while true {
            attempt += 1
            if attempt % 2 == 1 {
                browser.terminate()
                browser.launch()
                _ = waitUntil(20) { browser.textFields["TabBarItemTitle"].exists || browser.buttons["TabBarItemTitle"].exists || browser.otherElements["TabBarItemTitle"].exists }
            }
            XCUIDevice.shared.system.open(URL(string: url)!)
            if waitUntil(15, shown) { break }
            closeSafariTips()
            let address = browser.textFields["TabBarItemTitle"]
            if self.safelyHittable(address) {
                address.tap()
                Thread.sleep(forTimeInterval: 1)
                browser.typeText(url + "\n")
                if waitUntil(20, shown) { break }
            }
            if Date() > deadline {
                dumpTree(browser, as: "safari-no-page")
                XCTFail("Safari did not show \(url) in \(attempt) tries over nine minutes")
                break
            }
            if attempt == 4 { dumpTree(browser, as: "safari-no-page-yet") }
            Thread.sleep(forTimeInterval: attempt < 4 ? 5 : 15)
        }
        // The page is there; give Safari's own first-run tips a moment to appear, and close them.
        Thread.sleep(forTimeInterval: 1.5)
        closeSafariTips()
    }

    /// Open a page and focus one of its fields until Safari offers andvari's login for it. The system's store of
    /// suggestions is written off the app's main thread, so the first page after an unlock can come too early.
    /// A first tap can also bring a keyboard without the offer; only the offer counts, so each try taps the
    /// field a second time, by way of the heading, before Safari is started again.
    func openUntilFillOffered(_ url: String, heading: String, field label: String) -> Bool {
        for attempt in 1...3 {
            openInSafari(url, heading: heading)
            let field = webField(label)
            require(field, "the page's \(label) field")
            focus(field, heading: heading)
            if waitUntil(3, { self.fillOfferButton.exists }) { return true }
            safari.webViews.staticTexts[heading].firstMatch.tap()
            Thread.sleep(forTimeInterval: 1)
            field.tap()
            if waitUntil(5, { self.fillOfferButton.exists }) { return true }
            // What the keyboard's bar holds now: andvari's login, another provider's, or nothing.
            dumpEverything("no-offer-try-\(attempt)")
            Thread.sleep(forTimeInterval: 2)
        }
        return false
    }

    /// Type into a field of the page, closing what Safari offers for it first.
    func typeInPage(_ text: String, field: XCUIElement, heading: String) {
        // A keyboard on screen may belong to the field before, and closing Safari's offer can hand the focus back
        // to it: type only once this field itself has the keyboard.
        for _ in 0..<4 where !hasKeyboardFocus(field) {
            focus(field, heading: heading)
            closeFillOffer()
            if !hasKeyboardFocus(field) {
                field.tap()
                Thread.sleep(forTimeInterval: 1.5)
                closeFillOffer()
            }
        }
        if !hasKeyboardFocus(field) {
            dumpEverything("no-focus")
            XCTFail("the page's \(field.label) field never took the keyboard")
        }
        field.typeText(text)
    }

    /// Submit a login on the test site and answer iOS's offer to save it with andvari. False when no offer came.
    func submitLoginAndSaveToAndvari(page: String, heading: String, user: String, password: String, passwordLabel: String, submit: String) -> Bool {
        openInSafari(Fixture.siteOrigin + "/" + page, heading: heading)
        typeInPage(user, field: webField("Username"), heading: heading)
        typeInPage(password, field: safari.webViews.secureTextFields[passwordLabel], heading: heading)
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
        Thread.sleep(forTimeInterval: 4)
        // What the extension left in the App Group's save queue, for a reader of a failure about lost saves.
        let files = saveQueueFiles()
        SystemState.queueSnapshots.append(files)
        SystemState.queueLog.append("after \(user): \(files.joined(separator: ", "))")
        XCTContext.runActivity(named: "save queue after \(user): \(files.joined(separator: ", "))") { _ in }
        return true
    }

    /// The entry files of the App Group's save queue (`saves/q-<id>.json`), read from the simulator's disk: the runner
    /// is a simulator process and the containers are plain directories there. Diagnostics only; nothing is changed.
    func saveQueueFiles() -> [String] {
        let fm = FileManager.default
        // The runner's home is <device>/data/Containers/Data/Application/<id>; the groups are in …/Containers/Shared/AppGroup.
        let containers = URL(fileURLWithPath: NSHomeDirectory()).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let groups = containers.appendingPathComponent("Shared/AppGroup", isDirectory: true)
        guard let dirs = try? fm.contentsOfDirectory(at: groups, includingPropertiesForKeys: nil) else { return ["(no App Group directory at \(groups.path))"] }
        for dir in dirs {
            let meta = NSDictionary(contentsOf: dir.appendingPathComponent(".com.apple.mobile_container_manager.metadata.plist"))
            guard (meta?["MCMMetadataIdentifier"] as? String) == "group.com.silencelen.andvari" else { continue }
            let saves = dir.appendingPathComponent("saves", isDirectory: true)
            let names = (try? fm.contentsOfDirectory(atPath: saves.path)) ?? []
            return names.filter { $0.hasPrefix("q-") }.sorted()
        }
        return ["(the App Group's container was not found)"]
    }

    // MARK: - The Safari extension's popup

    /// Open andvari's popup on the page Safari shows and look at the phone until [done], answering Safari's
    /// per-site questions on the way. The popup asks for Face ID by itself once it has painted. [reach] is how
    /// Safari's page menu is reached while a page field has the keyboard.
    @discardableResult
    func openPopup(until done: @escaping () -> Bool, timeout: TimeInterval = 45, showFace: Bool = true, reach: PopupReach = .keyboardDone) -> Bool {
        closePopup()
        _ = waitUntil(4) { self.fillOfferButton.exists }
        closeFillOffer()
        let menu = safari.buttons["PageFormatMenuButton"]
        let menuInReach = { menu.exists && self.safelyHittable(menu) }
        let keyboardDone = safari.buttons.matching(NSPredicate(format: "label == 'Done'")).firstMatch
        if safari.keyboards.firstMatch.exists {
            switch reach {
            case .keyboardDone:
                // The keyboard's bar has a Done of its own, and the keyboard can hide Safari's toolbar.
                if keyboardDone.exists { tapWhereItIs(keyboardDone, in: safari) }
            case .addressBar where !menuInReach():
                // In the Compact and Bottom layouts the bar shrinks to the page's address above the keyboard: a tap on
                // it brings the bar, and its page menu, back. A tap that opened the address for typing is cancelled.
                let address = safari.otherElements.matching(NSPredicate(format: "identifier BEGINSWITH 'CapsuleNavigationBar'")).firstMatch
                if address.exists { tapWhereItIs(address, in: safari) }
                if !waitUntil(5, menuInReach) {
                    let cancel = safari.buttons["Cancel"]
                    if cancel.exists { tapWhereItIs(cancel, in: safari) }
                }
                shot("page-menu-by-the-address-bar")
                dumpTree(safari, as: "page-menu-by-the-address-bar")
            case .addressBar:
                break
            }
        }
        if !waitUntil(10, menuInReach) {
            dumpTree(safari, as: "no-page-menu")
            XCTFail("Safari's page menu button is not reachable")
            return false
        }
        menu.tap()
        let entry = safari.cells["andvari"]
        // Safari can take a press on its page menu button as nothing: on one simulator run the tree 8 s after the press
        // was the tree before it, with no menu and not one cell, and Safari was idle again about a second after it,
        // while the same press on the next try opened the menu in under three. So while Safari shows no cell at all
        // and the button still stands, it is pressed again, at most twice. A menu that opens without andvari still
        // fails below.
        let anyCell = safari.cells.firstMatch
        var presses = 1
        for _ in 0..<2 where !waitUntil(4, { self.onScreen(anyCell) }) && menuInReach() {
            menu.tap()
            presses += 1
        }
        if !waitUntil(8, { self.safelyHittable(entry) }) {
            dumpTree(safari, as: "no-andvari-in-page-menu")
            XCTFail("andvari is not in Safari's page menu" + (onScreen(anyCell) ? "" : "; Safari showed no menu after \(presses) presses of its button"))
            return false
        }
        entry.tap()
        let allow = safari.buttons["Allow for One Day"]
        let unlock = safari.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Unlock with'")).firstMatch
        var unlockSeenSince: Date?
        let check: () -> Bool = {
            // Safari asks, per site, whether the extension may see it; the popup waits behind that.
            if self.safelyHittable(allow) {
                self.tapWhereItIs(allow, in: self.safari)
                return false
            }
            if done() { return true }
            guard showFace else { return false }
            // The button is the retry after a prompt that was cancelled or missed. It is also on screen for a moment
            // while the popup's own prompt is still on its way, so it is used only once it has stayed for a while,
            // and tapped where it was: a button that has just gone must not fail the test.
            if self.onScreen(unlock) {
                if let since = unlockSeenSince {
                    if Date().timeIntervalSince(since) > 9 && !done() {
                        unlockSeenSince = nil
                        self.tapWhereItIs(unlock, in: self.safari)
                    }
                } else {
                    unlockSeenSince = Date()
                }
            } else {
                unlockSeenSince = nil
            }
            return false
        }
        return showFace ? matchFaceUntil(timeout, check) : waitUntil(timeout, check)
    }

    /// Close the popup's sheet if it is open, with its own Done (the check mark at its top).
    func closePopup() {
        guard popupWebView.exists else { return }
        let top = popupWebView.frame.minY
        let done = safari.buttons.matching(NSPredicate(format: "label == 'Done'")).allElementsBoundByIndex.first { abs($0.frame.minY - top) < 60 }
        if let done {
            tapWhereItIs(done, in: safari)
        } else {
            popupWebView.swipeDown(velocity: .fast)
        }
        _ = waitUntil(5) { !self.popupWebView.exists }
    }

    /// The popup's web view: Safari labels it with the extension's name.
    var popupWebView: XCUIElement {
        safari.webViews.matching(NSPredicate(format: "label == 'andvari'")).firstMatch
    }

    /// A login's row in the popup: its button reads the name, then the username.
    func popupLoginRow(_ name: String, _ user: String) -> XCUIElement {
        safari.webViews.buttons["\(name) \(user)"].firstMatch
    }

    /// One of the popup's list headings ("This site — …", "All logins", "Cards"), whatever its case on screen.
    func popupHeading(_ prefix: String) -> XCUIElement {
        safari.webViews.staticTexts.matching(NSPredicate(format: "label BEGINSWITH[c] %@", prefix)).firstMatch
    }

    /// Whether [row] is listed under "This site" (below that heading and above "All logins").
    func listedForThisSite(_ row: XCUIElement) -> Bool {
        let site = popupHeading("This site")
        let all = popupHeading("All logins")
        guard row.exists, site.exists, all.exists else { return false }
        return row.frame.minY > site.frame.maxY && row.frame.maxY < all.frame.minY
    }

    /// The box of the popup row that carries [name]: the smallest element around it that spans nearly the whole
    /// popup. The bar keeps out the name's own line inside the row, which begins to the right of the row's glyph
    /// and is about four fifths of the popup wide; the row itself is wider than nine tenths.
    func popupRowBox(_ name: String) -> XCUIElement? {
        let width = popupWebView.frame.width
        let around = safari.webViews.descendants(matching: .other).containing(NSPredicate(format: "label == %@", name)).allElementsBoundByIndex
        return around.filter { $0.frame.width >= width * 0.85 }.min { $0.frame.height < $1.frame.height }
    }

    /// The popup page's own root: the largest element in it that carries the extension's name.
    func popupRoot() -> XCUIElement? {
        let roots = popupWebView.descendants(matching: .other).matching(NSPredicate(format: "label == 'andvari'")).allElementsBoundByIndex
        return roots.max { $0.frame.height < $1.frame.height }
    }

    /// A row of the popup's lists: its text is the login's or card's name.
    func popupRow(_ name: String) -> XCUIElement {
        safari.webViews.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", name)).firstMatch
    }

    /// What the popup's Details panel says: the handler's and the worker's own account of the unlock. Nobody can
    /// attach a debugger to a Safari extension on iOS, in the simulator's CI even less.
    func popupDetails() -> String {
        let details = safari.webViews.descendants(matching: .any).matching(NSPredicate(format: "label == 'Details'")).firstMatch
        if self.safelyHittable(details) {
            details.tap()
            Thread.sleep(forTimeInterval: 4)
        }
        shot("popup-details")
        dumpTree(safari, as: "popup-details")
        let wanted = NSPredicate(format: "label CONTAINS 'Handler' OR label CONTAINS 'Worker' OR label CONTAINS 'App ask' OR label CONTAINS 'App answered' OR label CONTAINS 'Block' OR label CONTAINS 'Store opened' OR label CONTAINS 'Adoption' OR label CONTAINS 'Session locked' OR label CONTAINS 'Finish setup' OR label CONTAINS 'Open andvari'")
        let texts = safari.webViews.staticTexts.matching(wanted)
        var lines: [String] = []
        for index in 0..<min(texts.count, 20) {
            let line = texts.element(boundBy: index).label
            if !lines.contains(line) { lines.append(line) }
        }
        return lines.joined(separator: " | ")
    }

    /// Safari's own offer for a field it recognises: a sheet naming the site, the login and the provider.
    var fillOfferButton: XCUIElement { safari.buttons["FillPasswordButton"] }

    /// Safari's first-run tips are popovers that take every tap until they are closed.
    func closeSafariTips() {
        let tip = safari.buttons["xmark.circle.fill"]
        if self.safelyHittable(tip) {
            tip.tap()
            Thread.sleep(forTimeInterval: 1)
        }
    }

    /// Close Safari's offer sheet, leaving the keyboard and its AutoFill keys.
    func closeFillOffer() {
        closeSafariTips()
        let close = safari.buttons["xmark"]
        if close.exists {
            close.tap()
            Thread.sleep(forTimeInterval: 1)
        }
    }

    /// The AutoFill row above the keyboard, as text, for a reader working out what iOS offered.
    func dumpKeyboardArea(_ name: String) {
        dumpTree(safari, as: name)
    }

    // MARK: - Shared setup for the AutoFill tests

    /// andvari turned on under AutoFill From, with the app unlocked since, so its suggestions are in the system's
    /// store. The switch is turned on once per run and the app made ready once per class; a test that needs it and
    /// cannot have it fails with the reason, it does not pass.
    func requireAutoFillProvider() {
        if SystemState.providerEnabled {
            // The switch in Settings stays on, but the class before may have left the app signed out (the account
            // deletion test ends on the server screen), signed in to another account or with Face ID off, and the
            // extensions then have nothing to fill from. Once per class, the app is made ready again.
            if !SystemState.appReadyForFilling {
                prepareAppForFilling()
                relaunchAndUnlock()
                SystemState.appReadyForFilling = true
            }
            return
        }
        prepareAppForFilling()
        XCTAssertTrue(openAutoFillSettings(), "Settings has no AutoFill & Passwords screen")
        let toggle = autoFillProviderSwitch
        require(toggle, "the andvari switch under AutoFill From")
        if !isOn(toggle) {
            flip(toggle)
            Thread.sleep(forTimeInterval: 2)
            answerSystemAlerts()
        }
        XCTAssertTrue(waitUntil(5) { self.isOn(self.autoFillProviderSwitch) }, "andvari could not be turned on as an AutoFill provider")
        settingsApp.terminate()
        relaunchAndUnlock()
        SystemState.providerEnabled = true
        SystemState.appReadyForFilling = true
    }

    /// Everything on screen that is not the page: Safari's own tree and SpringBoard's, where system sheets live.
    func dumpEverything(_ name: String) {
        dumpTree(safari, as: name + "-safari")
        dumpTree(springboard, as: name + "-springboard")
    }

    /// An element anywhere in Safari or SpringBoard whose label contains [text] and that is not part of the page.
    func offered(_ text: String) -> XCUIElement? {
        for application in [safari, springboard] {
            let matches = application.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS[c] %@", text))
            for index in 0..<min(matches.count, 8) {
                let candidate = matches.element(boundBy: index)
                // The page's own fields carry the word too ("Username"); what iOS offers sits in the lower half. The place
                // is read from one snapshot first, so that only a candidate there is asked to stand still (a quarter of a
                // second each: safelyHittable).
                guard let frame = (try? candidate.snapshot())?.frame, frame.minY > application.frame.height * 0.45 else { continue }
                if self.safelyHittable(candidate) {
                    return candidate
                }
            }
        }
        return nil
    }

    /// Whether iOS has reacted to a focused field: Safari's offer, or a keyboard.
    var fieldHasInput: Bool { fillOfferButton.exists || safari.keyboards.firstMatch.exists }

    /// Tap a page's field until iOS reacts. A Safari that has just started sometimes takes the first tap as focus
    /// only, with neither a keyboard nor an offer.
    func focus(_ field: XCUIElement, heading: String) {
        field.tap()
        if waitUntil(4, { self.fieldHasInput }) {
            Thread.sleep(forTimeInterval: 1.5)
            closeSafariTips()
            return
        }
        safari.webViews.staticTexts[heading].firstMatch.tap()
        Thread.sleep(forTimeInterval: 1)
        field.tap()
        _ = waitUntil(5) { self.fieldHasInput }
        Thread.sleep(forTimeInterval: 1.5)
        closeSafariTips()
    }

    /// The codes RFC 6238 gives for the seeded secret around now (one step either side).
    func expectedOneTimeCodes() -> [String] {
        let key = SymmetricKey(data: Data("12345678901234567890".utf8))
        let step = UInt64(Date().timeIntervalSince1970) / 30
        return [step - 1, step, step + 1].map { counter in
            var bigEndian = counter.bigEndian
            let mac = Array(HMAC<Insecure.SHA1>.authenticationCode(for: Data(bytes: &bigEndian, count: 8), using: key))
            let offset = Int(mac[19] & 0x0f)
            let binary = (UInt32(mac[offset] & 0x7f) << 24) | (UInt32(mac[offset + 1]) << 16) | (UInt32(mac[offset + 2]) << 8) | UInt32(mac[offset + 3])
            return String(format: "%06d", binary % 1_000_000)
        }
    }

    func webField(_ label: String) -> XCUIElement {
        let text = safari.webViews.textFields[label]
        return text.exists ? text : safari.webViews.secureTextFields[label]
    }
}

/// What earlier tests of this run already set up.
enum SystemState {
    /// The save queue's files after each capture in this run (saveQueueFiles).
    static var queueLog: [String] = []
    static var queueSnapshots: [[String]] = []
    static var providerEnabled = false
    /// The app is signed in to the seeded account with Face ID on and unlocked since, as the extensions need it:
    /// made so once per test class, whatever the class before left.
    static var appReadyForFilling = false
    static var extensionEnabled = false
    static var everyWebsiteAllowed = false
}
