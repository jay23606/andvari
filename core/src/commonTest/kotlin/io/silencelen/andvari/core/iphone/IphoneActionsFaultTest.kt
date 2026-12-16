package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskOperatorResult
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeviceLinkScanResult
import io.silencelen.andvari.core.app.DeviceRow
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.HowDeviceJoined
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.LinkCreateResult
import io.silencelen.andvari.core.app.LinksApi
import io.silencelen.andvari.core.app.OwnLinkRow
import io.silencelen.andvari.core.app.PendingShareRow
import io.silencelen.andvari.core.app.ShareChoice
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.KitApi
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.OperatorHelpStage
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.RecoveryRequestRow
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SendFirstResult
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.TwoStepEnrolment
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The fake, with a snapshot that cannot be read when the case says so, and every member a plain call of Swift reaches
 * made to throw at once when the case says so.
 */
internal class FaultyEngine(val fake: FakeAppApi) : AppApi by fake {
    /** How many reads of the snapshot from now on fail: none at 0, every one at -1. */
    var failing = 0

    /** One read fails as soon as this holds (it is dropped then). */
    var failWhen: (() -> Boolean)? = null

    /** What a read that fails throws. */
    var fault: () -> Throwable = { IllegalStateException("the snapshot cannot be read") }

    /** Every member below throws. */
    var membersThrow = false

    /** The one member below, by its name, that throws while every other one answers (null: none of them alone). */
    var throwing: String? = null

    /** How often the snapshot was read: a call that loops on a fault reads it without end. */
    var reads = 0

    /** The members asked, by name. */
    val asked = ArrayList<String>()

    private fun failNow(): Boolean {
        reads++
        val w = failWhen
        if (w != null && w()) {
            failWhen = null
            return true
        }
        if (failing == 0) return false
        if (failing > 0) failing--
        return true
    }

    fun heal() {
        failing = 0
        failWhen = null
        membersThrow = false
        throwing = null
    }

    /** The old stores a case says are still there, told already or not; null: the fake's own. */
    var oldData: io.silencelen.andvari.core.app.OldDataLeft? = null

    override val snapshot: AppSnapshot
        get() {
            if (failNow()) throw fault()
            val s = fake.snapshot
            val old = oldData ?: return s
            return AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, old, s.busy)
        }

    override val snapshots: StateFlow<AppSnapshot>
        get() {
            if (failNow()) throw fault()
            return fake.snapshots
        }

    private inline fun <T> member(name: String, real: () -> T): T {
        asked += name
        if (membersThrow || name == throwing) throw IllegalStateException("the engine's fault")
        return real()
    }

    override fun start() = member("start") { fake.start() }
    override fun lock() = member("lock") { fake.lock() }
    override fun signInAgain(screen: LockedScreen) = member("signInAgain") { fake.signInAgain(screen) }
    override fun returnedToForeground() = member("returnedToForeground") { fake.returnedToForeground() }
    override fun wentAway() = member("wentAway") { fake.wentAway() }
    override fun networkReturned() = member("networkReturned") { fake.networkReturned() }
    override fun retryOldDataRemoval(notice: io.silencelen.andvari.core.app.OldDataLeft): Boolean =
        member("retryOldDataRemoval") { fake.retryOldDataRemoval(notice) }
    override fun acknowledgeOldData(notice: io.silencelen.andvari.core.app.OldDataLeft) =
        member("acknowledgeOldData") { fake.acknowledgeOldData(notice) }
    override fun signOutCheck(): SignOutCheck? = member("signOutCheck") { fake.signOutCheck() }
    override suspend fun signOut(): PlainResult = member("signOut") { fake.signOut() }
    override suspend fun signOutConfirmed(check: SignOutCheck): PlainResult = member("signOutConfirmed") { fake.signOutConfirmed(check) }
    override suspend fun sendBeforeSignOut(check: SignOutCheck): SendFirstResult = member("sendBeforeSignOut") { fake.sendBeforeSignOut(check) }
    override suspend fun tryOpeningAgain(check: SignOutCheck): PlainResult = member("tryOpeningAgain") { fake.tryOpeningAgain(check) }
    override suspend fun openAppLink(url: String): InviteResult = member("openAppLink") { fake.openAppLink(url) }
    override suspend fun unlock(screen: LockedScreen, password: String): VaultUnlockResult = member("unlock") { fake.unlock(screen, password) }
    override suspend fun quickUnlock(screen: LockedScreen): QuickUnlockResult = member("quickUnlock") { fake.quickUnlock(screen) }

    /** The fake's open content, the same object for the same content, with the members a plain call reaches made to throw as above. */
    private var contentOver: VaultContent? = null
    private var contentHanded: VaultContent? = null

    override val content: VaultContent?
        get() {
            val c = fake.content ?: return null
            if (contentOver !== c) {
                contentOver = c
                contentHanded = object : VaultContent by c {
                    override fun dismissNotice() = member("content.dismissNotice") { c.dismissNotice() }
                    override fun noticeShown(token: Long) = member("content.noticeShown") { c.noticeShown(token) }
                }
            }
            return contentHanded
        }

    override val links: LinksApi = object : LinksApi by fake.links {
        override fun dismissOpened() = member("dismissOpened") { fake.links.dismissOpened() }
        override suspend fun openLinks(): PlainResult = member("openLinks") { fake.links.openLinks() }
        override suspend fun createConnectLink(shares: List<ShareChoice>, minutes: Int): LinkCreateResult =
            member("createConnectLink") { fake.links.createConnectLink(shares, minutes) }
        override suspend fun createInvitation(minutes: Int): LinkCreateResult = member("createInvitation") { fake.links.createInvitation(minutes) }
        override suspend fun revokeLink(link: OwnLinkRow): PlainResult = member("revokeLink") { fake.links.revokeLink(link) }
        override suspend fun releaseShare(share: PendingShareRow): VaultActionResult = member("releaseShare") { fake.links.releaseShare(share) }
        override suspend fun openInvite(payload: String, source: PayloadSource): InviteResult =
            member("openInvite") { fake.links.openInvite(payload, source) }
    }

    override val recovery: io.silencelen.andvari.core.app.RecoveryApi = object : io.silencelen.andvari.core.app.RecoveryApi by fake.recovery {
        override suspend fun openRecovery(): PlainResult = member("openRecovery") { fake.recovery.openRecovery() }
        override fun kitAfterMoveLater(prompt: io.silencelen.andvari.core.app.KitAfterMovePrompt) =
            member("kitAfterMoveLater") { fake.recovery.kitAfterMoveLater(prompt) }
    }

    override val vaults: io.silencelen.andvari.core.app.SharedVaultsApi = object :
        io.silencelen.andvari.core.app.SharedVaultsApi by fake.vaults,
        io.silencelen.andvari.core.app.MoveNotes by (fake.vaults as io.silencelen.andvari.core.app.MoveNotes) {
        override suspend fun openMoveEverything(vault: io.silencelen.andvari.core.app.SharedVaultRow): io.silencelen.andvari.core.app.VaultActionResult =
            member("openMoveEverything") { fake.vaults.openMoveEverything(vault) }
        override fun unfinishedMoveLater(move: io.silencelen.andvari.core.app.UnfinishedVaultMove) =
            member("unfinishedMoveLater") { fake.vaults.unfinishedMoveLater(move) }
    }

    override val kit: KitApi = object : KitApi by fake.kit {
        override suspend fun retryKit(screen: KitScreen, password: String): KitConfirmResult = member("retryKit") { fake.kit.retryKit(screen, password) }
    }

    override val instance: InstanceApi = object : InstanceApi by fake.instance {
        override suspend fun followMove(card: InstanceCardState.Moved): MoveResult = member("followMove") { fake.instance.followMove(card) }
        override suspend fun finishMove(move: io.silencelen.andvari.core.app.UnfinishedMove): MoveResult = member("finishMove") { fake.instance.finishMove(move) }
        override suspend fun acceptKindChange(card: InstanceCardState.KindChanged): PlainResult = member("acceptKindChange") { fake.instance.acceptKindChange(card) }
        override fun kindChangeNotNow(card: InstanceCardState.KindChanged) = member("kindChangeNotNow") { fake.instance.kindChangeNotNow(card) }
        override suspend fun forgetServer(instance: InstanceSnapshot): PlainResult = member("forgetServer") { fake.instance.forgetServer(instance) }
        override suspend fun forgetServerConfirmed(check: ForgetServerCheck): PlainResult = member("forgetServerConfirmed") { fake.instance.forgetServerConfirmed(check) }
        override suspend fun forgetServerAtNewAddress(card: InstanceCardState.Moved): PlainResult = member("forgetServerAtNewAddress") { fake.instance.forgetServerAtNewAddress(card) }
        override fun forgetServerCheck(instance: InstanceSnapshot): ForgetServerCheck? = member("forgetServerCheck") { fake.instance.forgetServerCheck(instance) }
    }

    override val entry: EntryApi = object : EntryApi by fake.entry {
        override fun back(): Boolean = member("back") { fake.entry.back() }
        override fun startOver() = member("startOver") { fake.entry.startOver() }
        override fun openInviteEntry(screen: EntryScreen.FirstRun) = member("openInviteEntry") { fake.entry.openInviteEntry(screen) }
        override fun dismissNotice(screen: EntryScreen.FirstRun) = member("dismissNotice") { fake.entry.dismissNotice(screen) }
        override fun openOwnServer(screen: EntryScreen.FirstRun) = member("openOwnServer") { fake.entry.openOwnServer(screen) }
        override fun openSignIn(screen: EntryScreen.FirstRun) = member("openSignIn") { fake.entry.openSignIn(screen) }
        override fun openLinkDevice(screen: EntryScreen.SignInChoice) = member("openLinkDevice") { fake.entry.openLinkDevice(screen) }
        override fun openPasswordSignIn(screen: EntryScreen.SignInChoice) = member("openPasswordSignIn") { fake.entry.openPasswordSignIn(screen) }
        override fun openForgot(screen: EntryScreen.SignInChoice) = member("openForgot") { fake.entry.openForgot(screen) }
        override fun openKitEntry(screen: EntryScreen.Forgot) = member("openKitEntry") { fake.entry.openKitEntry(screen) }
        override fun openAskOperator(screen: EntryScreen.Forgot) = member("openAskOperator") { fake.entry.openAskOperator(screen) }
        override fun acceptOperatorRecovery(screen: EntryScreen.RecoveryWarning, understood: Boolean) =
            member("acceptOperatorRecovery") { fake.entry.acceptOperatorRecovery(screen, understood) }
        override fun keepRecoveryPrivate(screen: EntryScreen.RecoveryWarning) = member("keepRecoveryPrivate") { fake.entry.keepRecoveryPrivate(screen) }
        override fun chooseOnlyMe(screen: EntryScreen.CreateAccount) = member("chooseOnlyMe") { fake.entry.chooseOnlyMe(screen) }
        override fun reviewOperatorRecovery(screen: EntryScreen.CreateAccount) = member("reviewOperatorRecovery") { fake.entry.reviewOperatorRecovery(screen) }
        override fun linkInstead(screen: EntryScreen.LinkRequired) = member("linkInstead") { fake.entry.linkInstead(screen) }
        override fun dismissLinkDevice(screen: EntryScreen.LinkDeviceEnded) = member("dismissLinkDevice") { fake.entry.dismissLinkDevice(screen) }
        override fun declineTrustGate(screen: EntryScreen.TrustGate) = member("declineTrustGate") { fake.entry.declineTrustGate(screen) }
        override fun abandonOperatorHelp(screen: EntryScreen.OperatorHelp) = member("abandonOperatorHelp") { fake.entry.abandonOperatorHelp(screen) }
        override fun acceptRecoveredAccount(screen: EntryScreen.CheckAccount) = member("acceptRecoveredAccount") { fake.entry.acceptRecoveredAccount(screen) }
        override fun rejectRecoveredAccount(screen: EntryScreen.CheckAccount) = member("rejectRecoveredAccount") { fake.entry.rejectRecoveredAccount(screen) }
        override fun recoveredAccountNotNow(screen: EntryScreen.CheckAccount) = member("recoveredAccountNotNow") { fake.entry.recoveredAccountNotNow(screen) }

        override suspend fun confirmTrustGate(screen: EntryScreen.TrustGate): ServerResult =
            member("confirmTrustGate") { fake.entry.confirmTrustGate(screen) }

        override suspend fun createAccountOnAndvari(screen: EntryScreen.FirstRun): ServerResult =
            member("createAccountOnAndvari") { fake.entry.createAccountOnAndvari(screen) }

        override suspend fun resumeOperatorHelp(screen: EntryScreen.FirstRun): ServerResult =
            member("resumeOperatorHelp") { fake.entry.resumeOperatorHelp(screen) }

        override suspend fun removeHeldOperatorAccount(account: HeldOperatorAccount): PlainResult =
            member("removeHeldOperatorAccount") { fake.entry.removeHeldOperatorAccount(account) }

        override suspend fun choosePublicInstance(screen: EntryScreen.SignInServer): ServerResult =
            member("choosePublicInstance") { fake.entry.choosePublicInstance(screen) }

        override suspend fun chooseOwnServer(screen: EntryScreen.SignInServer, address: String): ServerResult =
            member("chooseOwnServer") { fake.entry.chooseOwnServer(screen, address) }

        override suspend fun submitServerAddress(screen: EntryScreen.OwnServer, input: String): ServerResult =
            member("submitServerAddress") { fake.entry.submitServerAddress(screen, input) }

        override suspend fun createAccountHere(screen: EntryScreen.Server): ServerResult =
            member("createAccountHere") { fake.entry.createAccountHere(screen) }

        override suspend fun signInHere(screen: EntryScreen.Server): ServerResult =
            member("signInHere") { fake.entry.signInHere(screen) }

        override suspend fun joinFromInvite(screen: EntryScreen.JoinInvite): ServerResult =
            member("joinFromInvite") { fake.entry.joinFromInvite(screen) }

        override suspend fun signInFromInvite(screen: EntryScreen.JoinInvite): ServerResult =
            member("signInFromInvite") { fake.entry.signInFromInvite(screen) }

        override suspend fun signInWhereInvited(screen: EntryScreen.NotTakingAccounts): ServerResult =
            member("signInWhereInvited") { fake.entry.signInWhereInvited(screen) }

        override suspend fun startSignUp(screen: EntryScreen.SignUpEmail, email: String, ageConfirmed: Boolean): SignUpStartResult =
            member("startSignUp") { fake.entry.startSignUp(screen, email, ageConfirmed) }

        override suspend fun verifySignUpCode(screen: EntryScreen.SignUpCode, code: String): CodeResult =
            member("verifySignUpCode") { fake.entry.verifySignUpCode(screen, code) }

        override suspend fun resendSignUpCode(screen: EntryScreen.SignUpCode): SignUpStartResult =
            member("resendSignUpCode") { fake.entry.resendSignUpCode(screen) }

        override suspend fun createAccount(screen: EntryScreen.CreateAccount, input: NewAccountInput): CreateAccountResult =
            member("createAccount") { fake.entry.createAccount(screen, input) }

        override suspend fun recoverAtNamedAddress(screen: EntryScreen.AddressMismatch): KitScanResult =
            member("recoverAtNamedAddress") { fake.entry.recoverAtNamedAddress(screen) }

        override suspend fun confirmKitRecovery(screen: EntryScreen.KitRecover): KitRecoverResult =
            member("confirmKitRecovery") { fake.entry.confirmKitRecovery(screen) }

        override suspend fun chooseReplacementPassword(screen: EntryScreen.ReplacePassword, password: String): ReplacePasswordResult =
            member("chooseReplacementPassword") { fake.entry.chooseReplacementPassword(screen, password) }

        override suspend fun requestOperatorHelp(screen: EntryScreen.AskOperator, email: String): AskOperatorResult =
            member("requestOperatorHelp") { fake.entry.requestOperatorHelp(screen, email) }

        override suspend fun verifyOperatorHelp(screen: EntryScreen.OperatorHelp, code: String): CodeResult =
            member("verifyOperatorHelp") { fake.entry.verifyOperatorHelp(screen, code) }

        override suspend fun refreshOperatorHelp(screen: EntryScreen.OperatorHelp): ServerResult =
            member("refreshOperatorHelp") { fake.entry.refreshOperatorHelp(screen) }

        override suspend fun submitKit(screen: EntryScreen.KitEntry, payload: String, source: PayloadSource): KitScanResult =
            member("submitKit") { fake.entry.submitKit(screen, payload, source) }

        override suspend fun submitTypedKit(screen: EntryScreen.KitEntry, email: String, serverAddress: String, groups: String): KitScanResult =
            member("submitTypedKit") { fake.entry.submitTypedKit(screen, email, serverAddress, groups) }

        override suspend fun submitDeviceLink(screen: EntryScreen.LinkDeviceEntry, payload: String, source: PayloadSource): DeviceLinkScanResult =
            member("submitDeviceLink") { fake.entry.submitDeviceLink(screen, payload, source) }

        override suspend fun submitInvite(screen: EntryScreen.InviteEntry, payload: String, source: PayloadSource): InviteResult =
            member("submitInvite") { fake.entry.submitInvite(screen, payload, source) }

        override suspend fun submitSignIn(screen: EntryScreen.SignIn, email: String, password: String): SignInAnswer =
            member("submitSignIn") { fake.entry.submitSignIn(screen, email, password) }

        override suspend fun submitSignInCode(screen: EntryScreen.SignIn, code: String): SignInAnswer =
            member("submitSignInCode") { fake.entry.submitSignInCode(screen, code) }

        override suspend fun submitLinkPassword(screen: EntryScreen.LinkDevicePassword, password: String): LinkPasswordResult =
            member("submitLinkPassword") { fake.entry.submitLinkPassword(screen, password) }

        override suspend fun submitLinkCode(screen: EntryScreen.LinkDevicePassword, code: String): LinkPasswordResult =
            member("submitLinkCode") { fake.entry.submitLinkCode(screen, code) }
    }
}

/** One model over the faulty engine, with the watcher Swift holds, on the screen a call is made on. */
internal class FaultBed(row: FaultRow) {
    val crashes = Crashes()
    val api = FaultyEngine(fake(row.scene))
    /** How often the phone's store of the Appearance choice was asked (a read or a write). */
    var storeAsked = 0

    /** How often the phone's store threw: it throws whenever the engine's members do. */
    var storeThrew = 0

    private fun storeFaultNow(what: String) {
        storeAsked++
        if (api.membersThrow) {
            storeThrew++
            throw IllegalStateException("the phone's store cannot be asked: $what")
        }
    }

    val m = model(
        api, crashes,
        keptAppearance = { storeFaultNow("read"); null },
        keepAppearance = { storeFaultNow("write") },
    )
    val screens = IphoneScreens(m, crashes.scope, onChange = {})
    val actions = screens.actions

    /** The sign-out's confirmation the case asks on. */
    var ask: SignOutAsk? = null

    /** The app link the case opens. */
    var link = ""

    /** The snapshot Swift drew last, read while it could be read. */
    var shown: AppSnapshot = api.snapshot

    /** Every line said above the screen, in the order it was said. */
    val faultsSaid = ArrayList<WentWrong>()

    init {
        crashes.scope.launch { m.wentWrong.collect { if (it != null) faultsSaid += it } }
        row.setUp(this)
        shown = api.snapshot
    }

    inline fun <reified T : EntryScreen> entry(): T = assertIs<T>(api.snapshot.entry)

    fun seen() = m.onSnapshot(api.snapshot)

    /** Where the engine's journey stands: the phase and the kind of screen. */
    fun place(): Pair<Any, Any?> = api.fake.snapshot.let { s -> s.phase to (s.entry?.let { it::class } ?: s.locked?.let { it::class }) }
}

/**
 * One plain call Swift makes. [bind] reads what the call needs (the screen on show) while the snapshot can be read, and
 * answers the call, to be made with a callback later: a method with a callback hands it on, a getter hands it its value.
 */
internal class FaultRow(
    val name: String,
    val scene: FakeScene,
    val answers: Boolean = false,
    val getter: Boolean = false,
    /** Once, as the bed is made: the way to the screen the call is made on. */
    val setUp: (FaultBed) -> Unit = {},
    /** Before every call: what it needs open (a confirmation, a cover), made while the snapshot can be read. */
    val arm: (FaultBed) -> Unit = {},
    /**
     * After the engine's member threw, the next call is refused: a code that may have reached the server is spent, and
     * stays so for as long as the sign-in asks for that code.
     */
    val memberFaultSpends: Boolean = false,
    val bind: (FaultBed) -> ((Any?) -> Unit) -> Unit,
)

private fun move(name: String, scene: FakeScene, setUp: (FaultBed) -> Unit = {}, bind: (FaultBed) -> () -> Unit) =
    FaultRow(name, scene, setUp = setUp) { b -> val f = bind(b); { _ -> f() } }

private fun asking(name: String, scene: FakeScene, setUp: (FaultBed) -> Unit = {}, arm: (FaultBed) -> Unit = {}, spends: Boolean = false, bind: (FaultBed) -> ((Any?) -> Unit) -> Unit) =
    FaultRow(name, scene, answers = true, setUp = setUp, arm = arm, memberFaultSpends = spends, bind = bind)

private fun getter(name: String, read: (IphoneActions) -> Any?) =
    FaultRow(name, FakeScene.FIRST_RUN, getter = true) { b -> { cb -> cb(read(b.actions)) } }

private fun plain(name: String, scene: FakeScene, setUp: (FaultBed) -> Unit = {}, arm: (FaultBed) -> Unit = {}, f: (FaultBed) -> Unit) =
    FaultRow(name, scene, setUp = setUp, arm = arm) { b -> { _ -> f(b) } }

/** The Sharing page, then its press that opens the links: the Links page stands. */
private val linksOpen: (FaultBed) -> Unit = { b ->
    b.actions.openSharing()
    b.actions.openLinks {}
    assertNotNull(b.api.fake.snapshot.account?.links, "the set-up leaves the Links page standing")
}

private val toChoice: (FaultBed) -> Unit = { b ->
    b.actions.openSignIn(b.entry())
    b.seen()
}

private val toForgot: (FaultBed) -> Unit = { b ->
    toChoice(b)
    b.actions.openForgot(b.entry())
    b.seen()
}

private val heldAccount: (FaultBed) -> Unit = { b ->
    b.api.fake.script.handoverMadeThisAccountTheOperator()
    b.seen()
}

private val askToRemove: (FaultBed) -> Unit = { b ->
    b.actions.askRemoveHeldOperator()
    assertTrue(b.actions.removeHeldAsked, "the bed: the confirmation is open")
}

/** A sign-in refused because this phone remembers an earlier account under the address: the offer on show. */
private val earlierOffered: (FaultBed) -> Unit = { b ->
    b.api.fake.script.publicInstance.addAccount("ada@example.com", FakeScenes.PASSWORD)
    b.api.fake.script.earlierAccountKnown = true
    b.api.fake.script.identityFault = true
    b.actions.submitSignIn(b.entry<EntryScreen.SignIn>(), "ada@example.com", FakeScenes.PASSWORD) {}
    b.seen()
    assertNotNull(b.api.snapshot.earlierAccount, "the bed: the offer on show")
}

private val earlierAsked: (FaultBed) -> Unit = { b -> b.actions.askToForgetEarlierAccount() }

/** The question "Forget this server" open on the stopped server's screen. */
private val forgetServerOpen: (FaultBed) -> Unit = { b -> b.actions.askToForgetServer(b.entry<EntryScreen.ServerChanged>().instance) }

/** The lock screen of an account whose deletion got no answer: the engine offers to forget it here. */
private val unknownDeletion: (FaultBed) -> Unit = { b -> b.api.fake.script.deletionOutcomeUnknown = true }

/** The question to forget that account open. */
private val forgetUnknownOpen: (FaultBed) -> Unit = { b -> b.actions.askToForgetUnknownDeletion() }

/** A notice of a move stored outside it that no snapshot of the bed holds. */
private val storedNotice = io.silencelen.andvari.core.app.MoveStoredNotice(
    "k9-old", "Old", null, "New", 1, 0, true,
    io.silencelen.andvari.core.app.CopyLine(io.silencelen.andvari.core.app.CopyKey.MOVE_STORED_OUTSIDE, emptyList()),
)

/** A move's note that no snapshot of the bed holds. */
private val moveNote = io.silencelen.andvari.core.app.MoveNote(
    "k9-old", null,
    listOf(io.silencelen.andvari.core.app.CopyLine(io.silencelen.andvari.core.app.CopyKey.MOVE_HALF_MADE_FROZEN, emptyList())), null,
)

/** A notice of a change that waited that no snapshot of the bed holds. */
private val waitingNotice = io.silencelen.andvari.core.app.WaitingNotice(
    "k9-found", "k9-vault", io.silencelen.andvari.core.app.WaitingKind.OTHER, null,
    io.silencelen.andvari.core.app.CopyLine(io.silencelen.andvari.core.app.CopyKey.WAITING_FOUND_MADE_AFTER_ALL, emptyList()),
    io.silencelen.andvari.core.app.WaitingUndo.RESTORE_VAULT, null, null,
)

/** A change that waits that no snapshot of the bed holds. */
private val waitingChange = io.silencelen.andvari.core.app.WaitingChange(
    "k9-vault", io.silencelen.andvari.core.app.WaitingKind.DELETION, null, null, 1L, io.silencelen.andvari.core.app.WaitingKnown.CANNOT_TELL,
    false, true, true, null, null, null, "k9-held-hash", Any(),
)
/** A recovery request prompt with one request that no snapshot of the bed holds. */
private val recoveryPrompt = AccountPrompt.RecoveryRequest(listOf(RecoveryRequestRow("request-1", OperatorHelpStage.HOLDING, 1L, 1L, 1L, AppPlatform.IOS)))

/** A recovery request prompt whose requests could not be read, which offers the way to Settings' recovery; no snapshot of the bed holds it. */
private val unreadableRecoveryPrompt = AccountPrompt.RecoveryRequest(emptyList(), unreadable = true)

/** A changed recovery key and a Keep that prompt that no snapshot of the bed holds. */
private val operatorServer = io.silencelen.andvari.core.app.InstanceLabel("Home", "https://home.example", ServerKind.PRIVATE_SERVER, false)
private val recoveryKeyPrompt = AccountPrompt.RecoveryKeyChanged(operatorServer)
private val keepOperatorPrompt = AccountPrompt.KeepOperatorRecovery(operatorServer)

/** A list of people to use on this device that no snapshot of the bed holds. */
private val peopleListPrompt = AccountPrompt.PeopleList(listOf(io.silencelen.andvari.core.app.ContactRow("user-1", "Ann", 1L, false, false, "", false)), false)

/** A person another device of the account made, asked as Use on this device, that no snapshot of the bed holds. */
private val personPrompt = AccountPrompt.NewPerson("user-2", "Bea", "Tablet")

/** A connection a sign-in still owes, whose answer can be sent again, that no snapshot of the bed holds. */
private val connectionPrompt = AccountPrompt.ConnectionNotMade("Cy", io.silencelen.andvari.core.app.ConnectResult.UNREACHABLE, true)

/** A link of the open account's own server opened while signed in: the engine says it was not used. */
private val linkNotUsed: (FaultBed) -> Unit = { b ->
    val link = b.api.fake.script.enrolLink(b.api.fake.script.publicInstance, null)
    b.crashes.scope.launch { b.api.fake.links.openInvite(link, PayloadSource.PASTED) }
    b.seen()
    assertNotNull(b.api.snapshot.account?.inviteNotUsed, "the bed: the link was not used")
}

/** The server this account is on moved and this device followed: the card of a new kit stands above the list. */
private val kitDue: (FaultBed) -> Unit = { b ->
    val fake = b.api.fake
    fake.newKitDue += assertNotNull(fake.session).server.origin
    fake.publish()
    b.seen()
    assertNotNull(b.api.snapshot.account?.kitAfterMove, "the bed: a kit due")
}

/** The card of a new kit as it stands now, read while the snapshot can be read. */
private fun kitPrompt(b: FaultBed) = assertNotNull(b.api.snapshot.account?.kitAfterMove, "the bed: a kit due")

/** A move of the shared vault stopped part-way: its offer to finish stands above the list. */
private val moveUnfinished: (FaultBed) -> Unit = { b ->
    val fake = b.api.fake
    assertNotNull(fake.session).account.vaults.first().moveUnfinishedInto = "Elsewhere"
    fake.publish()
    b.seen()
    assertEquals(1, b.api.snapshot.account?.unfinishedMoves?.size, "the bed: one unfinished move")
}

/** A server's move followed whose data did not reach the new address: the screen of the changed server holds it. */
private val followedNotFinished: (FaultBed) -> Unit = { b ->
    b.api.fake.script.namespaceMoveFails = true
    val card = assertIs<InstanceCardState.Moved>(b.entry<EntryScreen.ServerChanged>().instance.card, "the bed: a moved card")
    b.actions.followMove(card) {}
    b.seen()
    assertNotNull(b.entry<EntryScreen.ServerChanged>().instance.unfinishedMove, "the bed: a move not finished")
}

/** The number of the unfinished move that stands now, read while the snapshot can be read. */
private fun unfinishedNumber(b: FaultBed): Long =
    b.actions.unfinishedMoveNumber(assertNotNull(b.api.snapshot.account?.unfinishedMoves?.single(), "the bed: one unfinished move"))

/** One item in the open vault. */
private val itemSeeded: (FaultBed) -> Unit = { b ->
    assertNotNull(b.api.fake.fakeContent).seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "x")
    b.seen()
}

/** The open content says what a lock cut short: its own notice stands. */
private val contentNoticeRaised: (FaultBed) -> Unit = { b ->
    assertNotNull(b.api.fake.fakeContent).raiseLockCut(LockCutKind.SAVE, "k9-item", "", 1, 2)
    b.seen()
}

/** One item in the open vault, its page on show. */
private val itemOpen: (FaultBed) -> Unit = { b ->
    itemSeeded(b)
    b.actions.openItem(assertNotNull(b.m.contentState.value).items.single().itemId)
    assertNotNull(b.m.itemOnShow.value, "the bed: the page is on show")
}

/** The delete question open on the page on show, where a page is on show. */
private val deleteAsked: (FaultBed) -> Unit = { b -> b.m.itemOnShow.value?.let { b.actions.askDeleteItem(it.itemId) } }

/** The passkey question asked on the page on show, where a page is on show (it opens only on a login with a passkey). */
private val passkeyAsked: (FaultBed) -> Unit = { b -> b.m.itemOnShow.value?.let { b.actions.askRemovePasskey(it.itemId) } }

/** The editor open on the page on show, where a page is on show and no editor stands there. */
private val editorOpen: (FaultBed) -> Unit = { b -> b.m.itemOnShow.value?.let { if (it.editor == null) b.actions.openItemEditor(it.itemId) } }

/** The editor open on the page on show, with its question for leaving. */
private val leaveAsked: (FaultBed) -> Unit = { b ->
    editorOpen(b)
    b.m.itemOnShow.value?.let { p -> p.editor?.let { e -> b.actions.askLeaveItemEditor(p.itemId, e.number) } }
}

/** The item on show and the number of its editor; an empty id and no number where none stands, so the call is made all the same. */
private fun editorOf(b: FaultBed): Pair<String, Long> {
    val page = b.m.itemOnShow.value
    return page?.itemId.orEmpty() to (page?.editor?.number ?: -1L)
}

/** The choices of another vault open on the page on show, where a page is on show and they are closed. */
private val moveChoicesOpen: (FaultBed) -> Unit = { b -> b.m.itemOnShow.value?.let { if (it.moveOpen == null) b.actions.openMoveChoices(it.itemId) } }

/** The item on show and its open choices; an empty id and a fresh token where none stand, so the call is made all the same. */
private fun moveChoicesOf(b: FaultBed): Pair<String, Any> {
    val page = b.m.itemOnShow.value
    return page?.itemId.orEmpty() to (page?.moveOpen ?: Any())
}

/** One item with one file in the open vault, its page on show. */
private val itemWithFileOpen: (FaultBed) -> Unit = { b ->
    itemSeeded(b)
    val content = assertNotNull(b.api.fake.fakeContent)
    content.seedAttachment(assertNotNull(b.m.contentState.value).items.single().itemId, "f3.txt", "f3".encodeToByteArray())
    b.seen()
    b.actions.openItem(assertNotNull(b.m.contentState.value).items.single().itemId)
    assertNotNull(b.m.itemOnShow.value, "the bed: the page is on show")
}

/** The item on show, its page's opening and its first file; empty ids and a fresh opening where none stand, so the call is made all the same. */
private fun itemFileOf(b: FaultBed): Triple<String, Any, String> {
    val page = b.m.itemOnShow.value
    val file = page?.let { b.m.content.value?.itemDetail(it.itemId)?.attachments?.firstOrNull()?.id }
    return Triple(page?.itemId.orEmpty(), page?.files?.opening ?: Any(), file.orEmpty())
}

/** One item deleted from the open vault and the Trash open. */
private val trashOpen: (FaultBed) -> Unit = { b ->
    itemSeeded(b)
    b.crashes.scope.launch { assertNotNull(b.api.fake.content).deleteItem(assertNotNull(b.m.contentState.value).items.single().itemId) }
    b.seen()
    b.actions.openTrash {}
    b.seen()
}

/** The first entry the Trash lists and the Trash's opening; an empty id and a new opening where none stands, so the call is made all the same. */
private fun trashEntryOf(b: FaultBed): Pair<String, Any> =
    b.m.contentState.value?.trash?.firstOrNull()?.itemId.orEmpty() to (b.m.trashOpeningOnShow() ?: Any())

/** The second step of delete forever asked for the first entry, where the Trash lists one. */
private val purgeAsked: (FaultBed) -> Unit = { b -> val (id, o) = trashEntryOf(b); b.actions.askPurgeFromTrash(id, o) }

/** The kinds of a new item asked on the open vault's list. */
private val addKindsAsked: (FaultBed) -> Unit = { b -> b.actions.askAddKinds() }

/** A new item's editor open, where the kinds are asked and none stands. */
private val addingOpen: (FaultBed) -> Unit = { b -> if (b.m.addingItem == null) b.actions.openAddingItem("note") }

/** A new item's editor open, with its question for leaving. */
private val addingLeaveAsked: (FaultBed) -> Unit = { b ->
    addingOpen(b)
    b.m.addingItem?.let { b.actions.askLeaveAddingItem(it.number) }
}

/** The number of the new item's editor that stands; no number where none stands, so the call is made all the same. */
private fun addingOf(b: FaultBed): Long = b.m.addingItem?.number ?: -1L

private val signOutMade: (FaultBed) -> Unit ={ b -> b.ask = b.actions.askSignOut() }
private val signOutOpen: (FaultBed) -> Unit = { b -> assertNotNull(b.ask).open() }
private val nothingOpen: (FaultBed) -> Unit = {}
private val openedByTheLayer: (FaultBed) -> Unit = { b -> b.actions.openSignOutAsk() }

private fun signOut(name: String, open: Boolean = true, f: (SignOutAsk) -> Unit) =
    plain("signOut.$name", FakeScene.VAULTS, setUp = signOutMade, arm = if (open) signOutOpen else nothingOpen) { b -> f(assertNotNull(b.ask)) }

/**
 * Every plain call Swift makes, by name: the layer's methods and getters (`actions.`), the model's own calls Swift makes
 * as they are (`model.`), the watcher's end (`screens.`) and the steps of a sign-out's confirmation (`signOut.`).
 */
internal val faultRows: List<FaultRow> = listOf(
    plain("actions.lock", FakeScene.VAULTS) { it.actions.lock() },
    move("actions.dismissLinkNotUsed", FakeScene.VAULTS, linkNotUsed) { b -> val l = assertNotNull(b.api.snapshot.account?.inviteNotUsed); { b.actions.dismissLinkNotUsed(l) } },
    FaultRow("actions.bringLateIntoMove", FakeScene.VAULTS) { b -> { _ -> b.actions.bringLateIntoMove(1L) {} } },
    move("actions.dismissMoveStored", FakeScene.VAULTS) { b -> { b.actions.dismissMoveStored(1L) } },
    asking("actions.openKitAfterMove", FakeScene.VAULTS, kitDue) { b -> val p = kitPrompt(b); { cb -> b.actions.openKitAfterMove(p, cb) } },
    move("actions.kitAfterMoveLater", FakeScene.VAULTS, kitDue) { b -> val p = kitPrompt(b); { b.actions.kitAfterMoveLater(p) } },
    FaultRow("actions.unfinishedMoveNumber", FakeScene.VAULTS, setUp = moveUnfinished) { b ->
        val mv = assertNotNull(b.api.snapshot.account?.unfinishedMoves?.single());
        { _ -> b.actions.unfinishedMoveNumber(mv) }
    },
    asking("actions.finishUnfinishedMove", FakeScene.VAULTS, moveUnfinished) { b -> val n = unfinishedNumber(b); { cb -> b.actions.finishUnfinishedMove(n, cb) } },
    move("actions.unfinishedMoveLater", FakeScene.VAULTS, moveUnfinished) { b -> val n = unfinishedNumber(b); { b.actions.unfinishedMoveLater(n) } },
    move("actions.dismissMoveNote", FakeScene.VAULTS) { b -> { b.actions.dismissMoveNote(1L) } },
    move("actions.dismissWaitingNotice", FakeScene.VAULTS) { b -> { b.actions.dismissWaitingNotice(1L) } },
    FaultRow("actions.undoWaitingNotice", FakeScene.VAULTS) { b -> { _ -> b.actions.undoWaitingNotice(1L) {} } },
    move("actions.askWaitingUndo", FakeScene.VAULTS) { b -> { b.actions.askWaitingUndo(1L) } },
    FaultRow("actions.confirmWaitingUndo", FakeScene.VAULTS) { b -> { _ -> b.actions.confirmWaitingUndo(1L) {} } },
    move("actions.cancelWaitingUndo", FakeScene.VAULTS) { b -> { b.actions.cancelWaitingUndo(1L) } },
    move("actions.askHeldVaultSave", FakeScene.VAULTS) { b -> { b.actions.askHeldVaultSave("k9-held") } },
    move("actions.askHeldVaultRemove", FakeScene.VAULTS) { b -> { b.actions.askHeldVaultRemove("k9-held") } },
    move("actions.backFromHeldVaultAsk", FakeScene.VAULTS) { b -> { b.actions.backFromHeldVaultAsk("k9-held") } },
    FaultRow("actions.saveHeldVaultItems", FakeScene.VAULTS) { b -> { _ -> b.actions.saveHeldVaultItems("k9-held") {} } },
    move("actions.removeHeldVaultCopy", FakeScene.VAULTS) { b -> { b.actions.removeHeldVaultCopy("k9-held", Int.MAX_VALUE) } },
    move("actions.dismissContentError", FakeScene.VAULTS) { b -> { b.actions.dismissContentError() } },
    move("actions.dismissVaultNotice", FakeScene.VAULTS) { b -> { b.actions.dismissVaultNotice("k9-notice") } },
    // The content's own notice, put away by the token it was drawn with: made all the same where none stands.
    move("actions.dismissContentNotice", FakeScene.VAULTS, contentNoticeRaised) { b ->
        val mark = b.m.contentState.value?.noticeToken ?: -1L
        { b.actions.dismissContentNotice(mark) }
    },
    move("actions.toggleListSort", FakeScene.VAULTS) { b -> { b.actions.toggleListSort() } },
    move("actions.askListKinds", FakeScene.VAULTS) { b -> { b.actions.askListKinds() } },
    move("actions.chooseListKind", FakeScene.VAULTS, { b -> b.actions.askListKinds() }) { b -> { b.actions.chooseListKind("login") } },
    move("actions.cancelListKinds", FakeScene.VAULTS, { b -> b.actions.askListKinds() }) { b -> { b.actions.cancelListKinds() } },
    move("actions.askListVaults", FakeScene.VAULTS) { b -> { b.actions.askListVaults() } },
    move("actions.chooseListVault", FakeScene.VAULTS, { b -> b.actions.askListVaults() }) { b -> { b.actions.chooseListVault("all") } },
    move("actions.cancelListVaults", FakeScene.VAULTS, { b -> b.actions.askListVaults() }) { b -> { b.actions.cancelListVaults() } },
    // A call of the content, as a delete is: its answer is the content's.
    FaultRow("actions.openTrash", FakeScene.VAULTS) { b -> { _ -> b.actions.openTrash {} } },
    move("actions.closeTrash", FakeScene.VAULTS, { b -> b.actions.openTrash {} }) { b -> { b.actions.closeTrash() } },
    // Calls of the content, as a delete is: made all the same where the Trash lists nothing or went.
    FaultRow("actions.restoreFromTrash", FakeScene.VAULTS, setUp = trashOpen) { b -> val (id, o) = trashEntryOf(b); { _ -> b.actions.restoreFromTrash(id, o) {} } },
    // Calls of the content on a captured login: made all the same where the list holds none.
    FaultRow("actions.confirmPendingSave", FakeScene.VAULTS) { b -> val o = b.m.pendingSavesOpening() ?: Any(); { _ -> b.actions.confirmPendingSave("k9-save", o) {} } },
    FaultRow("actions.discardPendingSave", FakeScene.VAULTS) { b -> val o = b.m.pendingSavesOpening() ?: Any(); { _ -> b.actions.discardPendingSave("k9-save", o) {} } },
    move("actions.showPendingSavePassword", FakeScene.VAULTS) { b -> val o = b.m.pendingSavesOpening() ?: Any(); { b.actions.showPendingSavePassword("k9-save", o) } },
    // Calls of the content on the logins autofill saved by itself: made all the same where the list holds none.
    FaultRow("actions.undoAppliedSave", FakeScene.VAULTS) { b -> val o = b.m.pendingSavesOpening() ?: Any(); { _ -> b.actions.undoAppliedSave("k9-save", o) {} } },
    FaultRow("actions.undoAllAppliedSaves", FakeScene.VAULTS) { b -> val o = b.m.pendingSavesOpening() ?: Any(); { _ -> b.actions.undoAllAppliedSaves(o) {} } },
    FaultRow("actions.dismissAppliedSaves", FakeScene.VAULTS) { b -> val o = b.m.pendingSavesOpening() ?: Any(); { _ -> b.actions.dismissAppliedSaves(o) {} } },
    move("actions.askPurgeFromTrash", FakeScene.VAULTS, trashOpen) { b -> val (id, o) = trashEntryOf(b); { b.actions.askPurgeFromTrash(id, o) } },
    move("actions.keepInTrash", FakeScene.VAULTS, trashOpen) { b -> val (id, _) = trashEntryOf(b); { b.actions.keepInTrash(id) } },
    FaultRow("actions.purgeFromTrash", FakeScene.VAULTS, setUp = trashOpen, arm = purgeAsked) { b -> val (id, o) = trashEntryOf(b); { _ -> b.actions.purgeFromTrash(id, o) {} } },
    move("actions.openHealth", FakeScene.VAULTS) { b -> { b.actions.openHealth() } },
    move("actions.closeHealth", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.closeHealth() } },
    move("actions.chooseHealthTab", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.chooseHealthTab(IphoneHealthTab.DUPLICATES) } },
    move("actions.refreshHealth", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.refreshHealth() } },
    move("actions.dismissHealthMessage", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.dismissHealthMessage() } },
    FaultRow("actions.checkBreaches", FakeScene.VAULTS, setUp = { b -> b.actions.openHealth() }) { b -> { _ -> b.actions.checkBreaches {} } },
    getter("actions.healthBreachesSaid") { it.healthBreachesSaid },
    getter("actions.healthBreachesRuns") { it.healthBreachesRuns },
    getter("actions.healthTab") { it.healthTab },
    move("actions.askKeepDuplicate", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.askKeepDuplicate("k9-group", "k9-item") } },
    move("actions.askMergeDuplicates", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.askMergeDuplicates("k9-group") } },
    move("actions.closeDuplicateQuestion", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.closeDuplicateQuestion() } },
    FaultRow("actions.confirmDuplicateQuestion", FakeScene.VAULTS, setUp = { b -> b.actions.openHealth() }) { b -> { _ -> b.actions.confirmDuplicateQuestion(Any()) {} } },
    FaultRow("actions.markNotDuplicates", FakeScene.VAULTS, setUp = { b -> b.actions.openHealth() }) { b -> { _ -> b.actions.markNotDuplicates("k9-group") {} } },
    FaultRow("actions.restoreDuplicates", FakeScene.VAULTS, setUp = { b -> b.actions.openHealth() }) { b -> { _ -> b.actions.restoreDuplicates("k9-group") {} } },
    move("actions.setHealthShowSnoozed", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.setHealthShowSnoozed(true) } },
    FaultRow("actions.unsnoozeLogin", FakeScene.VAULTS, setUp = { b -> b.actions.openHealth() }) { b -> { _ -> b.actions.unsnoozeLogin("k9-item") {} } },
    move("actions.startCheckRun", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.startCheckRun(false) } },
    move("actions.checkLogin", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.checkLogin("k9-item") } },
    move("actions.healthPasswordToCopy", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.healthPasswordToCopy("k9-item", 1, "k9-mark") {} } },
    move("actions.healthSiteToOpen", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.healthSiteToOpen("k9-item", 1) } },
    getter("actions.healthCopied") { it.healthCopied },
    FaultRow("actions.recordCheck", FakeScene.VAULTS, setUp = { b -> b.actions.openHealth() }) { b -> { _ -> b.actions.recordCheck("k9-item", 1, "ok") {} } },
    move("actions.skipCheck", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.skipCheck() } },
    move("actions.stopCheckRun", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.stopCheckRun() } },
    FaultRow("actions.keepGoneLogin", FakeScene.VAULTS, setUp = { b -> b.actions.openHealth() }) { b -> { _ -> b.actions.keepGoneLogin("k9-item") {} } },
    FaultRow("actions.trashGoneLogin", FakeScene.VAULTS, setUp = { b -> b.actions.openHealth() }) { b -> { _ -> b.actions.trashGoneLogin("k9-item") {} } },
    FaultRow("actions.declineBadOffer", FakeScene.VAULTS, setUp = { b -> b.actions.openHealth() }) { b -> { _ -> b.actions.declineBadOffer("k9-item") {} } },
    move("actions.openBadOffer", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.openBadOffer("k9-item") } },
    move("actions.makeBadOfferPassword", FakeScene.VAULTS, { b -> b.actions.openHealth() }) { b -> { b.actions.makeBadOfferPassword("k9-item") } },
    FaultRow("actions.openTwoStep", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.openTwoStep {} } },
    move("actions.closeTwoStep", FakeScene.VAULTS, { b -> b.actions.openSettings() }) { b -> { b.actions.closeTwoStep() } },
    FaultRow("actions.turnOffTwoStepWithPassword", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.turnOffTwoStepWithPassword("", "") {} } },
    FaultRow("actions.confirmTwoStep", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.confirmTwoStep(TwoStepEnrolment(), "") {} } },
    FaultRow("actions.startTwoStep", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.startTwoStep("") {} } },
    FaultRow("actions.replaceTwoStepKey", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.replaceTwoStepKey("", "") {} } },
    FaultRow("actions.twoStepEnrolmentNumber", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.twoStepEnrolmentNumber(TwoStepEnrolment()) } },
    move("actions.openPasswordChange", FakeScene.VAULTS, { b -> b.actions.openSettings() }) { b -> { b.actions.openPasswordChange() } },
    move("actions.closePasswordChange", FakeScene.VAULTS, { b -> b.actions.openSettings() }) { b -> { b.actions.closePasswordChange() } },
    FaultRow("actions.changeMasterPassword", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.changeMasterPassword("", "") {} } },
    FaultRow("actions.openRecovery", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.openRecovery {} } },
    move("actions.closeRecovery", FakeScene.VAULTS, { b -> b.actions.openSettings() }) { b -> { b.actions.closeRecovery() } },
    FaultRow("actions.cancelRecoveryRequest", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.cancelRecoveryRequest(1L) {} } },
    FaultRow("actions.turnOffOperatorRecovery", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.turnOffOperatorRecovery("") {} } },
    FaultRow("actions.makeRecoveryKit", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.makeRecoveryKit("") {} } },
    move("actions.openOperatorRecoveryWarning", FakeScene.VAULTS, { b -> b.actions.openSettings() }) { b -> { b.actions.openOperatorRecoveryWarning() } },
    FaultRow("actions.recoveryWarningNumber", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b ->
        { _ -> b.actions.recoveryWarningNumber(io.silencelen.andvari.core.app.OperatorRecoveryWarning(io.silencelen.andvari.core.app.InstanceLabel("Home", "https://home.example", io.silencelen.andvari.core.app.ServerKind.PRIVATE_SERVER, false), false)) }
    },
    FaultRow("actions.turnOnOperatorRecovery", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.turnOnOperatorRecovery(1L, true, "") {} } },
    move("actions.closeOperatorRecoveryWarning", FakeScene.VAULTS, { b -> b.actions.openSettings() }) { b -> { b.actions.closeOperatorRecoveryWarning(1L) } },
    FaultRow("actions.turnOnQuickUnlock", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.turnOnQuickUnlock {} } },
    move("actions.quickUnlockNotNow", FakeScene.VAULTS, { b -> b.actions.openSettings() }) { b -> { b.actions.quickUnlockNotNow() } },
    move("actions.turnOffQuickUnlock", FakeScene.VAULTS, { b -> b.actions.openSettings() }) { b -> { b.actions.turnOffQuickUnlock() } },
    FaultRow("actions.turnOnQuickUnlockInFront", FakeScene.VAULTS) { b -> { _ -> b.actions.turnOnQuickUnlockInFront {} } },
    move("actions.quickUnlockNotNowInFront", FakeScene.VAULTS) { b -> { b.actions.quickUnlockNotNowInFront() } },
    move("actions.openAutofillSettings", FakeScene.VAULTS, { b -> b.actions.openSettings() }) { b -> { b.actions.openAutofillSettings() } },
    move("actions.chooseAppearance", FakeScene.VAULTS, { b -> b.actions.openSettings() }) { b -> { b.actions.chooseAppearance(IphoneAppearance.LIGHT) } },
    FaultRow("actions.recoveryRequestNumber", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b ->
        { _ -> b.actions.recoveryRequestNumber(RecoveryRequestRow("request-0", OperatorHelpStage.HOLDING, 1L, 1L, 1L, AppPlatform.IOS)) }
    },
    getter("actions.healthDuplicateAsked") { it.healthDuplicateAsked },
    FaultRow("actions.syncNow", FakeScene.VAULTS) { b -> { _ -> b.actions.syncNow {} } },
    move("actions.openSettings", FakeScene.VAULTS) { b -> { b.actions.openSettings() } },
    move("actions.closeSettings", FakeScene.VAULTS, { b -> b.actions.openSettings() }) { b -> { b.actions.closeSettings() } },
    move("actions.openSharing", FakeScene.VAULTS) { b -> { b.actions.openSharing() } },
    move("actions.closeSharing", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.closeSharing() } },
    FaultRow("actions.createSharedVault", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.createSharedVault("Team") {} } },
    getter("actions.sharingCreating") { it.sharingCreating },
    getter("actions.sharingCreateFree") { it.sharingCreateFree },
    FaultRow("actions.acceptIncomingVault", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.acceptIncomingVault(AccountPrompt.IncomingVault("vault", "Ann", "Team", 1L)) {} } },
    FaultRow("actions.declineIncomingVault", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.declineIncomingVault(AccountPrompt.IncomingVault("vault", "Ann", "Team", 1L)) {} } },
    FaultRow("actions.incomingNumber", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.incomingNumber(AccountPrompt.IncomingVault("vault", "Ann", "Team", 1L)) } },
    FaultRow("actions.compareNewKey", FakeScene.VAULTS) { b -> { _ -> b.actions.compareNewKey(AccountPrompt.KeyChanged("user", "Kim")) {} } },
    FaultRow("actions.keyChangedNumber", FakeScene.VAULTS) { b -> { _ -> b.actions.keyChangedNumber(AccountPrompt.KeyChanged("user", "Kim")) } },
    FaultRow("actions.cancelPromptedRecoveryRequest", FakeScene.VAULTS) { b -> { _ -> b.actions.cancelPromptedRecoveryRequest(recoveryPrompt, recoveryPrompt.requests.single()) {} } },
    FaultRow("actions.recoveryRequestWasMe", FakeScene.VAULTS) { b -> { _ -> b.actions.recoveryRequestWasMe(recoveryPrompt) {} } },
    FaultRow("actions.openRecoveryFromPrompt", FakeScene.VAULTS) { b -> { _ -> b.actions.openRecoveryFromPrompt(unreadableRecoveryPrompt) {} } },
    FaultRow("actions.recoveryPromptNumber", FakeScene.VAULTS) { b -> { _ -> b.actions.recoveryPromptNumber(recoveryPrompt) } },
    FaultRow("actions.recoveryPromptRowNumber", FakeScene.VAULTS) { b -> { _ -> b.actions.recoveryPromptRowNumber(recoveryPrompt.requests.single()) } },
    FaultRow("actions.answerRecoveryKeyChanged", FakeScene.VAULTS) { b -> { _ -> b.actions.answerRecoveryKeyChanged(recoveryKeyPrompt, false, "k1") {} } },
    FaultRow("actions.recoveryKeyChangedLater", FakeScene.VAULTS) { b -> { _ -> b.actions.recoveryKeyChangedLater(recoveryKeyPrompt) {} } },
    FaultRow("actions.answerKeepOperatorRecovery", FakeScene.VAULTS) { b -> { _ -> b.actions.answerKeepOperatorRecovery(keepOperatorPrompt, true, "k1") {} } },
    FaultRow("actions.keepOperatorRecoveryNotNow", FakeScene.VAULTS) { b -> { _ -> b.actions.keepOperatorRecoveryNotNow(keepOperatorPrompt) {} } },
    FaultRow("actions.operatorPromptNumber", FakeScene.VAULTS) { b -> { _ -> b.actions.operatorPromptNumber(recoveryKeyPrompt) } },
    FaultRow("actions.usePeople", FakeScene.VAULTS) { b -> { _ -> b.actions.usePeople(peopleListPrompt) {} } },
    FaultRow("actions.peopleLater", FakeScene.VAULTS) { b -> { _ -> b.actions.peopleLater(peopleListPrompt) {} } },
    FaultRow("actions.peopleListNumber", FakeScene.VAULTS) { b -> { _ -> b.actions.peopleListNumber(peopleListPrompt) } },
    FaultRow("actions.useOnThisDevice", FakeScene.VAULTS) { b -> { _ -> b.actions.useOnThisDevice(personPrompt) {} } },
    FaultRow("actions.dontUseOnThisDevice", FakeScene.VAULTS) { b -> { _ -> b.actions.dontUseOnThisDevice(personPrompt) {} } },
    FaultRow("actions.personPromptNumber", FakeScene.VAULTS) { b -> { _ -> b.actions.personPromptNumber(personPrompt) } },
    FaultRow("actions.retryConnection", FakeScene.VAULTS) { b -> { _ -> b.actions.retryConnection(connectionPrompt) {} } },
    FaultRow("actions.dropConnection", FakeScene.VAULTS) { b -> { _ -> b.actions.dropConnection(connectionPrompt) {} } },
    FaultRow("actions.connectionPromptNumber", FakeScene.VAULTS) { b -> { _ -> b.actions.connectionPromptNumber(connectionPrompt) } },
    FaultRow("actions.moveStoredNumber", FakeScene.VAULTS) { b -> { _ -> b.actions.moveStoredNumber(storedNotice) } },
    FaultRow("actions.moveNoteNumber", FakeScene.VAULTS) { b -> { _ -> b.actions.moveNoteNumber(moveNote) } },
    FaultRow("actions.waitingNoticeNumber", FakeScene.VAULTS) { b -> { _ -> b.actions.waitingNoticeNumber(waitingNotice) } },
    FaultRow("actions.restoreVault", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.restoreVault("vault") {} } },
    FaultRow("actions.deleteVault", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.deleteVault("vault") {} } },
    move("actions.leaveVault", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.leaveVault("vault") } },
    FaultRow("actions.confirmLeaveVault", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.confirmLeaveVault("vault") {} } },
    move("actions.cancelLeaveVault", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.cancelLeaveVault("vault") } },
    getter("actions.leaveAsked") { it.leaveAsked },
    FaultRow("actions.acceptOwnership", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.acceptOwnership("vault", 1L) {} } },
    FaultRow("actions.cancelOffer", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.cancelOffer("vault", 1L) {} } },
    FaultRow("actions.saveItemsElsewhere", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.saveItemsElsewhere("vault") {} } },
    FaultRow("actions.confirmSaveItemsElsewhere", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.confirmSaveItemsElsewhere("vault") {} } },
    move("actions.cancelSaveItemsElsewhere", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.cancelSaveItemsElsewhere("vault") } },
    FaultRow("actions.waitingChangeNumber", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.waitingChangeNumber(waitingChange) } },
    getter("actions.waitingChangeActs") { it.waitingChangeActs },
    FaultRow("actions.waitingChangeSaid", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.waitingChangeSaid("vault") } },
    FaultRow("actions.withdrawWaiting", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.withdrawWaiting(1L) {} } },
    FaultRow("actions.deleteWaitingNow", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.deleteWaitingNow(1L) {} } },
    FaultRow("actions.closeFrozenMove", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.closeFrozenMove("vault") {} } },
    FaultRow("actions.confirmVaultSender", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.confirmVaultSender("vault", "user") {} } },
    FaultRow("actions.sharingSaidAbove", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.sharingSaidAbove() } },
    getter("actions.saveElsewhereAsked") { it.saveElsewhereAsked },
    move("actions.removeFromThisDevice", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.removeFromThisDevice("vault") } },
    move("actions.confirmRemoveFromThisDevice", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.confirmRemoveFromThisDevice("vault", Int.MAX_VALUE) } },
    move("actions.cancelRemoveFromThisDevice", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.cancelRemoveFromThisDevice("vault") } },
    getter("actions.removeAsked") { it.removeAsked },
    FaultRow("actions.openMembers", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.openMembers("vault") {} } },
    move("actions.closeMembers", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.closeMembers() } },
    FaultRow("actions.memberNumber", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b ->
        { _ -> b.actions.memberNumber(MemberRow("vault", "user", PersonName.You(), RoleInVault.READER, false)) }
    },
    move("actions.changeRole", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.changeRole(1L) } },
    FaultRow("actions.confirmRoleChange", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.confirmRoleChange(1L) {} } },
    move("actions.cancelRoleChange", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.cancelRoleChange(1L) } },
    getter("actions.roleChangeAsked") { it.roleChangeAsked },
    move("actions.removeMember", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.removeMember(1L) } },
    FaultRow("actions.confirmRemoveMember", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.confirmRemoveMember(1L) {} } },
    move("actions.cancelRemoveMember", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.cancelRemoveMember(1L) } },
    FaultRow("actions.moveEverythingRemoving", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b ->
        val row = MemberRow("vault", "uid-member", PersonName.Contact("Member"), RoleInVault.READER, false); { _ -> b.actions.moveEverythingRemoving(1L, row) {} }
    },
    getter("actions.memberRemoveAsked") { it.memberRemoveAsked },
    FaultRow("actions.unlistMember", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.unlistMember(1L) {} } },
    move("actions.makeOwner", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.makeOwner(1L) } },
    FaultRow("actions.confirmOwnershipOffer", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.confirmOwnershipOffer(1L) {} } },
    move("actions.cancelOwnershipOffer", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.cancelOwnershipOffer(1L) } },
    getter("actions.ownershipOfferAsked") { it.ownershipOfferAsked },
    FaultRow("actions.warningNumber", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b ->
        { _ -> b.actions.warningNumber(io.silencelen.andvari.core.app.UncomparedShareWarning("vault", "Team", "user", "Ann", io.silencelen.andvari.core.trust.MemberRole.READER)) }
    },
    move("actions.warningDrawn", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.warningDrawn(1L) } },
    FaultRow("actions.confirmUncomparedShare", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.confirmUncomparedShare(1L) {} } },
    move("actions.cancelUncomparedShare", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.cancelUncomparedShare(1L) } },
    FaultRow("actions.addSomeone", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.addSomeone {} } },
    FaultRow("actions.contactNumber", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b ->
        { _ -> b.actions.contactNumber("vault", io.silencelen.andvari.core.app.ContactRow("user", "Ann", 0L, true, true, "", false)) }
    },
    FaultRow("actions.addContact", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.addContact(1L) {} } },
    move("actions.openRename", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.openRename("vault") } },
    move("actions.cancelRename", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.cancelRename("vault") } },
    FaultRow("actions.renameVault", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.renameVault("vault", "Team") {} } },
    getter("actions.renameOpen") { it.renameOpen },
    getter("actions.renameSaid") { it.renameSaid },
    FaultRow("actions.openDeletedVaults", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.openDeletedVaults {} } },
    move("actions.closeDeletedVaults", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.closeDeletedVaults() } },
    FaultRow("actions.restoreDeletedVault", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.restoreDeletedVault("vault") {} } },
    getter("actions.deletedVaults") { it.deletedVaults },
    getter("actions.deletedVaultsSaid") { it.deletedVaultsSaid },
    getter("actions.deletedVaultsRestoreOffered") { it.deletedVaultsRestoreOffered },
    getter("actions.moveRuns") { it.moveRuns },
    FaultRow("actions.openMoveEverything", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.openMoveEverything("vault") {} } },
    move("actions.closeMoveEverything", FakeScene.MOVE_EVERYTHING) { b -> { b.actions.closeMoveEverything(1L) } },
    FaultRow("actions.moveEverything", FakeScene.MOVE_EVERYTHING) { b -> { _ -> b.actions.moveEverything(1L, "Team", emptySet()) {} } },
    move("actions.acknowledgeKeyChange", FakeScene.OPENED_KEY_CHANGED) { b ->
        val opened = assertIs<io.silencelen.andvari.core.app.OpenedInvite.KeyChanged>(b.shown.account?.opened);
        { b.actions.acknowledgeKeyChange(opened) }
    },
    move("actions.dismissOpened", FakeScene.OPENED_CONNECT) { b ->
        val opened = assertNotNull(b.shown.account?.opened);
        { b.actions.dismissOpened(opened) }
    },
    asking("actions.connectOpened", FakeScene.OPENED_CONNECT) { b ->
        val opened = assertIs<io.silencelen.andvari.core.app.OpenedInvite.Connect>(b.shown.account?.opened);
        { cb -> b.actions.connectOpened(opened) { cb(null) } }
    },
    move("actions.giveOwnName", FakeScene.OPENED_CONNECT) { b ->
        val ask = NameAsk(LinkAct.connect(assertIs(b.shown.account?.opened)), null);
        { b.actions.giveOwnName(ask, "Ada") }
    },
    move("actions.dropNameAsk", FakeScene.OPENED_CONNECT) { b ->
        val ask = NameAsk(LinkAct.connect(assertIs(b.shown.account?.opened)), null);
        { b.actions.dropNameAsk(ask) }
    },
    asking("actions.confirmOpenedGate", FakeScene.OPENED_TRUST_GATE) { b ->
        val opened = assertIs<io.silencelen.andvari.core.app.OpenedInvite.TrustGate>(b.shown.account?.opened);
        { cb -> b.actions.confirmOpenedGate(opened) { cb(null) } }
    },
    // A change waits, so that with no fault too the call stays on the page: a check read again after a fault is shown
    // again before anything goes on.
    move("actions.switchOpened", FakeScene.OPENED_OTHER_INSTANCE, { b -> b.api.fake.offlineSave("Bank") }) { b ->
        val opened = assertIs<io.silencelen.andvari.core.app.OpenedInvite.OtherInstance>(b.shown.account?.opened);
        { b.actions.switchOpened(opened) }
    },
    move("actions.confirmSwitch", FakeScene.OPENED_OTHER_INSTANCE) { b ->
        val opened = assertIs<io.silencelen.andvari.core.app.OpenedInvite.OtherInstance>(b.shown.account?.opened);
        { b.actions.confirmSwitch(opened) }
    },
    move("actions.backFromSwitch", FakeScene.OPENED_OTHER_INSTANCE) { b ->
        val opened = assertIs<io.silencelen.andvari.core.app.OpenedInvite.OtherInstance>(b.shown.account?.opened);
        { b.actions.backFromSwitch(opened) }
    },
    move("actions.addDrawn", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.addDrawn(listOf(1L)) } },
    FaultRow("actions.compareNumber", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b ->
        { _ -> b.actions.compareNumber(io.silencelen.andvari.core.app.ContactRow("user", "Ann", 0L, false, true, "", true)) }
    },
    FaultRow("actions.openCompare", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b ->
        { _ -> b.actions.openCompare(1L) {} }
    },
    getter("actions.peopleFree") { it.peopleFree },
    FaultRow("actions.openPeople", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.openPeople {} } },
    move("actions.closePeople", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.closePeople() } },
    FaultRow("actions.confirmOnThisDevice", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b ->
        { _ -> b.actions.confirmOnThisDevice("user") {} }
    },
    FaultRow("actions.removeContact", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b ->
        { _ -> b.actions.removeContact("user") {} }
    },
    move("actions.reviewPeople", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.reviewPeople() } },
    FaultRow("actions.verifyCompare", FakeScene.COMPARE_READY) { b -> { _ -> b.actions.verifyCompare("user", 1L, "123456") {} } },
    move("actions.closeCompare", FakeScene.COMPARE_READY) { b -> { b.actions.closeCompare("user", 1L) } },
    FaultRow("actions.setImportVault", FakeScene.VAULTS) { b -> { _ -> b.actions.setImportVault("vault") {} } },
    FaultRow("actions.confirmImport", FakeScene.VAULTS) { b -> { _ -> b.actions.confirmImport {} } },
    move("actions.closeImport", FakeScene.VAULTS) { b -> { b.actions.closeImport() } },
    move("actions.openImportSource", FakeScene.VAULTS) { b -> { b.actions.openImportSource() } },
    move("actions.closeImportSource", FakeScene.VAULTS, { b -> b.actions.openImportSource() }) { b -> { b.actions.closeImportSource() } },
    move("actions.toggleImportHelp", FakeScene.VAULTS, { b -> b.actions.openImportSource() }) { b -> { b.actions.toggleImportHelp() } },
    FaultRow("actions.importCsv", FakeScene.VAULTS, setUp = { b -> b.actions.openImportSource() }) { b ->
        { _ -> b.actions.importCsv(byteArrayOf(1, 2, 3)) {} }
    },
    move("actions.importTooLarge", FakeScene.VAULTS, { b -> b.actions.openImportSource() }) { b -> { b.actions.importTooLarge() } },
    move("actions.importNotRead", FakeScene.VAULTS, { b -> b.actions.openImportSource() }) { b -> { b.actions.importNotRead() } },
    FaultRow("actions.openExport", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b ->
        { _ -> b.actions.openExport(io.silencelen.andvari.core.app.ExportKind.CSV) {} }
    },
    move("actions.setExportVault", FakeScene.VAULTS) { b -> { b.actions.setExportVault("vault", true) } },
    move("actions.closeExport", FakeScene.VAULTS) { b -> { b.actions.closeExport() } },
    FaultRow("actions.saveExportCsv", FakeScene.VAULTS) { b -> { _ -> b.actions.saveExportCsv(false, true, 1) {} } },
    move("actions.setExportAttachments", FakeScene.VAULTS) { b -> { b.actions.setExportAttachments(true) } },
    FaultRow("actions.saveExportBackup", FakeScene.VAULTS) { b -> { _ -> b.actions.saveExportBackup("", "", 1) {} } },
    FaultRow("actions.openDeletion", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.openDeletion {} } },
    move("actions.closeDeletion", FakeScene.VAULTS, { b -> b.actions.openSettings() }) { b -> { b.actions.closeDeletion() } },
    FaultRow("actions.deleteAccount", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.deleteAccount("", "", null) {} } },
    FaultRow("actions.checkDeletion", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.checkDeletion {} } },
    FaultRow("actions.openDevices", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.openDevices {} } },
    move("actions.closeDevices", FakeScene.VAULTS, { b -> b.actions.openSettings() }) { b -> { b.actions.closeDevices() } },
    move("actions.retryOldDataRemoval", FakeScene.VAULTS, { b ->
        b.api.oldData = io.silencelen.andvari.core.app.OldDataLeft(listOf(io.silencelen.andvari.core.app.PreCutoverStore.OFFLINE_CACHE), tellNow = false)
        b.actions.openSettings()
    }) { b -> { b.actions.retryOldDataRemoval() } },
    move("actions.acknowledgeOldData", FakeScene.VAULTS, { b ->
        b.api.oldData = io.silencelen.andvari.core.app.OldDataLeft(listOf(io.silencelen.andvari.core.app.PreCutoverStore.OFFLINE_CACHE), tellNow = true)
        b.seen()
    }) { b -> { b.actions.acknowledgeOldData() } },
    FaultRow("actions.deviceNumber", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.deviceNumber(DeviceRow("device", AppPlatform.IOS, "Ann", "1", 0L, 0L, true, HowDeviceJoined.REGISTERED, "", false)) } },
    FaultRow("actions.revokeDevice", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.revokeDevice(1L, "") {} } },
    FaultRow("actions.setRequireLink", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.setRequireLink(true, "") {} } },
    FaultRow("actions.startDeviceLink", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.startDeviceLink {} } },
    FaultRow("actions.cancelDeviceLink", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.cancelDeviceLink(1L) {} } },
    move("actions.dismissDeviceLink", FakeScene.VAULTS, { b -> b.actions.openSettings() }) { b -> { b.actions.dismissDeviceLink(1L) } },
    move("actions.leaveDeviceLink", FakeScene.VAULTS, { b -> b.actions.openSettings() }) { b -> { b.actions.leaveDeviceLink() } },
    FaultRow("actions.submitDeviceDigits", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.submitDeviceDigits(1L, "") {} } },
    FaultRow("actions.approveDeviceLink", FakeScene.VAULTS, setUp = { b -> b.actions.openSettings() }) { b -> { _ -> b.actions.approveDeviceLink(1L, "") {} } },
    asking("actions.retryKit", FakeScene.KIT_NOT_MADE) { b ->
        val k = b.entry<EntryScreen.Kit>().kit; { cb -> b.actions.retryKit(k, FakeScenes.PASSWORD) { cb(it) } }
    },
    move("actions.uncoverKit", FakeScene.KIT_REVEAL) { b -> { b.actions.uncoverKit() } },
    move("actions.proceedKitToConfirm", FakeScene.KIT_REVEAL) { b -> val k = b.entry<EntryScreen.Kit>().kit; { b.actions.proceedKitToConfirm(k) } },
    move("actions.confirmKit", FakeScene.KIT_CONFIRM) { b -> val k = b.entry<EntryScreen.Kit>().kit; { b.actions.confirmKit(k, List(k.groupsToType.size) { "g$it" }) } },
    move("actions.showKitAgain", FakeScene.KIT_CONFIRM) { b -> val k = b.entry<EntryScreen.Kit>().kit; { b.actions.showKitAgain(k) } },
    move("actions.openItem", FakeScene.VAULTS, itemSeeded) { b -> val id = assertNotNull(b.m.contentState.value).items.single().itemId; { b.actions.openItem(id) } },
    move("actions.closeItem", FakeScene.VAULTS, itemOpen) { b -> { b.actions.closeItem() } },
    move("actions.showSecret", FakeScene.VAULTS, itemOpen) { b -> val id = assertNotNull(b.m.itemOnShow.value).itemId; { b.actions.showSecret(id, SecretField.NOTES) } },
    move("actions.hideSecret", FakeScene.VAULTS, itemOpen) { b -> val id = assertNotNull(b.m.itemOnShow.value).itemId; { b.actions.hideSecret(id, SecretField.NOTES) } },
    move("actions.askDeleteItem", FakeScene.VAULTS, itemOpen) { b -> val id = assertNotNull(b.m.itemOnShow.value).itemId; { b.actions.askDeleteItem(id) } },
    FaultRow("actions.keepItem", FakeScene.VAULTS, setUp = itemOpen, arm = deleteAsked) { b -> val id = assertNotNull(b.m.itemOnShow.value).itemId; { _ -> b.actions.keepItem(id) } },
    // A call of the content, as a show is: its answer is the content's, which no fault of the engine's members reaches.
    FaultRow("actions.deleteItem", FakeScene.VAULTS, setUp = itemOpen, arm = deleteAsked) { b ->
        // A call made after the item was deleted finds no page: it is made all the same, for no item.
        val page = b.m.itemOnShow.value
        val id = page?.itemId.orEmpty()
        val opening: Any = page?.opening ?: Any()
        ({ _ -> b.actions.deleteItem(id, opening) {} })
    },
    move("actions.askRemovePasskey", FakeScene.VAULTS, itemOpen) { b -> val id = assertNotNull(b.m.itemOnShow.value).itemId; { b.actions.askRemovePasskey(id) } },
    FaultRow("actions.keepPasskey", FakeScene.VAULTS, setUp = itemOpen, arm = passkeyAsked) { b -> val id = assertNotNull(b.m.itemOnShow.value).itemId; { _ -> b.actions.keepPasskey(id) } },
    // A call of the content, as a delete is: made all the same where the page went.
    FaultRow("actions.removePasskey", FakeScene.VAULTS, setUp = itemOpen, arm = passkeyAsked) { b ->
        val page = b.m.itemOnShow.value
        val id = page?.itemId.orEmpty()
        val opening: Any = page?.opening ?: Any()
        ({ _ -> b.actions.removePasskey(id, opening) {} })
    },
    // Calls of the content, as a delete is: made all the same where the page went.
    FaultRow("actions.openItemHistory", FakeScene.VAULTS, setUp = itemOpen) { b ->
        val page = b.m.itemOnShow.value
        val id = page?.itemId.orEmpty()
        val opening: Any = page?.opening ?: Any()
        ({ _ -> b.actions.openItemHistory(id, opening) {} })
    },
    move("actions.closeItemHistory", FakeScene.VAULTS, itemOpen) { b -> val id = assertNotNull(b.m.itemOnShow.value).itemId; { b.actions.closeItemHistory(id) } },
    move("actions.askRestoreVersion", FakeScene.VAULTS, itemOpen) { b -> val id = assertNotNull(b.m.itemOnShow.value).itemId; { b.actions.askRestoreVersion(id, 1L) } },
    move("actions.keepVersion", FakeScene.VAULTS, itemOpen) { b -> val id = assertNotNull(b.m.itemOnShow.value).itemId; { b.actions.keepVersion(id) } },
    FaultRow("actions.restoreVersion", FakeScene.VAULTS, setUp = itemOpen) { b ->
        val page = b.m.itemOnShow.value
        val id = page?.itemId.orEmpty()
        val opening: Any = page?.opening ?: Any()
        ({ _ -> b.actions.restoreVersion(id, opening, 1L) {} })
    },
    move("actions.showVersionPassword", FakeScene.VAULTS, itemOpen) { b -> val id = assertNotNull(b.m.itemOnShow.value).itemId; { b.actions.showVersionPassword(id, 1L) } },
    move("actions.hideVersionPassword", FakeScene.VAULTS, itemOpen) { b -> val id = assertNotNull(b.m.itemOnShow.value).itemId; { b.actions.hideVersionPassword(id, 1L) } },
    move("actions.openMoveChoices", FakeScene.VAULTS, itemOpen) { b -> val id = assertNotNull(b.m.itemOnShow.value).itemId; { b.actions.openMoveChoices(id) } },
    FaultRow("actions.closeMoveChoices", FakeScene.VAULTS, setUp = itemOpen, arm = moveChoicesOpen) { b -> val (id, c) = moveChoicesOf(b); { _ -> b.actions.closeMoveChoices(id, c) } },
    // A call of the content, as a delete is: made all the same where the page or its choices went.
    FaultRow("actions.moveOrCopyItem", FakeScene.VAULTS, setUp = itemOpen, arm = moveChoicesOpen) { b ->
        val (id, c) = moveChoicesOf(b)
        ({ _ -> b.actions.moveOrCopyItem(id, c, FakeVaultContent.PERSONAL_VAULT_ID, false) {} })
    },
    // A call of the content, as a delete is: made all the same where the page or its file went.
    FaultRow("actions.saveItemFile", FakeScene.VAULTS, setUp = itemWithFileOpen) { b ->
        val (id, opening, file) = itemFileOf(b)
        ({ _ -> b.actions.saveItemFile(id, opening, file) {} })
    },
    // A call of the content: made all the same where the editor or its file went.
    FaultRow("actions.removeEditorFile", FakeScene.VAULTS, setUp = itemWithFileOpen, arm = editorOpen) { b ->
        val file = itemFileOf(b).third
        val (_, n) = editorOf(b)
        ({ _ -> b.actions.removeEditorFile(n, file) })
    },
    FaultRow("actions.editorFilesSaid", FakeScene.VAULTS, setUp = addKindsAsked, arm = addingOpen) { b ->
        val n = addingOf(b)
        ({ _ -> b.actions.editorFilesSaid(n) })
    },
    // Calls of the content: made all the same where the editor went.
    FaultRow("actions.addEditorFile", FakeScene.VAULTS, setUp = itemOpen, arm = editorOpen) { b ->
        val (_, n) = editorOf(b)
        ({ _ -> b.actions.addEditorFile(n, "e7-added.txt", byteArrayOf(1, 2, 3)) {} })
    },
    FaultRow("actions.editorFileTooLarge", FakeScene.VAULTS, setUp = itemOpen, arm = editorOpen) { b ->
        val (_, n) = editorOf(b)
        ({ _ -> b.actions.editorFileTooLarge(n, 5_000L) })
    },
    FaultRow("actions.editorFileNotRead", FakeScene.VAULTS, setUp = itemOpen, arm = editorOpen) { b ->
        val (_, n) = editorOf(b)
        ({ _ -> b.actions.editorFileNotRead(n) })
    },
    move("actions.openItemEditor", FakeScene.VAULTS, itemOpen) { b -> val id = assertNotNull(b.m.itemOnShow.value).itemId; { b.actions.openItemEditor(id) } },
    FaultRow("actions.askLeaveItemEditor", FakeScene.VAULTS, setUp = itemOpen, arm = editorOpen) { b -> val (id, n) = editorOf(b); { _ -> b.actions.askLeaveItemEditor(id, n) } },
    FaultRow("actions.keepItemEditor", FakeScene.VAULTS, setUp = itemOpen, arm = leaveAsked) { b -> val (id, n) = editorOf(b); { _ -> b.actions.keepItemEditor(id, n) } },
    FaultRow("actions.leaveItemEditor", FakeScene.VAULTS, setUp = itemOpen, arm = leaveAsked) { b -> val (id, n) = editorOf(b); { _ -> b.actions.leaveItemEditor(id, n) } },
    // A call of the content, as a delete is: made all the same where the page or its editor went.
    FaultRow("actions.saveItem", FakeScene.VAULTS, setUp = itemOpen, arm = editorOpen) { b ->
        val (id, n) = editorOf(b)
        val opening: Any = b.m.itemOnShow.value?.opening ?: Any()
        ({ _ -> b.actions.saveItem(id, opening, n, "Renamed", emptyMap()) {} })
    },
    // A call of the content, as the editor's save is: made all the same where the page or its editor went.
    FaultRow("actions.generateInItemEditor", FakeScene.VAULTS, setUp = itemOpen, arm = editorOpen) { b ->
        val (id, n) = editorOf(b)
        val opening: Any = b.m.itemOnShow.value?.opening ?: Any()
        ({ _ -> b.actions.generateInItemEditor(id, opening, n, "") })
    },
    // The Show press under a kept secret, a call of the ask as the save is a call of the content: made all the same
    // where the page or its editor went (the note's text is the kept field).
    FaultRow("actions.showInItemEditor", FakeScene.VAULTS, setUp = itemOpen, arm = editorOpen) { b ->
        val (id, n) = editorOf(b)
        val opening: Any = b.m.itemOnShow.value?.opening ?: Any()
        ({ _ -> b.actions.showInItemEditor(id, opening, n, IphoneTrustModel.EditField.NOTES) {} })
    },
    move("actions.askAddKinds", FakeScene.VAULTS) { b -> { b.actions.askAddKinds() } },
    move("actions.cancelAddKinds", FakeScene.VAULTS, addKindsAsked) { b -> { b.actions.cancelAddKinds() } },
    move("actions.openAddingItem", FakeScene.VAULTS, addKindsAsked) { b -> { b.actions.openAddingItem("note") } },
    FaultRow("actions.chooseAddingVault", FakeScene.VAULTS, setUp = addKindsAsked, arm = addingOpen) { b ->
        val n = addingOf(b)
        ({ _ -> b.actions.chooseAddingVault(n, FakeVaultContent.PERSONAL_VAULT_ID) })
    },
    FaultRow("actions.askLeaveAddingItem", FakeScene.VAULTS, setUp = addKindsAsked, arm = addingOpen) { b -> val n = addingOf(b); { _ -> b.actions.askLeaveAddingItem(n) } },
    FaultRow("actions.keepAddingItem", FakeScene.VAULTS, setUp = addKindsAsked, arm = addingLeaveAsked) { b -> val n = addingOf(b); { _ -> b.actions.keepAddingItem(n) } },
    FaultRow("actions.leaveAddingItem", FakeScene.VAULTS, setUp = addKindsAsked, arm = addingLeaveAsked) { b -> val n = addingOf(b); { _ -> b.actions.leaveAddingItem(n) } },
    // A call of the content, as the editor's save is: made all the same where the editor went.
    FaultRow("actions.saveAddingItem", FakeScene.VAULTS, setUp = addKindsAsked, arm = addingOpen) { b ->
        val n = addingOf(b)
        val opening: Any = b.m.addingItem?.opening ?: Any()
        ({ _ -> b.actions.saveAddingItem(opening, n, "Added", emptyMap()) {} })
    },
    FaultRow("actions.generateInAddingItem", FakeScene.VAULTS, setUp = addKindsAsked, arm = addingOpen) { b ->
        val n = addingOf(b)
        val opening: Any = b.m.addingItem?.opening ?: Any()
        ({ _ -> b.actions.generateInAddingItem(opening, n, "") })
    },
    FaultRow("actions.addingPasswordStart", FakeScene.VAULTS, setUp = addKindsAsked, arm = addingOpen) { b ->
        val n = addingOf(b)
        val opening: Any = b.m.addingItem?.opening ?: Any()
        ({ _ -> b.actions.addingPasswordStart(opening, n) })
    },
    getter("actions.contentState") { it.contentState },
    getter("actions.itemOnShow") { it.itemOnShow },
    move("actions.back", FakeScene.SIGN_IN_SERVER) { b -> { b.actions.back() } },
    move("actions.startOver", FakeScene.SIGN_IN_SERVER) { b -> { b.actions.startOver() } },
    move("actions.openInviteEntry", FakeScene.FIRST_RUN) { b -> val s = b.entry<EntryScreen.FirstRun>(); { b.actions.openInviteEntry(s) } },
    move("actions.dismissNotice", FakeScene.FIRST_RUN) { b -> val s = b.entry<EntryScreen.FirstRun>(); { b.actions.dismissNotice(s) } },
    move("actions.openOwnServer", FakeScene.FIRST_RUN) { b -> val s = b.entry<EntryScreen.FirstRun>(); { b.actions.openOwnServer(s) } },
    move("actions.openSignIn", FakeScene.FIRST_RUN) { b -> val s = b.entry<EntryScreen.FirstRun>(); { b.actions.openSignIn(s) } },
    move("actions.openLinkDevice", FakeScene.FIRST_RUN, toChoice) { b -> val s = b.entry<EntryScreen.SignInChoice>(); { b.actions.openLinkDevice(s) } },
    move("actions.openPasswordSignIn", FakeScene.FIRST_RUN, toChoice) { b -> val s = b.entry<EntryScreen.SignInChoice>(); { b.actions.openPasswordSignIn(s) } },
    move("actions.openForgot", FakeScene.FIRST_RUN, toChoice) { b -> val s = b.entry<EntryScreen.SignInChoice>(); { b.actions.openForgot(s) } },
    move("actions.openKitEntry", FakeScene.FIRST_RUN, toForgot) { b -> val s = b.entry<EntryScreen.Forgot>(); { b.actions.openKitEntry(s) } },
    move("actions.openAskOperator", FakeScene.FIRST_RUN, toForgot) { b -> val s = b.entry<EntryScreen.Forgot>(); { b.actions.openAskOperator(s) } },
    move("actions.acceptOperatorRecovery", FakeScene.RECOVERY_WARNING) { b ->
        val s = b.entry<EntryScreen.RecoveryWarning>(); { b.actions.acceptOperatorRecovery(s, true) }
    },
    move("actions.keepRecoveryPrivate", FakeScene.RECOVERY_WARNING) { b -> val s = b.entry<EntryScreen.RecoveryWarning>(); { b.actions.keepRecoveryPrivate(s) } },
    move("actions.chooseOnlyMe", FakeScene.CREATE_ACCOUNT_RECOVERY_CHOICE) { b -> val s = b.entry<EntryScreen.CreateAccount>(); { b.actions.chooseOnlyMe(s) } },
    move("actions.reviewOperatorRecovery", FakeScene.CREATE_ACCOUNT_RECOVERY_CHOICE) { b ->
        val s = b.entry<EntryScreen.CreateAccount>(); { b.actions.reviewOperatorRecovery(s) }
    },
    move("actions.linkInstead", FakeScene.LINK_REQUIRED) { b -> val s = b.entry<EntryScreen.LinkRequired>(); { b.actions.linkInstead(s) } },
    move("actions.dismissLinkDevice", FakeScene.LINK_DEVICE_CANCELLED) { b -> val s = b.entry<EntryScreen.LinkDeviceEnded>(); { b.actions.dismissLinkDevice(s) } },
    move("actions.openPasswordSignInAfterLink", FakeScene.LINK_DEVICE_CANCELLED) { b ->
        val s = b.entry<EntryScreen.LinkDeviceEnded>(); { b.actions.openPasswordSignInAfterLink(s) }
    },
    move("actions.declineTrustGate", FakeScene.GATE_TYPED_ADDRESS) { b -> val s = b.entry<EntryScreen.TrustGate>(); { b.actions.declineTrustGate(s) } },
    asking("actions.confirmTrustGate", FakeScene.GATE_TYPED_ADDRESS) { b ->
        val s = b.entry<EntryScreen.TrustGate>(); { cb -> b.actions.confirmTrustGate(s) { cb(it) } }
    },
    asking("actions.recoverAtNamedAddress", FakeScene.ADDRESS_MISMATCH_KIT) { b ->
        val s = b.entry<EntryScreen.AddressMismatch>(); { cb -> b.actions.recoverAtNamedAddress(s) { cb(it) } }
    },
    asking("actions.confirmKitRecovery", FakeScene.KIT_RECOVER) { b ->
        val s = b.entry<EntryScreen.KitRecover>(); { cb -> b.actions.confirmKitRecovery(s) { cb(it) } }
    },
    asking("actions.chooseReplacementPassword", FakeScene.REPLACE_PASSWORD) { b ->
        val s = b.entry<EntryScreen.ReplacePassword>(); { cb -> b.actions.chooseReplacementPassword(s, "a new one") { cb(it) } }
    },
    asking("actions.requestOperatorHelp", FakeScene.ASK_OPERATOR) { b ->
        val s = b.entry<EntryScreen.AskOperator>(); { cb -> b.actions.requestOperatorHelp(s, "ada@example.com") { cb(it) } }
    },
    asking("actions.verifyOperatorHelp", FakeScene.OPERATOR_HELP_CODE_NEEDED) { b ->
        val s = b.entry<EntryScreen.OperatorHelp>(); { cb -> b.actions.verifyOperatorHelp(s, "123456") { cb(it) } }
    },
    asking("actions.refreshOperatorHelp", FakeScene.OPERATOR_HELP_HOLDING) { b ->
        val s = b.entry<EntryScreen.OperatorHelp>(); { cb -> b.actions.refreshOperatorHelp(s) { cb(it) } }
    },
    move("actions.abandonOperatorHelp", FakeScene.OPERATOR_HELP_HOLDING) { b -> val s = b.entry<EntryScreen.OperatorHelp>(); { b.actions.abandonOperatorHelp(s) } },
    move("actions.acceptRecoveredAccount", FakeScene.OPERATOR_HELP_CHECK_ACCOUNT) { b ->
        val s = b.entry<EntryScreen.CheckAccount>(); { b.actions.acceptRecoveredAccount(s) }
    },
    move("actions.rejectRecoveredAccount", FakeScene.OPERATOR_HELP_CHECK_ACCOUNT) { b ->
        val s = b.entry<EntryScreen.CheckAccount>(); { b.actions.rejectRecoveredAccount(s) }
    },
    move("actions.recoveredAccountNotNow", FakeScene.OPERATOR_HELP_CHECK_ACCOUNT) { b ->
        val s = b.entry<EntryScreen.CheckAccount>(); { b.actions.recoveredAccountNotNow(s) }
    },
    asking("actions.submitKit", FakeScene.KIT_ENTRY) { b ->
        val s = b.entry<EntryScreen.KitEntry>(); { cb -> b.actions.submitKit(s, "andvari-kit:x", PayloadSource.PASTED) { cb(it) } }
    },
    asking("actions.submitTypedKit", FakeScene.KIT_ENTRY) { b ->
        val s = b.entry<EntryScreen.KitEntry>(); { cb -> b.actions.submitTypedKit(s, "kit.person@example.test", "https://kit.example.test", "1111 2222") { cb(it) } }
    },
    asking("actions.submitDeviceLink", FakeScene.LINK_DEVICE_ENTRY) { b ->
        val s = b.entry<EntryScreen.LinkDeviceEntry>(); { cb -> b.actions.submitDeviceLink(s, "https://link.example.invalid/d#x", PayloadSource.PASTED) { cb(it) } }
    },
    asking("actions.submitLinkPassword", FakeScene.LINK_DEVICE_PASSWORD) { b ->
        val s = b.entry<EntryScreen.LinkDevicePassword>(); { cb -> b.actions.submitLinkPassword(s, FakeScenes.PASSWORD) { cb(it) } }
    },
    asking("actions.submitLinkCode", FakeScene.LINK_DEVICE_PASSWORD) { b ->
        val s = b.entry<EntryScreen.LinkDevicePassword>(); { cb -> b.actions.submitLinkCode(s, "123456") { cb(it) } }
    },
    asking("actions.submitInvite", FakeScene.INVITE_ENTRY) { b ->
        val s = b.entry<EntryScreen.InviteEntry>(); { cb -> b.actions.submitInvite(s, "https://invite.example.invalid/i#x", PayloadSource.PASTED) { cb(it) } }
    },
    move("actions.signInAgain", FakeScene.LOCKED) { b -> val s = assertNotNull(b.api.snapshot.locked); { b.actions.signInAgain(s) } },
    move("actions.dismissSavedSignInNotice", FakeScene.FIRST_RUN) { b -> { b.actions.dismissSavedSignInNotice() } },
    move("actions.askRemoveHeldOperator", FakeScene.VAULTS, heldAccount) { b -> { b.actions.askRemoveHeldOperator() } },
    FaultRow("actions.keepHeldOperator", FakeScene.VAULTS, setUp = heldAccount, arm = askToRemove) { b -> { _ -> b.actions.keepHeldOperator() } },
    plain("actions.askToForgetEarlierAccount", FakeScene.SIGN_IN, setUp = earlierOffered) { it.actions.askToForgetEarlierAccount() },
    plain("actions.keepEarlierAccount", FakeScene.SIGN_IN, setUp = earlierOffered) { it.actions.keepEarlierAccount() },
    plain("actions.forgetEarlierAccount", FakeScene.SIGN_IN, setUp = earlierOffered, arm = earlierAsked) { it.actions.forgetEarlierAccount() },
    move("actions.askSignOut", FakeScene.VAULTS) { b -> { b.actions.askSignOut() } },
    move("actions.openSignOutAsk", FakeScene.VAULTS) { b -> { b.actions.openSignOutAsk() } },
    plain("actions.confirmSignOutAsk", FakeScene.VAULTS, arm = openedByTheLayer) { it.actions.confirmSignOutAsk() },
    plain("actions.closeSignOutAsk", FakeScene.VAULTS, arm = openedByTheLayer) { it.actions.closeSignOutAsk() },
    plain("actions.sendFirstBeforeSignOut", FakeScene.VAULTS, arm = openedByTheLayer) { it.actions.sendFirstBeforeSignOut() },
    plain("actions.tryOpeningBeforeSignOut", FakeScene.VAULTS, arm = openedByTheLayer) { it.actions.tryOpeningBeforeSignOut() },
    asking("actions.backupBeforeSignOut", FakeScene.VAULTS, arm = openedByTheLayer) { b -> { cb -> b.actions.backupBeforeSignOut { cb(it) } } },
    asking("actions.createAccountOnAndvari", FakeScene.FIRST_RUN) { b ->
        val s = b.entry<EntryScreen.FirstRun>(); { cb -> b.actions.createAccountOnAndvari(s) { cb(it) } }
    },
    asking("actions.resumeOperatorHelp", FakeScene.FIRST_RUN_HELP_WAITING) { b ->
        val s = b.entry<EntryScreen.FirstRun>(); { cb -> b.actions.resumeOperatorHelp(s) { cb(it) } }
    },
    asking("actions.removeHeldOperator", FakeScene.VAULTS, heldAccount, askToRemove) { b -> { cb -> b.actions.removeHeldOperator { cb(it) } } },
    asking("actions.choosePublicInstance", FakeScene.SIGN_IN_SERVER) { b ->
        val s = b.entry<EntryScreen.SignInServer>(); { cb -> b.actions.choosePublicInstance(s) { cb(it) } }
    },
    asking("actions.chooseOwnServer", FakeScene.SIGN_IN_SERVER) { b ->
        val s = b.entry<EntryScreen.SignInServer>(); { cb -> b.actions.chooseOwnServer(s, "https://vault.example.com") { cb(it) } }
    },
    asking("actions.submitServerAddress", FakeScene.OWN_SERVER) { b ->
        val s = b.entry<EntryScreen.OwnServer>(); { cb -> b.actions.submitServerAddress(s, "https://vault.example.com") { cb(it) } }
    },
    asking("actions.createAccountHere", FakeScene.SERVER) { b ->
        val s = b.entry<EntryScreen.Server>(); { cb -> b.actions.createAccountHere(s) { cb(it) } }
    },
    asking("actions.signInHere", FakeScene.SERVER) { b ->
        val s = b.entry<EntryScreen.Server>(); { cb -> b.actions.signInHere(s) { cb(it) } }
    },
    asking("actions.followMove", FakeScene.SERVER_CHANGED) { b ->
        val card = assertIs<InstanceCardState.Moved>(b.entry<EntryScreen.ServerChanged>().instance.card); { cb -> b.actions.followMove(card) { cb(it) } }
    },
    asking("actions.finishMove", FakeScene.SERVER_CHANGED, followedNotFinished) { b ->
        val move = assertNotNull(b.entry<EntryScreen.ServerChanged>().instance.unfinishedMove, "the bed: a move not finished"); { cb -> b.actions.finishMove(move) { cb(it) } }
    },
    move("actions.askToForgetServer", FakeScene.SERVER_STOPPED) { b ->
        val instance = b.entry<EntryScreen.ServerChanged>().instance; { b.actions.askToForgetServer(instance) }
    },
    plain("actions.cancelForgetServer", FakeScene.SERVER_STOPPED, arm = forgetServerOpen) { it.actions.cancelForgetServer() },
    asking("actions.forgetServer", FakeScene.SERVER_STOPPED, arm = forgetServerOpen) { b ->
        val asked = assertNotNull(b.actions.forgetServerAsked, "the bed: the question is open"); { cb -> b.actions.forgetServer(asked) { cb(it) } }
    },
    getter("actions.forgetServerAsked") { it.forgetServerAsked },
    move("actions.askToForgetUnknownDeletion", FakeScene.LOCKED, setUp = unknownDeletion) { b -> { b.actions.askToForgetUnknownDeletion() } },
    plain("actions.keepUnknownDeletion", FakeScene.LOCKED, setUp = unknownDeletion, arm = forgetUnknownOpen) { it.actions.keepUnknownDeletion() },
    asking("actions.forgetUnknownDeletion", FakeScene.LOCKED, setUp = unknownDeletion, arm = forgetUnknownOpen) { b ->
        val asked = assertNotNull(b.actions.forgetUnknownAsked, "the bed: the question is open"); { cb -> b.actions.forgetUnknownDeletion(asked) { cb(it) } }
    },
    getter("actions.forgetUnknownCheck") { it.forgetUnknownCheck },
    move("actions.askToForgetOtherServer", FakeScene.SERVER_CHANGED) { b ->
        val card = assertIs<InstanceCardState.Moved>(b.entry<EntryScreen.ServerChanged>().instance.card); { b.actions.askToForgetOtherServer(card) }
    },
    plain("actions.cancelForgetOtherServer", FakeScene.SERVER_CHANGED) { it.actions.cancelForgetOtherServer() },
    asking("actions.forgetOtherServer", FakeScene.SERVER_CHANGED) { b ->
        val ask = IphoneTrustModel.ForgetOtherServerAsk(assertIs<InstanceCardState.Moved>(b.entry<EntryScreen.ServerChanged>().instance.card), null); { cb -> b.actions.forgetOtherServer(ask) { cb(it) } }
    },
    getter("actions.forgetOtherServerAsked") { it.forgetOtherServerAsked },
    asking("actions.acceptKindChange", FakeScene.CARD_KIND_CHANGED) { b ->
        val card = assertIs<InstanceCardState.KindChanged>(b.api.fake.snapshot.instance?.card); { cb -> b.actions.acceptKindChange(card) { cb(it) } }
    },
    move("actions.kindChangeNotNow", FakeScene.CARD_KIND_CHANGED) { b ->
        val card = assertIs<InstanceCardState.KindChanged>(b.api.fake.snapshot.instance?.card); { b.actions.kindChangeNotNow(card) }
    },
    asking("actions.joinFromInvite", FakeScene.JOIN_INVITE) { b ->
        val s = b.entry<EntryScreen.JoinInvite>(); { cb -> b.actions.joinFromInvite(s) { cb(it) } }
    },
    asking("actions.signInFromInvite", FakeScene.JOIN_INVITE) { b ->
        val s = b.entry<EntryScreen.JoinInvite>(); { cb -> b.actions.signInFromInvite(s) { cb(it) } }
    },
    asking("actions.startSignUp", FakeScene.SIGN_UP_EMAIL) { b ->
        val s = b.entry<EntryScreen.SignUpEmail>(); { cb -> b.actions.startSignUp(s, "ada@example.com", true) { cb(it) } }
    },
    asking("actions.verifySignUpCode", FakeScene.SIGN_UP_CODE) { b ->
        val s = b.entry<EntryScreen.SignUpCode>(); { cb -> b.actions.verifySignUpCode(s, "654321") { cb(it) } }
    },
    asking("actions.resendSignUpCode", FakeScene.SIGN_UP_CODE) { b ->
        val s = b.entry<EntryScreen.SignUpCode>(); { cb -> b.actions.resendSignUpCode(s) { cb(it) } }
    },
    asking("actions.createAccount", FakeScene.CREATE_ACCOUNT) { b ->
        val s = b.entry<EntryScreen.CreateAccount>(); { cb -> b.actions.createAccount(s, NewAccountInput("ada@example.com", "Ada", "correct horse battery", false)) { cb(it) } }
    },
    plain("actions.passwordsDiffer", FakeScene.CREATE_ACCOUNT) { it.actions.passwordsDiffer() },
    asking("actions.signInWhereInvited", FakeScene.NOT_TAKING_ACCOUNTS) { b ->
        val s = b.entry<EntryScreen.NotTakingAccounts>(); { cb -> b.actions.signInWhereInvited(s) { cb(it) } }
    },
    asking("actions.submitSignIn", FakeScene.SIGN_IN) { b ->
        val s = b.entry<EntryScreen.SignIn>(); { cb -> b.actions.submitSignIn(s, "ada@example.com", FakeScenes.PASSWORD) { cb(it) } }
    },
    asking("actions.submitSignInCode", FakeScene.SIGN_IN_CODE_NEEDED, spends = true) { b ->
        val s = b.entry<EntryScreen.SignIn>(); { cb -> b.actions.submitSignInCode(s, "123456") { cb(it) } }
    },
    asking("actions.unlock", FakeScene.LOCKED) { b ->
        val s = assertNotNull(b.api.snapshot.locked); { cb -> b.actions.unlock(s, FakeScenes.PASSWORD) { cb(it) } }
    },
    asking("actions.quickUnlock", FakeScene.LOCKED) { b ->
        val s = assertNotNull(b.api.snapshot.locked); { cb -> b.actions.quickUnlock(s) { cb(it) } }
    },
    getter("actions.snapshot") { it.snapshot },
    getter("actions.said") { it.said },
    getter("actions.wentWrong") { it.wentWrong },
    getter("actions.content") { it.content },
    getter("actions.savedSignInUnreadable") { it.savedSignInUnreadable },
    getter("actions.kitCovered") { it.kitCovered },
    getter("actions.kitCoveredByFault") { it.kitCoveredByFault },
    getter("actions.kitIdleWarning") { it.kitIdleWarning },
    getter("actions.keepScreenOn") { it.keepScreenOn },
    getter("actions.kitRefusal") { it.kitRefusal },
    getter("actions.signInCodeSpent") { it.signInCodeSpent },
    getter("actions.removeHeldAsked") { it.removeHeldAsked },
    getter("actions.signOutAskShown") { it.signOutAskShown },
    getter("actions.forgetUnknownAsked") { it.forgetUnknownAsked },
    getter("actions.nameAsk") { it.nameAsk },
    plain("model.start", FakeScene.VAULTS) { it.m.start() },
    plain("model.openedAsTheApp", FakeScene.VAULTS) { it.m.openedAsTheApp() },
    plain("model.returnedToForeground", FakeScene.VAULTS) { it.m.returnedToForeground() },
    plain("model.networkReturned", FakeScene.VAULTS) { it.m.networkReturned() },
    plain("model.touched", FakeScene.VAULTS) { it.m.touched() },
    plain("model.tick", FakeScene.KIT_REVEAL) { it.m.tick() },
    plain("model.backgrounded", FakeScene.VAULTS) { it.m.backgrounded() },
    plain("model.wentAway", FakeScene.KIT_REVEAL) { it.m.wentAway() },
    plain("model.lock", FakeScene.VAULTS) { it.m.lock() },
    plain("model.uncoverKit", FakeScene.KIT_REVEAL, arm = { b -> b.m.wentAway(); b.m.returnedToForeground() }) { it.m.uncoverKit() },
    plain("model.openLink", FakeScene.FIRST_RUN, setUp = { b ->
        val script = b.api.fake.script
        b.link = script.connectInvite(script.addServer("https://vault.friends.example", "Friends", ServerKind.PRIVATE_SERVER), "Cy")
    }) { it.m.openLink(it.link) },
    plain("model.isAppLink", FakeScene.FIRST_RUN) { it.m.isAppLink("$JOIN_BASE/l") },
    plain("model.onSnapshot", FakeScene.VAULTS) { it.m.onSnapshot(it.shown) },
    plain("model.dismissWentWrong", FakeScene.FIRST_RUN) { it.m.dismissWentWrong() },
    plain("model.clearSaid", FakeScene.FIRST_RUN) { it.m.clearSaid() },
    plain("model.autofillProviderIs", FakeScene.VAULTS) { it.m.autofillProviderIs(false) },
    plain("model.takeAutofillSettingsAsk", FakeScene.VAULTS, setUp = { b ->
        b.actions.openSettings()
        b.seen()
    }, arm = { b ->
        b.m.autofillProviderIs(false)
        b.actions.openAutofillSettings()
    }) { it.m.takeAutofillSettingsAsk() },
    plain("model.autofillSettingsAnswered", FakeScene.VAULTS) { it.m.autofillSettingsAnswered() },
    plain("screens.close", FakeScene.FIRST_RUN) { it.screens.close() },
    signOut("open", open = false) { it.open() },
    signOut("refresh") { it.refresh() },
    signOut("close") { it.close() },
    signOut("back") { it.back() },
    signOut("confirm") { it.confirm() },
    signOut("sendFirst") { it.sendFirst() },
    signOut("tryAgain") { it.tryAgain() },
    signOut("asksTwice") { it.asksTwice },
    FaultRow("actions.openLinks", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.openLinks {} } },
    getter("actions.linksFree") { it.linksFree },
    FaultRow("actions.revokeLink", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.revokeLink("link") {} } },
    FaultRow("actions.linksShareNumber", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b ->
        { _ -> b.actions.linksShareNumber(io.silencelen.andvari.core.app.PendingShareRow("vault", "Team", io.silencelen.andvari.core.trust.MemberRole.READER, "user", "Ann")) }
    },
    FaultRow("actions.releaseShare", FakeScene.VAULTS, setUp = { b -> b.actions.openSharing() }) { b -> { _ -> b.actions.releaseShare(1L) {} } },
    move("actions.closeLinks", FakeScene.VAULTS, { b -> b.actions.openSharing() }) { b -> { b.actions.closeLinks() } },
    asking("actions.openSentLink", FakeScene.VAULTS, setUp = linksOpen) { b -> { cb -> b.actions.openSentLink("not-a-link", PayloadSource.PASTED) { cb(it) } } },
    getter("actions.linksOpening") { it.linksOpening },
    getter("actions.linksMinutes") { it.linksMinutes },
    getter("actions.linksClosable") { it.linksClosable },
    move("actions.chooseLinksMinutes", FakeScene.VAULTS, linksOpen) { b -> { b.actions.chooseLinksMinutes(IphoneLinksRows.lifetimes.last()) } },
    FaultRow("actions.linksVaultNumber", FakeScene.VAULTS, setUp = linksOpen) { b ->
        val vaultId = assertNotNull(b.shown.account).vaults.first().vaultId;
        { _ -> b.actions.linksVaultNumber(vaultId) }
    },
    FaultRow("actions.linksVaultRole", FakeScene.VAULTS, setUp = linksOpen) { b -> { _ -> b.actions.linksVaultRole(1L, true) } },
    move("actions.switchLinksVaultRole", FakeScene.VAULTS, linksOpen) { b -> { b.actions.switchLinksVaultRole(1L) } },
    asking("actions.makeConnectLink", FakeScene.VAULTS, setUp = linksOpen) { b -> { cb -> b.actions.makeConnectLink({ true }) { cb(it) } } },
    asking("actions.makeInvitation", FakeScene.VAULTS, setUp = linksOpen) { b -> { cb -> b.actions.makeInvitation { cb(it) } } },
)

/**
 * No fault leaves a plain call Swift makes: a snapshot that cannot be read, or a member of the engine that throws, is
 * contained, said once above the screen or in place, and the model goes on as if nothing had happened.
 */
class IphoneActionsFaultTest {
    private class Got {
        val answers = ArrayList<Any?>()
        val callback: (Any?) -> Unit = { answers += it }
    }

    private fun sameValue(expected: Any?, actual: Any?, label: String) =
        if (expected is Boolean) assertEquals(expected, actual, label) else assertSame(expected, actual, label)

    /** The call made with the fault [arm] sets, then once more with none, beside a bed where nothing threw. */
    private fun faultThenAgain(row: FaultRow, times: Int, armFault: (FaultyEngine) -> Unit): FaultBed {
        val b = FaultBed(row)
        val before = if (row.getter) Got().also { row.bind(b)(it.callback) }.answers.single() else null
        row.arm(b)
        val call = row.bind(b)
        armFault(b.api)
        val readsBefore = b.api.reads
        repeat(times) { i ->
            val got = Got()
            val thrown = runCatching { call(got.callback) }.exceptionOrNull()
            assertNull(thrown, "${row.name}, call ${i + 1}: the call returns")
            if (row.answers) assertEquals(listOf<Any?>(null), got.answers, "${row.name}, call ${i + 1}: once, with null")
            if (row.getter) sameValue(before, got.answers.single(), "${row.name}, call ${i + 1}: what it answered before")
        }
        assertTrue(b.api.reads - readsBefore < 100 * times, "${row.name}: nothing loops (${b.api.reads - readsBefore} reads)")
        b.crashes.none()

        // The fault is gone: the call works as on a bed where nothing threw.
        b.api.heal()
        val spent = row.memberFaultSpends && b.actions.signInCodeSpent
        val clean = FaultBed(row)
        val cleanGot = Got()
        row.arm(clean)
        row.bind(clean)(cleanGot.callback)
        val again = Got()
        row.arm(b)
        row.bind(b)(again.callback)
        if (spent) {
            assertEquals(listOf<Any?>(null), again.answers, "${row.name}: the spent code is not sent again")
        } else if (row.answers) {
            assertEquals(cleanGot.answers, again.answers, "${row.name}: the next call answers as if nothing had happened")
        }
        if (row.getter) sameValue(before, again.answers.single(), "${row.name}: the next read")
        assertEquals(clean.place(), b.place(), "${row.name}: the next call goes where it goes with no fault")
        b.crashes.none()
        clean.crashes.none()
        return b
    }

    /** Attack: the snapshot cannot be read once, at the call: the fault leaves the call, or the model is left stuck. */
    @Test
    fun aSnapshotThatCannotBeReadOnceLeavesNoCall() {
        for (row in faultRows) faultThenAgain(row, 1) { it.failing = 1 }
    }

    /** Attack: the snapshot cannot be read at all: a call loops on it, lets it out, or says the fault once per call. */
    @Test
    fun aSnapshotThatCannotBeReadAtAllLeavesNoCallAndIsSaidOnce() {
        for (row in faultRows) {
            val b = faultThenAgain(row, 2) { it.failing = -1 }
            assertTrue(b.faultsSaid.size <= 1, "${row.name}: said once, not once per call: ${b.faultsSaid.size}")
            b.faultsSaid.forEach { assertEquals(ModelLine.WENT_WRONG, it.line, "${row.name}: the model's own line") }
        }
    }

    /** Attack: the engine's member the call reaches throws: the fault leaves the call, or the model is left stuck. */
    @Test
    fun aMemberOfTheEngineThatThrowsLeavesNoCall() {
        for (row in faultRows) {
            val b = faultThenAgain(row, 1) { it.membersThrow = true }
            if (row.name == "actions.chooseAppearance") {
                assertTrue(b.storeThrew >= 1, "${row.name}: the call asked the phone's store while it threw (asked ${b.storeAsked}, threw ${b.storeThrew})")
            }
        }
    }

    /** Attack: a fault after the code send's guard was taken: the callback is not answered, or the guard stays taken. */
    @Test
    fun aFaultAfterTheCodeSendsGuardReleasesIt() {
        val row = faultRows.single { it.name == "actions.submitSignInCode" }
        val b = FaultBed(row)
        val s = b.entry<EntryScreen.SignIn>()
        // The guard is taken before the first read of the snapshot; that read fails.
        b.api.failing = 1
        val first = Got()
        b.actions.submitSignInCode(s, "123456", first.callback)
        assertEquals(listOf<Any?>(null), first.answers, "once, with null")
        assertEquals(emptyList(), b.api.asked, "the bed: nothing was sent")
        val second = Got()
        b.actions.submitSignInCode(s, "123456", second.callback)
        assertEquals(listOf("submitSignInCode"), b.api.asked, "the second press sends the code")
        assertEquals(1, second.answers.size, "the second press is answered once")
        assertNotNull(second.answers.single(), "with the engine's answer")
        b.crashes.none()
    }

    /** Attack: a fault after the removal's guard was taken: the callback is not answered, or the removal is refused for ever. */
    @Test
    fun aFaultAfterTheRemovalsGuardReleasesIt() {
        val row = faultRows.single { it.name == "actions.removeHeldOperator" }
        for (memberThrows in listOf(false, true)) {
            val b = FaultBed(row)
            askToRemove(b)
            // The guard is the model's mark of an end under way; the read after it fails, or the engine's member throws.
            if (memberThrows) b.api.membersThrow = true else b.api.failWhen = { b.m.endUnderWay }
            val first = Got()
            b.actions.removeHeldOperator(first.callback)
            assertEquals(listOf<Any?>(null), first.answers, "member throws $memberThrows: once, with null")
            assertTrue(!b.m.endUnderWay, "member throws $memberThrows: the guard is released")
            b.api.heal()
            b.api.asked.clear()
            askToRemove(b)
            val second = Got()
            b.actions.removeHeldOperator(second.callback)
            assertEquals(listOf("removeHeldOperatorAccount"), b.api.asked, "member throws $memberThrows: asked again, the removal is made")
            assertEquals(listOf<Any?>(PlainResult.DONE), second.answers, "member throws $memberThrows: with the engine's answer")
            b.crashes.none()
        }
    }

    /**
     * A cancellation is how work ends, never a fault: it is not contained, as everywhere in the model. A call that asks
     * the engine still answers its callback once, with null, before the cancellation goes on.
     */
    @Test
    fun aCancellationAtTheCallIsNotContained() {
        val move = FaultBed(faultRows.single { it.name == "actions.back" })
        move.api.fault = { CancellationException("cancelled") }
        move.api.failing = 1
        assertIs<CancellationException>(runCatching { move.actions.back() }.exceptionOrNull(), "a move")
        assertNull(move.actions.wentWrong, "a move: nothing said")

        val ask = FaultBed(faultRows.single { it.name == "actions.unlock" })
        val s = assertNotNull(ask.api.snapshot.locked)
        ask.api.fault = { CancellationException("cancelled") }
        ask.api.failing = 1
        val got = Got()
        assertIs<CancellationException>(runCatching { ask.actions.unlock(s, FakeScenes.PASSWORD, got.callback) }.exceptionOrNull(), "an ask")
        assertEquals(listOf<Any?>(null), got.answers, "an ask: once, with null")
    }

    /** An error that is not an exception is a fault as any other: contained, and said above the screen. */
    @Test
    fun anErrorThatIsNotAnExceptionIsContained() {
        val move = FaultBed(faultRows.single { it.name == "actions.back" })
        move.api.fault = { NotAnException() }
        move.api.failing = 1
        assertNull(runCatching { move.actions.back() }.exceptionOrNull(), "a move")
        assertEquals(ModelLine.WENT_WRONG, move.actions.wentWrong?.line, "a move: said above the screen")

        val ask = FaultBed(faultRows.single { it.name == "actions.unlock" })
        val s = assertNotNull(ask.api.snapshot.locked)
        ask.api.fault = { NotAnException() }
        ask.api.failing = 1
        val got = Got()
        assertNull(runCatching { ask.actions.unlock(s, FakeScenes.PASSWORD, got.callback) }.exceptionOrNull(), "an ask")
        assertEquals(listOf<Any?>(null), got.answers, "an ask: once, with null")
        assertEquals(ModelLine.WENT_WRONG, ask.actions.wentWrong?.line, "an ask: said above the screen")
        move.crashes.none()
        ask.crashes.none()
    }

    private class NotAnException : Error("an error of the shared code")
}
