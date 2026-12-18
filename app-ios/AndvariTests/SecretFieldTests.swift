import AndvariCore
import SwiftUI
import UIKit
import XCTest
@testable import Andvari

/// A secret typed into one of the app's rows is typed into a field that neither rewrites it nor learns it, whether the
/// field is hidden or shown with the eye, and the text saved is exactly the characters typed.
///
/// Every field here is the field the row view draws for the input's kind and state (SecretFieldSeam), shown in a
/// window of its own on the test host, and read through the UIKit view under it. A secret field, hidden or shown, has
/// autocorrection, spell checking, smart quotes, smart dashes, smart insert and delete, capitalization and inline
/// predictions off, and Writing Tools off where the system has them (iOS 18 and later): the traits the app's hardened
/// fields set (SecretFields.swift). With autocorrection, spell checking and predictions off, the keyboard learns
/// nothing of what is typed; a hidden field is also a secure text entry. The content type is the one-time code type
/// for every secret field, the same hidden and shown, as the hardened one-line field keeps its caller's content type
/// through a press of the eye: no secret field carries a password type, which would invite the system to offer to
/// keep what is typed.
///
/// Then each text of TypedProbes is typed into a field of its own one character at a time, and the bound text and the
/// field's own text must be those bytes exactly.
///
/// One test per kind of secret field the shared code builds with one line (the kind and the eye as its rows build
/// them), then the controls: the notes of an item, of many lines, and the fields that hold no secret, which keep what
/// they do today.
final class SecretFieldTests: XCTestCase {
    /// A kind of secret field: what it is, the input kind and whether the row has the eye, as the shared code builds
    /// it, and the content type it carries, hidden and shown alike.
    private struct Secret {
        let what: String
        let kind: IphoneInputKind
        let eye: Bool
        let content: UITextContentType?
    }

    /// A field that holds no secret, with what it does today (RowKeys): its keyboard, content type, capitals, and
    /// whether autocorrection is off.
    private struct Plain {
        let what: String
        let kind: IphoneInputKind
        let keyboard: UIKeyboardType
        let content: UITextContentType?
        let capitals: UITextAutocapitalizationType
        let correctionOff: Bool
    }

    override func setUp() {
        super.setUp()
        continueAfterFailure = true
    }

    // MARK: - Secrets of one line

    /// A login's password in the item editor and the new item's editor (IphoneItemEditRows, IphoneItemNewRows): NO_LEARN
    /// with the eye.
    @MainActor
    func test01_AnItemsPasswordIsTypedIntoAHardenedFieldHiddenAndShown() {
        secret(Secret(what: "an item's password", kind: RowNames.kindNoLearn, eye: true, content: .oneTimeCode))
    }

    /// A login's two-step secret (the one-time code's seed) in both editors: NO_LEARN with the eye.
    @MainActor
    func test02_AnItemsTwoStepSecretIsTypedIntoAHardenedFieldHiddenAndShown() {
        secret(Secret(what: "an item's two-step secret", kind: RowNames.kindNoLearn, eye: true, content: .oneTimeCode))
    }

    /// A card's number in both editors: NO_LEARN with the eye.
    @MainActor
    func test03_ACardNumberIsTypedIntoAHardenedFieldHiddenAndShown() {
        secret(Secret(what: "a card's number", kind: RowNames.kindNoLearn, eye: true, content: .oneTimeCode))
    }

    /// A card's security code in both editors: NO_LEARN with the eye.
    @MainActor
    func test04_ACardSecurityCodeIsTypedIntoAHardenedFieldHiddenAndShown() {
        secret(Secret(what: "a card's security code", kind: RowNames.kindNoLearn, eye: true, content: .oneTimeCode))
    }

    /// The recovery kit's text pasted or typed at a sign-in with the kit (IphoneEntryRows, the kit entry): NO_LEARN with
    /// the eye, in a fixed-width face.
    @MainActor
    func test05_TheKitTextAtSignInIsTypedIntoAHardenedFieldHiddenAndShown() {
        secret(Secret(what: "the kit's text at sign-in", kind: RowNames.kindNoLearn, eye: true, content: .oneTimeCode))
    }

    /// The kit's groups typed by hand at a sign-in with the kit (IphoneEntryRows, the kit entry): NO_LEARN with the eye.
    @MainActor
    func test06_TheKitGroupsAtSignInAreTypedIntoAHardenedFieldHiddenAndShown() {
        secret(Secret(what: "the kit's groups at sign-in", kind: RowNames.kindNoLearn, eye: true, content: .oneTimeCode))
    }

    /// A group of a new kit typed back to confirm it (IphoneKitRows, the confirm step): NO_LEARN without the eye, so it
    /// is only ever shown.
    @MainActor
    func test07_AKitGroupTypedBackToConfirmIsTypedIntoAHardenedField() {
        secret(Secret(what: "a kit group typed back", kind: RowNames.kindNoLearn, eye: false, content: .oneTimeCode))
    }

    /// The master password, wherever it is asked: sign-in, unlock, asked again, a device's approval, the current
    /// password of a change, two-step settings, recovery, deleting the account, a retry after the kit: MASTER_PASSWORD
    /// with the eye.
    @MainActor
    func test08_TheMasterPasswordIsTypedIntoAHardenedFieldHiddenAndShown() {
        secret(Secret(what: "the master password", kind: RowNames.kindMasterPassword, eye: true, content: .oneTimeCode))
    }

    /// A new master password and its repeat, at sign-up, at a change and after a recovery: NEW_MASTER_PASSWORD with
    /// the eye.
    @MainActor
    func test09_ANewMasterPasswordIsTypedIntoAHardenedFieldHiddenAndShown() {
        secret(Secret(what: "a new master password", kind: RowNames.kindNewMasterPassword, eye: true, content: .oneTimeCode))
    }

    /// The passphrase of an export and its repeat (IphoneExportRows): PASSWORD with the eye.
    @MainActor
    func test10_AnExportPassphraseIsTypedIntoAHardenedFieldHiddenAndShown() {
        secret(Secret(what: "an export's passphrase", kind: RowNames.kindPassword, eye: true, content: .oneTimeCode))
    }

    /// A code typed from another screen or app: a two-step code at sign-in, in two-step settings and when deleting the
    /// account, an email's code, a linked device's digits, the code read off another person's screen: ONE_TIME_CODE
    /// without the eye, so it is only ever shown.
    @MainActor
    func test11_AOneTimeCodeIsTypedIntoAHardenedField() {
        secret(Secret(what: "a one-time code", kind: RowNames.kindOneTimeCode, eye: false, content: .oneTimeCode))
    }

    // MARK: - Controls

    /// An item's notes, of many lines: the app's hardened editor, as today, and every byte kept.
    @MainActor
    func test20_AnItemsNotesStayInTheHardenedEditor() {
        let what = "an item's notes"
        XCTAssertTrue(RowNames.isSecret(RowNames.kindNoLearn), "\(what): NO_LEARN is not a secret kind")
        let hosted = HostedField(SecretFieldSeam.manyLineField(kind: RowNames.kindNoLearn, text: BoundText().binding))
        defer { hosted.close() }
        XCTAssertEqual(hosted.inputCount, 1, "\(what): not one field")
        guard let editor = hosted.textView else {
            XCTFail("\(what): no UITextView under the field")
            return
        }
        hardened(Traits(editor), what)
        for probe in TypedProbes.all + ["two\nlines"] {
            let bound = BoundText()
            let typing = HostedField(SecretFieldSeam.manyLineField(kind: RowNames.kindNoLearn, text: bound.binding))
            defer { typing.close() }
            guard let view = typing.textView else {
                XCTFail("\(what): no UITextView under the field")
                continue
            }
            XCTAssertTrue(typing.type(probe, into: view), "\(what): the field did not take the keyboard")
            sameBytes(bound.value, probe, "\(what): the bound text")
            sameBytes(view.text ?? "", probe, "\(what): the field's own text")
        }
    }

    @MainActor
    func test21_AnItemsNameKeepsItsField() {
        plain(Plain(what: "a name", kind: RowNames.kindName, keyboard: .default, content: .name, capitals: .words, correctionOff: false))
    }

    @MainActor
    func test22_AnEmailKeepsItsField() {
        plain(Plain(what: "an email", kind: RowNames.kindEmail, keyboard: .emailAddress, content: .emailAddress, capitals: .none, correctionOff: true))
    }

    @MainActor
    func test23_AUsernameKeepsItsField() {
        plain(Plain(what: "a username", kind: RowNames.kindUsername, keyboard: .emailAddress, content: .emailAddress, capitals: .none, correctionOff: true))
    }

    @MainActor
    func test24_AnAddressKeepsItsField() {
        plain(Plain(what: "an address", kind: RowNames.kindAddress, keyboard: UIKeyboardType.URL, content: UITextContentType.URL, capitals: .none, correctionOff: true))
    }

    @MainActor
    func test25_ACardsExpiryNumberKeepsItsField() {
        plain(Plain(what: "a card's expiry number", kind: RowNames.kindNumber, keyboard: .numberPad, content: nil, capitals: .none, correctionOff: true))
    }

    @MainActor
    func test26_ASearchKeepsItsField() {
        plain(Plain(what: "a search", kind: RowNames.kindSearch, keyboard: .default, content: nil, capitals: .none, correctionOff: true))
    }

    @MainActor
    func test27_ACardsPostalCodeKeepsItsField() {
        plain(Plain(what: "a card's postal code", kind: SecretFieldSeam.kindPlain, keyboard: .default, content: nil, capitals: .sentences, correctionOff: false))
    }

    // MARK: - The checks

    /// [field] hidden (where it has the eye) and shown: one UIKit text field, a secure entry exactly while hidden, the
    /// hardened traits and the content type in both states, then every probe typed in each state kept byte for byte.
    @MainActor
    private func secret(_ field: Secret, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(RowNames.isSecret(field.kind), "\(field.what): its kind is not a secret kind", file: file, line: line)
        // Hidden first, as the row first stands; then shown, as after one press of the eye.
        let states: [Bool] = field.eye ? [true, false] : [false]
        for hidden in states {
            let what = "\(field.what), \(hidden ? "hidden" : "shown")"
            let hosted = HostedField(SecretFieldSeam.oneLineField(kind: field.kind, eye: field.eye, revealed: !hidden, text: BoundText().binding))
            defer { hosted.close() }
            XCTAssertEqual(hosted.inputCount, 1, "\(what): not one field", file: file, line: line)
            guard let input = hosted.textField else {
                XCTFail("\(what): no UITextField under the field", file: file, line: line)
                continue
            }
            XCTAssertEqual(input.isSecureTextEntry, hidden, "\(what): a secure entry while shown, or a plain one while hidden", file: file, line: line)
            hardened(Traits(input), what, file: file, line: line)
            XCTAssertEqual(input.textContentType?.rawValue, field.content?.rawValue, "\(what): the content type", file: file, line: line)
            keepsEveryByte(field, hidden: hidden, what, file: file, line: line)
        }
    }

    @MainActor
    private func keepsEveryByte(_ field: Secret, hidden: Bool, _ what: String, file: StaticString, line: UInt) {
        for probe in TypedProbes.all {
            let bound = BoundText()
            let hosted = HostedField(SecretFieldSeam.oneLineField(kind: field.kind, eye: field.eye, revealed: !hidden, text: bound.binding))
            defer { hosted.close() }
            guard let input = hosted.textField else {
                XCTFail("\(what): no UITextField under the field", file: file, line: line)
                continue
            }
            XCTAssertTrue(hosted.type(probe, into: input), "\(what): the field did not take the keyboard", file: file, line: line)
            sameBytes(bound.value, probe, "\(what): the bound text", file: file, line: line)
            sameBytes(input.text ?? "", probe, "\(what): the field's own text", file: file, line: line)
        }
    }

    /// [field] as it stands without an eye: one UIKit text field, never a secure entry, with today's keyboard, content
    /// type, capitals and autocorrection.
    @MainActor
    private func plain(_ field: Plain, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertFalse(RowNames.isSecret(field.kind), "\(field.what): its kind is a secret kind", file: file, line: line)
        let hosted = HostedField(SecretFieldSeam.oneLineField(kind: field.kind, eye: false, revealed: false, text: BoundText().binding))
        defer { hosted.close() }
        XCTAssertEqual(hosted.inputCount, 1, "\(field.what): not one field", file: file, line: line)
        guard let input = hosted.textField else {
            XCTFail("\(field.what): no UITextField under the field", file: file, line: line)
            return
        }
        XCTAssertFalse(input.isSecureTextEntry, "\(field.what): a secure entry", file: file, line: line)
        XCTAssertEqual(input.keyboardType, field.keyboard, "\(field.what): the keyboard", file: file, line: line)
        XCTAssertEqual(input.textContentType?.rawValue, field.content?.rawValue, "\(field.what): the content type", file: file, line: line)
        XCTAssertEqual(input.autocapitalizationType, field.capitals, "\(field.what): the capitals", file: file, line: line)
        if field.correctionOff {
            XCTAssertEqual(input.autocorrectionType, .no, "\(field.what): autocorrection is on", file: file, line: line)
        } else {
            XCTAssertNotEqual(input.autocorrectionType, .no, "\(field.what): autocorrection is off", file: file, line: line)
        }
    }

    /// What a hardened field turns off.
    private func hardened(_ traits: Traits, _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertEqual(traits.autocorrection, .no, "\(what): autocorrection", file: file, line: line)
        XCTAssertEqual(traits.spellChecking, .no, "\(what): spell checking", file: file, line: line)
        XCTAssertEqual(traits.smartQuotes, .no, "\(what): smart quotes", file: file, line: line)
        XCTAssertEqual(traits.smartDashes, .no, "\(what): smart dashes", file: file, line: line)
        XCTAssertEqual(traits.smartInsertDelete, .no, "\(what): smart insert and delete", file: file, line: line)
        XCTAssertEqual(traits.capitals, UITextAutocapitalizationType.none, "\(what): capitals", file: file, line: line)
        XCTAssertEqual(traits.predictions, .no, "\(what): inline predictions", file: file, line: line)
        if let writingToolsOff = traits.writingToolsOff {
            XCTAssertTrue(writingToolsOff, "\(what): Writing Tools", file: file, line: line)
        }
    }

    private func sameBytes(_ saved: String, _ typed: String, _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertEqual(
            Array(saved.utf8), Array(typed.utf8),
            "\(what) is not what was typed: [\(TypedProbes.hex(saved))], typed [\(TypedProbes.hex(typed))]",
            file: file, line: line
        )
    }

    /// The keyboard traits of a UIKit field or text view, read where the test can compare them.
    private struct Traits {
        let autocorrection: UITextAutocorrectionType
        let spellChecking: UITextSpellCheckingType
        let smartQuotes: UITextSmartQuotesType
        let smartDashes: UITextSmartDashesType
        let smartInsertDelete: UITextSmartInsertDeleteType
        let capitals: UITextAutocapitalizationType
        let predictions: UITextInlinePredictionType
        /// Whether Writing Tools are off; nil before iOS 18, which has none.
        let writingToolsOff: Bool?

        @MainActor
        init(_ field: UITextField) {
            autocorrection = field.autocorrectionType
            spellChecking = field.spellCheckingType
            smartQuotes = field.smartQuotesType
            smartDashes = field.smartDashesType
            smartInsertDelete = field.smartInsertDeleteType
            capitals = field.autocapitalizationType
            predictions = field.inlinePredictionType
            if #available(iOS 18.0, *) {
                writingToolsOff = field.writingToolsBehavior == UIWritingToolsBehavior.none
            } else {
                writingToolsOff = nil
            }
        }

        @MainActor
        init(_ view: UITextView) {
            autocorrection = view.autocorrectionType
            spellChecking = view.spellCheckingType
            smartQuotes = view.smartQuotesType
            smartDashes = view.smartDashesType
            smartInsertDelete = view.smartInsertDeleteType
            capitals = view.autocapitalizationType
            predictions = view.inlinePredictionType
            if #available(iOS 18.0, *) {
                writingToolsOff = view.writingToolsBehavior == UIWritingToolsBehavior.none
            } else {
                writingToolsOff = nil
            }
        }
    }
}
