import AndvariCore
import SwiftUI
import UIKit

/// The list on show, drawn where the shared code says: in the root, or in a sheet over a still base. A list whose
/// `sheet` is nil is drawn in the root, as every list was. A list with a sheet key is drawn in a sheet with its own stack,
/// its inline title and its bar (`RowSheetPage`), over the base that the first list of that key carried, drawn frozen
/// under it: as the shared code drew it, every shown value hidden, inert to every input and hidden from a screen
/// reader (`RowInert`), and never read again. A page pushed inside the sheet keeps the key, so it is drawn in the same
/// sheet over the same base. Another key is another sheet: the sheet before goes and the new one comes, never one over
/// the other. A list with no key ends the sheet, and the base is let go in the same pass that draws that list, so no base
/// outlives its sheet; a lock, a sign-out, the session's end and a removal of this device's copy all come so. The sheet
/// carries the privacy cover and the kit's cover of its own, since it stands above the root's.
struct RowSheetHost: View {
    let list: IphoneRowList
    let screens: IphoneScreens
    /// The kit on show was covered when the app went away (`IphoneModel.kitCovered`): the sheet is covered too.
    let kitCovered: Bool
    @State private var hold = RowSheetHold()

    var body: some View {
        let key = RowNames.sheet(list)
        let base = hold.base(for: list)
        Group {
            if key == nil {
                RowListView(list: list, screens: screens)
            } else if let base {
                RowListView(list: base, screens: screens, frozen: true)
            } else {
                // A sheet without a base, which the shared code never gives: nothing live stands under the sheet.
                TreasuryBackground()
            }
        }
        // Up while the newest list has a key, and closed by that alone; a swipe never closes it by itself.
        .sheet(item: Binding(get: { key.map { RowSheetKey(id: $0) } }, set: { _ in })) { shown in
            RowSheetPage(list: list, key: shown.id, screens: screens, kitCovered: kitCovered)
        }
    }
}

/// A sheet's key, as the presentation tells one sheet from another: a new key is a new sheet.
struct RowSheetKey: Identifiable {
    let id: String
}

/// The frozen base of the sheet on show: taken from the first list of a key, kept while lists of that key come, and let
/// go at once when a list comes with another key, which takes its own, or with none. It is read in the host's body, so
/// a base and the list it stands under come from one pass, and nothing of it is read from the shared code again.
final class RowSheetHold {
    private var key: String?
    private var held: IphoneRowList?

    func base(for list: IphoneRowList) -> IphoneRowList? {
        guard let now = RowNames.sheet(list) else {
            key = nil
            held = nil
            return nil
        }
        if now != key || held == nil {
            key = now
            held = RowNames.sheetBase(list)
        }
        return held
    }
}

/// One sheet's content: the live list of the sheet's key, drawn by the one view that draws any list, in its own stack.
/// While the list on show has another key or none, the sheet is on its way out and draws nothing of a list. A swipe down
/// runs the sheet's own way out from the newest list (`RowSheetSwipe`), and only the list that comes after it decides
/// whether the sheet goes. The sheet is modal for a screen reader, and it carries the privacy cover and the kit's cover
/// of its own, as the root does: a sheet sits above the root's.
struct RowSheetPage: View {
    let list: IphoneRowList
    let key: String
    let screens: IphoneScreens
    let kitCovered: Bool

    var body: some View {
        Group {
            if RowNames.sheet(list) == key {
                RowListView(list: list, screens: screens)
                    .background {
                        RowSheetSwipe(onAttempt: { RowSheetPage.wayOut(of: list) })
                    }
            } else {
                TreasuryBackground()
                    .ignoresSafeArea()
            }
        }
        .interactiveDismissDisabled()
        .accessibilityHidden(kitCovered)
        .overlay {
            if kitCovered {
                Color(uiColor: .systemBackground)
                    .ignoresSafeArea()
                    .accessibilityIdentifier("new-root-kit-cover")
            }
        }
        .privacyShield()
    }

    /// The sheet's way out in [list], pressed as a tap of it is, where it is enabled: its way back drawn with a role in the
    /// bar (Done on Settings, Cancel on an editor, which asks before anything typed is left). A page pushed inside the
    /// sheet has the system's way back and no way out of the sheet, so a swipe there presses nothing and the sheet stays.
    static func wayOut(of list: IphoneRowList) {
        guard let back = RowShape(list).back, back.barRole != nil, back.enabled else { return }
        RowNames.press(back.tap, typed: [:])
    }
}

/// A part of a sheet's frozen base: drawn as it is, and inert to every input. It takes no touch, pointer or keyboard
/// focus, so no press, menu, long press or copy of it acts, and a screen reader neither reaches it nor offers its
/// actions. A part that is not frozen is left as it is.
struct RowInert: ViewModifier {
    let on: Bool

    @ViewBuilder
    func body(content: Content) -> some View {
        if on {
            content
                .disabled(true)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        } else {
            content
        }
    }
}

/// Turns a swipe down of the sheet it stands in into [onAttempt]. The sheet refuses to be swiped away
/// (`interactiveDismissDisabled`), so UIKit tells its presentation controller's delegate each time a person tries; a
/// relay stands in as that delegate, hands every call on to the delegate SwiftUI set, and runs [onAttempt] after it.
/// The sheet's view is also made modal for a screen reader, so nothing under the sheet is reached while it stands.
struct RowSheetSwipe: UIViewControllerRepresentable {
    let onAttempt: () -> Void

    func makeUIViewController(context: Context) -> RowSheetSwipeController {
        let controller = RowSheetSwipeController()
        controller.relay.onAttempt = onAttempt
        return controller
    }

    func updateUIViewController(_ controller: RowSheetSwipeController, context: Context) {
        controller.relay.onAttempt = onAttempt
        controller.hook()
    }
}

/// The controller of `RowSheetSwipe`: an empty view that takes no touch and is no element for a screen reader. It finds
/// the sheet it stands in, the presented controller above its view, and puts its relay in as that sheet's presentation
/// delegate, again whenever another delegate was set since.
final class RowSheetSwipeController: UIViewController {
    let relay = RowSheetSwipeRelay()

    override func loadView() {
        let empty = UIView()
        empty.backgroundColor = .clear
        empty.isUserInteractionEnabled = false
        empty.isAccessibilityElement = false
        view = empty
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        hook()
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        hook()
    }

    /// The sheet modal for a screen reader, and its presentation controller with the relay as its delegate, the delegate
    /// before it kept to hand calls on to. Nothing while this view stands in no presented controller yet.
    func hook() {
        guard let sheet = presentedSheet() else { return }
        sheet.view.accessibilityViewIsModal = true
        guard let presentation = sheet.presentationController else { return }
        if presentation.delegate !== relay {
            relay.earlier = presentation.delegate
            presentation.delegate = relay
        }
    }

    /// The presented controller this view stands in: the first controller up the responder chain from this view that is
    /// no other controller's child and was presented.
    private func presentedSheet() -> UIViewController? {
        var next: UIResponder? = viewIfLoaded
        while let responder = next {
            if let controller = responder as? UIViewController, controller.parent == nil, controller.presentingViewController != nil {
                return controller
            }
            next = responder.next
        }
        return nil
    }
}

/// A sheet's presentation delegate while the sheet stands: a call it does not answer itself goes on to the delegate
/// SwiftUI set, and a swipe the sheet refused goes there first and then runs [onAttempt].
final class RowSheetSwipeRelay: NSObject, UIAdaptivePresentationControllerDelegate {
    weak var earlier: UIAdaptivePresentationControllerDelegate?
    var onAttempt: (() -> Void)?

    override func responds(to aSelector: Selector!) -> Bool {
        if super.responds(to: aSelector) {
            return true
        }
        return earlier?.responds(to: aSelector) ?? false
    }

    override func forwardingTarget(for aSelector: Selector!) -> Any? {
        if let earlier = earlier, earlier.responds(to: aSelector) {
            return earlier
        }
        return super.forwardingTarget(for: aSelector)
    }

    func presentationControllerDidAttemptToDismiss(_ presentationController: UIPresentationController) {
        earlier?.presentationControllerDidAttemptToDismiss?(presentationController)
        onAttempt?()
    }
}
