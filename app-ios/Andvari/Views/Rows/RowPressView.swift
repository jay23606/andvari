import AndvariCore
import CoreImage.CIFilterBuiltins
import SwiftUI
import UIKit

// The views of the buttons and links, their look, and the way back.

/// A button, a row or a text link, in the look its kind gives (see `RowPressKind`). It is drawn disabled while the row
/// does not enable it, while it is busy (a spinner stands in place of its label), and while one of the inputs it sends
/// holds no text. A row and a second press draw the press's symbol, where it has one, before its words.
struct RowPressView: View {
    let row: IphoneRow.Press
    let ctx: RowContext
    @ObservedObject var desk: RowDesk

    /// The cap height of a row's words at the current text size. It is read here, where the text size has no cap, so
    /// that it keeps growing with the words after the row's symbol has stopped.
    @ScaledMetric(relativeTo: .body) private var wordsCapHeight: CGFloat = RowLook.wordsCapHeight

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
        .modifier(RowSpokenFocus(focus: ctx.spoken, id: RowNames.id(row)))
    }

    /// A row, a quiet one or a choice, has its words at the left, led by its symbol in a column of its own where it has
    /// one, and a chevron at the right only where the press opens another page: a choice, or a quiet row of a page.
    /// The symbol is centred on the capitals of the words' first line, also when they wrap, and the chevron stays
    /// centred on the row. The symbol and its column stop growing at the first accessibility size
    /// (`RowLook.symbolSizes`); the words keep growing, and a guide keeps the symbol centred on their first line's
    /// capitals (`RowLook.firstLineGuide`).
    /// Every other press has its words centred, a second press's led by its symbol, which grows with its words and
    /// stands on the baseline of their first line: a text link as wide as its words (a link that stands alone is
    /// centred on the page by its block), the rest the width of the list.
    @ViewBuilder
    private func words(_ kind: RowPressKind) -> some View {
        let symbol = Self.drawnSymbol(row.symbol, kind: kind)
        let capHeight = wordsCapHeight
        if kind == .quietPage || kind == .quietAction || kind == .quietRowDanger || kind == .choice {
            HStack(spacing: 12) {
                HStack(alignment: .firstTextBaseline, spacing: RowLook.symbolGap) {
                    if let symbol {
                        RowSymbolColumn(name: symbol)
                            .dynamicTypeSize(RowLook.symbolSizes)
                            .alignmentGuide(.firstTextBaseline) { d in
                                RowLook.firstLineGuide(centre: d[VerticalAlignment.center], capHeight: capHeight)
                            }
                    }
                    VStack(alignment: .leading, spacing: 4) {
                        label(kind)
                        underLine()
                    }
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                if kind == .quietPage || kind == .choice {
                    Image(systemName: "chevron.forward")
                        .font(.footnote.weight(.semibold))
                        .foregroundStyle(Palette.inkFaint)
                        .accessibilityHidden(true)
                }
            }
        } else if let symbol {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Self.symbolImage(symbol)
                centredWords(kind)
            }
            .frame(maxWidth: width(kind), alignment: .center)
        } else {
            centredWords(kind)
                .frame(maxWidth: width(kind), alignment: .center)
        }
    }

    /// The symbol drawn before a press's words: its own, where its look draws one (`RowPressKind.drawsSymbol`) and the
    /// system knows a symbol of that name; nil otherwise.
    static func drawnSymbol(_ symbol: String?, kind: RowPressKind) -> String? {
        kind.drawsSymbol ? RowBarPressView.known(symbol) : nil
    }

    /// A press's symbol before its words: at the words' text size and in gold. It is decoration, hidden from a screen
    /// reader, which reads the press's label alone.
    fileprivate static func symbolImage(_ name: String) -> some View {
        Image(systemName: name)
            .font(.body)
            .foregroundStyle(Palette.goldText)
            .accessibilityHidden(true)
    }

    /// The label and the line under it, centred.
    private func centredWords(_ kind: RowPressKind) -> some View {
        VStack(spacing: 4) {
            label(kind)
            underLine()
        }
        .multilineTextAlignment(.center)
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
        case .second, .danger, .quietPage, .quietAction, .quietRowDanger, .quietLink:
            return .body
        }
    }

    private func ink(_ kind: RowPressKind) -> Color {
        switch kind {
        case .main:
            return Palette.buttonInk
        case .danger, .quietRowDanger:
            return Palette.danger
        case .quietLink, .quietAction:
            return Palette.goldText
        case .second, .quietPage, .choice:
            return Palette.ink
        }
    }
}

/// The measures of a row's symbol: the width of the column it stands in at the default text size, the space between
/// the column and the row's words, and the text sizes the symbol and its column follow. They grow with the text up to
/// the first accessibility size and stop there while the words keep growing, so that the words keep their room on a
/// small phone at the largest sizes. The symbol stands centred on the capitals of the words' first line at every size.
extension RowLook {
    static let symbolColumn: CGFloat = 28
    static let symbolGap: CGFloat = 12
    static let symbolSizes: PartialRangeThrough<DynamicTypeSize> = ...DynamicTypeSize.accessibility1

    /// The cap height of a row's words, in their text style, at the default text size: where the measure that follows
    /// the words' text size starts.
    static let wordsCapHeight: CGFloat = UIFont.preferredFont(
        forTextStyle: .body,
        compatibleWith: UITraitCollection(preferredContentSizeCategory: .large)
    ).capHeight

    /// Where a row's symbol has its first baseline, measured from its top: half the words' cap height below the
    /// symbol's centre. Set on the words' first baseline, the symbol is then centred on the capitals of their first
    /// line, also at the sizes where it has stopped growing and the words have not.
    static func firstLineGuide(centre: CGFloat, capHeight: CGFloat) -> CGFloat {
        centre + capHeight / 2
    }
}

/// A row's symbol in the column it stands in before the row's words: 28 points wide at the default text size and
/// growing with the text as the symbol does, so that a symbol never reaches into its words. Its caller draws it under
/// `RowLook.symbolSizes`; the width is read here, inside it, so that the column stops growing where the symbol does.
struct RowSymbolColumn: View {
    let name: String
    @ScaledMetric(relativeTo: .body) private var width: CGFloat = RowLook.symbolColumn

    var body: some View {
        RowPressView.symbolImage(name)
            .frame(width: width)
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
