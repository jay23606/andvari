import AndvariCore
import SwiftUI

// A page of rows cut into sections: rows that read as content stand together on one raised, rounded background with a
// hairline between two rows, and the other rows stand alone between them. Lines that carry a tile and stand one after
// another are drawn as one grid of their tiles.

/// The measures of a page of rows that the sections add.
extension RowLook {
    /// The space above a page's first section, under the bar, and below its last, above the home indicator.
    static let pageTop: CGFloat = 8
    static let pageBottom: CGFloat = 32
    /// The space above and below a row that stands alone on a clear background.
    static let standAloneGap: CGFloat = 12
    /// The thickness of the hairline between two rows of a section: one pixel of a two-times screen.
    static let sectionHairline: CGFloat = 0.5
    /// The space between an entry's tile and its words, and between the entry's two lines.
    static let entryTileGap: CGFloat = 12
    static let entryLineGap: CGFloat = 2
}

/// Where each row of a page stands, and the vault's item list, told by its row's id.
enum RowSections {
    /// The id of the list of entries that is the vault's item list: its entries lead with an item's tile.
    static let itemList = "vault.items"

    /// Whether a list of entries is the vault's item list.
    static func isItemList(_ row: IphoneRow.Many) -> Bool {
        RowNames.id(row) == itemList
    }

    /// The start of the ids of the Trash's rows: each item there is a list of its one entry.
    static let trashRows = "vault.trash."

    /// Whether a list's entries lead with a tile: the vault's item list, the Trash's items, and any list with an entry
    /// of a kind (a list of items). Within such a list an entry of no kind shows its initial.
    static func isTiled(_ row: IphoneRow.Many) -> Bool {
        isItemList(row) || RowNames.id(row).hasPrefix(trashRows) || row.entries.contains { $0.kindSaid != nil }
    }

    /// Where a row stands on its page.
    enum Place {
        /// One row of the section that is open.
        case inSection
        /// A section of its own with this one row.
        case ownSection
        /// The header of a new section.
        case header
        /// Alone, with only the page's side margin.
        case alone
        /// The space between two sections.
        case gap
        /// A tile of the grid that is open: a line that carries one.
        case tile
        /// A segment of the segmented choice that is open: a choice that is one (`IphoneRow.Pick.segments`).
        case segment
        /// Drawn elsewhere, in the bar or over the screen: not in the page.
        case elsewhere
    }

    static func place(_ row: IphoneRow, shape: RowShape) -> Place {
        switch row {
        case let r as IphoneRow.Title:
            return r.small ? .header : .alone
        case is IphoneRow.Gap:
            return .gap
        case let r as IphoneRow.Line:
            return r.tile != nil ? .tile : .inSection
        case let r as IphoneRow.Pick where r.segments != nil:
            return .segment
        case is IphoneRow.Moment, is IphoneRow.Pick, is IphoneRow.Tick, is IphoneRow.Input,
             is IphoneRow.Code, is IphoneRow.Many, is IphoneRow.Field:
            return .inSection
        case let r as IphoneRow.Press:
            // A press of the list's own rows that the bar draws; a press that says the bar but stands inside another row
            // is drawn in the page as a row, so nothing is lost.
            if shape.inBar(r) {
                return .elsewhere
            }
            switch RowPressKind.of(r) {
            case .danger:
                return .ownSection
            case .choice, .quietPage, .quietAction, .quietRowDanger:
                return .inSection
            case .main, .second, .quietLink:
                return .alone
            }
        case let r as IphoneRow.Back:
            if let drawn = shape.back, drawn === r {
                return .elsewhere
            }
            return .alone
        case let r as IphoneRow.Ask:
            if let drawn = shape.over, drawn === r {
                return .elsewhere
            }
            // A question that asks for a sheet is drawn only in its sheet.
            if let drawn = shape.sheet, drawn === r {
                return .elsewhere
            }
            return .ownSection
        default:
            return .alone
        }
    }

    /// The rows of a page cut into blocks, top to bottom. A gap row and a title row start a new section: a small title is
    /// the header above the section's rows, a large one stands alone as a heading. A row that stands alone ends the
    /// section before it, so the rows after it start another. A danger press is a section of its own, under the header
    /// that opened it where no row came between. A question drawn in place is a section of its own too, so the rows after it start another. Lines that carry a tile and stand one after another are one grid of
    /// their tiles: the first ends the section before it, as a row that stands alone does, and the grid ends at the first
    /// row that is not one. The choices of one segmented choice, standing together, are one block in the same way: the
    /// first ends the section before it, and the block ends at the first row that is not a segment of the same choice.
    /// The title the bar shows is left out of the page, but the section or the grid before it still ends where it stood.
    /// Each block knows the space above it.
    static func blocks(_ rows: [IphoneRow], shape: RowShape) -> [RowBlock] {
        let inBar = RowBar.title(rows, shape: shape)
        var made: [RowBlock] = []
        var header: RowItem?
        var open: [RowItem] = []
        var grid: [RowItem] = []
        var segments: [RowItem] = []
        var segmentsOf: String?
        func closeGrid() {
            if !grid.isEmpty {
                made.append(RowBlock(id: "tiles." + grid[0].id, kind: .tiles(grid)))
            }
            grid = []
        }
        func closeSegments() {
            if let segmentsOf, !segments.isEmpty {
                made.append(RowBlock(id: "segments." + segmentsOf, kind: .segments(segmentsOf, segments)))
            }
            segments = []
            segmentsOf = nil
        }
        func close() {
            if header != nil || !open.isEmpty {
                let rowsOfSection = open.enumerated().map { index, item in
                    RowSectionRow(item: item, first: index == 0, inset: RowSections.inset(before: item.row))
                }
                let first = header?.id ?? open.first?.id ?? ""
                made.append(RowBlock(id: "section." + first, kind: .section(header: header, rows: rowsOfSection)))
            }
            header = nil
            open = []
        }
        // An empty list's diamond waits for the row after it: a quiet line there with no tile is its line, and the two
        // are one block.
        var emptyMark: RowItem?
        for item in RowItem.of(rows) {
            if let mark = emptyMark {
                emptyMark = nil
                if let line = item.row as? IphoneRow.Line, line.tile == nil, line.look == RowNames.lookQuiet {
                    made.append(RowBlock(id: "empty." + mark.id, kind: .empty(mark: mark, line: item)))
                    continue
                }
                made.append(RowBlock(id: "alone." + mark.id, kind: .alone(mark)))
            }
            if let mark = item.row as? IphoneRow.Mark, mark.variant == IphoneMarkVariant.empty {
                closeGrid()
                closeSegments()
                close()
                emptyMark = item
                continue
            }
            if let inBar, item.row === inBar {
                closeGrid()
                closeSegments()
                close()
                continue
            }
            // The search input that stands in the bar is drawn there by the system (`RowBarSearch`), never as a row; it
            // keeps its place and id in the list, so nothing around it moves.
            if let search = item.row as? IphoneRow.Input, search.inBar {
                continue
            }
            let placed = place(item.row, shape: shape)
            if placed != .tile {
                closeGrid()
            }
            let group = (item.row as? IphoneRow.Pick)?.segments
            if placed != .segment || group != segmentsOf {
                closeSegments()
            }
            switch placed {
            case .elsewhere:
                break
            case .inSection:
                open.append(item)
            case .ownSection:
                if !open.isEmpty {
                    close()
                }
                open.append(item)
                close()
            case .header:
                close()
                header = item
            case .alone:
                close()
                made.append(RowBlock(id: "alone." + item.id, kind: .alone(item)))
            case .gap:
                close()
                made.append(RowBlock(id: "gap." + item.id, kind: .gap(item)))
            case .tile:
                close()
                grid.append(item)
            case .segment:
                close()
                segmentsOf = group
                segments.append(item)
            }
        }
        if let mark = emptyMark {
            made.append(RowBlock(id: "alone." + mark.id, kind: .alone(mark)))
        }
        closeGrid()
        closeSegments()
        close()
        var index = 1
        while index < made.count {
            made[index].above = space(after: made[index - 1], before: made[index])
            index += 1
        }
        return made
    }

    /// The space between two blocks: none beside a gap, which is the space itself; a section's gap between two sections,
    /// where a grid of tiles counts as a section; a header's gap under a header with no rows of its own; and the space of
    /// a row that stands alone otherwise.
    static func space(after previous: RowBlock, before next: RowBlock) -> CGFloat {
        if previous.isGap || next.isGap {
            return 0
        }
        // An item page's head stands as far under the row before it as the page's top stands under the bar, and has the
        // head's space under it.
        if next.isPageHead {
            return RowLook.headerAbove
        }
        if previous.isPageHead {
            return RowLook.headerBelow
        }
        // The app's mark draws its own space above it but the page's top, which the page gives here as it does over a
        // first row; and it has the mark's space under it.
        if next.isBrandMark {
            return RowLook.pageTop
        }
        if previous.isBrandMark {
            return RowLook.markBelow
        }
        if previous.isSection && next.isSection {
            return RowLook.sectionGap
        }
        if previous.isHeaderOnly {
            return RowLook.headerGap
        }
        return RowLook.standAloneGap
    }

    /// Where the hairline above a row starts: after the tile where the row's first entry has one. A row led by a symbol
    /// has it start at its words instead, where it is drawn (`hairlineStart`).
    static func inset(before row: IphoneRow) -> CGFloat {
        if let many = row as? IphoneRow.Many, isTiled(many) {
            return RowLook.hairlineInsetAfterTile
        }
        return RowLook.hairlineInset
    }

    /// Whether a row of a section is led by a symbol in a column of its own: a press there is drawn as a row, led by
    /// its symbol where its look draws one and the system knows it.
    static func ledBySymbol(_ row: IphoneRow) -> Bool {
        guard let press = row as? IphoneRow.Press else {
            return false
        }
        return RowPressView.drawnSymbol(press.symbol, kind: RowPressKind.of(press)) != nil
    }

    /// Where the hairline above a row of a section starts, from the section's left edge: where the row's words start.
    /// A row led by a symbol has its words after the row's padding, the symbol's column (`symbolColumn`, as wide as the
    /// row draws it) and the gap; every other row keeps the start its block gave it (`inset`).
    static func hairlineStart(inset: CGFloat, symbolColumn: CGFloat?) -> CGFloat {
        guard let symbolColumn else {
            return inset
        }
        return RowLook.rowPadH + symbolColumn + RowLook.symbolGap
    }
}

/// One block of a page of rows, with the space above it.
struct RowBlock: Identifiable {
    enum Kind {
        /// Rows drawn together on one raised, rounded background, under the header that opened them where there is one.
        case section(header: RowItem?, rows: [RowSectionRow])
        /// A row that stands alone, with only the page's side margin.
        case alone(RowItem)
        /// The space a gap row opens between two sections.
        case gap(RowItem)
        /// Lines that carry a tile, drawn as one grid of their tiles with only the page's side margin.
        case tiles([RowItem])
        /// An empty list's diamond and the line after it, drawn as one centred block on no background.
        case empty(mark: RowItem, line: RowItem)
        /// The choices of one segmented choice (its id, then its choices), drawn as one segmented control on a clear row.
        case segments(String, [RowItem])
    }

    let id: String
    let kind: Kind
    var above: CGFloat = 0

    var isGap: Bool {
        if case .gap = kind {
            return true
        }
        return false
    }

    /// A section, a grid of tiles or a segmented choice, which has the space of a section above and under it.
    var isSection: Bool {
        if case .section = kind {
            return true
        }
        if case .tiles = kind {
            return true
        }
        if case .segments = kind {
            return true
        }
        return false
    }

    var isHeaderOnly: Bool {
        if case .section(let header, let rows) = kind {
            return header != nil && rows.isEmpty
        }
        return false
    }

    /// An item page's head standing alone (`IphoneRow.Header`; not a section's header).
    var isPageHead: Bool {
        if case .alone(let item) = kind {
            return item.row is IphoneRow.Header
        }
        return false
    }

    /// The app's mark standing alone (not an empty list's diamond).
    var isBrandMark: Bool {
        if case .alone(let item) = kind, let mark = item.row as? IphoneRow.Mark {
            return mark.variant != IphoneMarkVariant.empty
        }
        return false
    }
}

/// A row of a section: whether it is the section's first, which has no hairline above it, and where the hairline above
/// it starts.
struct RowSectionRow: Identifiable {
    let item: RowItem
    let first: Bool
    let inset: CGFloat

    var id: String {
        item.id
    }
}

/// One block of a page: a section, a row that stands alone, the space of a gap, or a grid of tiles. A text link that
/// stands alone is centred in the width of the page; the link itself keeps the width of its words, so its tap area does
/// not grow.
struct RowBlockView: View {
    let block: RowBlock
    let ctx: RowContext
    let desk: RowDesk

    var body: some View {
        switch block.kind {
        case .section(let header, let rows):
            RowSectionView(header: header, rows: rows, ctx: ctx, desk: desk)
        case .alone(let item):
            if let r = item.row as? IphoneRow.Press, RowPressKind.of(r) == .quietLink {
                RowView(row: item.row, ctx: ctx, desk: desk)
                    .frame(maxWidth: .infinity, minHeight: RowLook.rowMinHeight)
                    .id(item.id)
            } else {
                RowView(row: item.row, ctx: ctx, desk: desk)
                    .id(item.id)
            }
        case .gap(let item):
            RowView(row: item.row, ctx: ctx, desk: desk)
                .frame(height: RowLook.sectionGap)
                .id(item.id)
        case .tiles(let items):
            RowTileGrid(items: items)
        case .empty(let mark, let line):
            if let m = mark.row as? IphoneRow.Mark, let l = line.row as? IphoneRow.Line {
                RowEmptyMarkView(mark: m, line: l)
                    .id(block.id)
            }
        case .segments(let id, let items):
            RowSegmentsView(id: id, items: items, ctx: ctx, desk: desk)
        }
    }
}

/// A section: its header where it has one, then its rows on one raised, rounded background, with a hairline between two
/// rows. Each row gets the padding and the least height of a row; a list of entries pads its own entries, and a press
/// pads itself.
struct RowSectionView: View {
    let header: RowItem?
    let rows: [RowSectionRow]
    let ctx: RowContext
    let desk: RowDesk

    var body: some View {
        VStack(alignment: .leading, spacing: RowLook.headerGap) {
            if let header {
                RowView(row: header.row, ctx: ctx, desk: desk)
                    .padding(.horizontal, RowLook.rowPadH)
                    .id(header.id)
            }
            if !rows.isEmpty {
                VStack(alignment: .leading, spacing: 0) {
                    ForEach(rows) { row in
                        RowInSectionView(row: row, ctx: ctx, desk: desk)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(Palette.raised, in: RoundedRectangle(cornerRadius: RowLook.radius, style: .continuous))
            }
        }
    }
}

/// One row inside a section, with the hairline above it unless it is the section's first.
struct RowInSectionView: View {
    let row: RowSectionRow
    let ctx: RowContext
    let desk: RowDesk

    var body: some View {
        content
            .overlay(alignment: .top) {
                if !row.first {
                    RowSectionHairline(inset: row.inset, ledBySymbol: RowSections.ledBySymbol(row.item.row))
                        .dynamicTypeSize(RowLook.symbolSizes)
                }
            }
            .id(row.id)
    }

    /// A list of entries pads its own entries, and a press, a choice and a tick pad themselves so that a tap anywhere on
    /// their row reaches them; every other row gets the row's padding and least height here.
    @ViewBuilder private var content: some View {
        if row.item.row is IphoneRow.Many || row.item.row is IphoneRow.Press || row.item.row is IphoneRow.Pick || row.item.row is IphoneRow.Tick {
            RowView(row: row.item.row, ctx: ctx, desk: desk)
        } else {
            RowView(row: row.item.row, ctx: ctx, desk: desk)
                .padding(.vertical, RowLook.rowPadV)
                .padding(.horizontal, RowLook.rowPadH)
                .frame(maxWidth: .infinity, minHeight: RowLook.rowMinHeight, alignment: .leading)
        }
    }
}

/// The hairline above a row of a section, from where the row's words start (`RowSections.hairlineStart`) to the
/// section's right edge. Its caller draws it under `RowLook.symbolSizes`, as a row's symbol column is drawn, so that
/// the column read here is as wide as the row's.
struct RowSectionHairline: View {
    let inset: CGFloat
    let ledBySymbol: Bool
    @ScaledMetric(relativeTo: .body) private var symbolColumn: CGFloat = RowLook.symbolColumn

    var body: some View {
        Rectangle()
            .fill(Palette.edge)
            .frame(height: RowLook.sectionHairline)
            .padding(.leading, RowSections.hairlineStart(inset: inset, symbolColumn: ledBySymbol ? symbolColumn : nil))
            .accessibilityHidden(true)
    }
}
