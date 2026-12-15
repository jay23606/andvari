import AndvariCore
import Foundation

// How a press is drawn and placed: a gold button, a bordered one, a destructive row, a choice among equals, or a quiet
// press, which is a row in its section, a row whose words lose something, or a centred text link standing alone.

/// The look a press takes. The page places a press by it (in a section, or standing alone) and the press view draws by
/// it. A quiet press is told apart by its id: the shared code gives each press a stable id.
enum RowPressKind {
    case main, second, danger, choice, quietRow, quietRowDanger, quietLink

    static func of(_ row: IphoneRow.Press) -> RowPressKind {
        if row.style != RowNames.styleQuiet {
            return styled(row.style)
        }
        let id = RowNames.id(row)
        if RowPressIds.isLink(id) {
            return .quietLink
        }
        if RowPressIds.isDanger(id) {
            return .quietRowDanger
        }
        return .quietRow
    }
}

extension RowPressKind {
    /// The look a style gives where no id is known: a quiet press is then a plain row.
    static func styled(_ style: IphonePressStyle) -> RowPressKind {
        if style == RowNames.styleMain {
            return .main
        }
        if style == RowNames.styleSecond {
            return .second
        }
        if style == RowNames.styleDanger {
            return .danger
        }
        if style == RowNames.styleChoice {
            return .choice
        }
        return .quietRow
    }
}

/// One shape of id: it starts with `head` and ends with `tail`, which do not overlap. Where `oneStep` is set, the part
/// after `head` holds no dot (it is used with an empty `tail`), so that the presses the shared code names under that
/// id, one step further, are not taken with it.
private struct RowPressIdPattern {
    let head: String
    var tail = ""
    var oneStep = false

    func holds(_ id: String) -> Bool {
        guard id.count >= head.count + tail.count, id.hasPrefix(head), id.hasSuffix(tail) else {
            return false
        }
        if oneStep {
            return !id.dropFirst(head.count).contains(".")
        }
        return true
    }
}

/// The ids of the quiet presses that are not plain rows, as the shared code gives them.
private enum RowPressIds {
    /// Quiet presses that cancel, close, step back or put off, the first screen's way to sign in, and the privacy page:
    /// each stays a centred text link. A link is told before danger words, so the cancel of a removal is a link while
    /// the removal itself keeps its danger words.
    static let linkIds = [
        "firstRun.signIn",
        "firstRun.savedSignInUnreadable.dismiss",
        "vault.in.cancel",
        "vault.add.cancel",
        "vault.kind.cancel",
        "vault.sharing.deleted.back",
        "vault.item.move.back",
        "vault.compare.close",
        "vault.settings.deletion.close",
        "vault.settings.devices.close",
        "vault.links.close",
        "vault.settings.passChange.close",
        "vault.people.close",
        "vault.settings.recovery.close",
        "vault.settings.twoStep.close",
        "vault.sharing.members.close",
        "vault.health.message.close",
        "vault.above.kitAfterMove.later",
        "vault.settings.quick.notNow",
        "checkAccount.notNow",
        "vault.settings.oldData.tryAgain",
        "signUpCode.resend",
        "vault.settings.privacy",
        "vault.import.cancel",
        "vault.export.cancel",
        "vault.deviceLink.cancel",
        "vault.quickFront.no",
    ]

    static let linkPatterns = [
        RowPressIdPattern(head: "vault.held.", tail: ".ask.back"),
        RowPressIdPattern(head: "vault.trash.", tail: ".purge.back"),
        RowPressIdPattern(head: "vault.contentNotice.", tail: ".close"),
        RowPressIdPattern(head: "vault.above.", tail: ".close"),
        RowPressIdPattern(head: "vault.notice.", tail: ".close"),
        RowPressIdPattern(head: "vault.error.close."),
        RowPressIdPattern(head: "vault.move.", tail: ".close"),
        RowPressIdPattern(head: "vault.above.prompts.connection.", tail: ".drop"),
        RowPressIdPattern(head: "firstRun.", tail: ".dismiss"),
        RowPressIdPattern(head: "frame.kitWiped.dismiss."),
        RowPressIdPattern(head: "frame.policyWipe.dismiss."),
        RowPressIdPattern(head: "vault.linkNotUsed.dismiss."),
        RowPressIdPattern(head: "vault.above.", tail: ".later"),
        RowPressIdPattern(head: "vault.health.offer.bad.later."),
        RowPressIdPattern(head: "frame.oldData.tryAgain."),
        RowPressIdPattern(head: "frame.oldData.continue."),
        RowPressIdPattern(head: "", tail: ".startOver"),
        RowPressIdPattern(head: "vault.saves.applied.", tail: ".done"),
        RowPressIdPattern(head: "", tail: ".cancel"),
        RowPressIdPattern(head: "vault.settings.recovery.cancel."),
        RowPressIdPattern(head: "vault.sharing.warning.cancel."),
        RowPressIdPattern(head: "frame.wentWrong.dismiss."),
        RowPressIdPattern(head: "vault.sharing.vault.", tail: ".frozenMove.close"),
    ]

    /// Quiet presses that lose or give up something the person keeps: their words are drawn in the danger colour.
    static let dangerIds = [
        "vault.settings.deletion.open",
    ]

    static let dangerPatterns = [
        RowPressIdPattern(head: "vault.sharing.members.remove.", oneStep: true),
        RowPressIdPattern(head: "vault.trash.", tail: ".purge.confirm"),
        RowPressIdPattern(head: "vault.health.offer.gone.trash."),
        RowPressIdPattern(head: "vault.editor.", tail: ".remove"),
        RowPressIdPattern(head: "vault.people.person.", tail: ".remove"),
        RowPressIdPattern(head: "vault.settings.devices.revoke."),
        RowPressIdPattern(head: "vault.links.link.", tail: ".revoke"),
        RowPressIdPattern(head: "vault.saves.pending.", tail: ".discard"),
        RowPressIdPattern(head: "firstRun.heldOperator.remove."),
        RowPressIdPattern(head: "vault.held.", tail: ".remove"),
        RowPressIdPattern(head: "vault.sharing.vault.", tail: ".removeFromDevice"),
        RowPressIdPattern(head: "vault.sharing.vault.", tail: ".delete"),
        RowPressIdPattern(head: "vault.sharing.vault.", tail: ".leave"),
    ]

    static func isLink(_ id: String) -> Bool {
        linkIds.contains(id) || linkPatterns.contains(where: { $0.holds(id) })
    }

    static func isDanger(_ id: String) -> Bool {
        dangerIds.contains(id) || dangerPatterns.contains(where: { $0.holds(id) })
    }
}
