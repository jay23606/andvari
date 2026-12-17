import AndvariCore
import SwiftUI
import UIKit

/// The keyboard, the autofill hint and what the keyboard may learn, by the input's kind.
struct RowKeys {
    var keyboard: UIKeyboardType = .default
    var content: UITextContentType?
    var capitals: TextInputAutocapitalization = .sentences
    var noCorrection = false

    init(_ kind: IphoneInputKind) {
        if kind == RowNames.kindName {
            content = .name
            capitals = .words
        } else if kind == RowNames.kindEmail {
            keyboard = .emailAddress
            content = .emailAddress
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindUsername {
            keyboard = .emailAddress
            content = .username
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindAddress {
            keyboard = .URL
            content = .URL
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindNumber {
            keyboard = .numberPad
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindOneTimeCode {
            keyboard = .asciiCapable
            content = .oneTimeCode
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindPassword {
            keyboard = .asciiCapable
            content = .password
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindNewPassword {
            keyboard = .asciiCapable
            content = .newPassword
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindNoLearn {
            // Shown as typed, yet a secret: no correction, no suggestions, no autofill hint.
            keyboard = .asciiCapable
            capitals = .never
            noCorrection = true
        } else if kind == RowNames.kindSearch {
            // A name to find is kept as typed: site and product names are often not in the dictionary.
            capitals = .never
            noCorrection = true
        }
    }

    /// A password kind is typed into a hidden field.
    static func isHidden(_ kind: IphoneInputKind) -> Bool {
        kind == RowNames.kindPassword || kind == RowNames.kindNewPassword
    }
}

/// One line of typed text under its label. The text lives in the desk only, under the input's id; an echoed input
/// hands each change to the shared code (never a secret kind's). A hidden field shows an eye where the row says so.
/// The return key moves to the input it names or presses the press it names. An input of many lines is never hidden
/// and has no eye. A recovery kit's typed text (`kitText`) is drawn hidden while the screen is captured
/// (`ScreenCapture`), whatever its eye said, with no eye and so nothing to copy; its text is kept, and its eye is closed
/// when the capture begins, so that once it ends the text shows again only after a press of the eye.
struct RowInputView: View {
    let row: IphoneRow.Input
    let ctx: RowContext
    @ObservedObject var desk: RowDesk
    @ObservedObject var capture = ScreenCapture.shared

    var body: some View {
        let id = RowNames.id(row)
        let masked = row.kitText && capture.isCaptured
        VStack(alignment: .leading, spacing: 6) {
            RowWords(text: row.label, font: .subheadline, color: Palette.inkDim)
            HStack(spacing: 8) {
                field(id: id, masked: masked)
                    .padding(.vertical, 11)
                if row.eye && !row.lines && !masked {
                    Button {
                        desk.toggleRevealed(id)
                    } label: {
                        Image(systemName: desk.isRevealed(id) ? "eye.slash" : "eye")
                            .foregroundStyle(Palette.inkDim)
                            .frame(minWidth: RowLook.fieldSymbol, minHeight: RowLook.fieldSymbol)
                            .frame(minWidth: RowLook.fieldTap, minHeight: RowLook.fieldTap)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .modifier(SpokenLabel(words: (desk.isRevealed(id) ? row.eyeHide : row.eyeShow).map { RowNames.words($0) }))
                    .accessibilityIdentifier(id + ".eye")
                }
            }
            .padding(.horizontal, 12)
            .background(Palette.input, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .overlay(
                // The border goes round the field and its eye, gold while the page's focus is on this input.
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .strokeBorder(ctx.focus.wrappedValue == id ? Palette.goldText : Palette.inputEdge, lineWidth: 1)
            )
            if row.strength {
                // The shared code judges the typed text on every change; the text itself stays in the desk.
                let lines = IphoneStrengthLines.shared.lines(typed: desk.text(id, shape: ctx.shape))
                if !lines.isEmpty {
                    VStack(alignment: .leading, spacing: 2) {
                        ForEach(lines.indices, id: \.self) { i in
                            RowWords(text: lines[i].text, font: .footnote, color: strengthInk(lines[i].tone))
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier(id + ".strength")
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .onChange(of: capture.isCaptured) { _, captured in
            if captured && row.kitText && desk.isRevealed(id) {
                desk.toggleRevealed(id)
            }
        }
    }

    /// The ink of a strength line in its tone: the error tone as a line of the error look, a caution in gold.
    private func strengthInk(_ tone: IphoneTone) -> Color {
        if tone == RowNames.toneError {
            return Palette.danger
        }
        if tone == RowNames.toneCaution {
            return Palette.goldText
        }
        return Palette.inkDim
    }

    /// The field of the input: for an input of many lines, the app's field for a secret of several lines, which lets
    /// the keyboard learn nothing and whose return key makes a new line; for one line, [RowLineField], which draws
    /// nothing inside while it is empty and carries the row's label for VoiceOver only. [masked]: drawn hidden whatever
    /// the eye says (a kit's text while the screen is captured). A stored secret kept as it is (`kept`) draws the fixed
    /// stand-in (`keptFace`) while the field is empty, as drawing only, and VoiceOver reads the kept hint as the
    /// field's value instead; a typed character replaces the stand-in and emptying the field brings it back.
    @ViewBuilder
    private func field(id: String, masked: Bool) -> some View {
        let text = binding(id: id)
        let keptSpoken = row.kept.map { RowNames.words($0) }
        if row.lines {
            SecretTextEditor(text: text, monospaced: row.mono, identifier: id, label: RowNames.words(row.label), emptyValue: keptSpoken)
                .frame(minHeight: 96)
                .overlay(alignment: .topLeading) {
                    // Where the view's first line starts (its text inset), hidden from VoiceOver and from touches.
                    if let face = row.keptFace, text.wrappedValue.isEmpty {
                        Text(verbatim: face)
                            .font(row.mono ? .body.monospaced() : .body)
                            .foregroundStyle(Palette.inkDim)
                            .padding(.top, 6)
                            .allowsHitTesting(false)
                            .accessibilityHidden(true)
                    }
                }
        } else {
            RowLineField(
                kind: row.kind,
                eye: row.eye || masked,
                revealed: desk.isRevealed(id) && !masked,
                text: text,
                identifier: id,
                label: RowNames.words(row.label),
                monospaced: row.mono,
                focus: ctx.focus,
                returns: returns,
                onSubmit: { returned() },
                keptFace: row.keptFace,
                keptSpoken: keptSpoken
            )
        }
    }

    /// What the return key does: moves to the input the row names (next), presses the press it names (go), or ends.
    private var returns: RowReturn {
        guard let target = row.returnKey else { return .done }
        return ctx.shape.presses[target] != nil ? .go : .next
    }

    private func returned() {
        guard let target = row.returnKey else { return }
        if ctx.shape.resets[target] != nil {
            ctx.focus.wrappedValue = target
        } else if let press = ctx.shape.presses[target] {
            desk.press(press, shape: ctx.shape)
        }
    }

    private func binding(id: String) -> Binding<String> {
        let shape = ctx.shape
        let row = self.row
        let echo = row.echo && !RowNames.isSecret(row.kind)
        let hub = self.desk
        let screens = ctx.screens
        return Binding(
            get: { hub.text(id, shape: shape) },
            set: { new in
                // Typing happens in the keyboard, outside the window the touch watcher sees: count it as use here.
                screens.model.touched()
                let changed = new != hub.text(id, shape: shape)
                hub.setText(new, id: id, shape: shape)
                if echo {
                    RowNames.typed(row, text: new)
                }
                // Every input hands the change itself, never its text: an editor's input marks work not saved yet.
                if changed {
                    RowNames.changed(row)
                }
            }
        )
    }
}

/// What the return key of a one-line input says and does.
enum RowReturn {
    case done
    case next
    case go

    var label: SubmitLabel {
        switch self {
        case .done: return .done
        case .next: return .next
        case .go: return .go
        }
    }

    var key: UIReturnKeyType {
        switch self {
        case .done: return .done
        case .next: return .next
        case .go: return .go
        }
    }
}

/// The field of an input of ONE line, the only one the rows draw for it. A secret kind, and any input while it is
/// hidden, is typed into the app's hardened field for a secret of one line ([SecretTextField]): secure entry exactly
/// while hidden, and with the eye pressed the keyboard still neither rewrites what is typed (a smart quote or dash in a
/// password is a different password, and a master password typed so would not open the vault on another device) nor
/// learns it. Its content type stays its kind's through a press of the eye. Only a kind that holds no secret is a
/// SwiftUI text field, with its kind's keyboard. The accessibility identifier, the label, the focus and the return key
/// are on the field itself, where the UI tests find it by the row's id. [focus] is the screen's; with none (a test
/// that draws the field alone) the field takes no part in a page's focus.
struct RowLineField: View {
    let kind: IphoneInputKind
    let eye: Bool
    let revealed: Bool
    @Binding var text: String
    let identifier: String
    let label: String
    var monospaced = false
    var focus: FocusState<String?>.Binding? = nil
    var returns: RowReturn = .done
    var onSubmit: () -> Void = {}
    /// A stored secret kept as it is: the fixed stand-in drawn as the field's placeholder while it is empty, never its
    /// text; and the kept hint VoiceOver reads as its value meanwhile, never the stand-in. Nil for any other input.
    var keptFace: String? = nil
    var keptSpoken: String? = nil

    var body: some View {
        let keys = RowKeys(kind)
        let hidden = (eye || RowKeys.isHidden(kind)) && !revealed
        if RowNames.isSecret(kind) || hidden {
            SecretTextField(
                text: $text,
                placeholder: keptFace ?? "",
                secure: hidden,
                monospaced: monospaced,
                keyboard: keys.keyboard,
                contentType: keys.content,
                returnKey: returns.key,
                focused: focus?.wrappedValue == identifier,
                onFocusChange: { on in
                    guard let focus = focus else { return }
                    if on {
                        focus.wrappedValue = identifier
                    } else if focus.wrappedValue == identifier {
                        focus.wrappedValue = nil
                    }
                },
                onSubmit: { onSubmit() },
                identifier: identifier,
                label: label,
                // Done and Go let go of the keyboard, as the SwiftUI field of a plain row does; Next moves the focus.
                resignOnReturn: returns != .next,
                emptyValue: keptSpoken
            )
        } else {
            TextField("", text: $text)
                .accessibilityLabel(Text(verbatim: label))
                .font(monospaced ? .body.monospaced() : .body)
                .foregroundStyle(Palette.ink)
                .keyboardType(keys.keyboard)
                .textContentType(keys.content)
                .textInputAutocapitalization(keys.capitals)
                .autocorrectionDisabled(keys.noCorrection)
                .modifier(RowLineFocus(focus: focus, id: identifier))
                .submitLabel(returns.label)
                .onSubmit { onSubmit() }
                .accessibilityIdentifier(identifier)
        }
    }
}

/// The screen's focus on a field that holds no secret, where the screen gives one.
private struct RowLineFocus: ViewModifier {
    let focus: FocusState<String?>.Binding?
    let id: String

    @ViewBuilder
    func body(content: Content) -> some View {
        if let focus = focus {
            content.focused(focus, equals: id)
        } else {
            content
        }
    }
}
