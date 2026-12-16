import AndvariCore
import SwiftUI

// The head of an item's page: the tile of the item's kind, then the kind and vault line.

/// The measures of an item page's head: its tile at the default text size and the most it grows to (1.5 times, with
/// the body's text size), the size of a card's or a note's symbol on it, the space between the tile and the line, and
/// the space above the head and under it (the page puts both: the page's own top, 8, above a head that comes first).
extension RowLook {
    static let headerTile: CGFloat = 56
    static let headerTileCap: CGFloat = 84
    static let headerSymbol: CGFloat = 0.46
    static let headerTileGap: CGFloat = 12
    static let headerAbove: CGFloat = 8
    static let headerBelow: CGFloat = 16
}

/// An item page's head, on the page itself and not in a section: the tile of the item's kind at 56 points (the list's
/// tile scaled: a login's or a kindless item's initial, a card's or a note's symbol, in bright gold), then the line in
/// the subheadline's size, dim, centred on the tile's height. At the accessibility text sizes the tile grows up to 84
/// points and the line goes under it, at the start. The item's name is the bar's title, so the head does not say it.
/// A screen reader passes the tile by and hears the line once.
struct RowHeaderView: View {
    let row: IphoneRow.Header
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        Group {
            if typeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: RowLook.headerTileGap) {
                    tile
                    line
                }
            } else {
                HStack(alignment: .center, spacing: RowLook.headerTileGap) {
                    tile
                    line
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var tile: some View {
        ItemGlyph(name: row.initial, type: RowEntryKind.type(row.kind), base: RowLook.headerTile, cap: RowLook.headerTileCap, symbol: RowLook.headerSymbol)
    }

    private var line: some View {
        RowWords(text: row.line, font: .subheadline, color: Palette.inkDim)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityIdentifier(RowNames.id(row))
    }
}
