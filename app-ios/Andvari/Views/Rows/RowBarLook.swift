import AndvariCore
import SwiftUI
import UIKit

// The page's bar: a page reached by Back shows its title in the bar's middle instead of in the page, and a press of the
// list that says it stands in the bar is drawn there, at the edge it names.

/// Which title row of a page stands in the bar.
enum RowBar {
    /// The page's first title that is not small, on a page whose way back is drawn in the bar; none on a page without
    /// one, whose titles all stay in the page. A small title is a section's header and never moves.
    static func title(_ rows: [IphoneRow], shape: RowShape) -> IphoneRow.Title? {
        guard shape.back != nil else { return nil }
        for row in rows {
            if let title = row as? IphoneRow.Title, !title.small {
                return title
            }
        }
        return nil
    }
}

/// The title in the bar's middle: one line, cut at its end, in the serif of the bar's titles. It keeps the title row's
/// id, its words as its label and its header trait, so it is found and heard as the row was; the row itself is left out
/// of the page, so a screen reader meets it once. At the largest text sizes, where the bar keeps its own size and the
/// title is cut, a long press on it shows the whole title in the system's large content viewer.
struct RowBarTitleView: View {
    let row: IphoneRow.Title

    var body: some View {
        RowWords(text: row.text, font: .system(.headline, design: .serif).weight(.semibold))
            .lineLimit(1)
            .truncationMode(.tail)
            .accessibilityAddTraits(.isHeader)
            .accessibilityShowsLargeContentViewer {
                Text(verbatim: RowNames.words(row.text))
            }
            .accessibilityIdentifier(RowNames.id(row))
    }
}

/// A press that stands in the bar: its system symbol, in the bar's tint and at the size the system gives a bar item,
/// with its words as what a screen reader reads. While it is busy a spinner stands in the symbol's place. Where the row
/// has no symbol, or the system knows none of that name, its words stand there instead, so a press is never invisible.
/// It is enabled and pressed as a press in the rows is. A press drawn as its words for its role (Cancel, Save, Done,
/// Edit) has its words in the system's own look for the place its role gives it. A press that carries a menu is the
/// system's menu of its items: its own tap does nothing, and each item presses as a row of the list does.
struct RowBarPressView: View {
    let row: IphoneRow.Press
    let shape: RowShape
    @ObservedObject var desk: RowDesk
    /// VoiceOver's focus on the list's presses, where the list's view keeps one (`RowVoiceOverTarget`).
    var spoken: AccessibilityFocusState<String?>.Binding? = nil

    var body: some View {
        if row.menu.isEmpty {
            Button {
                desk.press(row, shape: shape)
            } label: {
                face
            }
            .disabled(!desk.canPress(row, shape: shape))
            .accessibilityLabel(Text(verbatim: RowNames.words(row.label)))
            .accessibilityIdentifier(RowNames.id(row))
            .modifier(RowSpokenFocus(focus: spoken, id: RowNames.id(row)))
        } else {
            // The menu's items are read from this drawing's row, which the list's view reads from the newest list at
            // every drawing: an item never presses with a tap of a list drawn before.
            Menu {
                ForEach(RowItem.of(row.menu)) { item in
                    RowBarMenuItemView(row: item.row, shape: shape, desk: desk)
                }
            } label: {
                face
            }
            .disabled(!desk.canPress(row, shape: shape))
            .accessibilityLabel(Text(verbatim: RowNames.words(row.label)))
            .accessibilityIdentifier(RowNames.id(row))
            .modifier(RowSpokenFocus(focus: spoken, id: RowNames.id(row)))
        }
    }

    @ViewBuilder
    private var face: some View {
        if row.busy {
            ProgressView()
        } else if row.barRole != nil {
            // The words alone, with no font or colour of their own, so the system draws them as its role's action: a
            // confirmation in bold, the others in the regular weight, in the bar's tint.
            Text(verbatim: RowNames.words(row.label))
        } else if let symbol = RowBarPressView.known(row.symbol) {
            Image(systemName: symbol)
        } else {
            RowWords(text: row.label, font: .body, color: Palette.goldText)
        }
    }

    /// The symbol's name where the system knows a symbol of that name; nil for none, an empty one or an unknown one.
    static func known(_ symbol: String?) -> String? {
        guard let symbol, !symbol.isEmpty, UIImage(systemName: symbol) != nil else { return nil }
        return symbol
    }
}

/// One item of a bar press's menu, as the system's menu draws it: a press is a button with its words and its symbol; a
/// choice among several carries the system's check mark while it is the chosen one, and its second line under its
/// words; a gap is the line that parts two groups. Each press acts through the desk and each choice through its own
/// tap, the same roads as a press and a choice in the rows; one that may not be pressed is drawn off.
struct RowBarMenuItemView: View {
    let row: IphoneRow
    let shape: RowShape
    @ObservedObject var desk: RowDesk

    var body: some View {
        switch row {
        case let press as IphoneRow.Press:
            Button {
                desk.press(press, shape: shape)
            } label: {
                if let symbol = RowBarPressView.known(press.symbol) {
                    Label(RowNames.words(press.label), systemImage: symbol)
                } else {
                    Text(verbatim: RowNames.words(press.label))
                }
            }
            .disabled(!desk.canPress(press, shape: shape))
            .accessibilityIdentifier(RowNames.id(press))
        case let pick as IphoneRow.Pick:
            Toggle(isOn: Binding(get: { pick.chosen }, set: { _ in RowNames.press(pick.tap, typed: [:]) })) {
                Text(verbatim: RowNames.words(pick.label))
                if let detail = pick.detail {
                    Text(verbatim: RowNames.words(detail))
                }
            }
            .disabled(!pick.enabled)
            .accessibilityIdentifier(RowNames.id(pick))
        case is IphoneRow.Gap:
            Divider()
        default:
            EmptyView()
        }
    }
}
