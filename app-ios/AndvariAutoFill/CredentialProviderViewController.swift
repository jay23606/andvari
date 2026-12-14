import AndvariCore
import AuthenticationServices
import os
import UIKit

/// System AutoFill (design 2026-11-09, "AutoFill"). Fill only: this process never contacts the server and never
/// runs the password KDF. It reads the app's encrypted snapshot from the App Group, unlocks it with Face ID through
/// the same Secure Enclave key and gates as the app's quick unlock, hands iOS the one credential, and zeroes the keys.
/// A fill queues a use of the item for the app to record, sealed to the account's published key.
final class CredentialProviderViewController: ASCredentialProviderViewController, UITableViewDataSource, UITableViewDelegate, UISearchBarDelegate {
    private enum Mode {
        case list
        case oneTimeCodeList
        case single(recordIdentifier: String, oneTimeCode: Bool)
        case configuration
        /// A login the system asked to save was not queued: the page says why and offers only Cancel. It carries the
        /// reason and nothing of the login.
        case notKept(SaveNotQueued)
        /// A passkey sign-in for the site id `rpId`, answered with the request's own `clientDataHash`. With an item id
        /// and a credential id the system named the passkey; without them the list is shown, its passkeys first, and
        /// `allowed` holds the credential ids the site accepts (empty: any).
        case passkey(itemId: String?, credentialId: Data?, rpId: String, clientDataHash: Data, allowed: [Data])
        /// A site asks for a new passkey for the site id `rpId` and the account `userName` with the handle `userHandle`,
        /// answered with the request's own `clientDataHash`. `acceptsEs256` says whether the site offers ES256, and
        /// `excluded` holds the credential ids the site names as already its own (empty when it names none).
        case passkeyRegistration(rpId: String, userName: String, userHandle: Data, clientDataHash: Data, acceptsEs256: Bool, excluded: [Data])
    }

    private static let log = Logger(subsystem: "io.silencelen.andvari.autofill", category: "save")
    /// The fill the app hands its extensions; nil while the app has not written its group folder or the App Group is
    /// not granted, and then nothing is offered.
    private let vault: IosExtensionFill? = IosExtensionFill.companion.shipping()
    /// This view's own unlock answered `Unlocked` and nothing has ended since: the only state in which a login, a
    /// password or a one-time code is read.
    private var open = false
    private var mode: Mode = .list
    /// The request's sites, each with the kind iOS gave it: the list marks "For this site" by these alone, and an App ID
    /// marks nothing. Empty for a chosen suggestion, whose request names no page.
    private var hosts: [FillSite] = []
    /// The identity the person chose above the keyboard, with its kind; nil for every other request.
    private var chosen: FillSite?
    private var logins: [FillLogin] = []
    private var shown: [FillLogin] = []
    /// The passkeys for the site id of a passkey request, shown above the logins; empty for every other request.
    private var passkeyRows: [IphonePasskeyIdentity] = []
    private var passkeyShown: [IphonePasskeyIdentity] = []
    private var started = false
    /// The unlock in flight, so it is cancelled when the request ends first.
    private var unlocking: Task<Void, Never>?
    /// The request has been answered (completed or cancelled): nothing may answer it again.
    private var finished = false
    private var hostObserver: NSObjectProtocol?
    private var listTimeout: Timer?
    /// How long an unlocked list may stay up before the keys are dropped and the request is cancelled.
    private static let listLifetime: TimeInterval = 120

    private let message = UILabel()
    private let table = UITableView(frame: .zero, style: .insetGrouped)
    private let search = UISearchBar()

    // MARK: - Requests from iOS

    /// The one place a service identifier's value is read: each with its kind, as the shared code's typed site. An App
    /// ID names an app, never a web site, whatever its labels look like; a kind this build does not know is read the
    /// same way, so nothing unknown is ever taken for a web address.
    private static func fillSites(_ ids: [ASCredentialServiceIdentifier]) -> [FillSite] {
        ids.map { (id) -> FillSite in
            if #available(iOS 26.2, *), id.type == ASCredentialServiceIdentifier.IdentifierType.app {
                return FillSite.companion.app(value: id.identifier)
            }
            switch id.type {
            case ASCredentialServiceIdentifier.IdentifierType.domain: return FillSite.companion.domain(value: id.identifier)
            case ASCredentialServiceIdentifier.IdentifierType.URL: return FillSite.companion.url(value: id.identifier)
            default: return FillSite.companion.app(value: id.identifier)
            }
        }
    }

    override func prepareCredentialList(for serviceIdentifiers: [ASCredentialServiceIdentifier]) {
        mode = .list
        hosts = Self.fillSites(serviceIdentifiers)
    }

    /// A passkey request is active: the list as for `prepareCredentialList(for:)`, with the site's passkeys above it.
    override func prepareCredentialList(for serviceIdentifiers: [ASCredentialServiceIdentifier], requestParameters: ASPasskeyCredentialRequestParameters) {
        mode = .passkey(
            itemId: nil,
            credentialId: nil,
            rpId: requestParameters.relyingPartyIdentifier,
            clientDataHash: requestParameters.clientDataHash,
            allowed: requestParameters.allowedCredentials
        )
        hosts = Self.fillSites(serviceIdentifiers)
    }

    @available(iOS 18.0, *)
    override func prepareOneTimeCodeCredentialList(for serviceIdentifiers: [ASCredentialServiceIdentifier]) {
        mode = .oneTimeCodeList
        hosts = Self.fillSites(serviceIdentifiers)
    }

    /// Every fill needs Face ID, so there is never a credential without interaction.
    override func provideCredentialWithoutUserInteraction(for credentialRequest: any ASCredentialRequest) {
        fail(.userInteractionRequired)
    }

    override func prepareInterfaceToProvideCredential(for credentialRequest: any ASCredentialRequest) {
        // The request names no page, only the suggestion the person chose: the list names no site for it, and the
        // chosen identity fills without the list only when the shared code vouches for it.
        hosts = []
        chosen = Self.fillSites([credentialRequest.credentialIdentity.serviceIdentifier]).first
        if credentialRequest.type == .passkeyAssertion {
            // The record is the login's item id; a passkey request without one is never answered with a password.
            guard let request = credentialRequest as? ASPasskeyCredentialRequest,
                  let identity = request.credentialIdentity as? ASPasskeyCredentialIdentity,
                  let record = identity.recordIdentifier else {
                fail(.credentialIdentityNotFound)
                return
            }
            mode = .passkey(
                itemId: record,
                credentialId: identity.credentialID,
                rpId: identity.relyingPartyIdentifier,
                clientDataHash: request.clientDataHash,
                allowed: []
            )
            return
        }
        guard let record = credentialRequest.credentialIdentity.recordIdentifier else {
            mode = .list
            return
        }
        var oneTimeCode = false
        if #available(iOS 18.0, *) {
            oneTimeCode = credentialRequest.type == .oneTimeCode
        }
        mode = .single(recordIdentifier: record, oneTimeCode: oneTimeCode)
    }

    /// The person picked andvari to create a passkey for a site. The request's values are kept for after the unlock, the
    /// way a passkey sign-in keeps its own; the passkey is made only once this view's own unlock has opened the fill.
    /// A request that is not a passkey request is refused before any prompt.
    override func prepareInterface(forPasskeyRegistration registrationRequest: any ASCredentialRequest) {
        guard let request = registrationRequest as? ASPasskeyCredentialRequest,
              let identity = request.credentialIdentity as? ASPasskeyCredentialIdentity else {
            fail(.failed)
            return
        }
        var excluded: [Data] = []
        if #available(iOS 18.0, *) {
            excluded = request.excludedCredentials?.map(\.credentialID) ?? []
        }
        mode = .passkeyRegistration(
            rpId: identity.relyingPartyIdentifier,
            userName: identity.userName,
            userHandle: identity.userHandle,
            clientDataHash: request.clientDataHash,
            acceptsEs256: request.supportedAlgorithms.contains { $0.rawValue == -7 },
            excluded: excluded
        )
    }

    override func prepareInterfaceForExtensionConfiguration() {
        mode = .configuration
    }

    /// iOS 26.2: the system offers to save a login to andvari. This process cannot reach the server and holds no
    /// key, so the login is sealed to the account's public key and queued for the app, which shows it before it is
    /// written. No unlock and no interface are needed for that.
    ///
    /// Each request is an entry of its own: the core mints its id. The request's `sessionID` starts again at "1" in
    /// every extension process, so it names nothing and is only logged, for diagnosis.
    ///
    /// A login that was not queued is not dropped without a word: the request asks for interaction, so the system can
    /// call `prepareInterface(for:)` with the save request, where the queue is tried once more and the page says why
    /// it was not kept. A refusal writes nothing, so the second try cannot queue the login twice.
    @available(iOS 26.2, *)
    override func performWithoutUserInteractionIfPossible(savePasswordRequest: ASSavePasswordRequest) {
        guard let reason = Self.queueOrWhy(savePasswordRequest, into: vault) else {
            Self.log.debug("save request \(savePasswordRequest.sessionID, privacy: .public): queued")
            extensionContext.completeSavePasswordRequest(completionHandler: nil)
            return
        }
        // Only the reason's name is logged: nothing of the login.
        Self.log.error("save request \(savePasswordRequest.sessionID, privacy: .public): not queued, \(reason.name, privacy: .public)")
        extensionContext.cancelRequest(withError: NSError(domain: ASExtensionErrorDomain, code: ASExtensionError.userInteractionRequired.rawValue))
    }

    /// iOS 26.2: the save asked for interaction, and the system is about to present this view. Nothing is carried over
    /// from the call without interaction, which may have been made on another instance: the queue is tried once here.
    /// Queued now, the request is completed and no page is needed; otherwise the page shows the reason's sentence.
    @available(iOS 26.2, *)
    override func prepareInterface(for savePasswordRequest: ASSavePasswordRequest) {
        guard let reason = Self.queueOrWhy(savePasswordRequest, into: vault) else {
            finished = true
            extensionContext.completeSavePasswordRequest(completionHandler: nil)
            return
        }
        mode = .notKept(reason)
    }

    /// One try at queueing the login of a save request: nil once queued, else why not. With no fill entry nothing can
    /// be queued, which is the fault reason. The login is read from the request and kept nowhere. The site goes with its
    /// kind: the shared code refuses a save named only by an App ID.
    @available(iOS 26.2, *)
    private static func queueOrWhy(_ request: ASSavePasswordRequest, into vault: IosExtensionFill?) -> SaveNotQueued? {
        guard let vault, let site = fillSites([request.serviceIdentifier]).first else { return SaveNotQueued.fault }
        let credential = request.credential
        return vault.queueSaveOrWhy(
            site: site,
            displayName: request.serviceIdentifier.displayName,
            username: credential.user,
            password: credential.password
        )
    }

    // MARK: - View

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemGroupedBackground

        let bar = UINavigationBar()
        let item = UINavigationItem(title: "andvari")
        item.leftBarButtonItem = UIBarButtonItem(systemItem: .cancel, primaryAction: UIAction { [weak self] _ in self?.fail(.userCanceled) })
        bar.items = [item]

        message.numberOfLines = 0
        message.textAlignment = .center
        message.textColor = .secondaryLabel
        message.font = .preferredFont(forTextStyle: .body)
        message.adjustsFontForContentSizeCategory = true

        search.placeholder = "Search logins"
        search.delegate = self
        search.autocapitalizationType = .none
        search.isHidden = true

        table.dataSource = self
        table.delegate = self
        table.isHidden = true

        let stack = UIStackView(arrangedSubviews: [bar, search, message, table])
        stack.axis = .vertical
        stack.setCustomSpacing(24, after: search)
        stack.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            stack.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            stack.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            stack.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        guard !started else { return }
        started = true
        // The app this sheet is over went to the background: the fill is over, and so is the unlock.
        hostObserver = NotificationCenter.default.addObserver(forName: .NSExtensionHostDidEnterBackground, object: nil, queue: .main) { [weak self] _ in
            self?.fail(.userCanceled)
        }
        start()
    }

    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        end()
    }

    /// Stop everything that could still act: the unlock in flight, the timer, and the keys.
    private func end() {
        open = false
        unlocking?.cancel()
        unlocking = nil
        listTimeout?.invalidate()
        listTimeout = nil
        if let hostObserver {
            NotificationCenter.default.removeObserver(hostObserver)
            self.hostObserver = nil
        }
        vault?.close()
    }

    /// The line for a fill with nothing to open, and for any answer that comes with no line of its own.
    private static var absentLine: String { IosExtensionWords.shared.of(gate: ExtensionGate.nothingToFill) }

    private func start() {
        // A request already answered (a save queued as the view was prepared) starts nothing.
        guard !finished else { return }
        if case .configuration = mode {
            show(IosExtensionWords.shared.providerChosen())
            return
        }
        // A save that was not kept: its sentence and the bar's Cancel only. No availability read, no unlock, no list.
        if case let .notKept(reason) = mode {
            show(IosExtensionWords.shared.of(reason: reason))
            return
        }
        guard let vault else {
            show(Self.absentLine)
            return
        }
        let availability = vault.availability()
        if availability is ExtensionAvailability.Ready {
            // A fill may start: the prompt follows.
        } else if let refused = availability as? ExtensionAvailability.Refused {
            show(vault.wordsForAvailability(availability: refused) ?? Self.absentLine)
            return
        } else {
            show(Self.absentLine)
            return
        }
        // Making a passkey asks with a prompt that names the site id; every other request asks the plain unlock.
        let makeFor: String?
        if case let .passkeyRegistration(rpId, _, _, _, _, _) = mode {
            makeFor = rpId
        } else {
            makeFor = nil
        }
        unlocking = Task { @MainActor [weak self] in
            guard let self else { return }
            let result: ExtensionUnlock
            do {
                if let makeFor {
                    result = try await vault.unlockToMakePasskey(rpId: makeFor)
                } else {
                    result = try await vault.unlock()
                }
            } catch {
                // A cancellation from the core ends the request as the person's cancel, never as a fill.
                fail(.userCanceled)
                return
            }
            // The request ended while Face ID was up: the core kept nothing, and nothing is answered twice.
            guard !Task.isCancelled, !finished else { return }
            answered(result, by: vault)
        }
    }

    /// Every answer of the unlock by name; only `Unlocked` leads on to the list and to any read.
    private func answered(_ result: ExtensionUnlock, by vault: IosExtensionFill) {
        if result is ExtensionUnlock.Unlocked {
            open = true
            unlocked()
        } else if result is ExtensionUnlock.Cancelled || result is ExtensionUnlock.Closed {
            fail(.userCanceled)
        } else if result is ExtensionUnlock.Refused || result is ExtensionUnlock.UseApp || result is ExtensionUnlock.KeyGone
            || result is ExtensionUnlock.FillCopyAbsent || result is ExtensionUnlock.FillCopyUnreadable {
            show(vault.wordsForUnlock(unlock: result) ?? Self.absentLine)
        } else {
            show(Self.absentLine)
        }
    }

    private func unlocked() {
        guard open, let vault else {
            fail(.credentialIdentityNotFound)
            return
        }
        switch mode {
        case let .single(record, oneTimeCode):
            // The suggestion named a record and no page: it fills without the list only when the shared code vouches
            // for the chosen identity as one the suggestion store may hold for that login now. Otherwise the person
            // picks from the list, which names no site for this request, so every pick asks first.
            if let chosen, vault.quickTypeFillable(itemId: record, identity: chosen) {
                complete(itemId: record, sites: [chosen], oneTimeCode: oneTimeCode, confirmed: false)
            } else {
                mode = oneTimeCode ? .oneTimeCodeList : .list
                unlocked()
            }
        case .oneTimeCodeList:
            // The logins for these sites before those without a code are left out: whether any stood says what an
            // empty list lacks.
            let found = vault.logins(sites: hosts)
            logins = found.filter(\.hasTotp)
            showList(anyLogin: !found.isEmpty)
        case .list, .configuration:
            logins = vault.logins(sites: hosts)
            showList(anyLogin: !logins.isEmpty)
        case let .passkey(itemId, credentialId, rpId, _, _):
            if let itemId, let credentialId {
                completePasskey(itemId: itemId, credentialId: credentialId.base64EncodedString())
            } else {
                // Only the passkeys whose own site id is this one; the signing call checks it again.
                passkeyRows = vault.passkeys(rpId: rpId)
                logins = vault.logins(sites: hosts)
                showList(anyLogin: !logins.isEmpty)
            }
        case .passkeyRegistration:
            completeRegistration()
        case .notKept:
            // The page of a save that was not kept never unlocks, so it never comes here.
            break
        }
    }

    /// The list of `logins`; `anyLogin` says whether the vault held any login for these hosts before a filter.
    private func showList(anyLogin: Bool) {
        shown = logins
        passkeyShown = passkeyRows
        if logins.isEmpty, passkeyRows.isEmpty {
            var oneTimeCodes = false
            if case .oneTimeCodeList = mode { oneTimeCodes = true }
            show(IosExtensionWords.shared.nothingToList(oneTimeCodes: oneTimeCodes, anyLogin: anyLogin))
            return
        }
        message.isHidden = true
        search.isHidden = false
        table.isHidden = false
        table.reloadData()
        // An unlocked list does not stay up indefinitely with the keys in memory.
        listTimeout?.invalidate()
        listTimeout = Timer.scheduledTimer(withTimeInterval: Self.listLifetime, repeats: false) { [weak self] _ in
            self?.fail(.userCanceled)
        }
    }

    private func show(_ text: String) {
        table.isHidden = true
        search.isHidden = true
        message.isHidden = false
        message.text = text
    }

    // MARK: - Completing

    /// Hand iOS login `itemId` through the shared code's gated release for a request of `sites`. `confirmed` says
    /// whether the person said yes on the confirm: the shared code releases a login that is not for the request's site
    /// only with that yes, and only `releaseAfterYes` passes it.
    private func complete(itemId: String, sites: [FillSite], oneTimeCode: Bool, confirmed: Bool) {
        guard !finished else { return }
        guard open, let vault else {
            fail(.credentialIdentityNotFound)
            return
        }
        defer { end() }
        if oneTimeCode {
            guard #available(iOS 18.0, *), let released = vault.release(itemId: itemId, sites: sites, oneTimeCode: true, confirmed: confirmed) else {
                fail(.credentialIdentityNotFound)
                return
            }
            // The fill is one use of the item: queued for the app to record, and nothing here waits on it.
            _ = vault.queueUse(itemId: itemId)
            finished = true
            extensionContext.completeOneTimeCodeRequest(using: ASOneTimeCodeCredential(code: released.secret))
            return
        }
        guard let released = vault.release(itemId: itemId, sites: sites, oneTimeCode: false, confirmed: confirmed) else {
            fail(.credentialIdentityNotFound)
            return
        }
        _ = vault.queueUse(itemId: itemId)
        finished = true
        extensionContext.completeRequest(withSelectedCredential: ASPasswordCredential(user: released.username, password: released.secret))
    }

    /// The confirm before a login that is not for the request's site is filled: the shared code's words for `ask`, the
    /// press that fills nothing as the cancel, and no preferred action. Only its yes reaches `releaseAfterYes`.
    private func askBeforeOtherSite(_ login: FillLogin, _ ask: FillPickAsk, oneTimeCode: Bool) {
        let words = IosExtensionWords.shared.of(ask: ask)
        let alert = UIAlertController(title: words.title, message: words.line, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: words.cancel, style: .cancel) { _ in })
        alert.addAction(UIAlertAction(title: words.fill, style: .default) { [weak self] _ in
            self?.releaseAfterYes(login, oneTimeCode: oneTimeCode)
        })
        present(alert, animated: true)
    }

    /// The confirm's yes: the one place a release says the person said yes.
    private func releaseAfterYes(_ login: FillLogin, oneTimeCode: Bool) {
        complete(itemId: login.itemId, sites: hosts, oneTimeCode: oneTimeCode, confirmed: true)
    }

    /// Answer the passkey request with login `itemId`'s passkey `credentialId` (standard base64). The core signs only for
    /// a record whose own site id is the request's and that the request's allow list holds, and sets the user-verified
    /// flag from `open`, which only this view's own unlock sets. Every byte value crosses as standard base64.
    private func completePasskey(itemId: String, credentialId: String) {
        guard !finished else { return }
        guard open, let vault, case let .passkey(_, _, rpId, clientDataHash, allowed) = mode else {
            fail(.credentialIdentityNotFound)
            return
        }
        defer { end() }
        guard let answer = vault.signPasskey(
            itemId: itemId,
            credentialId: credentialId,
            rpId: rpId,
            clientDataHash: clientDataHash.base64EncodedString(),
            allowed: allowed.map { $0.base64EncodedString() },
            userVerified: open
        ),
            let userHandle = Data(base64Encoded: answer.userHandle),
            let signature = Data(base64Encoded: answer.signature),
            let authenticatorData = Data(base64Encoded: answer.authenticatorData),
            let credentialID = Data(base64Encoded: answer.credentialId)
        else {
            fail(.credentialIdentityNotFound)
            return
        }
        // The sign-in is one use of the item: queued for the app to record, and nothing here waits on it.
        _ = vault.queueUse(itemId: itemId)
        finished = true
        extensionContext.completeAssertionRequest(using: ASPasskeyAssertionCredential(
            userHandle: userHandle,
            relyingParty: rpId,
            signature: signature,
            clientDataHash: clientDataHash,
            authenticatorData: authenticatorData,
            credentialID: credentialID
        ))
    }

    /// Make the passkey the registration request asks for and answer the site with it. The core answers with a
    /// credential only once the new passkey is kept, sealed, for the app; it sets the user-verified flag from `open`,
    /// which only this view's own unlock sets. Every byte value crosses as standard base64. A passkey that was not made
    /// says why on the page with Cancel only; a malformed request, or an answer that does not decode, is cancelled.
    private func completeRegistration() {
        guard !finished else { return }
        guard open, let vault, case let .passkeyRegistration(rpId, userName, userHandle, clientDataHash, acceptsEs256, excluded) = mode else {
            fail(.failed)
            return
        }
        // The system hands no site name, no display name and no page address for a registration.
        guard let made = vault.makePasskey(
            rpId: rpId,
            rpName: nil,
            userHandle: userHandle.base64EncodedString(),
            userName: userName,
            userDisplayName: nil,
            acceptsEs256: acceptsEs256,
            excluded: excluded.map { $0.base64EncodedString() },
            clientDataHash: clientDataHash.base64EncodedString(),
            userVerified: open,
            site: nil
        ) else {
            fail(.failed)
            return
        }
        if let credentialId = made.credentialId,
           let attestationObject = made.attestationObject,
           let credentialID = Data(base64Encoded: credentialId),
           let attestation = Data(base64Encoded: attestationObject) {
            finished = true
            extensionContext.completeRegistrationRequest(using: ASPasskeyRegistrationCredential(
                relyingParty: rpId,
                clientDataHash: clientDataHash,
                credentialID: credentialID,
                attestationObject: attestation
            ))
            end()
            return
        }
        if let line = vault.wordsForPasskey(made: made) {
            // The keys go now; the page stays with its line and Cancel, as for a save that was not kept.
            open = false
            vault.close()
            show(line)
            return
        }
        fail(.failed)
    }

    private func fail(_ code: ASExtensionError.Code) {
        end()
        guard !finished else { return }
        finished = true
        extensionContext.cancelRequest(withError: NSError(domain: ASExtensionErrorDomain, code: code.rawValue))
    }

    // MARK: - Table

    private var matching: [FillLogin] { shown.filter(\.matches) }
    private var others: [FillLogin] { shown.filter { !$0.matches } }

    /// The passkeys of a passkey request take the first section; with none, the sections are the logins' alone.
    private var passkeySection: Bool { !passkeyShown.isEmpty }

    /// The logins' own section number of the table's `section`.
    private func loginSection(_ section: Int) -> Int {
        passkeySection ? section - 1 : section
    }

    private func rows(_ section: Int) -> [FillLogin] {
        matching.isEmpty ? others : (section == 0 ? matching : others)
    }

    func numberOfSections(in tableView: UITableView) -> Int {
        let loginSections = passkeySection && logins.isEmpty ? 0 : (matching.isEmpty || others.isEmpty ? 1 : 2)
        return (passkeySection ? 1 : 0) + loginSections
    }

    func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        if passkeySection && section == 0 { return passkeyShown.count }
        return rows(loginSection(section)).count
    }

    func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        if passkeySection && section == 0 { return nil }
        if matching.isEmpty { return "All logins" }
        return loginSection(section) == 0 ? "For this site" : "Other logins"
    }

    func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let cell = tableView.dequeueReusableCell(withIdentifier: "login") ?? UITableViewCell(style: .subtitle, reuseIdentifier: "login")
        var content = cell.defaultContentConfiguration()
        if passkeySection && indexPath.section == 0 {
            // A passkey row: the account's name at the site, then the site id.
            let passkey = passkeyShown[indexPath.row]
            content.text = passkey.userName
            content.secondaryText = passkey.rpId
        } else {
            let login = rows(loginSection(indexPath.section))[indexPath.row]
            content.text = login.name
            content.secondaryText = [login.username, login.host ?? ""].filter { !$0.isEmpty }.joined(separator: " · ")
        }
        content.secondaryTextProperties.color = .secondaryLabel
        cell.contentConfiguration = content
        return cell
    }

    func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        if passkeySection && indexPath.section == 0 {
            let passkey = passkeyShown[indexPath.row]
            completePasskey(itemId: passkey.itemId, credentialId: passkey.credentialId)
            return
        }
        let login = rows(loginSection(indexPath.section))[indexPath.row]
        var oneTimeCode = false
        if case .oneTimeCodeList = mode { oneTimeCode = true }
        // Every section and every search result asks the shared code what the pick leads to: a login for the request's
        // site fills on the tap, any other login asks first, and a row it does not offer fills nothing.
        guard open, let vault else {
            fail(.credentialIdentityNotFound)
            return
        }
        let pick = vault.pick(itemId: login.itemId, sites: hosts, oneTimeCode: oneTimeCode)
        guard pick.offered else {
            tableView.deselectRow(at: indexPath, animated: true)
            return
        }
        if let ask = pick.ask {
            tableView.deselectRow(at: indexPath, animated: true)
            askBeforeOtherSite(login, ask, oneTimeCode: oneTimeCode)
        } else {
            complete(itemId: login.itemId, sites: hosts, oneTimeCode: oneTimeCode, confirmed: false)
        }
    }

    func searchBar(_ searchBar: UISearchBar, textDidChange searchText: String) {
        let query = searchText.trimmingCharacters(in: .whitespaces).lowercased()
        shown = query.isEmpty ? logins : logins.filter {
            $0.name.lowercased().contains(query) || $0.username.lowercased().contains(query) || ($0.host ?? "").lowercased().contains(query)
        }
        passkeyShown = query.isEmpty ? passkeyRows : passkeyRows.filter {
            $0.userName.lowercased().contains(query) || $0.rpId.lowercased().contains(query)
        }
        table.reloadData()
    }
}
