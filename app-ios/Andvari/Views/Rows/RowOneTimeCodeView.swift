import AndvariCore
import SwiftUI

// The view of an item's one-time code: the code on one line with the ring of the time it has left, its eye and its copy.

/// The measures of the one-time code's ring at the default text size: its size across, outside edge to outside edge,
/// and the width of its stroke, which grows with the ring.
extension RowLook {
    static let codeRing: CGFloat = 14
    static let codeRingStroke: CGFloat = 2
}

/// What the one-time code's view draws, worked out from the row's numbers alone.
enum RowOneTimeCode {
    /// The share of the code's period still to run, for the ring: the seconds left over the period, never below none
    /// and never above all of it; none where the period is not known.
    static func remaining(secondsLeft: Int, period: Int) -> Double {
        guard period > 0 else { return 0 }
        return min(max(Double(secondsLeft) / Double(period), 0), 1)
    }

    /// The code as drawn: its groups on one line, one space apart, so that a line breaks only between two groups.
    static func drawn(_ groups: [String]) -> String {
        groups.joined(separator: " ")
    }

    /// The code as a screen reader hears it: each of its characters on its own, one space apart, with nothing to mark
    /// where a group ends, so it is never heard as a number.
    static func spoken(_ groups: [String]) -> String {
        groups.joined().map(String.init).joined(separator: " ")
    }

    /// The seconds' words as wide as the period can make them: the same words with their number as many digits long as
    /// the period's, every digit an 8. Drawn hidden under the seconds, they keep the room the seconds take the same as
    /// the count goes from two digits to one, so the row does not change its shape as it counts down. Words that do not
    /// begin with a number are kept as they are.
    static func widest(_ words: String, period: Int) -> String {
        let digits = words.prefix { $0.isNumber }
        guard !digits.isEmpty else { return words }
        let count = max(digits.count, String(max(period, 0)).count)
        return String(repeating: "8", count: count) + words.dropFirst(digits.count)
    }
}

/// An item's one-time code as one row of its section: the row's label in small dim words over the code, drawn large in
/// gold with digits of one width, its groups on one line one space apart, and after the code a ring in gold that counts
/// down the time the code has left, with the seconds left in small dim words beside it. At the right stand the row's
/// presses, as a field's stand: where the row has one, the eye that hides the code again, drawn struck through as a
/// shown field's eye is; then the copy press, which turns to a check while the code is on the clipboard, with one light
/// success haptic.
///
/// Where the code and its time left do not fit on one line, the time goes under the code; where the code alone does
/// not fit, it wraps between two groups, never inside one (the shared code cuts it in groups of three, which always fit
/// a line). The seconds keep the room of their widest count, so the row keeps its shape as they count down. The
/// presses keep their place at the right, centred on the row, and the ring grows with the seconds' words.
///
/// A screen reader hears the label, then the code's characters one by one, then the seconds left in the row's spoken
/// words (never the drawn "28s"), then each press's own words, the eye's before the copy's. The ring is not heard. Only
/// the presses take a tap. The section draws the row's background and padding.
struct RowOneTimeCodeView: View {
    let row: IphoneRow.Code
    let ctx: RowContext
    @ObservedObject var desk: RowDesk

    /// Raised each time the copy turns to a check; the haptic follows it.
    @State private var copies = 0
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @ScaledMetric(relativeTo: .footnote) private var ringSize: CGFloat = RowLook.codeRing

    var body: some View {
        HStack(alignment: .center, spacing: 8) {
            VStack(alignment: .leading, spacing: 3) {
                RowWords(text: row.label, font: .footnote, color: Palette.inkDim)
                    .fixedSize(horizontal: false, vertical: true)
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .center, spacing: 10) {
                        code
                        timeLeft
                    }
                    VStack(alignment: .leading, spacing: 3) {
                        code
                        timeLeft
                    }
                }
            }
            .multilineTextAlignment(.leading)
            .frame(maxWidth: .infinity, alignment: .leading)
            if row.eyePress != nil || row.clipPress != nil {
                HStack(spacing: 0) {
                    if let eye = row.eyePress {
                        RowFieldPress(press: eye, symbol: "eye.slash", color: Palette.goldText, ctx: ctx, desk: desk)
                    }
                    if let clip = row.clipPress {
                        RowFieldPress.copy(clip, done: row.clipDone, ctx: ctx, desk: desk)
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(RowNames.id(row))
        .sensoryFeedback(.success, trigger: copies)
        .onChange(of: row.clipDone) { _, now in
            if now {
                copies += 1
            }
        }
    }

    /// The code itself: large, gold, digits of one width, one space between groups, wrapping only there.
    private var code: some View {
        Text(verbatim: RowOneTimeCode.drawn(row.groups))
            .font(.title.weight(.semibold).monospacedDigit())
            .foregroundStyle(Palette.goldText)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityLabel(Text(verbatim: RowOneTimeCode.spoken(row.groups)))
    }

    /// The ring of the time left and the seconds beside it, heard as the row's spoken words of the seconds left. The
    /// seconds stand over their widest count, drawn hidden and never heard, which keeps their room.
    private var timeLeft: some View {
        HStack(alignment: .center, spacing: 6) {
            ring
            if let seconds = row.seconds {
                ZStack(alignment: .leading) {
                    Text(verbatim: RowOneTimeCode.widest(RowNames.words(seconds), period: Int(row.periodSeconds)))
                        .font(.footnote.monospacedDigit())
                        .hidden()
                        .accessibilityHidden(true)
                    RowWords(text: seconds, font: .footnote.monospacedDigit(), color: Palette.inkDim)
                        .modifier(SpokenLabel(words: row.secondsSpoken.map { RowNames.words($0) }))
                }
                .lineLimit(1)
                .fixedSize()
            }
        }
    }

    /// A ring in gold over a faint track, inside its frame: the gold arc starts at the top and runs clockwise, full at
    /// the start of the code's period, and shortens back towards the top until it is gone as the code ends. Between the
    /// page's beats of a second it moves on smoothly to where the next beat will put it, so it is empty just as the code
    /// changes; a new code starts a ring of its own, so the ring never sweeps back. Where the phone asks for less motion
    /// it steps once a second instead. It is not heard.
    private var ring: some View {
        let seconds = Int(row.secondsLeft)
        let moving = !reduceMotion
        let share = RowOneTimeCode.remaining(secondsLeft: moving ? seconds - 1 : seconds, period: Int(row.periodSeconds))
        let line = ringSize * RowLook.codeRingStroke / RowLook.codeRing
        return ZStack {
            Circle()
                .inset(by: line / 2)
                .stroke(Palette.edge, lineWidth: line)
            Circle()
                .inset(by: line / 2)
                .trim(from: 0, to: share)
                .stroke(Palette.gold, style: StrokeStyle(lineWidth: line, lineCap: .round))
                .rotationEffect(.degrees(-90))
                .animation(moving ? .linear(duration: 1) : nil, value: share)
        }
        .frame(width: ringSize, height: ringSize)
        .id(row.groups)
        .accessibilityHidden(true)
    }
}
