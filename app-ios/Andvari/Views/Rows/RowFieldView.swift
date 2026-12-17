import AndvariCore
import SwiftUI

// The view of one field of a page: its label over its value, and at the right its small presses.

/// The measures of a field's presses: the frame of the symbol, and the least tap area, which is Apple's least.
extension RowLook {
    static let fieldSymbol: CGFloat = 32
    static let fieldTap: CGFloat = 44
}

/// One field as a row of its section: the label in small dim words over the value, which wraps over as many lines as it
/// needs and is never cut, never with a hyphen added inside an id. A value that the row marks fixed-width is drawn in the
/// fixed-width face, and while it is hidden its dots stand in that same face, on one line. While a value is hidden, a
/// screen reader hears the row's spoken word in its place, never the dots. At the right stand the row's own presses,
/// each where the row has one (under a hidden value instead, where its dots would not fit beside them): the eye,
/// which shows or hides the value, or the open press, which opens the web address the row shows; then the copy, which
/// always stands at the far right and turns to a check while the value is on the clipboard. Each is a
/// symbol with a tap area of at least 44 points square, heard as the press's own words, and drawn at half strength
/// while it may not be pressed. The presses sit at the top of the row: level with a one-line field's words, beside the
/// first lines of a longer one. Only the presses take a tap. The section draws the row's background and padding. When
/// the copy turns to a check, the phone gives one light success haptic.
struct RowFieldView: View {
    let row: IphoneRow.Field
    let ctx: RowContext
    @ObservedObject var desk: RowDesk

    /// Raised each time the copy turns to a check; the haptic follows it.
    @State private var copies = 0

    var body: some View {
        Group {
            if row.masked {
                // The mask is one mark and is never cut: where it does not fit on one line beside the presses at its full
                // size, the presses go to their own line under it, and the mask has the whole width.
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .top, spacing: 8) {
                        words
                        presses
                    }
                    VStack(alignment: .leading, spacing: 3) {
                        words
                        presses
                    }
                }
            } else {
                HStack(alignment: .top, spacing: 8) {
                    words
                    presses
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .sensoryFeedback(.success, trigger: copies)
        .onChange(of: row.clipDone) { _, now in
            if now {
                copies += 1
            }
        }
    }

    /// The label over the value, taking the width the presses leave.
    private var words: some View {
        VStack(alignment: .leading, spacing: 3) {
            RowWords(text: row.label, font: .footnote, color: Palette.inkDim)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier(RowNames.id(row))
            value
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier(row.valueId)
        }
        .multilineTextAlignment(.leading)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// The row's own presses side by side, each where the row has one: the eye or the open press (never both), then the
    /// copy, which always stands at the far right.
    @ViewBuilder private var presses: some View {
        if row.eyePress != nil || row.openPress != nil || row.clipPress != nil {
            // Their tops level with the label's at every text size: the copy symbol grows taller than the open symbol
            // at the largest sizes, and centred presses would leave the shorter one below the label's top.
            HStack(alignment: .top, spacing: 0) {
                if let eye = row.eyePress {
                    RowFieldPress(press: eye, symbol: row.masked ? "eye" : "eye.slash", color: Palette.goldText, ctx: ctx, desk: desk)
                }
                if let open = row.openPress {
                    RowFieldPress(press: open, symbol: "arrow.up.right.square", color: Palette.goldText, ctx: ctx, desk: desk)
                }
                if let clip = row.clipPress {
                    RowFieldPress.copy(clip, done: row.clipDone, ctx: ctx, desk: desk)
                }
            }
        }
    }

    /// The value. While hidden, its mask is one mark: it stays on one line at every text size and shrinks to fit where it
    /// must, to no less than 85 percent, and the row moves the presses under it before it would be cut. While shown, a
    /// value in the fixed-width face is an id as a whole (a username, a password, an address, a card's number) and breaks
    /// over lines only where no character is added; any other value (a cardholder, notes) is plain words.
    @ViewBuilder private var value: some View {
        let spoken = row.spoken.map { RowNames.words($0) }
        if row.masked {
            RowWords(text: row.value, font: valueFont, color: Palette.ink)
                .lineLimit(1)
                .minimumScaleFactor(0.85)
                .modifier(SpokenLabel(words: spoken))
        } else if row.mono {
            RowIdWords(text: row.value, face: IdFace(style: .body, mono: true), font: valueFont, color: Palette.ink, whole: true, spoken: spoken)
        } else {
            RowWords(text: row.value, font: valueFont, color: Palette.ink)
                .modifier(SpokenLabel(words: spoken))
        }
    }

    /// The value's face: fixed-width where the row asks it, hidden or shown; the dots of a hidden value stand in the
    /// face of the value.
    private var valueFont: Font {
        row.mono ? .body.monospaced() : .body
    }
}

/// One of a row's own presses (a field's eye or copy, a one-time code's eye or copy) as a symbol in a 32-point frame
/// inside a tap area of at least 44 points square, with a spinner in its place while the press is busy, drawn at half strength
/// while it may not be pressed. A screen reader hears the press's own words, not the symbol's name.
struct RowFieldPress: View {
    let press: IphoneRow.Press
    let symbol: String
    let color: Color
    let ctx: RowContext
    @ObservedObject var desk: RowDesk

    /// The copy press of a row: `doc.on.doc` in gold, turned to a check in the good colour while the row says the copy
    /// is done.
    static func copy(_ press: IphoneRow.Press, done: Bool, ctx: RowContext, desk: RowDesk) -> RowFieldPress {
        RowFieldPress(press: press, symbol: done ? "checkmark" : "doc.on.doc", color: done ? Palette.ok : Palette.goldText, ctx: ctx, desk: desk)
    }

    var body: some View {
        let can = desk.canPress(press, shape: ctx.shape)
        Button {
            desk.press(press, shape: ctx.shape)
        } label: {
            ZStack {
                Image(systemName: symbol)
                    .font(.body)
                    .foregroundStyle(color)
                    .opacity(press.busy ? 0 : 1)
                if press.busy {
                    ProgressView()
                }
            }
            .frame(minWidth: RowLook.fieldSymbol, minHeight: RowLook.fieldSymbol)
            .frame(minWidth: RowLook.fieldTap, minHeight: RowLook.fieldTap)
            .contentShape(Rectangle())
            .opacity(can ? 1 : 0.5)
        }
        .buttonStyle(.plain)
        .disabled(!can)
        .accessibilityLabel(RowNames.words(press.label))
        .accessibilityIdentifier(RowNames.id(press))
    }
}

/// A screen reader's label for an element, set only where there are words for it; with none, the element is read as it
/// would be without this modifier.
struct SpokenLabel: ViewModifier {
    let words: String?

    @ViewBuilder
    func body(content: Content) -> some View {
        if let words {
            content.accessibilityLabel(words)
        } else {
            content
        }
    }
}
