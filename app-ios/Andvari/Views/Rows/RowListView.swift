import AndvariCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Any list of rows of the shared code, drawn from top to bottom in a scroll view, cut into sections as `RowSections`
/// tells. The list decides everything: which
/// row shows, its words, whether a press is enabled. This view keeps only what a person types, the focus, and a file
/// waiting to be saved, and obeys the list's own properties: centred rows on a first screen, a refused way back, and a
/// screen that does not dim. A copy that the list hands over after its ask is written to the pasteboard when the list's
/// clip mark changes, and kept nowhere. A new screen key forgets every typed text and tells a screen reader that the screen
/// changed. A new page mark shows the new page from its top and takes the focus away, and a page that comes back after
/// a press of the list left it sends VoiceOver back to that press (`RowVoiceOverTarget`). A search field that takes the
/// focus is brought to the top of the shown part; a focused field that the list empties gives the focus up. A status
/// line of the list (one with an announce key) is said by a screen reader once per appearance, politely. A list drawn in
/// a sheet (`RowSheetHost`) cannot be swiped away: a swipe down runs the sheet's own way out instead.
///
/// Where `frozen` is set, the list is a sheet's base, drawn under the sheet as it is and inert to every input
/// (`RowInert`): its rows and its bar take no touch, pointer or keyboard focus and are hidden from a screen reader, it
/// asks nothing, takes no file, says no status line and leaves the screen's dimming to the sheet's list.
struct RowListView: View {
    let list: IphoneRowList
    let screens: IphoneScreens
    var frozen = false
    @StateObject private var desk = RowDesk()
    @FocusState private var focused: String?
    /// VoiceOver's focus on the list's presses: set only where a page comes back to the press that left it.
    @AccessibilityFocusState private var spoken: String?
    @Environment(\.openURL) private var openURL

    /// The identity of the scroll view's whole content, the same at every drawing: the place a new page is shown from.
    private enum Anchor: Hashable {
        case top
    }

    var body: some View {
        let shape = RowShape(list)
        let ctx = RowContext(shape: shape, screens: screens, focus: $focused, spoken: $spoken)
        let barTitle = RowBar.title(list.rows, shape: shape)
        NavigationStack {
            GeometryReader { geometry in
                ScrollViewReader { scroller in
                    ScrollView {
                        VStack(alignment: .leading, spacing: 0) {
                            // The rows cut into sections; each row keeps its own id, the same at every drawing: what the
                            // reader scrolls a row to by.
                            ForEach(RowSections.blocks(list.rows, shape: shape)) { block in
                                RowBlockView(block: block, ctx: ctx, desk: desk)
                                    .padding(.top, block.above)
                            }
                        }
                        .padding(.horizontal, RowLook.sideMargin)
                        .padding(.top, RowLook.pageTop)
                        .padding(.bottom, RowLook.pageBottom)
                        .frame(
                            maxWidth: .infinity,
                            minHeight: list.centred ? geometry.size.height : 0,
                            alignment: list.centred ? .center : .top
                        )
                        .id(Anchor.top)
                    }
                    .scrollDismissesKeyboard(.interactively)
                    // A list with a pull: pulled down, the shared code's run starts and the spinner stays until its done
                    // signal, which comes exactly once whatever the run's end. A frozen base offers no pull at all.
                    .modifier(RowPull(refresh: frozen ? nil : list.refresh))
                    // On the scroll view, not on the view that carries the sheet for saving a file: two system file sheets on
                    // one view can keep each other from showing.
                    .fileImporter(
                        isPresented: Binding(get: { desk.fileAsker != nil }, set: { shown in
                            if !shown {
                                desk.closeAsker()
                            }
                        }),
                        allowedContentTypes: [.item]
                    ) { result in
                        // The tap is taken from the desk, so the answer reaches it whether the chooser's closing or its answer comes first.
                        if let asker = desk.takeAsker() {
                            RowListView.answer(asker, result)
                        }
                    }
                    // Another page: shown from its top, at once, never left at the offset of the page before, and with no
                    // field focused, so the keyboard goes away with the page it was raised on. The mark stays the same
                    // while one page is typed into or drawn again, so this runs once per new page.
                    .onChange(of: list.pageMark) { _, _ in
                        focused = nil
                        scroller.scrollTo(Anchor.top, anchor: .top)
                    }
                    // The focus arrives at a search field of the list: its row goes to the top of the shown part, so what
                    // it finds below it has the room above the keyboard. Only when the focus moves to it, never while
                    // it is typed into; every other field keeps the system's own scrolling to a focused field.
                    .onChange(of: focused) { _, now in
                        if let now, RowListView.isSearch(now, in: list.rows) {
                            scroller.scrollTo(now, anchor: .top)
                        }
                    }
                }
            }
            .background(TreasuryBackground())
            // The list's search input that stands in the bar: drawn by the system under the bar, typed into as the row.
            // In a frozen base it is drawn empty and takes nothing typed.
            .modifier(RowBarSearch(row: RowListView.barSearch(in: list.rows), shape: shape, desk: desk, screens: screens, frozen: frozen))
            .navigationBarTitleDisplayMode(.inline)
            .navigationBarBackButtonHidden(true)
            .toolbar {
                // The way back where the page has one, then each press that stands at the bar's leading edge.
                // On a page with neither, the item holds nothing.
                ToolbarItem(placement: .topBarLeading) {
                    if shape.systemBack != nil || !shape.barLeading.isEmpty {
                        HStack {
                            if let back = shape.systemBack {
                                RowBackView(row: back)
                            }
                            ForEach(shape.barLeading, id: \.id) { press in
                                RowBarPressView(row: press, shape: shape, desk: desk, spoken: $spoken)
                            }
                        }
                        .modifier(RowInert(on: frozen))
                    }
                }
                // Each press that stands at the bar's trailing edge, in the list's order. While a sync runs, the sync
                // mark stands first, in the place of the list's Sync now press (which the list leaves out then), so the
                // bar does not shift; a screen reader hears it as the list's words for it. A frozen base draws no mark.
                ToolbarItemGroup(placement: .topBarTrailing) {
                    if list.syncing && !frozen {
                        ProgressView()
                            .accessibilityElement(children: .ignore)
                            .accessibilityLabel(Text(verbatim: list.syncingSaid.map { RowNames.words($0) } ?? ""))
                            .accessibilityIdentifier("vault.syncing")
                    }
                    ForEach(shape.barTrailing, id: \.id) { press in
                        RowBarPressView(row: press, shape: shape, desk: desk, spoken: $spoken)
                            .modifier(RowInert(on: frozen))
                    }
                }
                // The presses drawn as their words, each where the system puts its role: Cancel as the cancellation
                // action, Save and Done as the confirmation action, Edit as the primary action. A sheet's way out stands
                // the same way, Cancel as the cancellation action and Done as the confirmation action, alone on its
                // edge. On a page without one, its item holds nothing.
                ToolbarItem(placement: .cancellationAction) {
                    if let press = shape.barCancel {
                        RowBarPressView(row: press, shape: shape, desk: desk, spoken: $spoken)
                            .modifier(RowInert(on: frozen))
                    } else if let back = shape.backCancel {
                        RowBackView(row: back)
                            .modifier(RowInert(on: frozen))
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if let press = shape.barConfirm {
                        RowBarPressView(row: press, shape: shape, desk: desk, spoken: $spoken)
                            .modifier(RowInert(on: frozen))
                    } else if let back = shape.backConfirm {
                        RowBackView(row: back)
                            .modifier(RowInert(on: frozen))
                    }
                }
                ToolbarItem(placement: .primaryAction) {
                    if let press = shape.barPrimary {
                        RowBarPressView(row: press, shape: shape, desk: desk, spoken: $spoken)
                            .modifier(RowInert(on: frozen))
                    }
                }
                // A page reached by Back shows its title here, in the bar's middle, and not in the page.
                ToolbarItem(placement: .principal) {
                    if let barTitle {
                        RowBarTitleView(row: barTitle)
                            .modifier(RowInert(on: frozen))
                    }
                }
            }
            .toolbarBackground(Palette.background, for: .navigationBar)
        }
        .modifier(RowInert(on: frozen))
        .tint(Palette.goldText)
        // A list drawn in a sheet is never swiped away by the swipe alone: the sheet's swipe runs its way out.
        .interactiveDismissDisabled(list.backRefused || RowNames.sheet(list) != nil)
        .alert(
            Text(verbatim: shape.over.map { RowNames.words($0.question) } ?? ""),
            isPresented: Binding(get: { !frozen && shape.over != nil }, set: { _ in }),
            presenting: shape.over
        ) { ask in
            Button(role: RowListView.role(of: ask.no, otherwise: .cancel)) {
                desk.press(ask.no, shape: shape)
            } label: {
                Text(verbatim: RowNames.words(ask.no.label))
            }
            .accessibilityIdentifier(RowNames.id(ask.no))
            Button(role: RowListView.role(of: ask.yes, otherwise: nil)) {
                desk.press(ask.yes, shape: shape)
            } label: {
                Text(verbatim: RowNames.words(ask.yes.label))
            }
            .accessibilityIdentifier(RowNames.id(ask.yes))
            // A press in the question's body (moving everything out before a member is removed) is one more answer of
            // the alert, as the question drawn in place offered it: its own words, its own tap, never a default action.
            ForEach(RowListView.bodyPresses(of: ask), id: \.id) { press in
                Button(role: RowListView.role(of: press, otherwise: nil)) {
                    desk.press(press, shape: shape)
                } label: {
                    Text(verbatim: RowNames.words(press.label))
                }
                .disabled(!desk.canPress(press, shape: shape))
                .accessibilityIdentifier(RowNames.id(press))
            }
        } message: { ask in
            Text(verbatim: RowListView.message(of: ask))
        }
        // A question over the screen that asks for a sheet: up while its row stands in the newest list, and closed by
        // that alone (a yes, a cancel, a lock, a sign-out). The person cannot swipe it away.
        .sheet(isPresented: Binding(get: { !frozen && shape.sheet != nil }, set: { _ in })) {
            if let ask = shape.sheet {
                RowAskSheet(row: ask, ctx: ctx, desk: desk)
            }
        }
        .fileExporter(
            isPresented: Binding(get: { desk.fileToSave != nil }, set: { shown in
                if !shown {
                    desk.closeSaving()
                }
            }),
            document: desk.fileToSave.map { MemoryFile(data: $0.data) },
            contentTypes: [.data],
            defaultFilename: desk.fileToSave?.name,
            onCompletion: { result in
                // The exporter writes the bytes to a file of its own for the system's sheet; none is left behind.
                TemporaryFiles.clear()
                switch result {
                case .success(let url):
                    desk.takeSaving()?.made.saved(name: url.lastPathComponent)
                case .failure:
                    desk.takeSaving()?.made.notSaved()
                }
            },
            onCancellation: {
                TemporaryFiles.clear()
                desk.takeSaving()?.made.notSaved()
            }
        )
        // A frozen base runs none of these: it asks for no start text and takes no file, it leaves the screen's dimming
        // to the sheet's list, and it says nothing to a screen reader.
        .onAppear {
            if frozen { return }
            UIApplication.shared.isIdleTimerDisabled = list.keepAwake
            desk.opener = openURL
            desk.keep(shape)
            desk.takeFile(list)
            desk.takeClip(list)
        }
        .onDisappear {
            if frozen { return }
            UIApplication.shared.isIdleTimerDisabled = false
        }
        .onChange(of: list.keepAwake) { _, awake in
            if frozen { return }
            UIApplication.shared.isIdleTimerDisabled = awake
        }
        .onChange(of: list.screenKey) { _, _ in
            if frozen { return }
            focused = nil
            UIAccessibility.post(notification: .screenChanged, argument: nil)
        }
        // A page that a press of this list left comes back: VoiceOver goes back to that press, after the screen-changed
        // notice above where the screen changed too. A new page keeps the screen reader's own way.
        .onChange(of: RowListView.page(list)) { before, now in
            if frozen { return }
            if case .press(let id) = desk.voiceOver.change(from: before, to: now, drawn: Set(shape.presses.keys)) {
                // Half a second: later than the notice's own move and a closing question's return of the focus, which would win.
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) {
                    spoken = id
                }
            }
        }
        // VoiceOver moves to another element of the page: a press it left there did not lead away from the page.
        .onChange(of: spoken) { _, now in
            if frozen { return }
            desk.voiceOver.heard(now, on: list.pageMark)
        }
        .onChange(of: shape.signature) { _, _ in
            if frozen { return }
            desk.keep(shape)
        }
        // A status line is said once per appearance, at its first drawing and when its key changes; a drawing that
        // keeps its key says nothing, and the desk forgets a line the list no longer has.
        .onChange(of: shape.statuses, initial: true) { _, now in
            if frozen { return }
            desk.speak(now)
        }
        // The list emptied the focused field (its reset number went up under the same key): the focus is given up, so
        // the keyboard does not stay over the page. A move of the focus to another field changes the id, not this.
        .onChange(of: RowListView.focusedReset(focused, shape)) { before, now in
            if let before, let now, before.key == now.key, before.id == now.id, before.reset != now.reset {
                focused = nil
            }
        }
        .onChange(of: RowNames.fileMark(list)) { _, _ in
            if frozen { return }
            desk.takeFile(list)
        }
        // A copy of a stored secret answered through the ask: its clip is taken once and written to the pasteboard. A
        // frozen base takes none: only the live list on show writes a copy.
        .onChange(of: RowNames.clipMark(list)) { _, _ in
            if frozen { return }
            desk.takeClip(list)
        }
    }

    /// What the chooser of a press that asks a file came to, handed to its tap: the file's size first, and too large
    /// without reading it when it is over the press's room; else its bytes, one past the room at most, handed on once
    /// and kept nowhere here. The security-scoped access is ended in every case. A cancelled chooser answers nothing;
    /// any other failure answers that the file was not read.
    static func answer(_ tap: IphoneTap, _ result: Result<URL, Error>) {
        let url: URL
        switch result {
        case .success(let chosen):
            url = chosen
        case .failure(let error):
            if (error as? CocoaError)?.code == .userCancelled {
                return
            }
            RowNames.fileNotRead(tap)
            return
        }
        let scoped = url.startAccessingSecurityScopedResource()
        defer {
            if scoped {
                url.stopAccessingSecurityScopedResource()
            }
        }
        let room = RowNames.fileRoom(tap)
        do {
            if let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize, Int64(size) > room {
                RowNames.fileTooLarge(tap, size: Int64(size))
                return
            }
            let handle = try FileHandle(forReadingFrom: url)
            defer {
                try? handle.close()
            }
            var data = try handle.read(upToCount: Int(min(room, Int64(Int32.max))) + 1) ?? Data()
            RowNames.fileChosen(tap, name: url.lastPathComponent, data: data)
            data.resetBytes(in: 0..<data.count)
        } catch {
            RowNames.fileNotRead(tap)
        }
    }

    /// The page on show, for where VoiceOver goes (`RowVoiceOverTarget`): the list's screen key, its page mark and the
    /// key of its sheet.
    static func page(_ list: IphoneRowList) -> RowVoiceOverTarget.Page {
        RowVoiceOverTarget.Page(key: list.screenKey, mark: list.pageMark, sheet: RowNames.sheet(list))
    }

    /// The focused input with the list's key and the reset number the list gives it now; nothing while no input of the
    /// list holds the focus.
    struct FocusedReset: Equatable {
        let key: String
        let id: String
        let reset: Int32
    }

    static func focusedReset(_ focused: String?, _ shape: RowShape) -> FocusedReset? {
        guard let id = focused, let reset = shape.resets[id] else { return nil }
        return FocusedReset(key: shape.key, id: id, reset: reset)
    }

    /// Whether `id` names an input of the search kind among the list's own rows, the rows the scroll view finds by id.
    /// The list's search input that stands in the bar (`inBar`), where it has one: it is drawn there, never as a row.
    static func barSearch(in rows: [IphoneRow]) -> IphoneRow.Input? {
        rows.lazy.compactMap { $0 as? IphoneRow.Input }.first { $0.inBar }
    }

    static func isSearch(_ id: String, in rows: [IphoneRow]) -> Bool {
        rows.contains { row in
            guard let input = row as? IphoneRow.Input else { return false }
            return RowNames.id(input) == id && input.kind == RowNames.kindSearch
        }
    }

    /// The role of an answer of the iPhone's own question: a danger press is destructive.
    static func role(of press: IphoneRow.Press, otherwise: ButtonRole?) -> ButtonRole? {
        press.style == RowNames.styleDanger ? ButtonRole.destructive : otherwise
    }

    /// The presses of a question's body, in its order: each is one more answer of the alert over the screen.
    static func bodyPresses(of ask: IphoneRow.Ask) -> [IphoneRow.Press] {
        ask.body.compactMap { $0 as? IphoneRow.Press }
    }

    /// The words of a question over the screen's body: the alert's message holds words only, so the lines and notices of
    /// the body are its message, one to a line; a press of the body is an answer of its own (`bodyPresses`).
    static func message(of ask: IphoneRow.Ask) -> String {
        var lines: [String] = []
        for row in ask.body {
            if let line = row as? IphoneRow.Line {
                lines.append(RowNames.words(line.text))
            } else if let notice = row as? IphoneRow.Notice {
                lines.append(RowNames.words(notice.text))
            }
        }
        return lines.joined(separator: "\n")
    }
}

/// A question over the screen that asks for a sheet, drawn as a sheet over the page: the question, its body's rows and
/// its two answers as a question in place draws them, with the list's own context and desk, so its field, its eye and
/// its presses work as on a page. It sits on the page's background with a section's padding, has no drag bar and no
/// close mark, and cannot be swiped away: Cancel is the way out. It is only as tall as its content; content taller
/// than the screen takes the sheet's full height and scrolls. The privacy cover hides it, as it hides the app's other
/// sheets, which sit above the root's cover. Its field has the sheet's own focus, not the page's; the keyboard opens
/// when the person taps the field.
struct RowAskSheet: View {
    let row: IphoneRow.Ask
    let ctx: RowContext
    let desk: RowDesk
    /// The height of the content as last laid out; nothing until its first layout.
    @State private var height: CGFloat = 0
    @FocusState private var focused: String?

    var body: some View {
        ScrollView {
            RowAskView(row: row, ctx: RowContext(shape: ctx.shape, screens: ctx.screens, focus: $focused), desk: desk)
                .padding(.vertical, RowLook.rowPadV)
                .padding(.horizontal, RowLook.rowPadH)
                .background {
                    GeometryReader { geometry in
                        Color.clear
                            .onAppear {
                                height = geometry.size.height
                            }
                            .onChange(of: geometry.size.height) { _, now in
                                height = now
                            }
                    }
                }
        }
        .background(TreasuryBackground())
        // The list's own tint: the list sets it inside the modifier that presents this sheet, so the sheet does not take it.
        .tint(Palette.goldText)
        .presentationDetents(height > 0 ? [.height(height)] : [.large])
        .presentationDragIndicator(.hidden)
        .interactiveDismissDisabled()
        .privacyShield()
    }
}

/// One row, drawn by the view of its kind. A kind this build does not know is drawn as a marked line with its class
/// name and id. The way back is drawn in the bar and a question over the screen by the list, so neither is drawn here.
struct RowView: View {
    let row: IphoneRow
    let ctx: RowContext
    let desk: RowDesk

    var body: some View {
        switch row {
        case let r as IphoneRow.Title:
            RowTitleView(row: r)
        case let r as IphoneRow.Line:
            RowLineView(row: r)
        case let r as IphoneRow.Moment:
            RowMomentView(row: r)
        case let r as IphoneRow.Notice:
            RowNoticeView(row: r, ctx: ctx, desk: desk)
        case let r as IphoneRow.Press:
            RowPressView(row: r, ctx: ctx, desk: desk)
        case let r as IphoneRow.Back:
            if let drawn = ctx.shape.back, drawn === r {
                EmptyView()
            } else {
                RowBackView(row: r)
            }
        case let r as IphoneRow.Input:
            RowInputView(row: r, ctx: ctx, desk: desk)
        case let r as IphoneRow.Field:
            RowFieldView(row: r, ctx: ctx, desk: desk)
        case let r as IphoneRow.Tick:
            RowTickView(row: r, ctx: ctx)
        case let r as IphoneRow.Pick:
            RowPickView(row: r)
        case let r as IphoneRow.Waiting:
            RowWaitingView(row: r)
        case let r as IphoneRow.Code:
            if r.oneTime {
                RowOneTimeCodeView(row: r, ctx: ctx, desk: desk)
            } else {
                RowCodeView(row: r)
            }
        case let r as IphoneRow.Scan:
            RowScanView(row: r)
        case let r as IphoneRow.Picture:
            RowPictureView(row: r)
        case let r as IphoneRow.Ask:
            if let drawn = ctx.shape.over, drawn === r {
                EmptyView()
            } else if let drawn = ctx.shape.sheet, drawn === r {
                EmptyView()
            } else {
                RowAskView(row: r, ctx: ctx, desk: desk)
            }
        case let r as IphoneRow.Mark:
            RowMarkView(row: r)
        case let r as IphoneRow.Header:
            RowHeaderView(row: r)
        case let r as IphoneRow.Gap:
            RowGapView(row: r)
        case let r as IphoneRow.Many:
            RowManyView(row: r, ctx: ctx, desk: desk)
        default:
            RowUnknownView(row: row)
        }
    }
}

/// The pull of a list that has one (`IphoneRowList.refresh`): the system's pull to refresh, whose spinner stays until the
/// shared code's done signal; a list with none gets no pull at all.
struct RowPull: ViewModifier {
    let refresh: IphoneRefresh?

    func body(content: Content) -> some View {
        if let refresh {
            content.refreshable {
                await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
                    refresh.pull { done.resume() }
                }
            }
        } else {
            content
        }
    }
}

/// The list's search input that stands in the bar (`IphoneRow.Input.inBar`): the system's search field under the bar,
/// with the row's words as its prompt and the row's id as its identifier. What is typed is the row's own typed text,
/// echoed to the shared code as the row would echo it; the rows draw the input nowhere else. In a sheet's frozen base
/// (`frozen`) the field is drawn empty and inert: it shows no text, keeps nothing typed, touches no model and echoes
/// nothing to the shared code.
struct RowBarSearch: ViewModifier {
    let row: IphoneRow.Input?
    let shape: RowShape
    @ObservedObject var desk: RowDesk
    let screens: IphoneScreens
    var frozen = false

    func body(content: Content) -> some View {
        if let row {
            let id = RowNames.id(row)
            let shape = self.shape
            let hub = desk
            let screens = self.screens
            let frozen = self.frozen
            content.searchable(
                text: Binding(
                    get: { frozen ? "" : hub.text(id, shape: shape) },
                    set: { new in
                        if frozen {
                            return
                        }
                        screens.model.touched()
                        hub.setText(new, id: id, shape: shape)
                        if row.echo {
                            RowNames.typed(row, text: new)
                        }
                    }
                ),
                placement: .navigationBarDrawer(displayMode: .always),
                prompt: Text(verbatim: RowNames.words(row.label))
            )
        } else {
            content
        }
    }
}
