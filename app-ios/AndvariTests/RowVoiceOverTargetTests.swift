import XCTest
@testable import Andvari

/// Where VoiceOver goes when the page on show changes in place (`RowVoiceOverTarget`): a new page keeps the screen
/// reader's own way; a return to a page that a press left goes back to that press, several pages up too; a lock, a new
/// sheet or a press no longer drawn keeps the screen reader's own way.
final class RowVoiceOverTargetTests: XCTestCase {
    /// A page of the open vault, drawn in Settings' sheet unless another sheet, or none, is named.
    private func page(_ name: String, sheet: String? = "settings") -> RowVoiceOverTarget.Page {
        RowVoiceOverTarget.Page(key: "UNLOCKED:Vault+1", mark: "UNLOCKED:Vault+1/page:" + name, sheet: sheet)
    }

    private var settings: RowVoiceOverTarget.Page { page("settings") }
    private var health: RowVoiceOverTarget.Page { page("health") }
    private var item: RowVoiceOverTarget.Page { page("item") }
    private var editor: RowVoiceOverTarget.Page { page("item.editor") }

    func testANewPageAnswersNoPress() {
        var target = RowVoiceOverTarget()
        target.press("vault.settings.pages.health", on: settings.mark)
        XCTAssertEqual(target.change(from: settings, to: health, drawn: ["vault.settings.pages.health"]), .noPress)
    }

    func testAReturnAnswersThePressThatLeftThePage() {
        var target = RowVoiceOverTarget()
        target.press("item.edit", on: item.mark)
        XCTAssertEqual(target.change(from: item, to: editor, drawn: ["item.cancel", "item.save"]), .noPress)
        target.press("item.cancel", on: editor.mark)
        XCTAssertEqual(target.change(from: editor, to: item, drawn: ["item.edit"]), .press("item.edit"))
        // Answered once: the press is forgotten, and the editor's own press was never kept.
        XCTAssertEqual(target.openers, [])
    }

    func testAReturnTwoLevelsUpAnswersThePressThatLeftThatPage() {
        var target = RowVoiceOverTarget()
        target.press("vault.settings.pages.health", on: settings.mark)
        _ = target.change(from: settings, to: health, drawn: [])
        target.press("health.item.1", on: health.mark)
        _ = target.change(from: health, to: item, drawn: [])
        target.press("item.edit", on: item.mark)
        _ = target.change(from: item, to: editor, drawn: [])
        XCTAssertEqual(target.change(from: editor, to: health, drawn: ["health.item.1", "item.edit"]), .press("health.item.1"))
        // The pages left after it are forgotten too: the item's page comes next as a new page.
        XCTAssertEqual(target.openers.map(\.page), [settings.mark])
        XCTAssertEqual(target.change(from: health, to: item, drawn: ["item.edit"]), .noPress)
        XCTAssertEqual(target.change(from: item, to: settings, drawn: ["vault.settings.pages.health"]), .press("vault.settings.pages.health"))
    }

    func testALockClearsTheMemory() {
        var target = RowVoiceOverTarget()
        let list = page("list", sheet: nil)
        let opened = page("item", sheet: nil)
        let lock = RowVoiceOverTarget.Page(key: "LOCKED:Lock", mark: "LOCKED:Lock", sheet: nil)
        target.press("vault.item.1", on: list.mark)
        _ = target.change(from: list, to: opened, drawn: [])
        target.press("vault.lock", on: opened.mark)
        XCTAssertEqual(target.change(from: opened, to: lock, drawn: []), .noPress)
        XCTAssertEqual(target.openers, [])
        XCTAssertNil(target.pressed)
        XCTAssertEqual(target.change(from: lock, to: list, drawn: ["vault.item.1"]), .noPress)
    }

    func testAMissingPressAnswersNoPress() {
        var target = RowVoiceOverTarget()
        target.press("item.edit", on: item.mark)
        _ = target.change(from: item, to: editor, drawn: [])
        XCTAssertEqual(target.change(from: editor, to: item, drawn: ["item.copy"]), .noPress)
        // The return is spent all the same.
        XCTAssertEqual(target.openers, [])
    }

    func testANewSheetClearsTheMemory() {
        var target = RowVoiceOverTarget()
        target.press("item.edit", on: item.mark)
        _ = target.change(from: item, to: editor, drawn: [])
        XCTAssertEqual(target.change(from: editor, to: page("item", sheet: "item.edit"), drawn: ["item.edit"]), .noPress)
        XCTAssertEqual(target.openers, [])
    }

    func testAPressVoiceOverMovedOffOnItsPageDoesNotLeaveIt() {
        var target = RowVoiceOverTarget()
        target.press("vault.settings.sync", on: settings.mark)
        target.heard(nil, on: settings.mark)
        _ = target.change(from: settings, to: health, drawn: [])
        XCTAssertEqual(target.change(from: health, to: settings, drawn: ["vault.settings.sync"]), .noPress)
    }

    func testAFocusLostWithThePageItLeftKeepsThePress() {
        var target = RowVoiceOverTarget()
        target.press("item.edit", on: item.mark)
        target.heard(nil, on: editor.mark)
        _ = target.change(from: item, to: editor, drawn: [])
        XCTAssertEqual(target.change(from: editor, to: item, drawn: ["item.edit"]), .press("item.edit"))
    }
}
