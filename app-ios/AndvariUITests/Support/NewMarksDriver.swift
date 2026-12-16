import XCTest

// The driver of the marks in a page of rows: the app's mark at the top of the signed-out pages and the lock screen, and
// the empty-hoard diamond over an empty list's line. The shared driver of the new screens is
// NewScreensDriver.swift; this file only adds to it.

extension UITestCase {
    /// The app's mark [mark]: one element, heard once as the wordmark's word, centred in the window; drawn full (a 52
    /// point sigil) where [full], else compact (a 36 point sigil). The two are told apart by the height of the sigil over
    /// the wordmark, which does not grow with the text size: about 98 points full and about 67 compact, so 82 lies
    /// between.
    func expectNewBrandMark(_ mark: XCUIElement, full: Bool, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertEqual(mark.label, "andvari", "the app's mark is not heard once as the wordmark's word", file: file, line: line)
        let window = app.windows.firstMatch.frame
        let frame = mark.frame
        XCTAssertEqual(frame.midX, window.midX, accuracy: 2, "the app's mark is not centred: \(frame) in \(window)", file: file, line: line)
        if full {
            XCTAssertGreaterThan(frame.height, 82, "the app's mark is not drawn full: \(frame)", file: file, line: line)
        } else {
            XCTAssertLessThan(frame.height, 82, "the app's mark is not drawn compact: \(frame)", file: file, line: line)
        }
    }

    /// Each of [rows] stands wholly above the next on the page, in the order given (named by [names] in a failure).
    func expectNewOrder(_ rows: [XCUIElement], _ names: [String], file: StaticString = #filePath, line: UInt = #line) {
        for (at, row) in rows.enumerated() {
            require(row, names[at], file: file, line: line)
        }
        for at in rows.indices.dropLast() where rows[at].exists && rows[at + 1].exists {
            let upper = rows[at].frame
            let lower = rows[at + 1].frame
            XCTAssertLessThanOrEqual(upper.maxY, lower.minY + 0.5, "\(names[at]) does not stand above \(names[at + 1]): \(upper) over \(lower)", file: file, line: line)
        }
    }

    /// An empty list's line [line], drawn in one block with its diamond: the block (the mark's row id, the line's id and
    /// ".mark") holds the line and no other words, the line stands under the diamond's 44 points and the gap of 8 inside
    /// the block (measured from the drawn diamond, where the block's frame starts), and the line is centred in the window. The diamond itself is a shape a screen reader never stops on.
    func expectNewEmptyLine(_ line: XCUIElement, file: StaticString = #filePath, line callLine: UInt = #line) {
        let block = element(line.identifier + ".mark")
        require(block, "the empty list's block of its diamond and line", file: file, line: callLine)
        let window = app.windows.firstMatch.frame
        let frame = line.frame
        XCTAssertEqual(frame.midX, window.midX, accuracy: 2, "the empty list's line is not centred: \(frame) in \(window)", file: file, line: callLine)
        guard block.exists else { return }
        XCTAssertTrue(block.frame.insetBy(dx: -0.5, dy: -0.5).contains(frame), "the empty list's line is not in the block of its diamond: line \(frame), block \(block.frame)", file: file, line: callLine)
        // The block's frame starts at the drawn diamond, not at the top of its 44 points: the diamond's top point stands at
        // 4.5 of its 24-point grid, less half its 1.8 stroke, so (4.5 - 0.9) / 24 x 44 = 6.6 points into the box.
        let drawnTop: CGFloat = (4.5 - 0.9) / 24 * 44
        XCTAssertGreaterThanOrEqual(frame.minY - block.frame.minY, 44 + 8 - drawnTop - 1, "the empty list's line has no room for its diamond above it: line \(frame), block \(block.frame)", file: file, line: callLine)
        XCTAssertEqual(block.staticTexts.count, 1, "the empty list's block holds words other than its line", file: file, line: callLine)
    }
}
