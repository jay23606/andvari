import AndvariCore
import SwiftUI
import UIKit

/// A heading, heard as one by a screen reader. A large title is a section's heading in the serif face; a small one is
/// a section's header, written in upper case as the system writes one, or as written where the row says so, and heard
/// in its own words. A title that may shrink keeps to three lines and shrinks to no less than 85 percent at the
/// ordinary text sizes; at the largest text sizes it does not shrink and takes as many lines as it needs. It is never
/// cut.
struct RowTitleView: View {
    let row: IphoneRow.Title
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        if row.shrinkAtLargeType && typeSize.isAccessibilitySize {
            title
                .fixedSize(horizontal: false, vertical: true)
        } else if row.shrinkAtLargeType {
            title
                .lineLimit(3)
                .minimumScaleFactor(0.85)
        } else {
            title
        }
    }

    private var title: some View {
        words
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityAddTraits(.isHeader)
            .accessibilityIdentifier(RowNames.id(row))
    }

    @ViewBuilder private var words: some View {
        if row.small && IdRows.isAccountLine(row) {
            // A header that names the account: its address never breaks with an added hyphen. It is written in upper
            // case as every header is, and heard in its own words.
            RowIdWords(text: row.text, face: IdFace(style: .footnote), font: .footnote.weight(.semibold), color: Palette.inkDim, upper: true, spoken: RowNames.words(row.text))
        } else if row.small {
            header
                .accessibilityLabel(RowNames.words(row.text))
        } else if IdRows.isAccountLine(row) {
            // A title that names the account or its server: the ids in it never break with an added hyphen.
            RowIdWords(text: row.text, face: IdFace(style: .title3, serif: true), font: .system(.title3, design: .serif).weight(.semibold))
        } else {
            RowWords(text: row.text, font: .system(.title3, design: .serif).weight(.semibold))
        }
    }

    /// The header's words; words not approved yet keep the italic gold of every row.
    @ViewBuilder private var header: some View {
        if RowNames.isPlaceholder(row.text) {
            Text(verbatim: headerWords)
                .font(.footnote.weight(.semibold))
                .italic()
                .foregroundStyle(Palette.goldText)
        } else {
            Text(verbatim: headerWords)
                .font(.footnote.weight(.semibold))
                .foregroundStyle(Palette.inkDim)
        }
    }

    /// The header's words in upper case, or as written where the row says so.
    private var headerWords: String {
        let words = RowNames.words(row.text)
        return row.asWritten ? words : words.uppercased()
    }
}

/// Words in one of five looks. A line in the fixed-width look is an address or an id as a whole, and an account line
/// ([IdRows]) names one: neither ever breaks an id with an added hyphen. Every other line is plain words.
struct RowLineView: View {
    let row: IphoneRow.Line

    var body: some View {
        words
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityIdentifier(RowNames.id(row))
    }

    @ViewBuilder private var words: some View {
        if row.look == RowNames.lookMono || IdRows.isAccountLine(row) {
            RowIdWords(text: row.text, face: face, font: font, color: color, whole: row.look == RowNames.lookMono)
        } else {
            RowWords(text: row.text, font: font, color: color)
        }
    }

    /// How the line's words are set, for measuring the parts of an id in them.
    private var face: IdFace {
        if row.look == RowNames.lookQuiet || row.look == RowNames.lookError {
            return IdFace(style: .footnote)
        }
        if row.look == RowNames.lookMono {
            return IdFace(style: .callout, mono: true)
        }
        return IdFace(style: .body)
    }

    private var font: Font {
        if row.look == RowNames.lookQuiet {
            return .footnote
        }
        if row.look == RowNames.lookError {
            return .footnote.weight(.medium)
        }
        if row.look == RowNames.lookMono {
            return .callout.monospaced()
        }
        // A caution the person must read: the plain line's size and ink, in the semibold weight; never red.
        if row.look == RowNames.lookCaution {
            return .body.weight(.semibold)
        }
        return .body
    }

    private var color: Color {
        if row.look == RowNames.lookQuiet {
            return Palette.inkDim
        }
        if row.look == RowNames.lookError {
            return Palette.danger
        }
        return Palette.ink
    }
}

/// A moment as a value row: its label at the left, the time at the right in the phone's own way of writing dates.
struct RowMomentView: View {
    let row: IphoneRow.Moment

    var body: some View {
        let moment = Date(timeIntervalSince1970: TimeInterval(row.atMs) / 1000)
        HStack(alignment: .firstTextBaseline, spacing: 6) {
            RowWords(text: row.label, font: .subheadline, color: Palette.inkDim)
            Spacer(minLength: 8)
            Text(moment, format: .dateTime.year().month().day().hour().minute())
                .font(.subheadline)
                .foregroundStyle(Palette.ink)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier(RowNames.id(row))
    }
}

/// Words set apart on a plate in the notice's tone, after the tone's symbol, with its close and its own control
/// inside the plate. A notice that announces itself is spoken by a screen reader when it appears and when its words
/// change. The plate is drawn here rather than by the shared `Plate`, which takes plain words, two tones and a close
/// of its own, where a notice has words that may not be approved yet, three tones and presses of its own.
struct RowNoticeView: View {
    let row: IphoneRow.Notice
    let ctx: RowContext
    let desk: RowDesk

    var body: some View {
        let words = RowNames.words(row.text)
        HStack(alignment: .firstTextBaseline, spacing: 10) {
            Image(systemName: symbol)
                .font(.subheadline)
                .foregroundStyle(tone)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 10) {
                RowWords(text: row.text, font: .subheadline, color: ink)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if row.dismiss != nil || row.action != nil {
                    HStack(spacing: 16) {
                        if let action = row.action {
                            RowPressView(row: action, ctx: ctx, desk: desk)
                        }
                        if let dismiss = row.dismiss {
                            RowPressView(row: dismiss, ctx: ctx, desk: desk)
                        }
                    }
                }
            }
        }
        .padding(RowLook.noticePad)
        .background {
            RoundedRectangle(cornerRadius: RowLook.noticeRadius, style: .continuous)
                .fill(Palette.raised)
                .overlay(
                    RoundedRectangle(cornerRadius: RowLook.noticeRadius, style: .continuous)
                        .fill(tint)
                )
        }
        .overlay(
            RoundedRectangle(cornerRadius: RowLook.noticeRadius, style: .continuous)
                .strokeBorder(edge, lineWidth: 1)
        )
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(RowNames.id(row))
        .onAppear {
            announce(words)
        }
        .onChange(of: words) { _, new in
            announce(new)
        }
    }

    private func announce(_ words: String) {
        if row.announce {
            UIAccessibility.post(notification: .announcement, argument: words)
        }
    }

    private var ink: Color {
        row.tone == RowNames.toneError ? Palette.danger : Palette.ink
    }

    /// The tone's own colour: danger for an error, gold for a caution; a plain notice's symbol is dim ink.
    private var tone: Color {
        if row.tone == RowNames.toneError {
            return Palette.danger
        }
        if row.tone == RowNames.toneCaution {
            return Palette.gold
        }
        return Palette.inkDim
    }

    private var symbol: String {
        if row.tone == RowNames.toneError {
            return "xmark.octagon"
        }
        if row.tone == RowNames.toneCaution {
            return "exclamationmark.triangle"
        }
        return "info.circle"
    }

    /// The tone laid over the raised plate; a plain notice keeps the plate as it is.
    private var tint: Color {
        if row.tone == RowNames.toneError || row.tone == RowNames.toneCaution {
            return tone.opacity(RowLook.noticeTint)
        }
        return Color.clear
    }

    private var edge: Color {
        if row.tone == RowNames.toneError || row.tone == RowNames.toneCaution {
            return tone.opacity(RowLook.noticeEdge)
        }
        return Palette.edge
    }
}

/// Something going on: a spinner beside the line, a bar over it, or the line alone.
struct RowWaitingView: View {
    let row: IphoneRow.Waiting

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if row.hasPercent {
                ProgressView(value: Double(min(max(row.percent, 0), 100)), total: 100)
                    .tint(Palette.gold)
                RowWords(text: row.text, font: .callout, color: Palette.inkDim)
            } else if row.spinner {
                HStack(spacing: 10) {
                    ProgressView()
                        .tint(Palette.gold)
                    RowWords(text: row.text, font: .callout, color: Palette.inkDim)
                }
            } else {
                RowWords(text: row.text, font: .callout, color: Palette.inkDim)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier(RowNames.id(row))
    }
}

/// Groups of characters to read off or compare, in a fixed-width face, each in a small cell with its number above it
/// where the row says so. The grid reflows as the text grows: as many whole cells to a row as the width holds, down to
/// one, so a group keeps its full size and stays whole on one line at every text size. Only where a single group is
/// wider than the whole row may it shrink: to 85 percent at most, and below that only at the very largest text size,
/// to 50 percent at most. A group is never broken inside.
struct RowCodeView: View {
    let row: IphoneRow.Code
    @Environment(\.dynamicTypeSize) private var typeSize

    init(row: IphoneRow.Code) {
        self.row = row
    }

    /// How far a group that is wider than the whole row may shrink: below 85 percent only at the very largest size.
    private var groupScaleFloor: CGFloat {
        typeSize >= .accessibility5 ? 0.5 : 0.85
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            RowWords(text: row.label, font: .subheadline, color: Palette.inkDim)
            RowGroupGrid(spacing: 10, rowSpacing: 8) {
                ForEach(Array(row.groups.enumerated()), id: \.offset) { pair in
                    VStack(alignment: .leading, spacing: 2) {
                        if row.numbered {
                            Text(verbatim: String(pair.offset + 1))
                                .font(.caption2.monospacedDigit())
                                .foregroundStyle(Palette.inkDim)
                        }
                        // A person reads a group against paper, so it is never broken or cut.
                        Text(verbatim: pair.element)
                            .font(groupFont)
                            .monospacedDigit()
                            .foregroundStyle(Palette.ink)
                            .lineLimit(1)
                            .minimumScaleFactor(groupScaleFloor)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.vertical, RowLook.codeCellPadV)
                    .padding(.horizontal, RowLook.codeCellPadH)
                    .overlay(
                        RoundedRectangle(cornerRadius: RowLook.codeCellRadius, style: .continuous)
                            .strokeBorder(Palette.edgeStrong, lineWidth: 1)
                    )
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(RowNames.id(row))
    }

    private var groupFont: Font {
        row.large ? .largeTitle.monospaced().weight(.medium) : .title2.monospaced().weight(.medium)
    }
}

/// The code row's grid of cells, in reading order: every column as wide as the widest cell's own width at full size,
/// as many columns as the width holds (one at the least), and the room left over shared out among them. Where the
/// widest cell alone is wider than the row, there is one column as wide as the row, and the cell's text shrinks within
/// the floor the cell allows. Each row of the grid is as tall as its tallest cell.
struct RowGroupGrid: Layout {
    let spacing: CGFloat
    let rowSpacing: CGFloat

    /// The number of columns and the width of each, for `count` cells in `width`.
    private func columns(_ subviews: Subviews, width: CGFloat) -> (count: Int, width: CGFloat) {
        let widest = subviews.map { $0.sizeThatFits(.unspecified).width }.max() ?? 0
        guard widest > 0, width.isFinite, width > 0 else {
            return (max(1, subviews.count), widest)
        }
        let fit = Int(((width + spacing) / (widest + spacing)).rounded(.down))
        let count = min(max(1, fit), max(1, subviews.count))
        let each = (width - spacing * CGFloat(count - 1)) / CGFloat(count)
        return (count, max(0, each))
    }

    /// The height of each row of the grid, for cells `width` wide in `count` columns.
    private func rowHeights(_ subviews: Subviews, count: Int, width: CGFloat) -> [CGFloat] {
        var heights: [CGFloat] = []
        for start in stride(from: 0, to: subviews.count, by: count) {
            let end = min(start + count, subviews.count)
            let tallest = subviews[start..<end].map { $0.sizeThatFits(ProposedViewSize(width: width, height: nil)).height }.max() ?? 0
            heights.append(tallest)
        }
        return heights
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard !subviews.isEmpty else { return .zero }
        let grid = columns(subviews, width: proposal.width ?? .infinity)
        let heights = rowHeights(subviews, count: grid.count, width: grid.width)
        let height = heights.reduce(0, +) + rowSpacing * CGFloat(max(0, heights.count - 1))
        let width = proposal.width ?? (grid.width * CGFloat(grid.count) + spacing * CGFloat(grid.count - 1))
        return CGSize(width: width, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard !subviews.isEmpty else { return }
        let grid = columns(subviews, width: bounds.width)
        let heights = rowHeights(subviews, count: grid.count, width: grid.width)
        var y = bounds.minY
        for (line, height) in heights.enumerated() {
            for column in 0..<grid.count {
                let index = line * grid.count + column
                guard index < subviews.count else { break }
                let x = bounds.minX + CGFloat(column) * (grid.width + spacing)
                subviews[index].place(
                    at: CGPoint(x: x, y: y),
                    anchor: .topLeading,
                    proposal: ProposedViewSize(width: grid.width, height: height)
                )
            }
            y += height + rowSpacing
        }
    }
}

/// A mark the row says: the app's mark at the top of a signed-out page or the lock screen, full or compact; or the
/// empty-hoard diamond, centred, where no line follows it for the page to draw beside it (`RowEmptyMarkView`).
struct RowMarkView: View {
    let row: IphoneRow.Mark

    var body: some View {
        if row.variant == IphoneMarkVariant.empty {
            RowEmptySigil()
                .frame(maxWidth: .infinity)
                .padding(.top, RowLook.emptyAbove)
                .accessibilityIdentifier(RowNames.id(row))
        } else {
            RowBrandMark(row: row)
        }
    }
}

/// Where one group of rows ends and the next begins. The page puts the space between the two sections itself, so the
/// gap keeps only its place and its id, with no height of its own.
struct RowGapView: View {
    let row: IphoneRow.Gap

    var body: some View {
        Color.clear
            .frame(height: 0)
            .accessibilityIdentifier(RowNames.id(row))
    }
}

/// A kind of row this build does not know: its class name and id on a marked line, so it is seen at once.
struct RowUnknownView: View {
    let row: IphoneRow

    var body: some View {
        Text(verbatim: String(describing: type(of: row)) + " " + RowNames.id(row))
            .font(.footnote.monospaced())
            .foregroundStyle(Palette.danger)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(8)
            .overlay(
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .strokeBorder(Palette.danger, style: StrokeStyle(lineWidth: 1, dash: [4, 3]))
            )
            .accessibilityIdentifier(RowNames.id(row))
    }
}
