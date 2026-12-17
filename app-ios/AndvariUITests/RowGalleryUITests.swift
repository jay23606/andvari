import XCTest

/// The gallery of rows of the shared code, drawn by the one view that draws any list of rows, in a Debug build started
/// with `-AndvariNewEngine -AndvariRowGallery`. It walks every page and finds each row by its id (the ids of the shared
/// code's gallery): an echoed input changes the title that follows it, a pick and a tick change the lines that follow
/// them, a press that sends two of three inputs is enabled only once both hold text, and answers when pressed, an input
/// that starts with a text holds the gallery's start text, a press that also takes an input that may be empty answers
/// while that input holds nothing, an input of many lines holds the gallery's text of two lines, and an entry of a long
/// list, scrolled to where the lazy list has not built it yet, changes the line that names it. It reads no words but
/// those two start texts: a line is held only against what it said before. When it fails, it prints what the app shows.
final class RowGalleryUITests: XCTestCase {
    private let app = XCUIApplication(bundleIdentifier: "com.andvaripass.app")
    private let wait: TimeInterval = 60
    /// The text the gallery's started input starts with: the shared code's `IphoneGallery.START_TEXT`.
    private let galleryStartText = "gallery start"
    /// The text the gallery's input of many lines starts with: the shared code's `IphoneGallery.LINES_TEXT`.
    private let galleryLinesText = "first line\nsecond line"

    override func setUp() {
        super.setUp()
        continueAfterFailure = false
    }

    func testTheGalleryOfRowsWalksEveryPage() {
        app.launchArguments = ["-AndvariNewEngine", "-AndvariRowGallery"]
        app.launch()

        // Page 1 of 10: words.
        require("words.title", "the gallery's first page")
        require("words.line.mono", "the first page's lines")
        require("words.code.numbered", "the first page's code")
        next()

        // Page 2: notices and waiting.
        require("notices.caution", "the notices page")
        require("notices.waiting.percent", "the notices page's waiting bar")
        next()

        // Page 3: presses and picks. A pick changes the line that follows it.
        require("presses.main", "the presses page")
        let pickLine = require("presses.pick.line", "the line that follows the picks")
        let pickBefore = pickLine.label
        require("presses.pick.two", "the second pick").tap()
        changes(pickLine, from: pickBefore, "the line that follows the picks")

        // A press that gives a clip says so on the page's line; a second copy changes the line again.
        let clipPress = require("presses.clip", "the press that gives a clip")
        clipPress.tap()
        let clipSaid = require("presses.said", "the line a copy says")
        let clipBefore = clipSaid.label
        clipPress.tap()
        changes(clipSaid, from: clipBefore, "the line a copy says")
        next()

        // Page 4: inputs. The echoed input changes the title that follows it.
        let echoTitle = require("inputs.echo.title", "the title that follows the echoed input")
        let echoBefore = echoTitle.label
        let echo = require("inputs.echo", "the echoed input")
        echo.tap()
        echo.typeText("abc\n")
        changes(echoTitle, from: echoBefore, "the title that follows the echoed input")

        // The press that sends the first and the third of three inputs waits for both.
        let send = require("inputs.three.send", "the press that sends two of three inputs")
        XCTAssertFalse(send.isEnabled, "the press is enabled before its inputs hold text; \(describeScreen())")
        let first = require("inputs.three.a", "the first of three inputs")
        first.tap()
        first.typeText("one\n")
        XCTAssertFalse(send.isEnabled, "the press is enabled while its third input holds no text; \(describeScreen())")
        let third = require("inputs.three.c", "the third of three inputs")
        third.tap()
        third.typeText("three\n")
        enabled(send, "the press that sends two of three inputs")
        send.tap()
        require("inputs.said", "the line its answer says")

        // An input that starts with a text holds the gallery's start text.
        let started = require("inputs.start", "the input that starts with a text")
        XCTAssertTrue(holds(NSPredicate(format: "value == %@", galleryStartText), started), "the input that starts with a text holds another value; \(describeScreen())")

        // A press that also takes an input that may be empty is enabled while that input holds nothing, and answers.
        let emptySend = require("inputs.empty.send", "the press that takes an input that may be empty")
        enabled(emptySend, "the press that takes an input that may be empty")
        let emptySaid = require("inputs.said", "the line its answer says")
        let emptyBefore = emptySaid.label
        emptySend.tap()
        changes(emptySaid, from: emptyBefore, "the line its answer says")

        // An input of many lines holds the gallery's text of two lines, its line break kept.
        let manyLines = require("inputs.lines", "the input of many lines")
        XCTAssertTrue(holds(NSPredicate(format: "value == %@", galleryLinesText), manyLines), "the input of many lines holds another value; \(describeScreen())")

        // A tick changes the line that follows it. To a screen reader the tick is a switch (the toggle trait): what the
        // system reports for it before and after the tap is printed for the round's reader and held to nothing here.
        let tickLine = require("inputs.tick.line", "the line that follows the tick")
        let tickBefore = tickLine.label
        let tick = require("inputs.tick", "the tick")
        let tickSeenBefore = "element type \(tick.elementType.rawValue), value \(String(describing: tick.value))"
        tick.tap()
        changes(tickLine, from: tickBefore, "the line that follows the tick")
        print("RowGalleryUITests: the tick before its tap: \(tickSeenBefore); after: element type \(tick.elementType.rawValue), value \(String(describing: tick.value))")
        require("inputs.scan", "the camera's stand-in")
        require("inputs.picture", "the picture to scan")
        next()

        // Page 5: questions, in place and over the screen.
        require("asks.inPlace", "the question in place")
        require("asks.inPlace.yes", "the question's answer")
        require("asks.over.open", "the press that asks over the screen").tap()
        let alert = app.alerts.firstMatch
        guard alert.waitForExistence(timeout: wait) else {
            XCTFail("no question over the screen; \(describeScreen())")
            return
        }
        alert.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(holds(NSPredicate(format: "exists == false"), alert), "the question over the screen stayed; \(describeScreen())")
        next()

        // Page 6: a long list. Each entry is found by its row's id and its own id; a tap changes the line it says.
        require("lists.title", "the long list's page")
        require("lists.many.e01", "the long list's first entry")
        XCTAssertFalse(require("lists.many.e02", "the entry that is not enabled").isEnabled, "an entry that is not enabled can be tapped; \(describeScreen())")
        require("lists.many.e03", "the long list's third entry").tap()
        let said = require("lists.said", "the line that names the entry tapped last")
        let saidThird = said.label
        require("lists.many.e05", "the long list's fifth entry").tap()
        changes(said, from: saidThird, "the line that names the entry tapped last")
        let saidFifth = said.label
        let last = scrollTo("lists.many.e40", "the long list's last entry")
        last.tap()
        changes(said, from: saidFifth, "the line that names the entry tapped last")
        next()

        // Page 7: an item's bar, its Edit drawn as its words where the system puts the primary action.
        require("barItem.title", "the item bar page")
        require("barItem.bar.edit", "the item bar's Edit, the primary action")
        next()

        // Page 8: an editor's bar, Cancel as the cancellation action and Save as the confirmation action.
        require("barEditor.title", "the editor bar page")
        require("barEditor.bar.cancel", "the editor bar's Cancel, the cancellation action")
        require("barEditor.bar.save", "the editor bar's Save, the confirmation action")
        next()

        // Page 9: a sheet's way out drawn as Cancel, where the system puts the cancellation action.
        require("backCancel.title", "the page of the way out drawn as Cancel")
        require("backCancel.back", "the way out drawn as Cancel")
        next()

        // Page 10: a sheet's way out drawn as Done, where the system puts the confirmation action.
        require("backDone.title", "the page of the way out drawn as Done")
        require("backDone.back", "the way out drawn as Done")
        XCTAssertFalse(element("rows-gallery-next").isEnabled, "the last page offers a next page; \(describeScreen())")
    }

    func testTheWaysOutInTheTopBarStandWhereTheirRolesPutThemAndPressAsTheRowsDo() {
        app.launchArguments = ["-AndvariNewEngine", "-AndvariRowGallery", "-AndvariRowGalleryPage", "9"]
        app.launch()

        // Page 9: a sheet's way out drawn as Cancel, at the bar's leading edge, with no system way back beside it.
        require("backCancel.title", "the page of the way out drawn as Cancel")
        wayOut("backCancel.back", said: "backCancel.said", leading: true, "the way out drawn as Cancel")
        next()

        // Page 10: a sheet's way out drawn as Done, at the bar's trailing edge, with no way back at the leading edge.
        require("backDone.title", "the page of the way out drawn as Done")
        wayOut("backDone.back", said: "backDone.said", leading: false, "the way out drawn as Done")
        XCTAssertFalse(element("rows-gallery-next").isEnabled, "the last page offers a next page; \(describeScreen())")
    }

    /// A way out drawn as its words: one button in the top bar, on the half of the bar its role puts it, and no other
    /// button in the bar's leading third, where the system's way back would stand. A tap says so on the page's line,
    /// which stood nowhere before, and the gallery stays on its page.
    private func wayOut(_ id: String, said: String, leading: Bool, _ what: String) {
        let bar = app.navigationBars.firstMatch
        let way = bar.buttons.matching(identifier: id).firstMatch
        if !way.waitForExistence(timeout: wait) {
            XCTFail("no button \(what) (\(id)) in the top bar; \(describeScreen())")
            return
        }
        XCTAssertEqual(app.buttons.matching(identifier: id).count, 1, "\(what) is drawn more than once; \(describeScreen())")
        enabled(way, what)
        if leading {
            XCTAssertLessThan(way.frame.midX, bar.frame.midX, "\(what) stands in the bar's trailing half; \(describeScreen())")
        } else {
            XCTAssertGreaterThan(way.frame.midX, bar.frame.midX, "\(what) stands in the bar's leading half; \(describeScreen())")
        }
        let edge = bar.frame.minX + bar.frame.width / 3
        let beside: [String] = bar.buttons.allElementsBoundByIndex.filter { $0.identifier != id && $0.frame.maxX < edge }.map { $0.identifier }
        XCTAssertTrue(beside.isEmpty, "a way back beside \(what): \(beside); \(describeScreen())")
        let page = require("rows-gallery-page", "the page's label")
        let pageBefore = page.label
        XCTAssertFalse(element(said).exists, "the page's line stood before \(what) was tapped; \(describeScreen())")
        way.tap()
        require(said, "the line a tap of \(what) says")
        XCTAssertEqual(page.label, pageBefore, "the gallery left its page at a tap of \(what); \(describeScreen())")
    }

    func testThePressesInTheTopBarAreButtonsThatPressAsTheRowsDo() {
        app.launchArguments = ["-AndvariNewEngine", "-AndvariRowGallery"]
        app.launch()

        require("words.title", "the gallery's first page")
        next()
        require("notices.caution", "the notices page")
        next()

        // Page 3: presses. Its presses in the top bar are buttons there: the enabled one says so on the page's line
        // when pressed, and the one that is not enabled is not enabled.
        require("presses.main", "the presses page")
        let leading = requireButton("presses.bar.leading", "the press at the bar's leading edge")
        let trailing = requireButton("presses.bar.trailing", "the press at the bar's trailing edge")
        let disabled = requireButton("presses.bar.disabled", "the press in the bar that is not enabled")
        enabled(leading, "the press at the bar's leading edge")
        enabled(trailing, "the press at the bar's trailing edge")
        leading.tap()
        require("presses.said", "the line a press in the bar says")
        XCTAssertFalse(disabled.isEnabled, "the press in the bar that is not enabled can be tapped; \(describeScreen())")
    }

    /// The element with this id, scrolled to: a lazy list builds an entry only once it comes near the screen, so the
    /// screen is swiped up, at most twelve times, until the entry is there and can be tapped.
    private func scrollTo(_ id: String, _ what: String) -> XCUIElement {
        let found = element(id)
        var swipes = 0
        while !(found.exists && found.isHittable) {
            if swipes >= 12 {
                XCTFail("no \(what) (\(id)) after \(swipes) swipes; \(describeScreen())")
                break
            }
            app.swipeUp()
            swipes += 1
        }
        return found
    }

    /// The element of the row or control with this id, wherever it stands; it must come within the wait.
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

    /// The button with this id, wherever it stands, the top bar included; it must come within the wait.
    private func requireButton(_ id: String, _ what: String) -> XCUIElement {
        let found = app.buttons.matching(identifier: id).firstMatch
        if !found.waitForExistence(timeout: wait) {
            XCTFail("no button \(what) (\(id)); \(describeScreen())")
        }
        return found
    }

    /// To the next page. The page's own label must change: a tap right after the app came up has been seen to do
    /// nothing, so where the label stays for twenty seconds the control is tapped once more, and the test fails where
    /// the label stays after that too.
    private func next() {
        let page = require("rows-gallery-page", "the page's label")
        let before = page.label
        let control = require("rows-gallery-next", "control to the next page")
        control.tap()
        if holds(NSPredicate(format: "label != %@", before), page, within: 20) { return }
        control.tap()
        XCTAssertTrue(holds(NSPredicate(format: "label != %@", before), page), "the page stayed after two taps on next; \(describeScreen())")
    }

    private func changes(_ element: XCUIElement, from before: String, _ what: String) {
        XCTAssertTrue(holds(NSPredicate(format: "label != %@", before), element), "\(what) did not change; \(describeScreen())")
    }

    private func enabled(_ element: XCUIElement, _ what: String) {
        XCTAssertTrue(holds(NSPredicate(format: "isEnabled == true"), element), "\(what) stayed disabled; \(describeScreen())")
    }

    /// Whether the predicate comes to hold for the element within the wait, or within the seconds given.
    private func holds(_ predicate: NSPredicate, _ element: XCUIElement, within seconds: TimeInterval? = nil) -> Bool {
        let expectation = XCTNSPredicateExpectation(predicate: predicate, object: element)
        return XCTWaiter().wait(for: [expectation], timeout: seconds ?? wait) == .completed
    }

    /// Everything the app shows as text, printed in full, and the gallery's page in a short form for the failure's
    /// own message.
    private func describeScreen() -> String {
        print("RowGalleryUITests: the app's static texts:")
        for text in app.staticTexts.allElementsBoundByIndex {
            print("RowGalleryUITests:   [\(text.identifier)] \(text.label)")
        }
        print("RowGalleryUITests: the app's element tree:\n\(app.debugDescription)")
        let page = app.staticTexts["rows-gallery-page"]
        return "app state: \(app.state.rawValue); page: \(page.exists ? page.label : "absent")"
    }
}
