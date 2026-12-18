import Accessibility
import AndvariCore
import CoreImage.CIFilterBuiltins
import SwiftUI
import UIKit

/// A file a press made, held until the system's sheet for saving a file has taken it.
struct RowFile {
    let data: Data
    let name: String
    /// The file of the shared code it was copied from, which is told what became of it.
    let made: IphoneFile
}

/// One typed text, with the list's key and the input's reset number it was typed under: it counts only while both are
/// still the list's, so a new screen or a reset forgets it at once, in the same pass that draws the new list.
struct RowTyped {
    let text: String
    let key: String
    let reset: Int32
}

/// A status line of the list as it stands: the key of its appearance, which the shared code gives, and its words.
struct RowStatus: Equatable {
    let key: String
    let words: String
}

/// An input whose start text was asked for: under this key, this id and this reset number it is never asked again.
struct RowAsked: Hashable {
    let key: String
    let id: String
    let reset: Int32
}

/// What the row views need to know of the whole list: every input with its reset number, every press by its id
/// (the rows inside a notice and an ask included), the inputs that start with a text, the way back and the presses drawn
/// in the bar, and the question drawn over the screen: as the system's own question, or as a sheet.
struct RowShape {
    let key: String
    /// The list's page mark: which page the list draws.
    let page: String
    let resets: [String: Int32]
    let presses: [String: IphoneRow.Press]
    /// The inputs that start with a text, by id.
    let starts: [String: IphoneRow.Input]
    /// The list's way back, whatever its role: the page's title stands in the bar where it has one.
    let back: IphoneRow.Back?
    /// The way back drawn as the system's own, at the bar's leading edge: the list's way back where it has no role in the
    /// bar. A sheet's way out, a way back with a role, is drawn where the system puts its role instead.
    let systemBack: IphoneRow.Back?
    /// A sheet's way out, drawn as its words where the system puts its role: Cancel as the cancellation action, Done as
    /// the confirmation action. The shared code gives one way back at most, alone on its edge of the bar.
    let backCancel: IphoneRow.Back?
    let backConfirm: IphoneRow.Back?
    /// The question over the screen that the system's own question draws: never one that asks for a sheet.
    let over: IphoneRow.Ask?
    /// The question over the screen that asks for a sheet: drawn as a sheet over the page, never by the system's question.
    let sheet: IphoneRow.Ask?
    /// The presses of the list's own rows (not one inside a question or a notice) that say they stand in the top bar,
    /// at its leading and at its trailing edge, in the list's order; a press drawn as its words is not among them.
    let barLeading: [IphoneRow.Press]
    let barTrailing: [IphoneRow.Press]
    /// The presses of the list's own rows drawn in the bar as their words, by their role: where the system puts its
    /// cancellation, its confirmation and its primary action. The shared code gives at most one on each edge.
    let barCancel: IphoneRow.Press?
    let barConfirm: IphoneRow.Press?
    let barPrimary: IphoneRow.Press?
    /// The key and every input with its reset number: it changes exactly when a typed text may have to be forgotten.
    let signature: String
    /// The status lines of the list (those inside a question too), by id: each line that carries an announce key.
    let statuses: [String: RowStatus]

    init(_ list: IphoneRowList) {
        var resets: [String: Int32] = [:]
        var presses: [String: IphoneRow.Press] = [:]
        var starts: [String: IphoneRow.Input] = [:]
        var statuses: [String: RowStatus] = [:]
        func walk(_ rows: [IphoneRow]) {
            for row in rows {
                switch row {
                case let line as IphoneRow.Line:
                    if let key = line.announceKey {
                        statuses[RowNames.id(line)] = RowStatus(key: key, words: RowNames.words(line.text))
                    }
                case let input as IphoneRow.Input:
                    resets[RowNames.id(input)] = input.reset
                    if input.start != nil {
                        starts[RowNames.id(input)] = input
                    }
                case let press as IphoneRow.Press:
                    presses[RowNames.id(press)] = press
                case let notice as IphoneRow.Notice:
                    if let dismiss = notice.dismiss {
                        presses[RowNames.id(dismiss)] = dismiss
                    }
                    if let action = notice.action {
                        presses[RowNames.id(action)] = action
                    }
                case let ask as IphoneRow.Ask:
                    walk(ask.body)
                    presses[RowNames.id(ask.yes)] = ask.yes
                    presses[RowNames.id(ask.no)] = ask.no
                default:
                    break
                }
            }
        }
        walk(list.rows)
        var back: IphoneRow.Back?
        var over: IphoneRow.Ask?
        var sheet: IphoneRow.Ask?
        var barLeading: [IphoneRow.Press] = []
        var barTrailing: [IphoneRow.Press] = []
        var barCancel: IphoneRow.Press?
        var barConfirm: IphoneRow.Press?
        var barPrimary: IphoneRow.Press?
        for row in list.rows {
            if back == nil, let found = row as? IphoneRow.Back {
                back = found
            }
            if over == nil, let found = row as? IphoneRow.Ask, found.over, !found.sheet {
                over = found
            }
            if sheet == nil, let found = row as? IphoneRow.Ask, found.over, found.sheet {
                sheet = found
            }
            if let press = row as? IphoneRow.Press, let role = press.barRole {
                if role == RowNames.barRoleCancel {
                    barCancel = barCancel ?? press
                } else if role == RowNames.barRoleConfirm {
                    barConfirm = barConfirm ?? press
                } else if role == RowNames.barRolePrimary {
                    barPrimary = barPrimary ?? press
                }
            } else if let press = row as? IphoneRow.Press {
                if press.place == RowNames.placeBarLeading {
                    barLeading.append(press)
                } else if press.place == RowNames.placeBarTrailing {
                    barTrailing.append(press)
                }
            }
        }
        // A way back with a role stands where its role puts it; one with another role than Cancel's or Done's, which the
        // shared code never gives, stays the system's way back, so it is never left undrawn.
        var systemBack: IphoneRow.Back?
        var backCancel: IphoneRow.Back?
        var backConfirm: IphoneRow.Back?
        if let found = back {
            if let role = found.barRole, role == RowNames.barRoleCancel {
                backCancel = found
            } else if let role = found.barRole, role == RowNames.barRoleConfirm {
                backConfirm = found
            } else {
                systemBack = found
            }
        }
        key = list.screenKey
        page = list.pageMark
        self.resets = resets
        self.presses = presses
        self.starts = starts
        self.back = back
        self.systemBack = systemBack
        self.backCancel = backCancel
        self.backConfirm = backConfirm
        self.over = over
        self.sheet = sheet
        self.barLeading = barLeading
        self.barTrailing = barTrailing
        self.barCancel = barCancel
        self.barConfirm = barConfirm
        self.barPrimary = barPrimary
        self.statuses = statuses
        signature = list.screenKey + "|" + resets.keys.sorted().map { "\($0)=\(resets[$0] ?? 0)" }.joined(separator: "|")
    }

    /// Whether this very press is one the bar draws: compared by identity, as the way back is.
    func inBar(_ press: IphoneRow.Press) -> Bool {
        barLeading.contains { $0 === press } || barTrailing.contains { $0 === press }
            || barCancel === press || barConfirm === press || barPrimary === press
    }
}

/// A row with its id, for `ForEach`.
struct RowItem: Identifiable {
    let id: String
    let row: IphoneRow

    static func of(_ rows: [IphoneRow]) -> [RowItem] {
        rows.map { RowItem(id: RowNames.id($0), row: $0) }
    }
}

/// What every row view is handed: the list's shape, the shared code's screens (for a tick and an echo), and the
/// focus of the list's inputs.
struct RowContext {
    let shape: RowShape
    let screens: IphoneScreens
    let focus: FocusState<String?>.Binding
    /// VoiceOver's focus on the list's presses, where the list's view keeps one (`RowVoiceOverTarget`); nil elsewhere.
    var spoken: AccessibilityFocusState<String?>.Binding? = nil
}

/// The text a person types into a list's inputs, by the input's id, which hidden fields are shown for now, and a file
/// waiting to be saved. Typed text lives here only: it reaches the shared code through an echoed input's change or
/// through a press that names the input in its `sends`, and is never printed or logged. Every call comes from a view,
/// on the main thread, as `IphoneModel` calls the shared code.
@MainActor
final class RowDesk: ObservableObject {
    @Published private var typed: [String: RowTyped] = [:]
    /// The starts already asked for; a start's answer lives in `typed` only.
    private var asked: Set<RowAsked> = []
    @Published private(set) var revealed: Set<String> = []
    /// The presses that left the list's pages, for where VoiceOver goes back to; kept with the list's view, drawn by
    /// nothing.
    var voiceOver = RowVoiceOverTarget()
    private var revealedKey = ""
    @Published var fileToSave: RowFile?
    /// The file of a sheet that has just closed, kept until its end is told.
    var closedSaving: RowFile?
    /// The tap of the press that asks a file whose chooser is open; nil while none is.
    @Published var fileAsker: IphoneTap?
    /// The tap of a chooser that has just closed, kept until its answer takes it or the next chooser opens.
    var closedAsker: IphoneTap?
    /// The system's way of opening a web address, handed in by the list's view from its environment; nil until it is.
    var opener: OpenURLAction?
    /// The status lines said so far, by id: the key of the appearance each was said for. A line the list no longer has
    /// is forgotten here, so its next appearance is said again.
    private var spoken: [String: String] = [:]

    /// Every list's desk that is alive now, held weakly: a desk goes from here when its list's view lets go of it.
    private static let alive = NSHashTable<RowDesk>.weakObjects()

    init() {
        RowDesk.alive.add(self)
    }

    /// The vault locked, its person signed out or the app went to the background: the sheet for saving a file of every
    /// list ends, its file is told it was not saved, and no desk keeps the file's bytes any more.
    static func endEverySaving() {
        for desk in alive.allObjects {
            desk.takeSaving()?.made.notSaved()
        }
    }

    /// The text of input `id`, or nothing where it was typed under another key or another reset number.
    func text(_ id: String, shape: RowShape) -> String {
        guard let entry = typed[id], let reset = shape.resets[id], entry.key == shape.key, entry.reset == reset else {
            return ""
        }
        return entry.text
    }

    func setText(_ text: String, id: String, shape: RowShape) {
        guard let reset = shape.resets[id] else { return }
        typed[id] = RowTyped(text: text, key: shape.key, reset: reset)
    }

    /// Forgets every text that no longer counts (another key, another reset number, an input the list no longer has),
    /// and every shown field the list no longer has; under a new key every field is hidden again. Then each input that
    /// starts with a text is asked for it once under its key and reset number; an answer becomes its typed text where
    /// none counts yet, and is forgotten as typed text is. A start text is not echoed.
    func keep(_ shape: RowShape) {
        typed = typed.filter { pair in
            pair.value.key == shape.key && shape.resets[pair.key] == pair.value.reset
        }
        asked = asked.filter { mark in
            mark.key == shape.key && shape.resets[mark.id] == mark.reset
        }
        for (id, input) in shape.starts {
            guard let reset = shape.resets[id] else { continue }
            let mark = RowAsked(key: shape.key, id: id, reset: reset)
            guard !asked.contains(mark) else { continue }
            asked.insert(mark)
            guard let started = RowNames.start(input) else { continue }
            if let entry = typed[id], entry.key == shape.key, entry.reset == reset {
                continue
            }
            typed[id] = RowTyped(text: started, key: shape.key, reset: reset)
        }
        if revealedKey != shape.key {
            revealed = []
            revealedKey = shape.key
        }
        revealed = revealed.filter { shape.resets[$0] != nil }
    }

    /// Says each status line of `statuses` that has not been said for its appearance yet: once, when it appears or
    /// when its key changes (a new wrong answer), and not at a drawing that keeps its key, though its words may change
    /// (the seconds of a wait). The announcement is polite: it waits for what a screen reader is saying and cuts
    /// nothing off. A line that is gone from the list is forgotten.
    func speak(_ statuses: [String: RowStatus]) {
        for id in statuses.keys.sorted() {
            guard let status = statuses[id], spoken[id] != status.key else { continue }
            var words = AttributedString(status.words)
            words.accessibilitySpeechAnnouncementPriority = .low
            AccessibilityNotification.Announcement(words).post()
        }
        spoken = statuses.mapValues { $0.key }
    }

    func isRevealed(_ id: String) -> Bool {
        revealed.contains(id)
    }

    func toggleRevealed(_ id: String) {
        if revealed.contains(id) {
            revealed.remove(id)
        } else {
            revealed.insert(id)
        }
    }

    /// Whether a press can be pressed now: the row enables it, it is not busy, and every input it sends holds text;
    /// an input in its `mayBeEmpty` never holds it back.
    func canPress(_ row: IphoneRow.Press, shape: RowShape) -> Bool {
        guard row.enabled, !row.busy else { return false }
        for id in row.sends where text(id, shape: shape).trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return false
        }
        return true
    }

    /// A press with the texts of exactly its `sends` and its `mayBeEmpty`, the latter empty where nothing was typed. A press that returns a file asks the shared code for it and
    /// keeps it for the system's sheet for saving a file. A press that gives a clip asks the shared code for it and
    /// copies it with its own time; it keeps nothing. A press that prints asks the shared code for its page and hands it
    /// to the phone's print panel (`printPage`). A press that asks a file opens the chooser for its tap. A press that
    /// opens an address asks the shared code for it at this tap and opens it; it keeps nothing. The copy of a stored
    /// secret is pressed as any other press: its text comes later, through the ask, and the list's view takes it when
    /// the list's clip mark changes (`takeClip`).
    func press(_ row: IphoneRow.Press, shape: RowShape) {
        guard canPress(row, shape: shape) else { return }
        // Kept with its page: where VoiceOver goes back to when that page comes back.
        voiceOver.press(RowNames.id(row), on: shape.page)
        var given: [String: String] = [:]
        for id in row.sends {
            given[id] = text(id, shape: shape)
        }
        for id in row.mayBeEmpty {
            given[id] = text(id, shape: shape)
        }
        if row.asksFile {
            closedAsker = nil
            fileAsker = row.tap
        } else if row.opensAddress {
            if let address = row.tap.address(), let url = WebAddress.url(address) {
                opener?(url)
            }
        } else if row.givesClip {
            if let clip = RowNames.clip(row.tap) {
                Clipboard.copy(clip.text, goneAfter: clip.goneAfter)
            }
        } else if row.printsPage {
            printPage(row.tap)
        } else if row.returnsFile {
            if let file = RowNames.file(row.tap, typed: given) {
                takeSaving()?.made.notSaved()
                fileToSave = file
            }
        } else {
            RowNames.press(row.tap, typed: given)
        }
    }

    /// The page a press that prints makes at this call, drawn as one A4 page of PDF data in memory: its lines from the
    /// top in a plain font, its groups in a fixed-width one, the QR picture after the lines the page puts above it (made
    /// as the picture row makes it, drawn without smoothing), and that data handed to the phone's own print panel under
    /// the page's title. No file is written; the bytes, the image and the data are locals of this call, and the panel
    /// lets go of the data when it closes, when it cannot be shown, as soon as no kit is on show, or when the app goes
    /// to the background (`endPrinting`). No page: nothing opens.
    private func printPage(_ tap: IphoneTap) {
        guard let page = tap.page() else { return }
        var picture: UIImage?
        if let bytes = page.picture {
            let count = Int(bytes.size)
            var data = Data(count: count)
            var index = 0
            while index < count {
                data[index] = UInt8(bitPattern: bytes.get(index: Int32(index)))
                index += 1
            }
            let filter = CIFilter.qrCodeGenerator()
            filter.message = data
            filter.correctionLevel = "M"
            if let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 8, y: 8)),
               let cg = CIContext().createCGImage(output, from: output.extent) {
                picture = UIImage(cgImage: cg)
            }
        }
        let bounds = CGRect(x: 0, y: 0, width: 595, height: 842)
        let margin: CGFloat = 48
        let width = bounds.width - 2 * margin
        let attributes: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 11), .foregroundColor: UIColor.black]
        // The groups, which a person copies by hand, in a fixed-width 18 point font; the shared code's page puts five
        // lines above them (title, keep-private, email, server, date) and the picture right after them.
        let groupAttributes: [NSAttributedString.Key: Any] = [.font: UIFont.monospacedSystemFont(ofSize: 18, weight: .regular), .foregroundColor: UIColor.black]
        let firstGroup = 5
        let above = Int(page.linesAbove)
        let pdf = UIGraphicsPDFRenderer(bounds: bounds).pdfData { context in
            context.beginPage()
            context.cgContext.interpolationQuality = .none
            var y = margin
            func drawPicture() {
                guard let image = picture else { return }
                image.draw(in: CGRect(x: margin, y: y, width: 160, height: 160))
                y += 172
            }
            for (index, line) in page.lines.enumerated() {
                if index == above { drawPicture() }
                let text = line as NSString
                let style = index >= firstGroup && index < above ? groupAttributes : attributes
                let height = ceil(text.boundingRect(with: CGSize(width: width, height: .greatestFiniteMagnitude), options: .usesLineFragmentOrigin, attributes: style, context: nil).height)
                text.draw(with: CGRect(x: margin, y: y, width: width, height: height), options: .usesLineFragmentOrigin, attributes: style, context: nil)
                y += height + 6
            }
            if above >= page.lines.count { drawPicture() }
        }
        let info = UIPrintInfo.printInfo()
        info.jobName = page.title
        info.outputType = .grayscale
        let panel = UIPrintInteractionController.shared
        panel.printInfo = info
        panel.printingItem = pdf
        let shown = panel.present(animated: true) { done, _, _ in
            done.printingItem = nil
            Self.printOpen = false
            Self.printSheet = nil
        }
        // The app's own record of the open panel, which endPrinting closes by, made whatever the present answered: on
        // iOS 26 the panel is a sheet in the app's window, what the shared controller holds is no record of whether it
        // stands, and it is not known that a present answering no shows nothing (round 89: the panel, its preview
        // drawing the kit's page, stayed open while the screen was captured).
        Self.printOpen = true
        Self.printSheet = Self.printSheetShown()
        if Self.printSheet == nil {
            Task { @MainActor in
                if Self.printOpen && Self.printSheet == nil {
                    Self.printSheet = Self.printSheetShown()
                }
            }
        }
        // A panel that could not be shown may never call its completion: the shared controller lets go of the page now.
        if !shown {
            panel.printingItem = nil
        }
    }

    /// Whether this app's print panel may stand and has not closed, and the sheet it stands in once it is found.
    private static var printOpen = false
    private static weak var printSheet: UIViewController?

    /// The controller the key window presents that holds the system's print panel (a controller of the print panel's
    /// own kind, it or one of its children), or nothing. Only such a controller is ever taken for the panel's sheet,
    /// so a sheet or alert of the app raised at the same moment is never closed in its place.
    private static func printSheetShown() -> UIViewController? {
        let windows = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap { $0.windows }
        var next = windows.first(where: { $0.isKeyWindow })?.rootViewController?.presentedViewController
        while let shown = next {
            if holdsPrintPanel(shown) {
                return shown
            }
            next = shown.presentedViewController
        }
        return nil
    }

    private static func holdsPrintPanel(_ controller: UIViewController) -> Bool {
        if String(describing: type(of: controller)).contains("Print") {
            return true
        }
        return controller.children.contains { holdsPrintPanel($0) }
    }

    /// No kit is on show any more, the vault locked, its person signed out or the app went to the background: an open
    /// print panel closes at once, and the shared print controller lets go of the page it was handed. A job already
    /// handed to the system's print centre is the system's and goes on. It closes by the app's own record that its
    /// panel is open, whatever the shared controller holds, and where the controller's own dismissal leaves the sheet
    /// standing, the sheet is dismissed from the controller that presents it, at once and with no animation. Nothing
    /// happens while no panel is open and the controller holds no page.
    static func endPrinting() {
        let panel = UIPrintInteractionController.shared
        guard printOpen || panel.printingItem != nil else { return }
        panel.dismiss(animated: false)
        // The sheet recorded at the present, else looked for now (it may have come up after both looks there). Only
        // while its presenter presents exactly that sheet: a presenter that presents nothing would dismiss itself.
        if let sheet = printSheet ?? printSheetShown(), let presenter = sheet.presentingViewController, presenter.presentedViewController === sheet {
            presenter.dismiss(animated: false)
        }
        printOpen = false
        printSheet = nil
        panel.printingItem = nil
    }

    /// The file a run of a press handed the list's form, taken once and kept for the system's sheet for saving a file;
    /// nothing where none waits for this list.
    func takeFile(_ list: IphoneRowList) {
        if let file = RowNames.takeFile(list) {
            takeSaving()?.made.notSaved()
            fileToSave = file
        }
    }

    /// The clip a copy of a stored secret handed the list's form once its ask was answered, taken once: its text is
    /// written to the pasteboard by the one write every copy makes (this device only, gone after the clip's own time),
    /// and the clip is told it was written only when the pasteboard took the write, so the page says it copied only
    /// then. Nothing where none waits for this list. The clip and its text are locals of this call: nothing keeps,
    /// prints or logs them.
    func takeClip(_ list: IphoneRowList) {
        guard let taken = RowNames.takeClip(list) else { return }
        let before = UIPasteboard.general.changeCount
        Clipboard.copy(taken.text, goneAfter: taken.goneAfter)
        if UIPasteboard.general.changeCount != before {
            RowNames.written(taken.clip)
        }
    }

    /// The sheet for saving a file closed: its file is kept until its end is told. A second closing changes nothing.
    func closeSaving() {
        if let open = fileToSave {
            closedSaving = open
            fileToSave = nil
        }
    }

    /// The file whose end is to be told, whether its sheet has closed yet or not; afterwards neither place keeps it.
    func takeSaving() -> RowFile? {
        let saving = fileToSave ?? closedSaving
        closedSaving = nil
        if fileToSave != nil {
            fileToSave = nil
        }
        return saving
    }

    /// The chooser closed: its tap is kept for its answer, and no chooser is open. A second closing changes nothing.
    func closeAsker() {
        if let open = fileAsker {
            closedAsker = open
            fileAsker = nil
        }
    }

    /// The tap the chooser's answer goes to, whether the chooser has closed yet or not; afterwards neither is kept.
    func takeAsker() -> IphoneTap? {
        let asker = fileAsker ?? closedAsker
        closedAsker = nil
        if fileAsker != nil {
            fileAsker = nil
        }
        return asker
    }
}
