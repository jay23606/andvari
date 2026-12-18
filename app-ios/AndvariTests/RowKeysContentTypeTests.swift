import AndvariCore
import UIKit
import XCTest
@testable import Andvari

/// No input kind of the shared code gets a password's or a username's content type from the row view's keys, so iOS
/// neither offers to keep what is typed into a row in the system's password store nor fills a stored password there.
/// Every kind whose text is a secret gets the one-time code type instead, which is not a password's type.
///
/// The kinds are read from the shared code itself (IphoneInputKind.values()), so a kind added there is checked too.
final class RowKeysContentTypeTests: XCTestCase {
    /// The content types no row may carry.
    private let refused: [UITextContentType] = [
        UITextContentType.password, UITextContentType.newPassword, UITextContentType.username
    ]

    /// Every entry of IphoneInputKind, in the shared code's order.
    private func everyKind() -> [IphoneInputKind] {
        let all = IphoneInputKind.values()
        var kinds: [IphoneInputKind] = []
        for index in 0..<all.size {
            if let kind = all.get(index: index) {
                kinds.append(kind)
            }
        }
        return kinds
    }

    /// Every kind is read, the kinds named below among them.
    @MainActor
    func test01_EveryKindOfTheSharedCodeIsRead() {
        let kinds = everyKind()
        XCTAssertEqual(kinds.count, Int(IphoneInputKind.values().size), "a kind of the shared code could not be read")
        let named = [
            RowNames.kindUsername, RowNames.kindOneTimeCode, RowNames.kindPassword, RowNames.kindNewPassword,
            RowNames.kindMasterPassword, RowNames.kindNewMasterPassword, RowNames.kindNoLearn,
        ]
        for kind in named {
            XCTAssertTrue(kinds.contains(kind), "\(kind.name) is not among the kinds read")
        }
    }

    /// No kind gets a password's or a username's content type.
    @MainActor
    func test02_NoKindGetsAPasswordOrUsernameContentType() {
        for kind in everyKind() {
            guard let content = RowKeys(kind).content else { continue }
            XCTAssertFalse(refused.contains(content), "\(kind.name): \(content.rawValue)")
        }
    }

    /// Every kind RowNames.isSecret names gets the one-time code type, the master password's kinds among them.
    @MainActor
    func test03_EverySecretKindGetsTheOneTimeCodeType() {
        let secrets = everyKind().filter { RowNames.isSecret($0) }
        XCTAssertTrue(secrets.contains(RowNames.kindMasterPassword), "MASTER_PASSWORD is not a secret kind")
        XCTAssertTrue(secrets.contains(RowNames.kindNewMasterPassword), "NEW_MASTER_PASSWORD is not a secret kind")
        for kind in secrets {
            XCTAssertEqual(RowKeys(kind).content?.rawValue, UITextContentType.oneTimeCode.rawValue, "\(kind.name)")
        }
    }

    /// A username is typed with the email keyboard and carries the email's content type.
    @MainActor
    func test04_AUsernameGetsTheEmailContentType() {
        XCTAssertEqual(RowKeys(RowNames.kindUsername).content?.rawValue, UITextContentType.emailAddress.rawValue)
    }
}
