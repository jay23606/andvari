import AndvariCore
import SwiftUI
import XCTest
@testable import Andvari

/// How a press of the rows is drawn, by its style and its id (the drawing itself is proved by the UI tests and the
/// picture tests): a quiet press that opens another page is a row with a chevron; one that closes, steps back or puts
/// off is a text link; one whose words lose something keeps its danger words; and every other quiet press, any id that
/// no list names among them, is an action row with no chevron. A row and a second press draw their symbol before their
/// words; a main or danger press never draws one. A row's symbol and its column stop growing at the first accessibility
/// size, and the hairline above a row led by a symbol starts where the row's words start.
final class RowPressKindTests: XCTestCase {
    private func quiet(_ id: String) -> RowPressKind {
        RowPressKind.of(style: IphonePressStyle.quiet, id: id)
    }

    func testEveryPressThatOpensAPageIsARowWithAChevron() {
        for id in [
            "firstRun.resumeHelp",
            "vault.sharing.links",
            "vault.sharing.people",
            "vault.sharing.vault.family.moveEverything",
            "vault.sharing.vault.0b9c1f2e-7a41-4c33-9d0e-5f1a2b3c4d5e.moveEverything",
            "vault.settings.pages.sharing",
            "vault.settings.pages.health",
            "vault.settings.pages.trash",
            "vault.settings.pages.import",
        ] {
            XCTAssertEqual(quiet(id), .quietPage, id)
        }
    }

    /// The vault list draws no press of password health, the import, sharing or the Trash: Settings' first section is the
    /// one road to those pages. The ids of the list's former presses of them promise no page: each is an action row, as
    /// any id no list names.
    func testTheListsFormerPressesOfSettingsFirstSectionPagesAreNoPages() {
        for id in [
            "vault.health",
            "vault.import",
            "vault.sharing",
            "vault.trash",
        ] {
            XCTAssertEqual(quiet(id), .quietAction, id)
        }
    }

    /// The Close of the step a login's page says after the new password was saved to it is a text link, as a quiet Close
    /// is wherever it stands.
    func testTheCloseOfTheStepAfterANewPasswordIsALink() {
        for id in [
            "vault.item.offerStep.close.item-a",
            "vault.item.offerStep.close.0b9c1f2e-7a41-4c33-9d0e-5f1a2b3c4d5e",
        ] {
            XCTAssertEqual(quiet(id), .quietLink, id)
        }
    }

    /// The Close of the line the open vault says when a new password's save answered after the login's page had gone is
    /// a text link too.
    func testTheCloseOfTheLineAfterALateSaveOfANewPasswordIsALink() {
        for id in [
            "vault.offerSaved.close.item-a",
            "vault.offerSaved.close.0b9c1f2e-7a41-4c33-9d0e-5f1a2b3c4d5e",
        ] {
            XCTAssertEqual(quiet(id), .quietLink, id)
        }
    }

    func testAnIdNoListNamesIsAnActionRow() {
        for id in [
            "a.press.no.list.names",
            "vault.item.edit.1.generate",
            "vault.item.new.1.generate",
            "vault.settings.quick.turnOff",
            "vault.sharing.members.add",
            "vault.health.checked.runAll",
            "vault.import.source.help",
            "vault.sharing.deleted.open",
            "vault.sharing.vault.family.copyItems",
        ] {
            XCTAssertEqual(quiet(id), .quietAction, id)
        }
    }

    func testTheCardsOfSettingsAndThePressesOfAnItemsPageAreActionRows() {
        for id in [
            "vault.settings.passChange.open",
            "vault.settings.twoStep.open",
            "vault.settings.devices.open",
            "vault.settings.recovery.open",
            "vault.item.history.open.item-a",
            "vault.item.move.item-a",
        ] {
            XCTAssertEqual(quiet(id), .quietAction, id)
        }
        XCTAssertEqual(quiet("vault.settings.deletion.open"), .quietRowDanger)
        for id in [
            "vault.settings.passChange.close",
            "vault.settings.twoStep.close",
            "vault.settings.devices.close",
            "vault.settings.recovery.close",
            "vault.settings.deletion.close",
        ] {
            XCTAssertEqual(quiet(id), .quietLink, id)
        }
    }

    func testSignOutHasDangerWordsInSettingsAndIsALinkOnTheLockScreen() {
        XCTAssertEqual(quiet("vault.settings.signOut"), .quietRowDanger)
        XCTAssertEqual(quiet("lock.signOut"), .quietLink)
    }

    func testTheBacksOfTheDuplicateQuestionsAreLinks() {
        for id in [
            "vault.health.duplicate.item-a|item-b.back",
            "vault.health.duplicate.item-a|item-b.member.item-a.back",
            "vault.health.duplicate.item-a|item-b.member.item-b.back",
        ] {
            XCTAssertEqual(quiet(id), .quietLink, id)
        }
    }

    func testKeepThisOneAndMergeAreActionRowsAtBothSteps() {
        for id in [
            "vault.health.duplicate.item-a|item-b.member.item-a.keep",
            "vault.health.duplicate.item-a|item-b.member.item-a.keep.1",
            "vault.health.duplicate.item-a|item-b.merge",
            "vault.health.duplicate.item-a|item-b.merge.1",
        ] {
            XCTAssertEqual(quiet(id), .quietAction, id)
        }
    }

    func testForgetThisServerHasDangerWordsInSettingsAndStaysASecondPressOnTheLockScreen() {
        XCTAssertEqual(quiet("vault.settings.server.forget.forget"), .quietRowDanger)
        XCTAssertEqual(RowPressKind.of(style: IphonePressStyle.second, id: "lock.forget.forget"), .second)
        // Settings' press is named by its whole id, so another press that ends the same way does not take its words.
        XCTAssertNotEqual(quiet("lock.forget.forget"), .quietRowDanger)
    }

    func testThePressesThatWereAlreadyRightKeepTheirLook() {
        for id in [
            "firstRun.signIn",
            "vault.settings.quick.notNow",
            "vault.sharing.deleted.back",
            "vault.item.move.back",
            "vault.sharing.members.close",
            "vault.health.message.close",
            "vault.sharing.vault.family.rename.cancel",
            "vault.sharing.vault.work.leaveAsk.cancel",
            "vault.trash.item-a.purge.back",
        ] {
            XCTAssertEqual(quiet(id), .quietLink, id)
        }
        for id in [
            "vault.settings.deletion.open",
            "vault.sharing.vault.family.delete",
            "vault.sharing.vault.work.leave",
        ] {
            XCTAssertEqual(quiet(id), .quietRowDanger, id)
        }
    }

    func testAMainOrDangerPressNeverDrawsASymbol() {
        for style in [IphonePressStyle.main, IphonePressStyle.danger] {
            for id in ["vault.item.edit.1.generate", "lock.quick", "vault.settings.pages.sharing", "a.press.no.list.names"] {
                let kind = RowPressKind.of(style: style, id: id)
                XCTAssertFalse(kind.drawsSymbol, "\(style) \(id)")
                XCTAssertNil(RowPressView.drawnSymbol("wand.and.stars", kind: kind), "\(style) \(id)")
            }
        }
    }

    func testARowAndASecondPressDrawASymbolTheSystemKnows() {
        let drawing: [(IphonePressStyle, String)] = [
            (IphonePressStyle.choice, "firstRun.createAccount"),
            (IphonePressStyle.second, "lock.quick"),
            (IphonePressStyle.quiet, "vault.item.edit.1.generate"),
            (IphonePressStyle.quiet, "vault.settings.pages.sharing"),
        ]
        for (style, id) in drawing {
            let kind = RowPressKind.of(style: style, id: id)
            XCTAssertEqual(RowPressView.drawnSymbol("wand.and.stars", kind: kind), "wand.and.stars", id)
            XCTAssertNil(RowPressView.drawnSymbol(nil, kind: kind), id)
            XCTAssertNil(RowPressView.drawnSymbol("", kind: kind), id)
            XCTAssertNil(RowPressView.drawnSymbol("no.symbol.of.this.name", kind: kind), id)
        }
    }

    func testALinkAndDangerWordsStayTheirWordsAlone() {
        for id in ["firstRun.signIn", "lock.signOut", "vault.settings.signOut", "vault.settings.server.forget.forget"] {
            XCTAssertNil(RowPressView.drawnSymbol("wand.and.stars", kind: quiet(id)), id)
        }
    }

    func testARowsSymbolAndItsColumnGrowNoFurtherThanTheFirstAccessibilitySize() {
        XCTAssertEqual(RowLook.symbolColumn, 28)
        for size in [DynamicTypeSize.xSmall, .large, .xxxLarge, .accessibility1] {
            XCTAssertTrue(RowLook.symbolSizes.contains(size), "\(size)")
        }
        for size in [DynamicTypeSize.accessibility2, .accessibility3, .accessibility4, .accessibility5] {
            XCTAssertFalse(RowLook.symbolSizes.contains(size), "\(size)")
        }
    }

    func testTheHairlineAboveARowLedByASymbolStartsWhereItsWordsStart() {
        let wordsStart: [(column: CGFloat, start: CGFloat)] = [(28, 56), (33, 61), (40.5, 68.5)]
        for (column, start) in wordsStart {
            for inset in [RowLook.hairlineInset, RowLook.hairlineInsetAfterTile] {
                XCTAssertEqual(RowSections.hairlineStart(inset: inset, symbolColumn: column), start, "\(column)")
            }
        }
    }

    func testTheHairlineAboveARowWithNoSymbolKeepsTheStartOfItsBlock() {
        XCTAssertEqual(RowSections.hairlineStart(inset: RowLook.hairlineInset, symbolColumn: nil), 16)
        XCTAssertEqual(RowSections.hairlineStart(inset: RowLook.hairlineInsetAfterTile, symbolColumn: nil), 60)
    }

    /// A row's symbol stops growing at the first accessibility size while its words grow on, so it is placed by a guide
    /// and not by its own baseline: its first baseline stands half the words' cap height below its centre, which puts
    /// its centre on the middle of the capitals of the words' first line.
    func testACappedSymbolIsCentredOnTheCapitalsOfTheFirstLine() {
        XCTAssertEqual(RowLook.firstLineGuide(centre: 11, capHeight: 12), 17)
        XCTAssertEqual(RowLook.firstLineGuide(centre: 14, capHeight: 37), 32.5)
    }

    func testTheGuideGrowsWithTheWordsCapHeightWhileTheSymbolsCentreStaysPut() {
        let centre: CGFloat = 11
        var last = RowLook.firstLineGuide(centre: centre, capHeight: 12)
        for capHeight: CGFloat in [14, 20, 28, 37.5] {
            let guide = RowLook.firstLineGuide(centre: centre, capHeight: capHeight)
            XCTAssertGreaterThan(guide, last, "\(capHeight)")
            XCTAssertEqual(guide - capHeight / 2, centre, "\(capHeight)")
            last = guide
        }
    }

    /// The measure that follows the words' text size starts from the cap height of their 17-point text at the default
    /// size, about 12 points: not their size, their line's height or the height of their small letters.
    func testTheWordsCapHeightStartsFromTheirTextAtTheDefaultSize() {
        XCTAssertGreaterThan(RowLook.wordsCapHeight, 11)
        XCTAssertLessThan(RowLook.wordsCapHeight, 13)
    }
}
