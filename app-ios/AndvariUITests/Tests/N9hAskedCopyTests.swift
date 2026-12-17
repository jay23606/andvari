import XCTest

/// The copy of a stored secret on the new screens, by its one road: the press asks, the item's page hands the copy over
/// once the ask is answered, the app writes it to the general pasteboard, and only then does the page say it copied. A
/// cancelled ask writes nothing and says nothing. Each test starts a new process, so no earlier yes stands and the
/// first copy asks. The pasteboard is looked at by its change count only; its text is never read.
final class N9hAskedCopyTests: UITestCase {
    private static let passwordCopyPrefix = "vault.item.password.copy."
    private static let passwordCopied = "vault.item.password.copy.said"
    private static let codeCopyPrefix = "vault.item.code.copy."
    private static let codeCopied = "vault.item.code.copy.said"
    private static let codeShowPrefix = "vault.item.code.show."

    /// The seeded login's page, opened from the open vault; its id, or nil with the test failed.
    private func openSiteItem() -> String? {
        launchNewScreens()
        var opened: String?
        step("item") {
            reachNewVault()
            opened = openNewEntry(named: Fixture.siteItem)
        }
        return opened
    }

    /// A press of the page brought where it can be pressed; false, with the test failed, where it does not stand.
    private func reach(_ press: XCUIElement, _ what: String) -> Bool {
        if !waitUntil(10, { press.exists }) {
            reachNewRow(press)
        }
        if !waitUntil(20, { press.exists }) {
            dumpTree(app, as: "no-copy-press")
            XCTFail("\(what) does not stand on the item's page; on show: \(newScreenOnShow())")
            return false
        }
        return true
    }

    /// The password's Copy asks; the ask is cancelled; then, three seconds on (a copy waits for its writer one second at
    /// most), the pasteboard has not been written, the line that it copied does not stand, and the press still reads as
    /// it did.
    func test01_ACancelledAskWritesNothing() {
        guard let itemId = openSiteItem() else { return }
        let copy = element(Self.passwordCopyPrefix + itemId)
        let said = element(Self.passwordCopied)
        guard reach(copy, "the password's copy press") else { return }
        let words = copy.label
        let before = pasteboardWrites
        step("asked") {
            pressNew(copy, "the password's copy press")
            XCTAssertTrue(waitUntil(20) { self.newAskCancel.exists }, "the copy of a stored password did not ask; on show: \(newScreenOnShow())")
        }
        step("cancelled") {
            pressNew(newAskCancel, "the ask's cancel press")
            XCTAssertTrue(waitUntil(15) { !self.newAskField.exists }, "the ask still stands after its cancel; on show: \(newScreenOnShow())")
            let wrote = waitUntil(3) { said.exists || self.pasteboardWrites != before }
            XCTAssertFalse(wrote, "a cancelled ask wrote the pasteboard or said it copied")
            XCTAssertEqual(pasteboardWrites, before, "the pasteboard was written after a cancelled ask")
            XCTAssertFalse(said.exists, "the line that it copied stands after a cancelled ask")
            XCTAssertEqual(copy.label, words, "the copy press reads as copied after a cancelled ask")
        }
    }

    /// The password's Copy asks; the ask is answered; the line that it copied comes, and when it stands the pasteboard
    /// has been written and the press reads otherwise.
    func test02_AStoredPasswordsCopyWritesThePasteboardBeforeItSaysCopied() {
        guard let itemId = openSiteItem() else { return }
        let copy = element(Self.passwordCopyPrefix + itemId)
        let said = element(Self.passwordCopied)
        guard reach(copy, "the password's copy press") else { return }
        let words = copy.label
        let before = pasteboardWrites
        step("copied") {
            pressNew(copy, "the password's copy press")
            XCTAssertFalse(said.exists, "the line that it copied stands before the ask was answered")
            guard answerNewAsk(with: Fixture.password, at: "the password's copy", required: true, until: { said.exists }) else { return }
            var writesWhenSaid = before
            let shown = waitUntil(15) {
                guard said.exists else { return false }
                writesWhenSaid = self.pasteboardWrites
                return true
            }
            XCTAssertTrue(shown, "the line that it copied did not come within 15 s of the answered ask; on show: \(newScreenOnShow())")
            if shown {
                XCTAssertNotEqual(writesWhenSaid, before, "the page said it copied while the pasteboard was not written")
                XCTAssertNotEqual(copy.label, words, "the copy press did not change its words at the copy")
            }
        }
    }

    /// The hidden one-time code's Copy goes the same road: it asks, the answered ask writes the pasteboard, the line that
    /// it copied comes, and the code stays hidden (its Show press still stands).
    func test03_TheCodesCopyGoesTheSameRoad() {
        guard let itemId = openSiteItem() else { return }
        let copy = element(Self.codeCopyPrefix + itemId)
        let said = element(Self.codeCopied)
        let show = element(Self.codeShowPrefix + itemId)
        guard reach(copy, "the hidden code's copy press") else { return }
        XCTAssertTrue(show.exists, "the one-time code is not hidden behind its Show press when the page opens")
        let before = pasteboardWrites
        step("code-copied") {
            pressNew(copy, "the hidden code's copy press")
            guard answerNewAsk(with: Fixture.password, at: "the code's copy", required: true, until: { said.exists }) else { return }
            var writesWhenSaid = before
            let shown = waitUntil(15) {
                guard said.exists else { return false }
                writesWhenSaid = self.pasteboardWrites
                return true
            }
            XCTAssertTrue(shown, "the line that the code was copied did not come within 15 s of the answered ask; on show: \(newScreenOnShow())")
            if shown {
                XCTAssertNotEqual(writesWhenSaid, before, "the page said the code was copied while the pasteboard was not written")
            }
            XCTAssertTrue(show.exists, "the copy showed the code: its Show press is gone")
        }
    }
}
