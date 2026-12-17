import XCTest

/// A secret typed on the keyboard is kept exactly as typed, hidden or shown with the eye: the system keyboard's smart
/// punctuation, which turns an apostrophe and straight double quotes into curly ones and a double hyphen into a dash,
/// never reaches it. Typed through the simulator's own keyboard into the inputs of the gallery of rows (a Debug build
/// started with `-AndvariNewEngine -AndvariRowGallery`, page 4), which the one row view draws as it draws every
/// screen's inputs: the gallery's input of each secret kind, by its row id `inputs.kind.<kind>`. A field's value is read
/// only while it is shown.
final class N9fSecretTypingTests: XCTestCase {
    private let app = XCUIApplication(bundleIdentifier: "com.andvaripass.app")
    private let wait: TimeInterval = 60
    /// Typed as a person types it; the field must then hold exactly this text.
    private let typed = "it's--ok \"x\" -- y"

    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    /// NO_LEARN, which the gallery draws without the eye: shown as typed.
    func test01_ASecretShownAsTypedKeepsEveryCharacter() {
        openInputsPage()
        typeAndRead("inputs.kind.no_learn", reveal: .never, "the secret shown as typed")
    }

    /// PASSWORD, shown with the eye before it is typed.
    func test02_APasswordTypedWhileShownKeepsEveryCharacter() {
        openInputsPage()
        typeAndRead("inputs.kind.password", reveal: .beforeTyping, "the password typed while shown")
    }

    /// PASSWORD, typed hidden and then shown with the eye.
    func test03_APasswordTypedHiddenThenShownKeepsEveryCharacter() {
        openInputsPage()
        typeAndRead("inputs.kind.password", reveal: .afterTyping, "the password typed hidden")
    }

    /// NEW_PASSWORD, shown with the eye before it is typed.
    func test04_ANewPasswordTypedWhileShownKeepsEveryCharacter() {
        openInputsPage()
        typeAndRead("inputs.kind.new_password", reveal: .beforeTyping, "the new password typed while shown")
    }

    /// ONE_TIME_CODE, which has no eye: shown as typed.
    func test05_AOneTimeCodeKeepsEveryCharacter() {
        openInputsPage()
        typeAndRead("inputs.kind.one_time_code", reveal: .never, "the one-time code")
    }

    // MARK: - Steps

    private enum Reveal {
        case never
        case beforeTyping
        case afterTyping
    }

    private func openInputsPage() {
        app.launchArguments = ["-AndvariNewEngine", "-AndvariRowGallery", "-AndvariRowGalleryPage", "4"]
        app.launch()
        require("inputs.echo", "the inputs page")
        requireLiveSmartPunctuation()
    }

    /// The control that gives the secret cases their meaning: the same keyboard, typing an apostrophe into the gallery's
    /// plain (not secret) one-line input, must turn it into a right single quotation mark. If it does not, smart
    /// punctuation is not live on this simulator in this run, and a kept secret would prove nothing, so the test fails.
    /// The plain input capitalises the start of a sentence, so its first letter may come out in either case.
    private func requireLiveSmartPunctuation() {
        let id = "inputs.kind.plain"
        let plain = scrollTo(id, "the plain input")
        plain.tap()
        typeOnKeys("it's", into: plain)
        let curly = "it\u{2019}s"
        let capital = "I" + curly.dropFirst()
        let live = holds(NSPredicate(format: "value == %@ OR value == %@", curly, capital), scrollTo(id, "the plain input"), within: 10)
        let value = (scrollTo(id, "the plain input").value as? String) ?? ""
        XCTAssertTrue(
            live,
            "smart punctuation is not live on this keyboard (the plain input holds [\(hex(value))]), so this run proves nothing about secrets; \(describeScreen())"
        )
        dismissKeyboard()
    }

    private func typeAndRead(_ id: String, reveal: Reveal, _ what: String) {
        if reveal == .beforeTyping {
            pressEye(of: id, what)
        }
        let target = scrollTo(id, what)
        target.tap()
        typeOnKeys(typed, into: target)
        dismissKeyboard()
        if reveal == .afterTyping {
            pressEye(of: id, what)
        }
        // Read anew: the element under the id may be another field once the eye was pressed.
        let shown = scrollTo(id, what)
        let kept = holds(NSPredicate(format: "value == %@", typed), shown, within: 10)
        let value = (shown.value as? String) ?? ""
        XCTAssertTrue(
            kept,
            "\(what) holds [\(hex(value))], typed [\(hex(typed))]; \(describeScreen())"
        )
    }

    /// Types [text] as a person does, by tapping the on-screen keyboard's keys, so that the keyboard's own handling (smart
    /// punctuation, the shift at the start of a sentence) sees every character. `typeText` would not do: it reaches the
    /// field as key events of a hardware keyboard, which that handling never sees. A letter is tapped in whichever case
    /// the keyboard shows it, so a keyboard that capitalises shows up in the value; a character not on the shown keys
    /// is reached with the keyboard's "more" key.
    ///
    /// Every key is proven typed before the field's value is judged: after each character's key, [field] must hold one
    /// character more than before (a hidden field reads as one mark per character). A tap that left the field exactly
    /// as it read before reached no field at all, since the field takes every key the keyboard sends; that key is tapped
    /// again, twice at most, each time with a line that starts with N9fSecretTypingTests: in the test log. Any other
    /// change of the field (a character taken away or turned into another, or more than one come) fails the test at
    /// once, as does a key that three taps did not bring into the field.
    private func typeOnKeys(_ text: String, into field: XCUIElement) {
        let keyboard = app.keyboards.firstMatch
        XCTAssertTrue(keyboard.waitForExistence(timeout: 10), "no on-screen keyboard; \(describeScreen())")
        var held = reading(of: field)
        for ch in text {
            let name = ch == " " ? "space" : String(ch)
            var landed = false
            for tap in 1...3 {
                var key = keyOf(name, in: keyboard)
                var turns = 0
                while key == nil && turns < 3 {
                    guard let more = keyOf("more", in: keyboard) else { break }
                    more.tap()
                    turns += 1
                    key = keyOf(name, in: keyboard)
                }
                guard let found = key else {
                    XCTFail("no key for [\(hex(String(ch)))] on the on-screen keyboard; \(describeScreen())")
                    return
                }
                found.tap()
                let now = readingAfterKey(of: field, from: held)
                if now == held {
                    print("N9fSecretTypingTests: tap \(tap) of the key for [\(hex(String(ch)))] left the field at \(held.count) characters")
                    continue
                }
                guard now.count == held.count + 1 else {
                    XCTFail("the key for [\(hex(String(ch)))] took the field from \(held.count) to \(now.count) characters, not to one more; \(describeScreen())")
                    return
                }
                landed = true
                held = now
                break
            }
            if !landed {
                XCTFail("three taps of the key for [\(hex(String(ch)))] left the field at \(held.count) characters; \(describeScreen())")
                return
            }
        }
    }

    /// What [field] reads: a hidden field one mark per character, an empty field nothing (not its placeholder).
    private func reading(of field: XCUIElement) -> String {
        guard field.exists, let value = field.value as? String, value != field.placeholderValue else { return "" }
        return value
    }

    /// What [field] reads once that differs from [before], or after three seconds as it stands.
    private func readingAfterKey(of field: XCUIElement, from before: String) -> String {
        let deadline = Date().addingTimeInterval(3)
        var now = reading(of: field)
        while now == before && Date() < deadline {
            Thread.sleep(forTimeInterval: 0.2)
            now = reading(of: field)
        }
        return now
    }

    /// Puts the on-screen keyboard away, so it covers no input or eye: its return or done key, else a tap on the page's
    /// label. The test fails if the keyboard is still up after that.
    private func dismissKeyboard() {
        let keyboard = app.keyboards.firstMatch
        guard keyboard.exists else { return }
        if let key = ["return", "Return", "done", "Done"].lazy.compactMap({ self.keyOf($0, in: keyboard) ?? self.buttonOf($0, in: keyboard) }).first {
            key.tap()
        } else {
            app.staticTexts["rows-gallery-page"].firstMatch.tap()
        }
        XCTAssertTrue(holds(NSPredicate(format: "exists == false"), keyboard, within: 10), "the on-screen keyboard did not go away; \(describeScreen())")
    }

    /// A button of the on-screen keyboard named [name]: some systems draw the return key as a button, not a key (iOS 26
    /// shows a "Done" button). Looked for only to put the keyboard away; letters are typed on its keys alone, so a word
    /// the keyboard suggests is never tapped in place of a key.
    private func buttonOf(_ name: String, in keyboard: XCUIElement) -> XCUIElement? {
        let button = keyboard.buttons.matching(NSPredicate(format: "label == %@ OR identifier == %@", name, name)).firstMatch
        return button.exists && button.isHittable ? button : nil
    }

    private func keyOf(_ name: String, in keyboard: XCUIElement) -> XCUIElement? {
        for candidate in Set([name, name.uppercased()]) {
            let key = keyboard.keys.matching(NSPredicate(format: "label == %@ OR identifier == %@", candidate, candidate)).firstMatch
            if key.exists && key.isHittable { return key }
        }
        return nil
    }

    private func pressEye(of id: String, _ what: String) {
        let eye = scrollTo(id + ".eye", "the eye of \(what)")
        let before = eye.label
        eye.tap()
        XCTAssertTrue(holds(NSPredicate(format: "label != %@", before), eye), "the eye of \(what) did not change; \(describeScreen())")
    }

    private func hex(_ text: String) -> String {
        text.utf8.map { String(format: "%02x", $0) }.joined(separator: " ")
    }

    /// The element with this id, scrolled to: the screen is swiped up, at most eight times, and then down, at most
    /// sixteen times, until the element is there and can be tapped (it may be below the view or above it).
    private func scrollTo(_ id: String, _ what: String) -> XCUIElement {
        let found = element(id)
        var swipes = 0
        while !(found.exists && found.isHittable) {
            if swipes >= 24 {
                XCTFail("no \(what) (\(id)) after \(swipes) swipes up and down; \(describeScreen())")
                break
            }
            if swipes < 8 { app.swipeUp() } else { app.swipeDown() }
            swipes += 1
        }
        return found
    }

    @discardableResult
    private func require(_ id: String, _ what: String) -> XCUIElement {
        let found = element(id)
        if !found.waitForExistence(timeout: wait) {
            XCTFail("no \(what) (\(id)); \(describeScreen())")
        }
        return found
    }

    private func element(_ id: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: id).firstMatch
    }

    /// To the next page; where the page's label stays for twenty seconds the control is tapped once more.
    private func next() {
        let page = require("rows-gallery-page", "the page's label")
        let before = page.label
        let control = require("rows-gallery-next", "control to the next page")
        control.tap()
        if holds(NSPredicate(format: "label != %@", before), page, within: 20) { return }
        control.tap()
        XCTAssertTrue(holds(NSPredicate(format: "label != %@", before), page), "the page stayed after two taps on next; \(describeScreen())")
    }

    private func holds(_ predicate: NSPredicate, _ element: XCUIElement, within seconds: TimeInterval? = nil) -> Bool {
        let expectation = XCTNSPredicateExpectation(predicate: predicate, object: element)
        return XCTWaiter().wait(for: [expectation], timeout: seconds ?? wait) == .completed
    }

    private func describeScreen() -> String {
        print("N9fSecretTypingTests: the app's element tree:\n\(app.debugDescription)")
        let page = app.staticTexts["rows-gallery-page"]
        return "app state: \(app.state.rawValue); page: \(page.exists ? page.label : "absent")"
    }
}
