import XCTest
@testable import Andvari

/// The helpers of the one-time code's row (the drawing itself is proved by the app's flow test and the picture tests):
/// the groups are drawn one space apart and heard one character at a time, with nothing that marks a group's end; the
/// ring runs from full at the start of the code's period to empty at its end, never past either; and the seconds keep
/// the room of their widest count.
final class OneTimeCodeRowTests: XCTestCase {
    func testTheGroupsAreDrawnOneSpaceApartAndHeardOneCharacterAtATime() {
        XCTAssertEqual(RowOneTimeCode.drawn(["733", "587"]), "733 587")
        XCTAssertEqual(RowOneTimeCode.spoken(["733", "587"]), "7 3 3 5 8 7")
        XCTAssertEqual(RowOneTimeCode.drawn(["123", "456", "78"]), "123 456 78")
        XCTAssertEqual(RowOneTimeCode.spoken(["123", "456", "78"]), "1 2 3 4 5 6 7 8")
        XCTAssertEqual(RowOneTimeCode.drawn([]), "")
        XCTAssertEqual(RowOneTimeCode.spoken([]), "")
    }

    func testTheSecondsKeepTheRoomOfTheirWidestCount() {
        XCTAssertEqual(RowOneTimeCode.widest("28s", period: 30), "88s")
        XCTAssertEqual(RowOneTimeCode.widest("9s", period: 30), "88s")
        XCTAssertEqual(RowOneTimeCode.widest("9s", period: 120), "888s")
        XCTAssertEqual(RowOneTimeCode.widest("9s", period: 0), "8s")
        XCTAssertEqual(RowOneTimeCode.widest("s", period: 30), "s")
        XCTAssertEqual(RowOneTimeCode.widest("", period: 30), "")
    }

    func testTheRingRunsFromFullToEmptyOverThePeriod() {
        XCTAssertEqual(RowOneTimeCode.remaining(secondsLeft: 30, period: 30), 1)
        XCTAssertEqual(RowOneTimeCode.remaining(secondsLeft: 15, period: 30), 0.5)
        XCTAssertEqual(RowOneTimeCode.remaining(secondsLeft: 0, period: 30), 0)
        XCTAssertEqual(RowOneTimeCode.remaining(secondsLeft: 1, period: 60), 1.0 / 60.0, accuracy: 1e-9)
    }

    func testTheRingNeverRunsPastFullOrEmptyAndIsEmptyWithNoPeriod() {
        XCTAssertEqual(RowOneTimeCode.remaining(secondsLeft: 31, period: 30), 1)
        XCTAssertEqual(RowOneTimeCode.remaining(secondsLeft: -1, period: 30), 0)
        XCTAssertEqual(RowOneTimeCode.remaining(secondsLeft: 28, period: 0), 0)
        XCTAssertEqual(RowOneTimeCode.remaining(secondsLeft: 28, period: -30), 0)
    }
}
