import AndvariCore
import CoreImage.CIFilterBuiltins
import SwiftUI
import UIKit

// The views of the buttons and links, their look, and the way back.

/// A button, a row or a text link, in the look its kind gives (see `RowPressKind`). It is drawn disabled while the row
/// does not enable it, while it is busy (a spinner stands in place of its label), and while one of the inputs it sends
/// holds no text.
struct RowPressView: View {
    let row: IphoneRow.Press
    let ctx: RowContext
    @ObservedObject var desk: RowDesk

    var body: some View {
        let kind = RowPressKind.of(row)
        if kind == .main {
            press(kind)
                .buttonStyle(PrimaryButtonStyle())
        } else if kind == .second {
            press(kind)
                .buttonStyle(QuietButtonStyle())
        } else {
            press(kind)
                .buttonStyle(RowPressLook(style: row.style, kind: kind))
        }
    }

    /// The button with its words; its look is set by the caller.
    private func press(_ kind: RowPressKind) -> some View {
        Button {
            desk.press(row, shape: ctx.shape)
        } label: {
            words(kind)
        }
        .disabled(!desk.canPress(row, shape: ctx.shape))
        .accessibilityIdentifier(RowNames.id(row))
    }

    /// A row, a quiet one or a choice, has its words at the left and, unless its words lose something, a chevron at
    /// the right. Every other press has its words centred: a text link as wide as its words (a link that stands alone
    /// is centred on the page by its block), the rest the width of the list.
    @ViewBuilder
    private func words(_ kind: RowPressKind) -> some View {
        if kind == .quietRow || kind == .quietRowDanger || kind == .choice {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    label(kind)
                    underLine()
                }
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, alignment: .leading)
                if kind != .quietRowDanger {
                    Image(systemName: "chevron.forward")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(Palette.inkFaint)
                        .accessibilityHidden(true)
                }
            }
        } else {
            VStack(spacing: 4) {
                label(kind)
                underLine()
            }
            .multilineTextAlignment(.center)
            .frame(maxWidth: width(kind), alignment: .center)
        }
    }

    /// The label, or a spinner in its place while the press is busy.
    private func label(_ kind: RowPressKind) -> some View {
        ZStack {
            RowWords(text: row.label, font: pressFont(kind), color: ink(kind))
                .opacity(row.busy ? 0 : 1)
            if row.busy {
                ProgressView()
            }
        }
    }

    /// The line under the label, where the row has one.
    @ViewBuilder
    private func underLine() -> some View {
        if let under = row.under {
            RowWords(text: under, font: .footnote, color: Palette.inkDim)
        }
    }

    /// A text link is as wide as its words, so its tap area is its words; every other centred press takes the width of
    /// the list.
    private func width(_ kind: RowPressKind) -> CGFloat? {
        kind == .quietLink ? nil : CGFloat.infinity
    }

    private func pressFont(_ kind: RowPressKind) -> Font {
        switch kind {
        case .main, .choice:
            return .body.weight(.semibold)
        case .second, .danger, .quietRow, .quietRowDanger, .quietLink:
            return .body
        }
    }

    private func ink(_ kind: RowPressKind) -> Color {
        switch kind {
        case .main:
            return Palette.buttonInk
        case .danger, .quietRowDanger:
            return Palette.danger
        case .quietLink:
            return Palette.goldText
        case .second, .quietRow, .choice:
            return Palette.ink
        }
    }
}

/// How a press looks. A press that is a row in its section carries the row's padding itself (a choice is taller), fills
/// the row's width and takes a tap anywhere on it; the page draws only the section's background and the hairlines
/// around it. A text link stays a text link. Every press is at least a row high in all and shows at half strength while
/// disabled. A press that gives only its style takes the kind that style gives: the gold button and the bordered one
/// draw their whole shape, the others draw as a row.
struct RowPressLook: ButtonStyle {
    let style: IphonePressStyle
    var kind: RowPressKind? = nil

    func makeBody(configuration: Configuration) -> some View {
        RowPressBody(style: style, kind: kind, configuration: configuration)
    }
}

struct RowPressBody: View {
    let style: IphonePressStyle
    var kind: RowPressKind? = nil
    let configuration: ButtonStyleConfiguration
    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        let drawn = kind ?? RowPressKind.styled(style)
        let shape = RoundedRectangle(cornerRadius: 10, style: .continuous)
        if drawn == .main {
            configuration.label
                .padding(.vertical, 13)
                .padding(.horizontal, 12)
                .background(LinearGradient(colors: [Palette.goldHigh, Palette.goldLow], startPoint: .top, endPoint: .bottom), in: shape)
                .opacity(isEnabled ? (configuration.isPressed ? 0.85 : 1) : 0.5)
                .saturation(isEnabled ? 1 : 0.4)
        } else if drawn == .second {
            configuration.label
                .padding(.vertical, 12)
                .padding(.horizontal, 12)
                .background(Palette.raised, in: shape)
                .overlay(shape.strokeBorder(Palette.edgeStrong, lineWidth: 1))
                .opacity(isEnabled ? (configuration.isPressed ? 0.7 : 1) : 0.5)
        } else if drawn == .quietLink {
            configuration.label
                .frame(minHeight: RowLook.rowMinHeight)
                .contentShape(Rectangle())
                .opacity(isEnabled ? (configuration.isPressed ? 0.6 : 1) : 0.5)
        } else {
            configuration.label
                .padding(.vertical, drawn == .choice ? 16 : RowLook.rowPadV)
                .padding(.horizontal, RowLook.rowPadH)
                .frame(maxWidth: .infinity, minHeight: RowLook.rowMinHeight)
                .contentShape(Rectangle())
                .opacity(isEnabled ? (configuration.isPressed ? 0.7 : 1) : 0.5)
        }
    }
}

/// The screen's way back, drawn in the bar where the iPhone draws one: a back chevron and the label, in gold. A sheet's
/// way out, a way back with a role in the bar, is its words alone, as a press drawn as its words is (`RowBarPressView`):
/// the list's view puts it where the system puts its role, and the system draws it in that role's look.
struct RowBackView: View {
    let row: IphoneRow.Back

    var body: some View {
        Button {
            RowNames.press(row.tap, typed: [:])
        } label: {
            if row.barRole != nil {
                Text(verbatim: RowNames.words(row.label))
            } else {
                HStack(spacing: 4) {
                    Image(systemName: "chevron.backward")
                        .font(.body.weight(.semibold))
                    RowWords(text: row.label, font: .body, color: Palette.goldText)
                }
                .foregroundStyle(Palette.goldText)
            }
        }
        .disabled(!row.enabled)
        .accessibilityIdentifier(RowNames.id(row))
    }
}
