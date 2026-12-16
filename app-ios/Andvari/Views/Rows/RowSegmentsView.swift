import AndvariCore
import SwiftUI

/// A segmented choice (`IphoneRow.Pick.segments`): its two to four choices as one segmented control on a clear row,
/// with the page's side margin and no background of its own, under the id of the segmented choice. Each segment says
/// its choice's words; the chosen one is selected; choosing another segment calls that choice's own tap, and the next
/// list shows it chosen. A choice that is already chosen calls nothing. The control is drawn off where no choice is
/// enabled (the shared code enables a choice's segments alike).
///
/// Where the segments' words do not fit the page's width whole (at the largest text sizes), the choices are drawn as
/// the rows of a section instead, each a choice among several with its check mark ([RowPickView]), under their own ids:
/// a segment's words are never cut.
struct RowSegmentsView: View {
    let id: String
    let items: [RowItem]
    let ctx: RowContext
    let desk: RowDesk

    private var picks: [IphoneRow.Pick] {
        items.compactMap { $0.row as? IphoneRow.Pick }
    }

    var body: some View {
        ViewThatFits(in: .horizontal) {
            Picker(selection: selection) {
                ForEach(picks, id: \.id) { pick in
                    Text(verbatim: RowNames.words(pick.label))
                        .tag(pick.id)
                }
            } label: {
                EmptyView()
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            .disabled(!picks.contains { $0.enabled })
            .accessibilityIdentifier(id)
            RowSectionView(header: nil, rows: rows, ctx: ctx, desk: desk)
        }
        .id(id)
    }

    /// The choices as the rows of a section, for words that do not fit the control.
    private var rows: [RowSectionRow] {
        items.enumerated().map { index, item in
            RowSectionRow(item: item, first: index == 0, inset: RowSections.inset(before: item.row))
        }
    }

    /// The chosen choice's id; a choice of another segment calls that choice's tap, once, where it is enabled.
    private var selection: Binding<String> {
        Binding(
            get: { picks.first { $0.chosen }?.id ?? "" },
            set: { chosen in
                guard let pick = picks.first(where: { $0.id == chosen }), pick.enabled, !pick.chosen else {
                    return
                }
                RowNames.press(pick.tap, typed: [:])
            }
        )
    }
}
