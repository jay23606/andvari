import AndvariCore
import AuthenticationServices
import Foundation
import SafariServices

/// The extension's native messages. `{"type": "appServer"}` asks which server the andvari app uses, so the extension
/// can use the same one (extension/src/appserver.ts). `saveKey` and `queueSave` hand a login the extension sealed to the
/// app's save queue. `vaultOpen`, `vaultSecret` and `vaultClose` are the extension's only vault: the fill the app hands
/// its extensions, opened behind Face ID (AppVaultSession below).
final class SafariWebExtensionHandler: NSObject, NSExtensionRequestHandling {
    func beginRequest(with context: NSExtensionContext) {
        let item = context.inputItems.first as? NSExtensionItem
        let message = item?.userInfo?[SFExtensionMessageKey] as? [String: Any]
        switch message?["type"] as? String {
        case "appServer":
            // The server the app published in its App Group's suite (IosExtensionFill.appServer), or nil.
            let origin = IosExtensionFill.companion.appServer()
            // NSNull reaches the extension as null: the app has no server yet.
            // nativeSave: on iOS 26.2 and later the system offers to save passwords to andvari itself (the AutoFill
            // extension's save request), so the web extension then shows no save prompt of its own.
            // Only while andvari is the enabled AutoFill provider: otherwise the system never calls it, and the
            // extension's own prompt must stay. Asked of the system now, at every answer (the person changes it in
            // Settings without opening the app); the app's last published value is the fallback if it does not answer.
            var answer: [String: Any] = ["ok": true, "type": "appServer", "url": origin.map { $0 as Any } ?? NSNull(), "nativeSave": false]
            guard #available(iOS 26.2, *) else {
                reply(answer, to: context)
                return
            }
            let published = IosExtensionFill.companion.providerEnabled()
            let lock = NSLock()
            var answered = false
            let finish: (Bool) -> Void = { enabled in
                lock.lock()
                let first = !answered
                answered = true
                lock.unlock()
                guard first else { return }
                answer["nativeSave"] = enabled
                self.reply(answer, to: context)
            }
            ASCredentialIdentityStore.shared.getState { finish($0.isEnabled) }
            DispatchQueue.global().asyncAfter(deadline: .now() + 1.5) { finish(published) }
        case "saveKey":
            // The account a captured login may be sealed to, as the app published it (public material), or null.
            let key = Self.savesDirectory().flatMap { try? String(contentsOf: $0.appendingPathComponent("key.json"), encoding: .utf8) }
            reply(["ok": true, "type": "saveKey", "key": key.map { $0 as Any } ?? NSNull()], to: context)
        case "queueSave":
            let queued = Self.queueSave(id: message?["id"] as? String, entry: message?["entry"] as? String)
            reply(["ok": true, "type": "queueSave", "queued": queued == .queued, "taken": queued == .taken], to: context)
        case "vaultOpen":
            AppVaultSession.open { self.reply($0, to: context) }
        case "vaultSecret":
            AppVaultSession.secret(
                ticket: message?["ticket"] as? String,
                itemId: message?["itemId"] as? String,
                want: message?["want"] as? String,
                name: message?["name"] as? String,
                fields: message?["fields"] as? [String] ?? []
            ) { self.reply($0, to: context) }
        case "vaultClose":
            AppVaultSession.close(ticket: message?["ticket"] as? String)
            reply(["ok": true, "type": "vaultClose"], to: context)
        default:
            reply(["ok": false], to: context)
        }
    }

    // The save queue, in the layout and bounds of the Kotlin core (FileSaveQueue, SaveQueue): `saves/q-<id>.json`,
    // at most 50 entries of at most 8 KiB. An entry is ciphertext sealed by the extension; this never sees a login.
    // The fill's own queueSave is not used here: it takes the login in the clear and seals it itself, while the
    // extension hands an entry it has already sealed, under an id of its own that may be taken.
    private static let maxEntries = 50
    private static let maxEntryBytes = 8 * 1024

    /// The folder of the save queue the app reads, in its App Group (IosExtensionFill.savesFolder): its published key
    /// (`key.json`) and the entries waiting for it. Nil where the group is not provisioned.
    private static func savesDirectory() -> URL? {
        IosExtensionFill.companion.savesFolder().map { URL(fileURLWithPath: $0, isDirectory: true) }
    }

    private enum Queued { case queued, taken, refused }

    /// An entry is never replaced: it is written to a temporary file of its own and renamed into place with
    /// RENAME_EXCL, which fails when the name is taken (as the core's FileSaveQueue does). The extension mints a new id
    /// for every capture, so a taken id is answered as such and it tries again under another.
    private static func queueSave(id: String?, entry: String?) -> Queued {
        guard let id, let entry, let dir = savesDirectory(),
              id.range(of: "\\A[A-Za-z0-9-]{1,64}\\z", options: .regularExpression) != nil,
              let data = entry.data(using: .utf8), !data.isEmpty, data.count <= maxEntryBytes
        else { return .refused }
        let fm = FileManager.default
        // Only while the app has published a key: no account, no queue.
        guard fm.fileExists(atPath: dir.appendingPathComponent("key.json").path) else { return .refused }
        let queued = ((try? fm.contentsOfDirectory(atPath: dir.path)) ?? []).filter { $0.hasPrefix("q-") && $0.hasSuffix(".json") }
        if queued.count >= maxEntries { return .refused }
        let file = dir.appendingPathComponent("q-\(id).json")
        let tmp = dir.appendingPathComponent("q-\(id).json.\(UUID().uuidString).tmp")
        do {
            try data.write(to: tmp, options: [.withoutOverwriting, .completeFileProtectionUnlessOpen])
        } catch {
            return .refused
        }
        if renamex_np(tmp.path, file.path, UInt32(RENAME_EXCL)) != 0 {
            let taken = errno == EEXIST
            try? fm.removeItem(at: tmp)
            return taken ? .taken : .refused
        }
        return .queued
    }

    private func reply(_ body: [String: Any], to context: NSExtensionContext) {
        let response = NSExtensionItem()
        response.userInfo = [SFExtensionMessageKey: body]
        context.completeRequest(returningItems: [response], completionHandler: nil)
    }
}

/// The Safari extension's vault: it has no sign-in of its own. This opens the fill the app hands its extensions
/// (`IosExtensionFill`: the record the app wrote for filling, quick unlock's gates, the Face ID prompt over the record's
/// key, then the fill snapshot; no network, no password KDF, no tokens). The prompt's words are the shared code's.
///
/// What crosses to the extension, and when:
/// - `open` answers with the logins' names, usernames and web addresses. No password and no one-time code.
/// - `open` also lists the payment cards: a name and a masked line each.
/// - `secret` answers with ONE thing of one item: a login's username and password (`want: "login"`), its current
///   one-time code (`want: "code"`), or the named fields of one card (`want: "card"`). Never more than was asked.
/// Nothing of the vault is read unless the unlock answered `Unlocked`; every other answer, and a fill that is not there,
/// gives the extension a state and at most a line to show.
///
/// How long an unlock lasts: one Face ID opens the vault for this process for at most `lifetime` seconds, under a
/// random ticket only the caller of `open` holds. `close` (the popup went away), the deadline, or a new `open` wipes
/// the keys. The deadline is checked on a monotonic clock at every use, not only by a timer. iOS may end this process
/// between two messages; `secret` then finds nothing open and runs Face ID again itself, so a fill still completes.
enum AppVaultSession {
    private static let lifetime: TimeInterval = 90
    /// The fill, only after its unlock answered `Unlocked` and until the next wipe: the one state in which a login, a
    /// password, a card or a one-time code is read.
    private static var vault: IosExtensionFill?
    private static var ticket: String?
    private static var deadline: UInt64 = 0
    private static var expiry: DispatchWorkItem?
    /// Bumped by every unlock and wipe: an unlock that finishes after a later one keeps nothing.
    private static var generation = 0
    /// When this process loaded the handler: with the pid, it tells whether two messages met the same process.
    private static let processStart = Date()

    /// What a reply says about this process, for the popup's Details. No secret: a pid, times and booleans.
    @MainActor
    private static func diag(asked: String?) -> [String: Any] {
        [
            "pid": Int(ProcessInfo.processInfo.processIdentifier),
            "processAgeSeconds": Int(Date().timeIntervalSince(processStart)),
            "hadVault": vault != nil,
            "ticketGiven": asked != nil,
            "ticketFound": asked != nil && asked == ticket,
            "pastDeadline": vault != nil && monotonicNow() >= deadline,
        ]
    }

    /// Kotlin suspend functions are called from the main thread.
    private static func onMain(_ work: @escaping @MainActor () async -> Void) {
        Task { @MainActor in await work() }
    }

    /// Nanoseconds on a clock that keeps counting while the device sleeps.
    private static func monotonicNow() -> UInt64 {
        clock_gettime_nsec_np(CLOCK_MONOTONIC)
    }

    /// The line for a fill with nothing to open, and for any answer that comes with no line of its own.
    private static var absentLine: String { IosExtensionWords.shared.of(gate: ExtensionGate.nothingToFill) }

    @MainActor
    private static func wipe() {
        generation += 1
        expiry?.cancel()
        expiry = nil
        vault?.close()
        vault = nil
        ticket = nil
        deadline = 0
    }

    /// The open vault, if the deadline has not passed; a vault past it is wiped here.
    @MainActor
    private static func live() -> IosExtensionFill? {
        guard let vault else { return nil }
        if monotonicNow() >= deadline {
            wipe()
            return nil
        }
        return vault
    }

    /// The gates, Face ID, then the fill snapshot. The result is one of: "open" (with a fresh ticket), "openApp" (with
    /// the line to show), or "cancelled". Only `Unlocked` keeps a vault. With `name`, the prompt names the login about
    /// to be used (the core cuts it to one short line, and refuses one with nothing left to show).
    @MainActor
    private static func unlock(naming name: String? = nil) async -> (state: String, message: String?) {
        wipe()
        let mine = generation
        // No fill entry (no group folder, or the App Group is not granted): nothing can open.
        guard let fresh = IosExtensionFill.companion.shipping() else {
            return ("openApp", absentLine)
        }
        let availability = fresh.availability()
        if availability is ExtensionAvailability.Ready {
            // A fill may start: the prompt follows.
        } else if let refused = availability as? ExtensionAvailability.Refused {
            let line = fresh.wordsForAvailability(availability: refused) ?? absentLine
            fresh.close()
            return ("openApp", line)
        } else {
            fresh.close()
            return ("openApp", absentLine)
        }
        let result: ExtensionUnlock
        do {
            if let name {
                result = try await fresh.unlockNaming(name: name)
            } else {
                result = try await fresh.unlock()
            }
        } catch {
            // A cancellation from the core ends the request as the person's cancel, never as an open vault.
            fresh.close()
            return ("cancelled", nil)
        }
        if result is ExtensionUnlock.Unlocked {
            // The only answer that goes on to keep the vault.
        } else if result is ExtensionUnlock.Cancelled || result is ExtensionUnlock.Closed {
            fresh.close()
            return ("cancelled", nil)
        } else if result is ExtensionUnlock.Refused || result is ExtensionUnlock.UseApp || result is ExtensionUnlock.KeyGone
            || result is ExtensionUnlock.FillCopyAbsent || result is ExtensionUnlock.FillCopyUnreadable {
            let line = fresh.wordsForUnlock(unlock: result) ?? absentLine
            fresh.close()
            return ("openApp", line)
        } else {
            fresh.close()
            return ("openApp", absentLine)
        }
        var bytes = [UInt8](repeating: 0, count: 32)
        // Another unlock or a close ran while Face ID was up: this one keeps nothing.
        guard mine == generation, SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else {
            fresh.close()
            return ("cancelled", nil)
        }
        wipe()
        vault = fresh
        ticket = bytes.map { String(format: "%02x", $0) }.joined()
        deadline = monotonicNow() + UInt64(lifetime * 1_000_000_000)
        let timer = DispatchWorkItem { Task { @MainActor in wipe() } }
        expiry = timer
        DispatchQueue.main.asyncAfter(deadline: .now() + lifetime, execute: timer)
        return ("open", nil)
    }

    static func open(_ done: @escaping ([String: Any]) -> Void) {
        onMain {
            let before = diag(asked: nil)
            let (state, message) = await unlock()
            var body: [String: Any] = ["ok": true, "type": "vaultOpen", "state": state, "diag": before]
            if let message { body["message"] = message }
            if state == "open", let vault = live(), let ticket {
                body["ticket"] = ticket
                if let ready = vault.availability() as? ExtensionAvailability.Ready { body["email"] = ready.emailNorm }
                // Names, usernames and addresses only.
                body["items"] = vault.logins(sites: []).map { login -> [String: Any] in
                    ["itemId": login.itemId, "name": login.name, "username": login.username, "uris": login.uris, "hasTotp": login.hasTotp]
                }
                // Cards: the name and a masked line. No number, date or code.
                body["cards"] = vault.cards().map { card -> [String: Any] in
                    ["itemId": card.itemId, "name": card.name, "subtitle": card.subtitle, "hasNumber": card.hasNumber, "hasExpiry": card.hasExpiry, "hasCvv": card.hasCvv, "hasName": card.hasName]
                }
            }
            done(body)
        }
    }

    /// The card fields a caller may name; anything else is ignored.
    private static let cardFields: Set<String> = ["number", "expMonth", "expYear", "cvv", "name", "postal"]

    static func secret(ticket asked: String?, itemId: String?, want: String?, name: String?, fields: [String], _ done: @escaping ([String: Any]) -> Void) {
        onMain {
            guard let itemId, !itemId.isEmpty, want == "login" || want == "code" || want == "card" else {
                done(["ok": true, "type": "vaultSecret", "state": "refused"])
                return
            }
            // The open vault serves only the caller that opened it. Anything else is a new unlock whose prompt names the
            // login the caller named; the name is checked against the item once the vault is open, so a prompt never
            // names one login while another is released.
            let found = diag(asked: asked)
            let answer = done
            let done: ([String: Any]) -> Void = { body in
                var body = body
                body["diag"] = found
                answer(body)
            }
            var ownUnlock = false
            if live() == nil || asked == nil || asked != ticket {
                guard let name, !name.isEmpty else {
                    done(["ok": true, "type": "vaultSecret", "state": "refused"])
                    return
                }
                let (state, message) = await unlock(naming: name)
                if state != "open" {
                    var body: [String: Any] = ["ok": true, "type": "vaultSecret", "state": state]
                    if let message { body["message"] = message }
                    done(body)
                    return
                }
                ownUnlock = true
            }
            defer {
                // A vault this call opened itself is not kept: its ticket was never handed out.
                if ownUnlock { wipe() }
            }
            // The gates are asked again at every release, not only at the unlock: a sign-out, a server switch, a policy
            // that now forbids the cache, Face ID turned off or a removed record ends this vault at once, though its
            // ticket and its 90 seconds have not run out. Only Ready goes on.
            if let open = live() {
                let availability = open.availability()
                if availability is ExtensionAvailability.Ready {
                    // The gates still hold.
                } else if let refused = availability as? ExtensionAvailability.Refused {
                    let line = open.wordsForAvailability(availability: refused) ?? absentLine
                    wipe()
                    done(["ok": true, "type": "vaultSecret", "state": "openApp", "message": line])
                    return
                } else {
                    wipe()
                    done(["ok": true, "type": "vaultSecret", "state": "openApp", "message": absentLine])
                    return
                }
            }
            guard let vault = live() else {
                done(["ok": true, "type": "vaultSecret", "state": "refused"])
                return
            }
            var body: [String: Any] = ["ok": true, "type": "vaultSecret", "state": "secret"]
            if want == "card" {
                // One card, and of it only the fields asked for (the form's own fields, or the one being copied).
                guard let card = vault.cards().first(where: { $0.itemId == itemId }), !ownUnlock || card.name == name else {
                    done(["ok": true, "type": "vaultSecret", "state": "refused"])
                    return
                }
                var released: [String: String] = [:]
                for field in Set(fields).intersection(cardFields) {
                    if let value = vault.cardField(itemId: itemId, field: field) { released[field] = value }
                }
                body["card"] = released
                done(body)
                return
            }
            guard let login = vault.logins(sites: []).first(where: { $0.itemId == itemId }), !ownUnlock || login.name == name else {
                done(["ok": true, "type": "vaultSecret", "state": "refused"])
                return
            }
            if want == "code" {
                guard let code = vault.oneTimeCode(itemId: itemId) else {
                    done(["ok": true, "type": "vaultSecret", "state": "refused"])
                    return
                }
                body["totpCode"] = code
            } else {
                guard let credential = vault.credential(itemId: itemId) else {
                    done(["ok": true, "type": "vaultSecret", "state": "refused"])
                    return
                }
                body["username"] = credential.username
                body["password"] = credential.password
            }
            done(body)
        }
    }

    static func close(ticket asked: String?) {
        onMain {
            if asked != nil, asked == ticket { wipe() }
        }
    }
}
