import SwiftUI

/// Where VoiceOver goes when the page on show changes in place, in the root as in a sheet. A new page keeps the screen
/// reader's own way. A return to a page that a press left sends VoiceOver back to that press, which is then forgotten;
/// where that press is no longer drawn, the return keeps the screen reader's own way too. The pages left stand in the
/// order they were left, so a return several pages up forgets every page left after it as well. A change of phase (a
/// lock, a sign-out, the session's end) or of sheet forgets them all. Nothing here draws or says anything.
struct RowVoiceOverTarget {
    /// Where VoiceOver is sent after a change of page.
    enum Answer: Equatable {
        /// The press with this id: the one that left the page now on show.
        case press(String)
        /// No press: the screen reader's own way.
        case noPress
    }

    /// A page on show: its list's screen key and page mark, and the key of the sheet it is drawn in (nil in the root).
    struct Page: Equatable {
        let key: String
        let mark: String
        let sheet: String?

        /// The phase the screen key starts with, before its first colon: a lock, a sign-out and the session's end each
        /// change it.
        var phase: Substring {
            key.prefix(while: { $0 != ":" })
        }
    }

    /// A page left by a press: the page's mark and the press's id.
    struct Opener: Equatable {
        let page: String
        let press: String
    }

    /// The pages left by a press, the first one left first.
    private(set) var openers: [Opener] = []
    /// The press pressed last, with the mark of the page it was pressed on, until the page changes or VoiceOver moves
    /// to another element of that page.
    private(set) var pressed: Opener?

    /// A press with this id was pressed on the page with this mark.
    mutating func press(_ id: String, on page: String) {
        pressed = Opener(page: page, press: id)
    }

    /// VoiceOver moved to the press with this id, or to an element that is no press (nil), while the page with this mark
    /// stood: a press pressed on that page that VoiceOver then left is not what leaves the page. A focus lost with the
    /// page the press stood on changes nothing.
    mutating func heard(_ id: String?, on page: String) {
        if let last = pressed, last.page == page, last.press != id {
            pressed = nil
        }
    }

    /// The page on show changed from `before` to `now`, whose list holds the presses in `drawn`: where VoiceOver goes.
    mutating func change(from before: Page, to now: Page, drawn: Set<String>) -> Answer {
        let last = pressed
        pressed = nil
        if before.phase != now.phase || before.sheet != now.sheet {
            openers = []
            return .noPress
        }
        if let back = openers.lastIndex(where: { $0.page == now.mark }) {
            let press = openers[back].press
            openers.removeSubrange(back...)
            return drawn.contains(press) ? .press(press) : .noPress
        }
        if let last, last.page == before.mark {
            openers.append(last)
        }
        return .noPress
    }
}

/// VoiceOver's focus on a press, where the list's view keeps one: the press with this id takes it when the list's view
/// sends it there (`RowVoiceOverTarget`). Without a binding the press is drawn as it is.
struct RowSpokenFocus: ViewModifier {
    let focus: AccessibilityFocusState<String?>.Binding?
    let id: String

    @ViewBuilder
    func body(content: Content) -> some View {
        if let focus = focus {
            content.accessibilityFocused(focus, equals: id)
        } else {
            content
        }
    }
}
