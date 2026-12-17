import UIKit
import XCTest

/// The ask before a stored secret is shown or copied, as the new screens draw it: a sheet over the item's page with the
/// master password's field, its confirm press and its cancel press, answered here as the pictures of Settings' switch
/// answer it (the password typed into the field, then the confirm pressed). And the item's one-time code, which stands
/// hidden behind its Show press until the ask is answered. The general pasteboard is only ever looked at by its change
/// count: its text is never read.
extension UITestCase {
    var newAskField: XCUIElement { element("ask.password") }
    var newAskConfirm: XCUIElement { element("ask.confirm") }
    var newAskCancel: XCUIElement { element("ask.cancel") }

    /// The change count of the general pasteboard: it goes up at every write, whoever wrote.
    var pasteboardWrites: Int { UIPasteboard.general.changeCount }

    /// After a press that may ask, at [what]: where the ask comes before [done] does, [password] typed into its field,
    /// its confirm pressed, and the sheet waited out. Where [required], the ask must come; otherwise [done] coming first
    /// answers nothing (the ask's grace after an earlier yes). True when the ask was answered or rightly did not come;
    /// false, with the test failed, when neither came within [timeout] seconds or the sheet stayed.
    @discardableResult
    func answerNewAsk(with password: String, at what: String, required: Bool, timeout: TimeInterval = 20, until done: () -> Bool, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        // Here the ask is waited for and answered: the watch for an ask nobody answers holds off until this ends.
        holdAskWatch()
        defer { releaseAskWatch() }
        let field = newAskField
        let came = waitUntil(timeout) { field.exists || (!required && done()) }
        if !came {
            dumpTree(app, as: "no-ask")
            XCTFail("\(what): no ask came within \(Int(timeout)) s; on show: \(newScreenOnShow())", file: file, line: line)
            return false
        }
        if !field.exists {
            return true
        }
        enter(password, into: field, what: "\(what): the ask's password field", file: file, line: line)
        pressNew(newAskConfirm, "\(what): the ask's confirm press", file: file, line: line)
        if !waitUntil(30, { !field.exists }) {
            dumpTree(app, as: "ask-stayed")
            XCTFail("\(what): the ask still stood 30 s after its confirm; on show: \(newScreenOnShow())", file: file, line: line)
            return false
        }
        return true
    }

    /// On an item's page: its hidden one-time code shown by its Show press, the ask answered with [password] where it
    /// asks. True once the shown code's Hide press stands; false, with the test failed, otherwise.
    @discardableResult
    func showNewItemCode(answering password: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let show = newElement(beginningWith: "vault.item.code.show.")
        let hide = newElement(beginningWith: "vault.item.code.hide.")
        if !waitUntil(10, { show.exists }) {
            reachNewRow(show)
        }
        if !waitUntil(20, { show.exists }) {
            dumpTree(app, as: "no-code-show")
            XCTFail("the item's page drew no Show press of its hidden one-time code within 30 s; on show: \(newScreenOnShow())", file: file, line: line)
            return false
        }
        pressNew(show, "the Show press of the hidden one-time code", file: file, line: line)
        guard answerNewAsk(with: password, at: "the code's Show press", required: false, until: { hide.exists }, file: file, line: line) else {
            return false
        }
        if !waitUntil(15, { hide.exists }) {
            dumpTree(app, as: "code-not-shown")
            XCTFail("the one-time code was not shown within 15 s of its Show press and the ask; on show: \(newScreenOnShow())", file: file, line: line)
            return false
        }
        return true
    }
}
