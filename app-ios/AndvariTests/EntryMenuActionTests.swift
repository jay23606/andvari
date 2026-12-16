import AndvariCore
import XCTest
@testable import Andvari

/// The actions a screen reader offers on an entry with a menu (the dialog, the context menu and the entry's activation
/// are proved by the UI tests and the picture tests): every press of the menu but a losing one, which is reached only
/// through the dialog the entry's own activation opens.
final class EntryMenuActionTests: XCTestCase {
    func testALosingPressIsNeverOfferedAsAnAction() {
        XCTAssertFalse(RowEntryView.offeredAsAction(IphonePressStyle.danger))
    }

    func testEveryOtherPressIsOfferedAsAnAction() {
        for style in [IphonePressStyle.main, IphonePressStyle.second, IphonePressStyle.quiet, IphonePressStyle.choice] {
            XCTAssertTrue(RowEntryView.offeredAsAction(style), "\(style)")
        }
    }
}
