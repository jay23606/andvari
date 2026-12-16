import AndvariCore
import SwiftUI

/// One row that holds an ordered list of entries, however long, in a lazy stack: only the entries near the screen are
/// built, so hundreds of entries cost no more than a screenful. The entries are rows of the section the row stands in,
/// with a hairline between two of them. Each entry is a button with its title and, where there is one, its detail under
/// it; an entry that is not enabled is drawn faded and cannot be tapped. An entry is told apart by its row's id and its
/// own id, never by where it stands: that is its identity in the stack and its accessibility identifier,
/// `<row id>.<entry id>`, so a list built again with entries added, taken away or moved keeps each entry's identity and
/// its tap.
struct RowManyView: View {
    let row: IphoneRow.Many
    let ctx: RowContext
    @ObservedObject var desk: RowDesk

    var body: some View {
        let tiled = RowSections.isTiled(row)
        LazyVStack(alignment: .leading, spacing: 0) {
            ForEach(RowManyItem.of(row)) { item in
                RowEntryView(entry: item.entry, identifier: item.id, tiled: tiled, ctx: ctx, desk: desk)
                    .overlay(alignment: .top) {
                        if !item.first {
                            Rectangle()
                                .fill(Palette.edge)
                                .frame(height: RowLook.sectionHairline)
                                .padding(.leading, tiled ? RowLook.hairlineInsetAfterTile : RowLook.hairlineInset)
                                .accessibilityHidden(true)
                        }
                    }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(RowNames.id(row))
    }
}

/// An entry with its identity: the row's id and the entry's own id, joined by a full stop; and whether it is the list's
/// first entry, which has no hairline above it.
struct RowManyItem: Identifiable {
    let id: String
    let entry: IphoneEntry
    let first: Bool

    static func of(_ row: IphoneRow.Many) -> [RowManyItem] {
        let rowId = RowNames.id(row)
        return row.entries.enumerated().map { index, entry in
            RowManyItem(id: rowId + "." + entry.id, entry: entry, first: index == 0)
        }
    }
}

/// One entry of a long list, a row with the padding and the least height of a row. In a list of items (the vault's item
/// list, the Trash) it is the item's row: the tile of the item's kind (a login's initial on the gold-lit plate, a card's
/// or a note's symbol; an item of no kind its initial), then its name and, where there is one, its second line in a
/// monospaced type, cut in the middle where it is too long; that line (a username, an address, a card's mask) is an id
/// as a whole, breaks only where no character is added, and keeps a card's mask of bullets and last four digits
/// together. Each of the two takes one line, and up to two at the accessibility text sizes, where the tile is level with
/// the top of the name. In another list: its title, its detail under it where there is one (plain words), and a chevron
/// at the right. At the right, before the chevron, stand the entry's mark where it has one (short words, such as a
/// shared vault's name or a member's role, small and gold, at most 120 points wide and cut at their end) and, while a
/// save of it waits to be sent, the waiting symbol. At the accessibility text sizes the two stand on a line of their own
/// under the entry's words, and the mark may take that line's width.
///
/// A tap hands the entry's own tap to the shared code with no texts. An entry that does not act only says what it says:
/// it is no button, has no chevron, and its presses stand as rows of their own after it. Where the entry has spoken
/// words, a screen reader hears them in place of its second line; it hears the tile's kind as the entry's value, and the
/// waiting symbol as its own words.
///
/// An entry with a menu (its own presses) is a button that opens them, whether or not it acts: a tap opens the system's
/// dialog, titled always with the words the list gives for it (they name the entry), with the presses in the list's
/// order, a losing one marked destructive, one that may not be pressed drawn off, and the system's own Cancel, which
/// calls nothing; a long press opens the same presses as a context menu under the same title, with no preview of its
/// own and nothing else in it; a screen reader offers each press but a losing one as an action of the entry, named by the
/// press's words and the entry's title, and reaches a losing one through the dialog. Every one of these calls the press's own tap, with the texts it sends, as a row's press does:
/// a press that asks before it acts still asks, over the page. The entry's own tap is never called. The dialog closes
/// when the screen changes, when the entry's presses change, and when the app leaves the front; the list closes it as
/// well by no longer drawing the entry. The entry has no chevron: a dialog, not a page, follows the tap.
struct RowEntryView: View {
    let entry: IphoneEntry
    let identifier: String
    var tiled: Bool = false
    let ctx: RowContext
    @ObservedObject var desk: RowDesk
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.scenePhase) private var scenePhase
    /// Whether the dialog of the entry's menu is open.
    @State private var menuOpen = false

    var body: some View {
        // The closes stand outside the entry's branches, so the dialog closes too where its menu goes: it can never stay
        // asked for while the entry has no menu and open by itself when one comes back.
        entryBody
            .onChange(of: scenePhase) { _, now in
                if now != .active {
                    menuOpen = false
                }
            }
            .onChange(of: ctx.shape.key) { _, _ in
                menuOpen = false
            }
            .onChange(of: menuMark) { _, _ in
                menuOpen = false
            }
    }

    @ViewBuilder private var entryBody: some View {
        if !menu.isEmpty {
            Button {
                menuOpen = true
            } label: {
                content(chevron: false)
            }
            .buttonStyle(.plain)
            .disabled(!entry.enabled)
            .modifier(SpokenValue(words: entry.kindSaid.map { RowNames.words($0) }))
            .accessibilityIdentifier(identifier)
            .confirmationDialog(Text(verbatim: menuTitle), isPresented: $menuOpen, titleVisibility: .visible) {
                menuPresses
            }
            .contextMenu {
                Section {
                    menuPresses
                } header: {
                    Text(verbatim: menuTitle)
                }
            }
            .accessibilityActions {
                ForEach(menu.filter { RowEntryView.offeredAsAction($0.style) }, id: \.id) { press in
                    Button {
                        desk.press(press, shape: ctx.shape)
                    } label: {
                        Text(verbatim: RowNames.words(press.label) + ", " + RowNames.words(entry.title))
                    }
                }
            }
        } else if entry.acts {
            Button {
                RowNames.press(entry.tap, typed: [:])
            } label: {
                content(chevron: !tiled)
            }
            .buttonStyle(.plain)
            .disabled(!entry.enabled)
            .modifier(SpokenValue(words: entry.kindSaid.map { RowNames.words($0) }))
            .accessibilityIdentifier(identifier)
        } else {
            content(chevron: false)
                .accessibilityElement(children: .combine)
                .modifier(SpokenValue(words: entry.kindSaid.map { RowNames.words($0) }))
                .accessibilityIdentifier(identifier)
        }
    }

    /// The entry's menu: its presses in the list's order; none where it has no menu.
    private var menu: [IphoneRow.Press] {
        entry.menu
    }

    /// Whether a press of the menu of the style [style] is offered to a screen reader as an action of the entry: every
    /// press but a losing one (DANGER), which is reached only through the dialog the entry's own activation opens, so
    /// that the dialog is its one step on every road.
    static func offeredAsAction(_ style: IphonePressStyle) -> Bool {
        style != RowNames.styleDanger
    }

    /// The title of the entry's dialog and context menu: the words the list gives for it (the entry's own title, which
    /// names the entry), else the entry's title.
    private var menuTitle: String {
        entry.menuTitle.map { RowNames.words($0) } ?? RowNames.words(entry.title)
    }

    /// What the open dialog was drawn from: each press's id and whether it may be pressed. A change closes the dialog,
    /// so it never stands with presses the newest list no longer offers.
    private var menuMark: [String] {
        menu.map { RowNames.id($0) + (desk.canPress($0, shape: ctx.shape) ? "|on" : "|off") }
    }

    /// The menu's presses as buttons, the same in the dialog and the context menu: the press's words, destructive where
    /// it loses something, drawn off where it may not be pressed, and calling its own tap.
    @ViewBuilder private var menuPresses: some View {
        ForEach(menu, id: \.id) { press in
            Button(role: RowListView.role(of: press, otherwise: nil)) {
                desk.press(press, shape: ctx.shape)
            } label: {
                Text(verbatim: RowNames.words(press.label))
            }
            .disabled(!desk.canPress(press, shape: ctx.shape))
            .accessibilityIdentifier(RowNames.id(press))
        }
    }

    /// The entry's row: its tile where the list has tiles, its words, its mark and waiting symbol, and its chevron where
    /// [chevron].
    private func content(chevron: Bool) -> some View {
        HStack(alignment: tiled && typeSize.isAccessibilitySize ? .top : .center, spacing: RowLook.entryTileGap) {
            if tiled {
                ItemGlyph(name: RowNames.words(entry.title), type: RowEntryKind.type(entry))
            }
            words
                .frame(maxWidth: .infinity, alignment: .leading)
            trailing
            if chevron {
                Image(systemName: "chevron.forward")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(Palette.inkFaint)
                    .accessibilityHidden(true)
            }
        }
        .padding(.vertical, RowLook.rowPadV)
        .padding(.horizontal, RowLook.rowPadH)
        .frame(maxWidth: .infinity, minHeight: RowLook.rowMinHeight, alignment: .leading)
        .contentShape(Rectangle())
        .opacity(entry.enabled ? 1 : 0.5)
    }

    /// The entry's mark and its waiting symbol at the right of the row, each where it has one. At the accessibility text
    /// sizes they stand under the entry's words instead (`below`), so that the name keeps the row's width.
    @ViewBuilder private var trailing: some View {
        if !typeSize.isAccessibilitySize {
            if let mark = entry.mark {
                RowWidthCap(most: RowLook.entryMarkWidth) {
                    markWords(mark)
                        .lineLimit(1)
                }
            }
            waitingSymbol
        }
    }

    /// At the accessibility text sizes: the entry's mark and its waiting symbol on a line of their own under its words,
    /// the mark no longer held to 120 points, on up to two lines.
    @ViewBuilder private var below: some View {
        if typeSize.isAccessibilitySize && (entry.mark != nil || entry.waiting) {
            HStack(alignment: .center, spacing: 8) {
                if let mark = entry.mark {
                    markWords(mark)
                        .lineLimit(2)
                }
                waitingSymbol
            }
        }
    }

    private func markWords(_ mark: IphoneText) -> some View {
        RowWords(text: mark, font: .caption, color: Palette.goldText)
            .truncationMode(.tail)
    }

    @ViewBuilder private var waitingSymbol: some View {
        if entry.waiting {
            Image(systemName: "arrow.up.circle")
                .font(.body)
                .foregroundStyle(Palette.inkFaint)
                .accessibilityLabel(entry.waitingSaid.map { RowNames.words($0) } ?? "")
        }
    }

    @ViewBuilder private var words: some View {
        if tiled {
            VStack(alignment: .leading, spacing: RowLook.entryLineGap) {
                RowWords(text: entry.title, font: .body.weight(.semibold), color: Palette.ink)
                    .lineLimit(typeSize.isAccessibilitySize ? 2 : 1)
                if let detail = entry.detail {
                    RowIdWords(text: detail, face: IdFace(style: .footnote, mono: true), font: .footnote.monospaced(), color: Palette.inkDim, whole: true, spoken: entry.spoken.map { RowNames.words($0) })
                        .lineLimit(typeSize.isAccessibilitySize ? 2 : 1)
                        .truncationMode(.middle)
                }
                below
            }
        } else {
            VStack(alignment: .leading, spacing: 3) {
                RowWords(text: entry.title, font: .body, color: Palette.ink)
                if let detail = entry.detail {
                    RowWords(text: detail, font: .footnote, color: Palette.inkDim)
                        .modifier(SpokenLabel(words: entry.spoken.map { RowNames.words($0) }))
                }
                below
            }
        }
    }
}

/// The widest an entry's mark may be before its words are cut at their end.
extension RowLook {
    static let entryMarkWidth: CGFloat = 120
}

/// Its one view at the width it wants, but never wider than [most]: a line of words is cut where it would be wider,
/// and a short one keeps its own width, leaving the rest to the views beside it.
struct RowWidthCap: Layout {
    let most: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard let view = subviews.first else { return .zero }
        let wanted = view.sizeThatFits(.unspecified).width
        let width = min(wanted, most, proposal.width ?? .infinity)
        return view.sizeThatFits(ProposedViewSize(width: width, height: proposal.height))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        subviews.first?.place(at: CGPoint(x: bounds.minX, y: bounds.midY), anchor: .leading, proposal: ProposedViewSize(width: bounds.width, height: bounds.height))
    }
}

/// What an entry's or a page head's tile shows, as the tile's own names: a card's symbol, a note's symbol, or the
/// initial (a login, or an item of no kind).
enum RowEntryKind {
    static func type(_ kind: IphoneEntryKind) -> String {
        if kind == IphoneEntryKind.card {
            return "card"
        }
        if kind == IphoneEntryKind.note {
            return "note"
        }
        return ""
    }

    static func type(_ entry: IphoneEntry) -> String {
        type(entry.kind)
    }
}

/// A screen reader's value for an element, set only where there are words for it; with none, the element is read as it
/// would be without this modifier.
struct SpokenValue: ViewModifier {
    let words: String?

    @ViewBuilder
    func body(content: Content) -> some View {
        if let words {
            content.accessibilityValue(words)
        } else {
            content
        }
    }
}
