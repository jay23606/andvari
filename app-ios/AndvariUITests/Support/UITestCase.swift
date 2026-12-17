import CryptoKit
import XCTest

/// What the tests need to know about the job's backend. The workflow passes these as TEST_RUNNER_ variables; the
/// defaults are the values in app-ios/uitest/env.sh.
enum Fixture {
    private static func value(_ name: String, _ fallback: String) -> String {
        guard let value = ProcessInfo.processInfo.environment[name], !value.isEmpty else { return fallback }
        return value
    }

    static let serverOrigin = value("UITEST_SERVER_ORIGIN", "http://127.0.0.1:8087")
    static let email = value("UITEST_EMAIL", "uitest@andvari-uitest.test")
    static let password = value("UITEST_PASSWORD", "correct horse battery staple uitest 1")
    /// The second, empty account the seed tool made for the deletion test to delete.
    static let throwawayEmail = value("UITEST_THROWAWAY_EMAIL", "throwaway@andvari-uitest.test")
    static let throwawayPassword = value("UITEST_THROWAWAY_PASSWORD", "correct horse battery staple throwaway 2")
    static let siteOrigin = value("UITEST_SITE_ORIGIN", "https://site.andvari-uitest.test:8443")
    static let siteHost = value("UITEST_SITE_HOST", "site.andvari-uitest.test")
    static let httpOrigin = value("UITEST_HTTP_ORIGIN", "http://plainhttp-uitest.test:8081")
    static let otherOrigin = value("UITEST_OTHER_ORIGIN", "https://other-uitest.test:8443")
    static let otherHost = value("UITEST_OTHER_HOST", "other-uitest.test")
    /// The test site's plain-http port on the loopback address, for the control requests (Backend.swift).
    static let controlOrigin = value("UITEST_CONTROL_ORIGIN", "http://127.0.0.1:8081")
    /// The test site's stand-in payment provider, the one origin a card is filled into here (owner decision 2026-11-14);
    /// only the Safari extension's UI-test build lists it.
    static let providerOrigin = value("UITEST_PROVIDER_ORIGIN", "https://pay.andvari-uitest.test:8443")
    static let cardNumber = "4111111111111111"
    /// The seeded card's expiry, 12/2031, as the digits a field shows it in ("12/31", "12 / 31" or "12/2031").
    static let cardExpiryDigits: Set<String> = ["1231", "122031"]
    static let cardCode = "123"
    static let secondItem = "UITest Site second"
    static let secondUser = "alice.second"
    static let secondPassword = "second-Passw0rd-site"
    static let cardItem = "UITest Card"

    /// The seeded logins (tools/uitest-seed).
    static let siteItem = "UITest Site"
    static let siteUser = "alice"
    static let sitePassword = "alice-Passw0rd-site"
    static let httpItem = "UITest Plain HTTP"
    static let seededNames = ["UITest Site", "UITest Site second", "UITest Plain HTTP", "Example Mail", "No Address", "UITest Note", "UITest Card"]

    /// The first 16 hex digits of a value's SHA-256: how the test site's page shows what a form submitted
    /// (app-ios/uitest/serve-site.py), so a test compares it with the seeded value without the page showing the value.
    static func digest(_ value: String) -> String {
        String(SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined().prefix(16))
    }
}

/// A test is a list of named steps. Every step ends with a screenshot, kept in the result bundle and written as
/// `<Class>.<test>__NN_<step>.png` beside the summary, so a reader without a simulator can see each one.
class UITestCase: XCTestCase {
    static let bundleID = "com.andvaripass.app"

    let app = XCUIApplication(bundleIdentifier: UITestCase.bundleID)
    let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
    private var stepNumber = 0
    /// How many times this process has started this case, this try included.
    private var startNumber = 1
    /// What every file of this try carries before its extension, decided at the try's first write: nothing for a
    /// first try, `__try2`, `__try3` and on for a case run again, so a later try never writes over an earlier one's
    /// pictures and dumps.
    private var tryMark: String?
    /// The watch for an ask nobody answers ([askLeftStandingLimit]): how many asks stand on purpose now
    /// ([holdAskWatch]), since when its looks have found the ask standing (nil while one did not), and its last look.
    private var askWatchHolds = 0
    private var askStandingSince: Date?
    private var askLastLook = Date.distantPast

    /// How long the ask for the master password may stand over the app, unanswered, while a wait looks for something
    /// else, before the test fails and stops; nil, the default, for no watch. A class whose waits should never sit
    /// under an ask nobody answers sets it; an ask that stands on purpose holds the watch ([holdAskWatch]).
    var askLeftStandingLimit: TimeInterval? { nil }

    override class func setUp() {
        super.setUp()
        Recorder.shared.register()
        // What the class before left the app as (signed out, another account, Face ID off) is not this class's state.
        SystemState.appReadyForFilling = false
    }

    override func setUp() {
        super.setUp()
        continueAfterFailure = false
        stepNumber = 0
        tryMark = nil
        startNumber = Recorder.shared.noteStart(of: self)
    }

    override func tearDown() {
        // Whatever is on screen when the test ends, pass or fail.
        shot("end")
        dismissLeftoverSystemSheets()
        // A failed case keeps what its class can say about the page beside its tree dumps; last, so that a failing
        // read cannot cut the picture or the cleanup.
        if (testRun?.totalFailureCount ?? 0) > 0, let events = pageEventsAtFailure() {
            keepText(events, as: "page-events")
        }
        super.tearDown()
    }

    /// A provider chooser or a provider's list that a failed test left open covers the next test's screen, and a
    /// tap meant for the screen under it lands on the sheet. Close them; this never fails a test.
    func dismissLeftoverSystemSheets() {
        for application in [app, XCUIApplication(bundleIdentifier: "com.apple.mobilesafari")] where application.state == .runningForeground {
            let chooser = application.buttons["andvari"]
            let cancel = application.buttons.matching(NSPredicate(format: "label == 'Cancel'")).firstMatch
            if chooser.exists && application.buttons["Passwords"].exists && cancel.exists {
                tapWhereItIs(cancel, in: application)
                Thread.sleep(forTimeInterval: 1)
            }
            if application.staticTexts["AutoFill Password"].exists || application.navigationBars["andvari"].exists {
                let close = application.buttons.matching(NSPredicate(format: "label IN {'Close', 'Cancel'}")).firstMatch
                if close.exists {
                    tapWhereItIs(close, in: application)
                    Thread.sleep(forTimeInterval: 1)
                }
            }
        }
    }

    // MARK: - Steps and screenshots

    func step(_ name: String, _ body: () throws -> Void) rethrows {
        try XCTContext.runActivity(named: name) { _ in
            do {
                try body()
            } catch {
                shot(name + "-failed")
                throw error
            }
            shot(name)
        }
    }

    func shot(_ name: String) {
        stepNumber += 1
        let safe = name.map { $0.isLetter || $0.isNumber || $0 == "-" ? $0 : "-" }
        let file = String(format: "%@__%02d_%@%@.png", Recorder.name(of: self), stepNumber, String(safe), markOfThisTry())
        let screenshot = XCUIScreen.main.screenshot()
        let attachment = XCTAttachment(screenshot: screenshot)
        attachment.name = file
        attachment.lifetime = .keepAlways
        add(attachment)
        if let directory = Recorder.outDirectory {
            let folder = directory.appendingPathComponent("screenshots", isDirectory: true)
            try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            if (try? screenshot.pngRepresentation.write(to: folder.appendingPathComponent(file))) != nil {
                Recorder.shared.noteScreenshot(file, for: self)
            }
        }
    }

    /// Leave the test present but skipped, with the reason in the summary.
    func skip(_ reason: String) throws -> Never {
        Recorder.shared.noteSkip(reason, for: self)
        shot("skipped")
        throw XCTSkip(reason)
    }

    /// The UI tree of an app, as text, in the result bundle and beside the screenshots: what a failed query saw.
    func dumpTree(_ application: XCUIApplication, as name: String) {
        keepText(application.debugDescription, as: name)
    }

    /// [text] in the result bundle and in the folder `trees`, as `<Class>.<test>__<name>.txt` with this try's mark.
    /// A failure to write it never fails the test.
    func keepText(_ text: String, as name: String) {
        let mark = markOfThisTry()
        let attachment = XCTAttachment(string: text)
        attachment.name = name + mark + ".txt"
        attachment.lifetime = .keepAlways
        add(attachment)
        if let directory = Recorder.outDirectory {
            let folder = directory.appendingPathComponent("trees", isDirectory: true)
            try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            let file = Recorder.name(of: self) + "__" + name + mark + ".txt"
            try? text.write(to: folder.appendingPathComponent(file), atomically: true, encoding: .utf8)
        }
    }

    /// What a class adds to a failed case's evidence beside its tree dumps (a test page's own event log), or nil.
    func pageEventsAtFailure() -> String? {
        nil
    }

    /// This try's mark, decided once at its first write: the highest try whose files the folders `screenshots` and
    /// `trees` already hold for this case, plus one, or the number of this process's starts of the case if higher.
    /// A first try writes the names it always wrote.
    private func markOfThisTry() -> String {
        if let mark = tryMark { return mark }
        let name = Recorder.name(of: self)
        var number = startNumber
        if let directory = Recorder.outDirectory {
            var highest = 0
            for folder in ["screenshots", "trees"] {
                let path = directory.appendingPathComponent(folder, isDirectory: true).path
                let files = (try? FileManager.default.contentsOfDirectory(atPath: path)) ?? []
                for file in files where file.hasPrefix(name + "__") {
                    let stem = URL(fileURLWithPath: file).deletingPathExtension().lastPathComponent
                    let parts = stem.components(separatedBy: "__try")
                    highest = max(highest, parts.count > 1 ? Int(parts[parts.count - 1]) ?? 1 : 1)
                }
            }
            number = max(number, highest + 1)
        }
        let mark = number > 1 ? "__try\(number)" : ""
        tryMark = mark
        return mark
    }

    // MARK: - Finding and waiting

    /// Any element with this accessibility identifier, whatever its type.
    func element(_ identifier: String, in application: XCUIApplication? = nil) -> XCUIElement {
        (application ?? app).descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    /// Wait for [condition], answering the system's own alerts meanwhile: after every look that finds it false, the
    /// deadline included, so a short wait whose one look outlasts it (a press checked for where a tap reaches it takes
    /// seconds on a slow runner) still answers an alert that covers what it waits for.
    @discardableResult
    func waitUntil(_ timeout: TimeInterval = 20, _ condition: () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while true {
            if condition() { return true }
            answerSystemAlerts()
            watchForAskLeftStanding()
            if Date() >= deadline { return false }
            Thread.sleep(forTimeInterval: 0.3)
        }
    }

    /// From every wait that has not yet found what it waits for, at most once every 5 s: where [askLeftStandingLimit] is
    /// set and nothing holds the watch, whether the ask's password field stands over the app. Once the looks have found
    /// it standing for the limit, the test fails, naming itself and the screen, and stops there (continueAfterFailure is
    /// off), so it never waits on under an ask nobody will answer.
    private func watchForAskLeftStanding() {
        guard let limit = askLeftStandingLimit, askWatchHolds == 0 else { return }
        let now = Date()
        guard now.timeIntervalSince(askLastLook) >= 5 else { return }
        askLastLook = now
        guard newAskField.exists else {
            askStandingSince = nil
            return
        }
        let since = askStandingSince ?? now
        askStandingSince = since
        let stood = now.timeIntervalSince(since)
        guard stood >= limit else { return }
        askStandingSince = nil
        dumpTree(app, as: "ask-left-standing")
        XCTFail("\(name): the ask for the master password has stood unanswered for \(Int(stood)) s while the test waited for something else; on show: \(newScreenOnShow())")
    }

    /// The watch for an ask nobody answers is held while an ask stands on purpose (one being answered, or one pictured
    /// and answered wrong); each hold ends with [releaseAskWatch], after which the watch counts anew.
    func holdAskWatch() {
        askWatchHolds += 1
    }

    func releaseAskWatch() {
        askWatchHolds = max(0, askWatchHolds - 1)
        askStandingSince = nil
    }

    func require(_ element: XCUIElement, _ what: String, timeout: TimeInterval = 20, file: StaticString = #filePath, line: UInt = #line) {
        if !waitUntil(timeout, { element.exists }) {
            dumpTree(app, as: "missing-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
            XCTFail("\(what) did not appear within \(Int(timeout)) s", file: file, line: line)
        }
    }

    /// Tap where [element] is now, without failing the test if it went away in the meantime (a retry button that
    /// the thing it retries has just replaced). The tap lands on the app's own coordinates.
    func tapWhereItIs(_ element: XCUIElement, in application: XCUIApplication) {
        // A snapshot, not `frame`: an element gone since `exists` throws here instead of failing the test.
        guard element.exists, let snapshot = try? element.snapshot() else { return }
        let frame = snapshot.frame
        guard !frame.isEmpty else { return }
        application.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: frame.midX, dy: frame.midY)).tap()
    }

    /// iOS asks things of its own over the app: to save the password just typed, and to allow Face ID.
    func answerSystemAlerts() {
        let notNow = springboard.buttons["Not Now"]
        if notNow.exists {
            tapWhereItIs(notNow, in: springboard)
            return
        }
        // iOS's own offer to keep the master password just typed ("Save Password?", the Passwords app's) is drawn
        // in the app's window, over the screen the test wants next.
        if app.state == .runningForeground {
            let inApp = app.alerts.buttons["Not Now"].firstMatch
            let loose = app.buttons.matching(NSPredicate(format: "label == 'Not Now'")).firstMatch
            if inApp.exists {
                tapWhereItIs(inApp, in: app)
                return
            }
            if loose.exists && app.staticTexts["Save Password?"].exists {
                tapWhereItIs(loose, in: app)
                return
            }
        }
        let alert = springboard.alerts.firstMatch
        if alert.exists {
            for title in ["OK", "Allow", "Not Now"] where alert.buttons[title].exists {
                alert.buttons[title].tap()
                return
            }
        }
    }

    // MARK: - Typing

    /// Empty a field that already holds text (an AutoFill fill, an earlier try), so what is typed next is all it holds.
    func clearField(_ field: XCUIElement) {
        guard let value = field.value as? String, !value.isEmpty, value != field.placeholderValue else { return }
        field.tap()
        Thread.sleep(forTimeInterval: 0.6)
        field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: value.count + 2))
    }

    func enter(_ text: String, into field: XCUIElement, what: String, file: StaticString = #filePath, line: UInt = #line) {
        require(field, what, file: file, line: line)
        // On a slow runner the field exists before it can be touched (a sheet still arriving, the cover still leaving).
        _ = waitUntil(15) { self.safelyHittable(field) }
        // The keyboard takes a moment to belong to the field, longer the first time a simulator shows one; a tap
        // that lands while something else still has the focus is tried again.
        for _ in 0..<3 {
            field.tap()
            if waitUntil(5, { self.hasKeyboardFocus(field) }) { break }
        }
        if !hasKeyboardFocus(field) {
            dumpTree(app, as: "no-keyboard-focus")
            XCTFail("\(what) never took the keyboard", file: file, line: line)
        }
        field.typeText(text)
    }

    /// Scroll [application]'s list until [element] sits in the middle part of the screen, clear of the bars above and
    /// the floating search bar below: a row partly behind one of them is "hittable" and still takes no tap. A row the
    /// list has not built yet is taken to be further down.
    @discardableResult
    func scrollToComfort(_ element: XCUIElement, in application: XCUIApplication? = nil, tries: Int = 12) -> Bool {
        let application = application ?? app
        let height = application.windows.firstMatch.frame.height
        let at = { (y: CGFloat) in application.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: y)) }
        var asked = false
        for _ in 0..<tries {
            if element.exists {
                let frame = element.frame
                let placed = frame.minY > height * 0.18 && frame.maxY < height * 0.8
                if placed && safelyHittable(element) { return true }
                if placed && !asked {
                    // Where it should be and still not to be tapped: something is over it. iOS puts questions of its
                    // own over the app (its offer to save a password just typed): answered once, and looked at again.
                    asked = true
                    answerSystemAlerts()
                    Thread.sleep(forTimeInterval: 0.8)
                    continue
                }
                // Above the comfortable band: drag the list down; below it: drag it up. A third of a screen at a time.
                if frame.minY <= height * 0.18 {
                    drag(at(0.45), to: at(0.75))
                } else {
                    drag(at(0.7), to: at(0.4))
                }
            } else {
                drag(at(0.7), to: at(0.4))
            }
            Thread.sleep(forTimeInterval: 0.6)
        }
        return self.safelyHittable(element)
    }

    /// A slow drag that holds at its end, so the list stops where the finger does instead of coasting on.
    private func drag(_ from: XCUICoordinate, to: XCUICoordinate) {
        from.press(forDuration: 0.1, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 0.2)
    }

    /// Whether [element] holds the keyboard (XCUITest's own attribute, as its tree dumps show it).
    func hasKeyboardFocus(_ element: XCUIElement) -> Bool {
        element.exists && ((element.value(forKey: "hasKeyboardFocus") as? Bool) ?? false)
    }
}
