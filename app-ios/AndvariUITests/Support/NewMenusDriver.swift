import XCTest

// The driver of entries' menus: an entry whose own presses open from it (a member, a device, a person, an editor's
// file, a Trash item). A tap on the entry opens the system's dialog of its presses, titled with the entry; a long press
// opens the same presses as a context menu. A press that asks first asks over the page, as the system's alert. The
// shared driver of the new screens is NewScreensDriver.swift; this file only adds to it.

extension UITestCase {
    /// Tap [entry], whose menu holds the press [pressId], then that press in the dialog that opens. [words] are the
    /// press's words, used only where the dialog does not carry its buttons' ids (see `newOverButton`). The dialog closes
    /// by itself where the entry's presses change while it stands (a sync that makes the page busy for a moment); where
    /// the press is not found and no dialog stands, the entry is tapped once more.
    func pressNewInMenu(of entry: XCUIElement, _ pressId: String, words: String, _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        let onPage = newHittableButtons(words: words).count
        pressNew(entry, "the entry whose menu holds \(what)", file: file, line: line)
        var press = newOverButton(pressId, words: words, what, anywhere: onPage == 0, required: false, file: file, line: line)
        if press == nil && !newSomethingOver {
            print("pressNewInMenu: no dialog stood for \(what); the entry is tapped once more")
            pressNew(entry, "the entry whose menu holds \(what), once more", file: file, line: line)
            press = newOverButton(pressId, words: words, what, anywhere: onPage == 0, file: file, line: line)
        } else if press == nil {
            press = newOverButton(pressId, words: words, what, timeout: 1, anywhere: onPage == 0, file: file, line: line)
        }
        press?.tap()
    }

    /// The press [pressId] of the alert or dialog up over the page, tapped. [words] are as for `pressNewInMenu`; here they
    /// are looked for only among the system's sheets, popovers and alerts.
    func pressNewOver(_ pressId: String, words: String, _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        guard let press = newOverButton(pressId, words: words, what, anywhere: false, file: file, line: line) else { return }
        press.tap()
    }

    /// The buttons and menu items of the app whose words are [words] and that a tap reaches now.
    func newHittableButtons(words: String) -> [XCUIElement] {
        let named = NSPredicate(format: "label == %@", words)
        return [app.buttons.matching(named), app.menuItems.matching(named)]
            .flatMap { $0.allElementsBoundByIndex }
            .filter { $0.exists && $0.isHittable }
    }

    /// The button [id] of a dialog, a context menu or an alert up over the page, once it stands still where a tap
    /// reaches it and is enabled, within [timeout] seconds. It is found by its id. Where the system does not give its
    /// buttons the ids the app sets, it is found by its words [words]: first among the buttons of the system's sheets,
    /// popovers and alerts; then, where [anywhere] (no button of the page had those words before the menu opened), among
    /// every button and menu item, only where exactly one can be tapped. A line that starts with newOverButton: says
    /// which way it was found, so a round tells which the system does. Nil where it was not found, with the test failed
    /// where [required].
    func newOverButton(_ id: String, words: String, _ what: String, timeout: TimeInterval = 10, anywhere: Bool, required: Bool = true, file: StaticString = #filePath, line: UInt = #line) -> XCUIElement? {
        let byId = element(id)
        let named = NSPredicate(format: "label == %@", words)
        let over = [app.sheets, app.popovers, app.alerts].map { $0.buttons.matching(named).firstMatch }
        let ready = { (e: XCUIElement) in e.exists && e.isEnabled && self.safelyHittable(e) }
        var found: XCUIElement?
        var how = ""
        _ = waitUntil(timeout) {
            if ready(byId) {
                found = byId
                how = "its id"
                return true
            }
            if let one = over.first(where: ready) {
                found = one
                how = "its words in the system's sheet, popover or alert"
                return true
            }
            if anywhere {
                let hittable = self.newHittableButtons(words: words).filter { $0.isEnabled }
                if hittable.count == 1 {
                    found = hittable[0]
                    how = "its words, the only button of them"
                    return true
                }
            }
            return false
        }
        guard let found else {
            if required {
                dumpTree(app, as: "not-over-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
                XCTFail("\(what) did not stand over the page, enabled, within \(Int(timeout)) s, found neither by its id \(id) nor by its words; on show: \(newScreenOnShow())", file: file, line: line)
            }
            return nil
        }
        print("newOverButton: \(what) found by \(how)")
        return found
    }

    /// Whether something the system draws over the page stands: a sheet, a popover or an alert.
    var newSomethingOver: Bool {
        app.sheets.firstMatch.exists || app.popovers.firstMatch.exists || app.alerts.firstMatch.exists
    }
}
