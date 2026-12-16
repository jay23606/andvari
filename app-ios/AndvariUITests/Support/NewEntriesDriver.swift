import XCTest

// The driver of entries that say more: an entry's kind, mark and waiting symbol, an item page's head, and the Trash's
// entries. The shared driver of the new screens is NewScreensDriver.swift; this file only adds to it.

extension UITestCase {
    /// The entry [entry] is heard with [kind] as its value: the words of its tile's kind, which the tile itself does not
    /// say to a screen reader.
    func expectNewEntryKind(_ entry: XCUIElement, _ kind: String, file: StaticString = #filePath, line: UInt = #line) {
        require(entry, "the entry of kind \(kind)", file: file, line: line)
        XCTAssertEqual(entry.value as? String, kind, "the entry \(entry.label) is not heard as a \(kind)", file: file, line: line)
    }

    /// An item page's head, told by its line [head], on a page just opened (its top under the bar, the head its first
    /// row): the head starts 8 points under the bar. At the default text sizes the line stands to the right of the 56
    /// point tile (after the page's margin, the tile and the gap of 12), centred on the tile's height. At the largest
    /// text size the tile has grown to its cap of 84 points and the line stands 12 under it, at the page's start. The
    /// tile itself is not heard, so it is measured by the room it leaves the line. The page is given 5 s to settle after
    /// its push before the measures are read.
    func expectNewItemHead(_ head: XCUIElement, largest: Bool, file: StaticString = #filePath, line: UInt = #line) {
        require(head, "the item page's head", file: file, line: line)
        guard head.exists else { return }
        let window = app.windows.firstMatch.frame
        let bar = { self.app.navigationBars.firstMatch.frame }
        let afterTile = window.minX + 16 + 56 + 12
        let tileTop = { bar().maxY + 8 }
        let placed = {
            largest ? abs(head.frame.minY - (tileTop() + 84 + 12)) <= 2 : abs(head.frame.midY - (tileTop() + 28)) <= 2
        }
        _ = waitUntil(5, placed)
        let frame = head.frame
        if largest {
            XCTAssertLessThan(frame.minX, afterTile - 20, "the head's line does not go under the tile at the largest text size: \(frame)", file: file, line: line)
            XCTAssertEqual(frame.minY, tileTop() + 84 + 12, accuracy: 2, "the head's line does not stand 12 under a tile capped at 84 points, 8 under the bar, at the largest text size: line \(frame), bar \(bar())", file: file, line: line)
        } else {
            XCTAssertGreaterThanOrEqual(frame.minX, afterTile - 2, "the head's line does not stand to the right of the tile: \(frame)", file: file, line: line)
            XCTAssertEqual(frame.midY, tileTop() + 28, accuracy: 2, "the head's line is not centred on the tile's height 8 points under the bar: line \(frame), bar \(bar())", file: file, line: line)
        }
        XCTAssertLessThanOrEqual(frame.maxX, window.maxX + 0.5, "the head's line stands outside the window: \(frame) in \(window)", file: file, line: line)
    }

    /// The Trash's entry of the item [itemId]: the one entry of the item's list, whose label is the item's name, then its
    /// second line.
    func newTrashEntry(of itemId: String) -> XCUIElement {
        element("vault.trash." + itemId + ".name." + itemId)
    }
}
