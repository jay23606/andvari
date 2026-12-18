import AndvariCore
import SwiftUI
import UIKit

// An id drawn so that it never gains a character where it breaks over lines.

/// How the text of an id breaks over lines. An id (an email address, a server or site name, a username, a code) breaks
/// only where the break adds no character: after an @, a full stop, a slash, a hyphen or an underscore that is already in
/// it, and, inside a part that is wider than a whole line, after any character. Left to itself, the system breaks a word
/// that is wider than a line with a hyphen of its own, which a reader can take for a character of the id. Plain words
/// keep the system's own breaking. A hidden value's mask (bullets, or two bullets and a card's last four digits) is kept
/// whole. The marks that allow a break are zero-width spaces and the marks that keep a mask whole are word joiners; both
/// go only into the text that is drawn, never into what is copied or what a screen reader hears.
enum IdBreaks {
    /// The zero-width space: a place where a line may break, drawn as nothing.
    static let breakMark = Character(Unicode.Scalar(UInt32(0x200B))!)
    /// The word joiner: no line breaks on either side of it, drawn as nothing.
    static let joinMark = Character(Unicode.Scalar(UInt32(0x2060))!)
    /// The characters after which an id may break.
    static let breakAfter: Set<Character> = ["@", ".", "/", "-", "_"]
    /// The bullet of a hidden value's mask.
    static let maskDot: Character = "•"

    /// [text] without any mark that lets a line break or keeps a mask whole: what is heard and what a test reads.
    static func plain(_ text: String) -> String {
        String(String.UnicodeScalarView(text.unicodeScalars.filter { $0.value != 0x200B && $0.value != 0x2060 }))
    }

    /// [text] as it is drawn. It is split into tokens at its spaces. Where [whole] (a text that is an id as a whole),
    /// every token is an id; otherwise (an account line, a sentence that names an account and its server) only a token
    /// that [isId]. An id gets a break mark after each place an id may break, and each of its parts that does not [fits]
    /// on one line a break mark after each character; a mask is kept whole; any other token stays as it is. The marks the
    /// text already holds are dropped first, so a text is never marked twice.
    static func drawn(_ text: String, whole: Bool, fits: (String) -> Bool) -> String {
        var out = ""
        var token: [Character] = []
        for c in plain(text) {
            if c.isWhitespace {
                out += drawnToken(token, whole: whole, fits: fits)
                token = []
                out.append(c)
            } else {
                token.append(c)
            }
        }
        out += drawnToken(token, whole: whole, fits: fits)
        return out
    }

    /// Whether [token], in an account line, reads as an id: it holds an @, a slash or an underscore, or a full stop with
    /// a letter after it. A plain word holds none of these, and a number never counts as an id ([isNumber]).
    static func isId(_ token: [Character]) -> Bool {
        if isNumber(token) {
            return false
        }
        for (i, c) in token.enumerated() {
            if c == "@" || c == "/" || c == "_" {
                return true
            }
            if c == ".", i + 1 < token.count, token[i + 1].isLetter {
                return true
            }
        }
        return false
    }

    /// Whether [token] is a number, such as 1.5 or 25.0: digits, full stops and commas only, at least one digit. A number
    /// in words never breaks after its full stop.
    static func isNumber(_ token: [Character]) -> Bool {
        var digit = false
        for c in token {
            if c.isNumber {
                digit = true
            } else if c != "." && c != "," {
                return false
            }
        }
        return digit
    }

    /// The parts of an id [token]: a part ends after each character an id may break after, where the next character is
    /// not one of them too, so the two slashes of "https://" stay together.
    static func parts(of token: [Character]) -> [[Character]] {
        var parts: [[Character]] = []
        var part: [Character] = []
        for (i, c) in token.enumerated() {
            part.append(c)
            let next: Character? = i + 1 < token.count ? token[i + 1] : nil
            if breakAfter.contains(c), let n = next, !breakAfter.contains(n) {
                parts.append(part)
                part = []
            }
        }
        if !part.isEmpty {
            parts.append(part)
        }
        return parts
    }

    private static func drawnToken(_ token: [Character], whole: Bool, fits: (String) -> Bool) -> String {
        if token.isEmpty {
            return ""
        }
        if token[0] == maskDot {
            return joined(token, by: joinMark)
        }
        if !whole && !isId(token) {
            return String(token)
        }
        var out = ""
        for (i, part) in parts(of: token).enumerated() {
            if i > 0 {
                out.append(breakMark)
            }
            let text = String(part)
            out += fits(text) ? text : joined(part, by: breakMark)
        }
        return out
    }

    private static func joined(_ chars: [Character], by mark: Character) -> String {
        var out = ""
        for (i, c) in chars.enumerated() {
            if i > 0 {
                out.append(mark)
            }
            out.append(c)
        }
        return out
    }
}

/// Which rows are ids, told by what the row is, never by guessing at its words. A line in the fixed-width look, a shown
/// field value in the fixed-width face and the vault list's second line are ids as a whole; those views say so
/// themselves. The account lines below are sentences, lines or titles that name the account or its server: the lock
/// screen's title; the kit page's line of its email and its line of the account a new kit is for; Settings' line of the
/// account's email; the email on the page that asks for the code sent to it and on the page that asks the operator for
/// help; the title of the page that replaces the password; and the header of the notice that the kit was wiped. Every
/// other title, line and value is plain words and keeps the system's breaking.
enum IdRows {
    static let accountLines: Set<String> = [
        "lock.title", "vault.kit.email", "vault.kit.account", "vault.settings.email", "signUpCode.email",
        "operatorHelp.email", "replacePassword.title", "frame.kitWiped.account",
    ]

    static func isAccountLine(_ row: IphoneRow) -> Bool {
        accountLines.contains(RowNames.id(row))
    }
}

/// How an id's text is set, for measuring its parts: its text style, and whether its face is fixed-width or serif. A
/// part is measured semibold (bold where the phone asks for bold text), as wide as or wider than any weight the rows
/// draw, so a part that is measured to fit does fit.
struct IdFace {
    let style: UIFont.TextStyle
    var mono: Bool = false
    var serif: Bool = false

    /// The width of [text] in this face at the text size [size].
    func width(of text: String, at size: DynamicTypeSize, bold: Bool) -> CGFloat {
        let traits = UITraitCollection(preferredContentSizeCategory: IdFace.category(size))
        let points = UIFont.preferredFont(forTextStyle: style, compatibleWith: traits).pointSize
        let weight: UIFont.Weight = bold ? .bold : .semibold
        var font = mono ? UIFont.monospacedSystemFont(ofSize: points, weight: weight) : UIFont.systemFont(ofSize: points, weight: weight)
        if serif, let descriptor = font.fontDescriptor.withDesign(.serif) {
            font = UIFont(descriptor: descriptor, size: points)
        }
        return (text as NSString).size(withAttributes: [.font: font]).width
    }

    /// The system's size category of a SwiftUI text size.
    static func category(_ size: DynamicTypeSize) -> UIContentSizeCategory {
        switch size {
        case .xSmall: return .extraSmall
        case .small: return .small
        case .medium: return .medium
        case .large: return .large
        case .xLarge: return .extraLarge
        case .xxLarge: return .extraExtraLarge
        case .xxxLarge: return .extraExtraExtraLarge
        case .accessibility1: return .accessibilityMedium
        case .accessibility2: return .accessibilityLarge
        case .accessibility3: return .accessibilityExtraLarge
        case .accessibility4: return .accessibilityExtraExtraLarge
        case .accessibility5: return .accessibilityExtraExtraExtraLarge
        @unknown default: return .accessibilityExtraExtraExtraLarge
        }
    }
}

/// A text of the shared code that is or holds an id, drawn as [RowWords] draws a text, but broken over lines only where
/// [IdBreaks] lets it: never with an added hyphen. Used only for the rows [IdRows] names. Where [whole], every token is
/// taken for an id (a value in the fixed-width face); otherwise (an account line) only the tokens that read as one, and
/// its words and numbers keep the system's breaking. The text takes the whole width it is offered, and measures that
/// width to know which parts of an id fit on one line; until it is measured, a part longer than six characters is taken
/// not to fit. Where [upper], its words are written in upper case, as a section's header writes them. A screen reader
/// hears [spoken] where it is given, else the text itself without any mark.
struct RowIdWords: View {
    let text: IphoneText
    let face: IdFace
    var font: Font = .body
    var color: Color = Palette.ink
    var whole: Bool = false
    var upper: Bool = false
    var spoken: String? = nil

    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.legibilityWeight) private var legibility
    @State private var lineWidth: CGFloat = 0

    /// How much wider than its measure a part may draw: the measure's face is close to the drawn one, not the same.
    private static let margin: CGFloat = 1.05
    /// The longest part taken to fit before the width is measured.
    private static let unmeasuredLongest = 6

    var body: some View {
        let words = RowNames.words(text)
        let plain = IdBreaks.plain(upper ? words.uppercased() : words)
        drawnWords(IdBreaks.drawn(plain, whole: whole, fits: fits))
            .frame(maxWidth: .infinity, alignment: .leading)
            .background {
                GeometryReader { geometry in
                    Color.clear
                        .onAppear {
                            lineWidth = geometry.size.width
                        }
                        .onChange(of: geometry.size.width) { _, now in
                            lineWidth = now
                        }
                }
                .accessibilityHidden(true)
            }
            .accessibilityLabel(Text(verbatim: spoken ?? plain))
    }

    private func fits(_ part: String) -> Bool {
        if lineWidth <= 0 {
            return part.count <= RowIdWords.unmeasuredLongest
        }
        return face.width(of: part, at: typeSize, bold: legibility == .bold) * RowIdWords.margin <= lineWidth
    }

    /// Words not approved yet keep the italic gold of every row.
    @ViewBuilder private func drawnWords(_ drawn: String) -> some View {
        if RowNames.isPlaceholder(text) {
            Text(verbatim: drawn)
                .font(font)
                .italic()
                .foregroundStyle(Palette.goldText)
        } else {
            Text(verbatim: drawn)
                .font(font)
                .foregroundStyle(color)
        }
    }
}
