import AndvariCore
import SwiftUI

// The two marks a page of rows can carry: the app's mark (the sigil over the wordmark) at the top of a signed-out page
// or the lock screen, and the empty-hoard diamond over the line that says a list holds nothing.

/// The measures of the two marks.
extension RowLook {
    /// The sigil of the app's mark: full on the first screen and the lock screen, compact on the other signed-out pages
    /// and everywhere at the accessibility text sizes.
    static let markSigilFull: CGFloat = 52
    static let markSigilCompact: CGFloat = 36
    /// The wordmark's size under the full sigil (the size of `.title` at the default text size); under the compact sigil
    /// it is scaled by the same 36/52. The mark is a picture: neither grows with the text size.
    static let markWordFull: CGFloat = 28
    /// The space above the app's mark and under it. The mark draws the part of the space above it that the page's own
    /// top (8) does not give; the page gives the rest, and the space under it.
    static let markAbove: CGFloat = 24
    static let markBelow: CGFloat = 16
    /// The empty-hoard diamond: its size, its stroke on its 24-point grid, the space above it, and the space between it
    /// and its line (Android's empty list: 60 above in all, 8 between).
    static let emptyDiamond: CGFloat = 44
    static let emptyDiamondStroke: CGFloat = 1.8
    static let emptyAbove: CGFloat = 48
    static let emptyLineGap: CGFloat = 8
}

/// The empty-hoard diamond, Android's EmptySigil (`M12 4.5 19 12l-7 7.5L5 12Z`) on a 24-point grid: from the top
/// (12, 4.5) to the right (19, 12), the foot (12, 19.5) and the left (5, 12).
struct EmptySigilShape: Shape {
    func path(in rect: CGRect) -> Path {
        let unit = min(rect.width, rect.height) / 24
        let originX = rect.midX - 12 * unit
        let originY = rect.midY - 12 * unit
        func point(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
            CGPoint(x: originX + x * unit, y: originY + y * unit)
        }
        var path = Path()
        path.move(to: point(12, 4.5))
        path.addLine(to: point(19, 12))
        path.addLine(to: point(12, 19.5))
        path.addLine(to: point(5, 12))
        path.closeSubpath()
        return path
    }
}

/// The empty-hoard diamond at 44 points in gold, its stroke 1.8 on its grid with round ends and corners, as Android
/// draws it. It is not heard.
struct RowEmptySigil: View {
    var body: some View {
        EmptySigilShape()
            .stroke(Palette.gold, style: StrokeStyle(lineWidth: RowLook.emptyDiamondStroke * RowLook.emptyDiamond / 24, lineCap: .round, lineJoin: .round))
            .frame(width: RowLook.emptyDiamond, height: RowLook.emptyDiamond)
            .accessibilityHidden(true)
    }
}

/// The app's mark: the sigil over the wordmark, centred, with its space above it (the page puts the space under it).
/// Full or compact as the row says; full is drawn compact at the accessibility text sizes, so the first choice or field
/// comes up sooner. A screen reader hears it once, as the wordmark's word, as a heading.
struct RowBrandMark: View {
    let row: IphoneRow.Mark
    @Environment(\.dynamicTypeSize) private var typeSize

    private var compact: Bool {
        row.size == IphoneMarkSize.compact || typeSize.isAccessibilitySize
    }

    var body: some View {
        let sigil = compact ? RowLook.markSigilCompact : RowLook.markSigilFull
        VStack(spacing: 12 * sigil / RowLook.markSigilFull) {
            Sigil(size: sigil)
            Wordmark(size: RowLook.markWordFull * sigil / RowLook.markSigilFull)
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier(RowNames.id(row))
        .frame(maxWidth: .infinity)
        .padding(.top, RowLook.markAbove - RowLook.pageTop)
    }
}

/// An empty list's mark and its line, as one block centred in the page's width and on no background: the diamond, then
/// the line under it in the body's size, dim. Nothing else stands in the empty area. A screen reader passes the diamond
/// by and hears the line. The line keeps its row's id; the block, a container a screen reader does not stop on, keeps
/// the mark's.
struct RowEmptyMarkView: View {
    let mark: IphoneRow.Mark
    let line: IphoneRow.Line

    var body: some View {
        VStack(spacing: RowLook.emptyLineGap) {
            RowEmptySigil()
            RowWords(text: line.text, font: .body, color: Palette.inkDim)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier(RowNames.id(line))
                .id(RowNames.id(line))
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(RowNames.id(mark))
        .id(RowNames.id(mark))
        .frame(maxWidth: .infinity)
        .padding(.top, RowLook.emptyAbove)
    }
}
