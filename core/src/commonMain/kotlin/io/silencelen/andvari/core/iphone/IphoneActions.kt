package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskOperatorResult
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.ComparisonResult
import io.silencelen.andvari.core.app.ConnectResult
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeletedVaultView
import io.silencelen.andvari.core.app.DeviceLinkScanResult
import io.silencelen.andvari.core.app.DeviceRow
import io.silencelen.andvari.core.app.DigitsResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.UnfinishedMove
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PasswordChangeResult
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.PendingShareRow
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.RecoveryRequestRow
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.TwoStepEnrolment
import io.silencelen.andvari.core.app.TwoStepResult
import io.silencelen.andvari.core.app.UncomparedShareWarning
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job

/**
 * What a Swift screen calls: one plain method for each thing a person can do on a screen, and one typed getter for
 * each part of a screen Swift watches ([IphoneScreenPart]). Swift cannot make the model's own calls: they take a
 * suspending function with a receiver, a generic result and default arguments. Every method here is plain: not
 * suspending, no generic of its own, no default argument, and every parameter is the screen's own object, a string, a
 * flag or a callback.
 *
 * - **A method that asks the engine something** takes one callback and calls it exactly once, on the model's thread:
 *   with the engine's answer in its own type, or with null where the call did not run to an answer (the model is
 *   closed, the snapshot could not be read, the work was cancelled, a fault was contained and said by the model, or
 *   the model's own guard sent nothing). The callback may be called before the method returns.
 * - **A method that only moves between screens** answers nothing and goes through [IphoneTrustModel.act], contained
 *   as every act is.
 * - Where the model has its own call for a thing (a code that must not be sent twice, a question asked first), the
 *   method goes through that call, so that its guard holds.
 *
 * It keeps nothing but the model: no password, no code, no screen and no result. A secret goes straight into the call.
 * Handed to Swift as [IphoneScreens.actions].
 */
class IphoneActions internal constructor(private val model: IphoneTrustModel) {

    // ---- every entry screen ----

    /** Back to the screen before ([io.silencelen.andvari.core.app.EntryApi.back]). */
    fun back() = model.act { entry.back() }

    /** Abandon the journey for the first screen ([io.silencelen.andvari.core.app.EntryApi.startOver]). */
    fun startOver() = model.act { entry.startOver() }

    // ---- the first screen ----

    fun openInviteEntry(screen: EntryScreen.FirstRun) = model.act { entry.openInviteEntry(screen) }

    // ---- "Scan an invite" ----

    /**
     * An invitation scanned or pasted on [screen] ([io.silencelen.andvari.core.app.EntryApi.submitInvite]): only an
     * invitation is acted on; a device link answers [InviteResult.DEVICE_LINK_NOT_HERE], a recovery kit
     * [InviteResult.KIT_NOT_AN_INVITE], and neither starts anything.
     */
    fun submitInvite(screen: EntryScreen.InviteEntry, payload: String, source: PayloadSource, answer: (InviteResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.submitInvite(screen, payload, source) }, after) }

    fun createAccountOnAndvari(screen: EntryScreen.FirstRun, answer: (ServerResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.createAccountOnAndvari(screen) }, after) }

    fun dismissNotice(screen: EntryScreen.FirstRun) = model.act { entry.dismissNotice(screen) }

    fun openOwnServer(screen: EntryScreen.FirstRun) = model.act { entry.openOwnServer(screen) }

    fun openSignIn(screen: EntryScreen.FirstRun) = model.act { entry.openSignIn(screen) }

    fun resumeOperatorHelp(screen: EntryScreen.FirstRun, answer: (ServerResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.resumeOperatorHelp(screen) }, after) }

    /** Take away the first screen's "this device's saved sign-in could not be read". */
    fun dismissSavedSignInNotice() = model.dismissSavedSignInNotice()

    /** "Remove this account from this phone": the confirmation opens ([IphoneTrustModel.askRemoveHeldOperator]). */
    fun askRemoveHeldOperator() = model.askRemoveHeldOperator()

    /** The person backs out of that confirmation: nothing is removed. */
    fun keepHeldOperator() = model.keepHeldOperator()

    /** The confirmation's answer ([IphoneTrustModel.removeHeldOperator]): null when nothing was asked of the engine. */
    fun removeHeldOperator(answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.removeHeldOperatorAnswering(after) }

    // ---- the sign-in's choice ----

    fun openLinkDevice(screen: EntryScreen.SignInChoice) = model.act { entry.openLinkDevice(screen) }

    fun openPasswordSignIn(screen: EntryScreen.SignInChoice) = model.act { entry.openPasswordSignIn(screen) }

    fun openForgot(screen: EntryScreen.SignInChoice) = model.act { entry.openForgot(screen) }

    // ---- the forgotten password ----

    fun openKitEntry(screen: EntryScreen.Forgot) = model.act { entry.openKitEntry(screen) }

    fun openAskOperator(screen: EntryScreen.Forgot) = model.act { entry.openAskOperator(screen) }

    // ---- the warning before the operator's recovery ----

    /** Turns the operator's recovery on for [screen]; the engine does nothing unless [understood] is true. */
    fun acceptOperatorRecovery(screen: EntryScreen.RecoveryWarning, understood: Boolean) = model.act { entry.acceptOperatorRecovery(screen, understood) }

    fun keepRecoveryPrivate(screen: EntryScreen.RecoveryWarning) = model.act { entry.keepRecoveryPrivate(screen) }

    // ---- the sign-in's server ----

    fun choosePublicInstance(screen: EntryScreen.SignInServer, answer: (ServerResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.choosePublicInstance(screen) }, after) }

    fun chooseOwnServer(screen: EntryScreen.SignInServer, address: String, answer: (ServerResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.chooseOwnServer(screen, address) }, after) }

    // ---- "Use your own server" ----

    fun submitServerAddress(screen: EntryScreen.OwnServer, address: String, answer: (ServerResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.submitServerAddress(screen, address) }, after) }

    // ---- the server the app is connected to ----

    /** Begin sign-up on the server of [screen] ([io.silencelen.andvari.core.app.EntryApi.createAccountHere]). */
    fun createAccountHere(screen: EntryScreen.Server, answer: (ServerResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.createAccountHere(screen) }, after) }

    /** Sign in on the server of [screen] ([io.silencelen.andvari.core.app.EntryApi.signInHere]). */
    fun signInHere(screen: EntryScreen.Server, answer: (ServerResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.signInHere(screen) }, after) }

    // ---- the server whose card changed ----

    /**
     * Follow the signed move [card] says, the card on show ([io.silencelen.andvari.core.app.InstanceApi.followMove]): the
     * server's data on this device moves to the new address, unless this device already pins that address.
     */
    fun followMove(card: InstanceCardState.Moved, answer: (MoveResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ instance.followMove(card) }, after) }

    /**
     * The press that tries again on a followed move whose data on this device has not reached the new address yet, the move on show
     * ([io.silencelen.andvari.core.app.InstanceApi.finishMove]): the data moves to the new address once more.
     */
    fun finishMove(move: UnfinishedMove, answer: (MoveResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ instance.finishMove(move) }, after) }

    /**
     * Confirm the Trust Gate of the change of kind [card] asks about, the card on show
     * ([io.silencelen.andvari.core.app.InstanceApi.acceptKindChange]): the new kind's rules apply from here.
     */
    fun acceptKindChange(card: InstanceCardState.KindChanged, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ instance.acceptKindChange(card) }, after) }

    /**
     * "Not now" on the gate of the change of kind [card] asks about ([io.silencelen.andvari.core.app.InstanceApi.kindChangeNotNow]):
     * the gate closes until the next unlock and the old kind stays in force.
     */
    fun kindChangeNotNow(card: InstanceCardState.KindChanged) = model.act { instance.kindChangeNotNow(card) }

    /**
     * "Forget this server" pressed for [instance], the one of the screen on show: the question opens
     * ([IphoneTrustModel.askToForgetServer]). Nothing is forgotten and nothing is sent.
     */
    fun askToForgetServer(instance: InstanceSnapshot) = model.askToForgetServer(instance)

    /** The person backs out of that question: nothing is forgotten. */
    fun cancelForgetServer() = model.cancelForgetServer()

    /**
     * The question's yes for [ask], the state the row was drawn from ([IphoneTrustModel.forgetServerAnswering]): nothing
     * until that state has been on show for [IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS], and never where a backup file
     * could still be made; then the forgetting, once. Null when nothing was asked of the engine.
     */
    fun forgetServer(ask: IphoneTrustModel.ForgetServerAsk, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.forgetServerAnswering(ask, after) }

    /**
     * "Forget the server at the new address" pressed for the move [card], the card on show: the question opens
     * ([IphoneTrustModel.askToForgetOtherServer]). Nothing is forgotten and nothing is sent.
     */
    fun askToForgetOtherServer(card: InstanceCardState.Moved) = model.askToForgetOtherServer(card)

    /** The person backs out of that question: nothing is forgotten. */
    fun cancelForgetOtherServer() = model.cancelForgetOtherServer()

    /**
     * That question's yes for [ask], the state the row was drawn from ([IphoneTrustModel.forgetOtherServerAnswering]):
     * nothing until it has been on show for [IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS]; then the server at the move's
     * new address is forgotten, once, never the server whose card is on show. Null when nothing was asked of the engine.
     */
    fun forgetOtherServer(ask: IphoneTrustModel.ForgetOtherServerAsk, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.forgetOtherServerAnswering(ask, after) }

    // ---- the server an invitation led to, where the person has no account yet ----

    /** Begin sign-up on the server of [screen] ([io.silencelen.andvari.core.app.EntryApi.joinFromInvite]). */
    fun joinFromInvite(screen: EntryScreen.JoinInvite, answer: (ServerResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.joinFromInvite(screen) }, after) }

    /** Sign in on the server of [screen], to an account the person already has there ([io.silencelen.andvari.core.app.EntryApi.signInFromInvite]). */
    fun signInFromInvite(screen: EntryScreen.JoinInvite, answer: (ServerResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.signInFromInvite(screen) }, after) }

    // ---- sign-up: the address a code is sent to ----

    /**
     * Ask for a code to [email] on the server of [screen] ([io.silencelen.andvari.core.app.EntryApi.startSignUp]), with
     * [ageConfirmed] as the person ticked it. The answer never says whether the address has an account.
     */
    fun startSignUp(screen: EntryScreen.SignUpEmail, email: String, ageConfirmed: Boolean, answer: (SignUpStartResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.startSignUp(screen, email, ageConfirmed) }, after) }

    // ---- sign-up: the six digits the server emailed ----

    /**
     * Send the six digits [code] for the address of [screen] ([io.silencelen.andvari.core.app.EntryApi.verifySignUpCode]).
     * A wrong, expired or used-up code is one answer.
     */
    fun verifySignUpCode(screen: EntryScreen.SignUpCode, code: String, answer: (CodeResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.verifySignUpCode(screen, code) }, after) }

    /**
     * Ask for another code for the address of [screen] ([io.silencelen.andvari.core.app.EntryApi.resendSignUpCode]); it
     * replaces the one before. The answer never says whether the address has an account.
     */
    fun resendSignUpCode(screen: EntryScreen.SignUpCode, answer: (SignUpStartResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.resendSignUpCode(screen) }, after) }

    // ---- sign-up: the new account's form ----

    /**
     * Make the account of [screen] with what [input] holds ([io.silencelen.andvari.core.app.EntryApi.createAccount]).
     * The master password goes into the call as handed in, and nothing here keeps it.
     */
    fun createAccount(screen: EntryScreen.CreateAccount, input: NewAccountInput, answer: (CreateAccountResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.createAccount(screen, input) }, after) }

    /** Only the person can recover the account of [screen] again ([io.silencelen.andvari.core.app.EntryApi.chooseOnlyMe]). */
    fun chooseOnlyMe(screen: EntryScreen.CreateAccount) = model.act { entry.chooseOnlyMe(screen) }

    /**
     * Show the warning that comes before the operator's recovery can be chosen
     * ([io.silencelen.andvari.core.app.EntryApi.reviewOperatorRecovery]); it turns nothing on.
     */
    fun reviewOperatorRecovery(screen: EntryScreen.CreateAccount) = model.act { entry.reviewOperatorRecovery(screen) }

    /** The two new master passwords typed on the form are not the same: the model says so, and nothing is asked. */
    fun passwordsDiffer() = model.say(ModelLine.PASSWORDS_DIFFER)

    // ---- the server an invitation led to, which takes no new accounts ----

    /** Sign in on the server of [screen], where the person already has an account ([io.silencelen.andvari.core.app.EntryApi.signInWhereInvited]). */
    fun signInWhereInvited(screen: EntryScreen.NotTakingAccounts, answer: (ServerResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.signInWhereInvited(screen) }, after) }

    // ---- the sign-in ----

    fun submitSignIn(screen: EntryScreen.SignIn, email: String, password: String, answer: (SignInAnswer?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.submitSignIn(screen, email, password) }, after) }

    /**
     * The two-step code, through [IphoneTrustModel.submitSignInCode]'s guard: while a code is spent or one is being
     * sent, nothing is sent and [answer] gets null.
     */
    fun submitSignInCode(screen: EntryScreen.SignIn, code: String, answer: (SignInAnswer?) -> Unit) =
        answerOnce(answer) { after -> model.sendSignInCode(screen, code, after) }

    // ---- an account that must be linked ----

    fun linkInstead(screen: EntryScreen.LinkRequired) = model.act { entry.linkInstead(screen) }

    // ---- "Link from your other device" ----

    /**
     * A device link scanned or pasted on [screen] ([io.silencelen.andvari.core.app.EntryApi.submitDeviceLink]): only a
     * device link is acted on; an invitation or a recovery kit handed in here answers
     * [DeviceLinkScanResult.NOT_A_DEVICE_LINK] and starts nothing.
     */
    fun submitDeviceLink(screen: EntryScreen.LinkDeviceEntry, payload: String, source: PayloadSource, answer: (DeviceLinkScanResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.submitDeviceLink(screen, payload, source) }, after) }

    // ---- a device link that ended without linking this device ----

    /** Leave the ended link of [screen] for another link ([io.silencelen.andvari.core.app.EntryApi.dismissLinkDevice]). */
    fun dismissLinkDevice(screen: EntryScreen.LinkDeviceEnded) = model.act { entry.dismissLinkDevice(screen) }

    /**
     * From the ended link of [screen], the sign-in with the master password, through the model's own move
     * ([IphoneTrustModel.openPasswordSignInAfterLink]): each step only from the screen it is asked on.
     */
    fun openPasswordSignInAfterLink(screen: EntryScreen.LinkDeviceEnded) = model.openPasswordSignInAfterLink(screen)

    // ---- a recovery kit ----

    /**
     * A recovery kit scanned or its text pasted on [screen] ([io.silencelen.andvari.core.app.EntryApi.submitKit]): only
     * a kit is acted on; anything else answers [KitScanResult.NOT_A_KIT] and starts nothing. Nothing is sent to the
     * kit's server before the recovery is confirmed.
     */
    fun submitKit(screen: EntryScreen.KitEntry, payload: String, source: PayloadSource, answer: (KitScanResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.submitKit(screen, payload, source) }, after) }

    /**
     * A recovery kit typed by hand on [screen] ([io.silencelen.andvari.core.app.EntryApi.submitTypedKit]): the
     * account's address, the server's address and the kit's eleven groups as typed. Nothing is sent to the server
     * before the recovery is confirmed; a server this device does not trust yet opens the Trust Gate first.
     */
    fun submitTypedKit(screen: EntryScreen.KitEntry, email: String, serverAddress: String, groups: String, answer: (KitScanResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.submitTypedKit(screen, email, serverAddress, groups) }, after) }

    /**
     * Recover the account [screen] names on its server ([io.silencelen.andvari.core.app.EntryApi.confirmKitRecovery]):
     * nothing is sent before this; on anything but [KitRecoverResult.DONE] the kit's secret is gone from this device.
     */
    fun confirmKitRecovery(screen: EntryScreen.KitRecover, answer: (KitRecoverResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.confirmKitRecovery(screen) }, after) }

    // ---- the new master password after a recovery ----

    /**
     * The new master password for the account [screen] recovered
     * ([io.silencelen.andvari.core.app.EntryApi.chooseReplacementPassword]). The password goes into the call as handed
     * in, and nothing here keeps it.
     */
    fun chooseReplacementPassword(screen: EntryScreen.ReplacePassword, password: String, answer: (ReplacePasswordResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.chooseReplacementPassword(screen, password) }, after) }

    // ---- asking the server's operator for help ----

    /**
     * Ask the operator of the server of [screen] for help with the account at [email]
     * ([io.silencelen.andvari.core.app.EntryApi.requestOperatorHelp]), with no mailbox value. The server answers the
     * same for every address.
     */
    fun requestOperatorHelp(screen: EntryScreen.AskOperator, email: String, answer: (AskOperatorResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.requestOperatorHelp(screen, email) }, after) }

    /**
     * The code the server emailed for the request of [screen] ([io.silencelen.andvari.core.app.EntryApi.verifyOperatorHelp]).
     * The code goes into the call as handed in, and nothing here keeps it.
     */
    fun verifyOperatorHelp(screen: EntryScreen.OperatorHelp, code: String, answer: (CodeResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.verifyOperatorHelp(screen, code) }, after) }

    /** Ask the server where the request of [screen] stands now ([io.silencelen.andvari.core.app.EntryApi.refreshOperatorHelp]). */
    fun refreshOperatorHelp(screen: EntryScreen.OperatorHelp, answer: (ServerResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.refreshOperatorHelp(screen) }, after) }

    /** Drop the request of [screen] from this phone ([io.silencelen.andvari.core.app.EntryApi.abandonOperatorHelp]); the server is told nothing. */
    fun abandonOperatorHelp(screen: EntryScreen.OperatorHelp) = model.act { entry.abandonOperatorHelp(screen) }

    // ---- the check of the account a recovery delivered ----

    /**
     * "It is the same" on [screen] ([io.silencelen.andvari.core.app.EntryApi.acceptRecoveredAccount]). At the first step
     * it is asked at once (the engine then shows the second step). At the second step it does nothing until that very
     * step has been on show for [IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS] ([IphoneTrustModel.checkAccountHoldOver]),
     * so the second touch of a double tap does not take the account as the person's.
     */
    fun acceptRecoveredAccount(screen: EntryScreen.CheckAccount) {
        if (screen.confirming && !model.checkAccountHoldOver(screen)) return
        model.act { entry.acceptRecoveredAccount(screen) }
    }

    /** The account ID is not the person's ([io.silencelen.andvari.core.app.EntryApi.rejectRecoveredAccount]): never held. */
    fun rejectRecoveredAccount(screen: EntryScreen.CheckAccount) = model.act { entry.rejectRecoveredAccount(screen) }

    /** Leave the check unanswered, the request kept ([io.silencelen.andvari.core.app.EntryApi.recoveredAccountNotNow]): never held. */
    fun recoveredAccountNotNow(screen: EntryScreen.CheckAccount) = model.act { entry.recoveredAccountNotNow(screen) }

    // ---- the master password of the account being linked ----

    /**
     * The master password of the account being linked, on [screen] ([io.silencelen.andvari.core.app.EntryApi.submitLinkPassword]):
     * it goes only to the origin pinned before the claim; [LinkPasswordResult.CODE_NEEDED] leaves the screen asking for
     * the two-step code.
     */
    fun submitLinkPassword(screen: EntryScreen.LinkDevicePassword, password: String, answer: (LinkPasswordResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.submitLinkPassword(screen, password) }, after) }

    /**
     * The two-step code of the account being linked, on [screen] ([io.silencelen.andvari.core.app.EntryApi.submitLinkCode]):
     * it goes with the keys derived from the password already given, which is never sent again.
     */
    fun submitLinkCode(screen: EntryScreen.LinkDevicePassword, code: String, answer: (LinkPasswordResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.submitLinkCode(screen, code) }, after) }

    // ---- the Trust Gate ----

    /** Confirm the gate on show: the engine pins the server's card and goes on with what raised the gate. */
    fun confirmTrustGate(screen: EntryScreen.TrustGate, answer: (ServerResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.confirmTrustGate(screen) }, after) }

    /** Decline the gate: the journey ends, and nothing was sent to the server but the request for its card. */
    fun declineTrustGate(screen: EntryScreen.TrustGate) = model.act { entry.declineTrustGate(screen) }

    // ---- the address that served a card made for another address ----

    /**
     * Start the kit's recovery again at the address the card names
     * ([io.silencelen.andvari.core.app.EntryApi.recoverAtNamedAddress]); every check runs again there.
     */
    fun recoverAtNamedAddress(screen: EntryScreen.AddressMismatch, answer: (KitScanResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ entry.recoverAtNamedAddress(screen) }, after) }

    // ---- the lock screen ----

    fun unlock(screen: LockedScreen, password: String, answer: (VaultUnlockResult?) -> Unit) =
        answerOnce(answer) { after -> model.run({ this.unlock(screen, password) }, after) }

    fun quickUnlock(screen: LockedScreen, answer: (QuickUnlockResult?) -> Unit) =
        answerOnce(answer) { after -> model.quickUnlockFromLock(screen, after) }

    fun signInAgain(screen: LockedScreen) = model.act { this.signInAgain(screen) }

    // ---- the open vault ----

    /** The person's lock of the open vault: the model's own lock ([IphoneTrustModel.lock]), never the engine's directly. */
    fun lock() = model.lock()

    /**
     * Put away the link this account could not use ([io.silencelen.andvari.core.app.AccountSnapshot.inviteNotUsed]), as
     * a plain intent: only while [line] is still the account's, so a press kept from an earlier list asks nothing.
     */
    fun dismissLinkNotUsed(line: CopyLine) = model.act { if (snapshot.account?.inviteNotUsed === line) links.dismissOpened() }

    /**
     * Copy into the new vault the items added or changed in a move's old vault after its copies, for the notice of the
     * number [number] ([moveStoredNumber]) as it stands at this call ([IphoneTrustModel.copyMoveStoredAnswering]): once,
     * only where the notices above the vault's list are on show, nothing is busy, no such copy runs and that notice offers
     * a copy. [answer] gets the engine's answer while that content and a notice for that old vault still stand, or null
     * where nothing was asked or the answer came late. Its name does not begin with the word copy, which the iPhone's
     * export would rename.
     */
    fun bringLateIntoMove(number: Long, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.copyMoveStoredAnswering(number, after) }

    /** Close the notice of the number [number], the object that stands now, only where the notices above the list are on show. */
    fun dismissMoveStored(number: Long) = model.dismissMoveStoredNumbered(number)

    /**
     * Make a new kit on the card of a kit due after a server's move, for [prompt], the very card the press was drawn from
     * ([IphoneTrustModel.openKitAfterMoveAnswering]): the Settings page stands and the engine opens its card Recovery
     * once, where the kit is made with the master password typed there. [answer] gets the engine's answer, or null where
     * nothing was asked.
     */
    fun openKitAfterMove(prompt: io.silencelen.andvari.core.app.KitAfterMovePrompt, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.openKitAfterMoveAnswering(prompt, after) }

    /** Later on the card of a kit due after a server's move, for that very card ([IphoneTrustModel.kitAfterMoveLater]). */
    fun kitAfterMoveLater(prompt: io.silencelen.andvari.core.app.KitAfterMovePrompt) = model.kitAfterMoveLater(prompt)

    /** The number of the unfinished move [move] for its offer's ids above the vault's pages ([IphoneTrustModel.unfinishedMoveNumber]). */
    fun unfinishedMoveNumber(move: io.silencelen.andvari.core.app.UnfinishedVaultMove): Long = model.unfinishedMoveNumber(move)

    /**
     * Finish on the offer of the number [number] ([IphoneTrustModel.finishUnfinishedMoveAnswering]): the engine opens the
     * move's page for that move's own vault, once. [answer] gets the engine's answer, or null where nothing was asked or
     * the answer came late.
     */
    fun finishUnfinishedMove(number: Long, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.finishUnfinishedMoveAnswering(number, after) }

    /** Later on the offer of the number [number], the move that stands now ([IphoneTrustModel.unfinishedMoveLaterNumbered]). */
    fun unfinishedMoveLater(number: Long) = model.unfinishedMoveLaterNumbered(number)

    /** Close the move's note of the number [number] ([moveNoteNumber]), as [dismissMoveStored] closes a notice. */
    fun dismissMoveNote(number: Long) = model.dismissMoveNoteNumbered(number)

    /**
     * Close the notice of a change that waited of the number [number] ([waitingNoticeNumber]), the object that stands now,
     * only where the notices above the vault's list are on show.
     */
    fun dismissWaitingNotice(number: Long) = model.dismissWaitingNoticeNumbered(number)

    /**
     * Undo, for the notice of a change that waited of the number [number] ([waitingNoticeNumber]) as it stands at this call,
     * the deletion of a vault (a restore) or an ownership offer (its cancel), on the vault's row that stands for the
     * notice's vault now ([IphoneTrustModel.undoWaitingNoticeAnswering]): once, only where the notices above the vault's
     * list are on show, nothing is busy, no other such undo and no copy of a stored move runs, and that notice still
     * offers it. [answer] gets the engine's answer while that content and a notice of that id still stand, or null where
     * nothing was asked (the notice's vault gone from this device among them) or the answer came late.
     */
    fun undoWaitingNotice(number: Long, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.undoWaitingNoticeAnswering(number, after) }

    /**
     * The undo press of the notice of a change that waited of the number [number] where it removes a member again or
     * changes a role back ([IphoneTrustModel.askWaitingUndo]): its question opens under that notice, in place of any other
     * such question, and its hold starts. The engine is asked nothing.
     */
    fun askWaitingUndo(number: Long) = model.askWaitingUndo(number)

    /**
     * The yes of that question ([IphoneTrustModel.confirmWaitingUndoAnswering]): after the hold, once, while the question
     * stands for that very notice, the member's removal or role change on the vault's members list. [answer] gets the
     * engine's answer while that content and a notice of that id still stand, or null where nothing was asked (the member
     * not listed among them) or the answer came late.
     */
    fun confirmWaitingUndo(number: Long, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.confirmWaitingUndoAnswering(number, after) }

    /** The question's Cancel: the question of the notice of the number [number] closes, and nothing is asked ([IphoneTrustModel.cancelWaitingUndo]). */
    fun cancelWaitingUndo(number: Long) = model.cancelWaitingUndo(number)

    /**
     * Ask before the items of the copy [vaultId], a vault no longer shared with this account, are copied into the
     * personal vault ([IphoneTrustModel.askHeldSave]): only where the list of such copies is drawn and its Copy press is
     * enabled. Nothing is copied yet.
     */
    fun askHeldVaultSave(vaultId: String) = model.askHeldSave(vaultId)

    /**
     * Ask before this device's copy [vaultId] is removed ([IphoneTrustModel.askHeldRemove]): only where the list of such
     * copies is drawn and its press is enabled. Nothing is removed yet: the copy can be the only one left.
     */
    fun askHeldVaultRemove(vaultId: String) = model.askHeldRemove(vaultId)

    /** Back on the question of the copy [vaultId]: it goes and nothing is asked ([IphoneTrustModel.backFromHeldAsk]). */
    fun backFromHeldVaultAsk(vaultId: String) = model.backFromHeldAsk(vaultId)

    /**
     * The yes of the question before a copy: every item of [vaultId] is copied into the personal vault, once, only while
     * that question stands for that copy ([IphoneTrustModel.saveHeldVaultAnswering]). [answer] gets the engine's answer,
     * or null where nothing was asked. Its name does not begin with the word copy, which the iPhone's export would rename.
     */
    fun saveHeldVaultItems(vaultId: String, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.saveHeldVaultAnswering(vaultId, after) }

    /**
     * The yes of the question before a removal: this device's copy [vaultId] is removed, once, only while that question
     * stands for that copy and the row that stands would lose no more changes than [lost], the count the question showed
     * when this yes was drawn ([IphoneTrustModel.removeHeldVault]).
     */
    fun removeHeldVaultCopy(vaultId: String, lost: Int) = model.removeHeldVault(vaultId, lost)

    /** Put away the open content's error ([VaultContent.dismissError]): only on the content the model hands now; with none, nothing. */
    fun dismissContentError() {
        model.content.value?.dismissError()
    }

    /** Put away the open content's notice [id] ([VaultContent.dismissVaultNotice]): only on the content the model hands now. */
    fun dismissVaultNotice(id: String) {
        model.content.value?.dismissVaultNotice(id)
    }

    /**
     * The Close of the open content's own notice that was drawn with [token] ([ContentState.noticeToken]): the notice is
     * reported shown ([VaultContent.noticeShown]), as the Close proves it stood on the person's screen, so what it said a
     * lock cut short is not said again at the next unlock; then it is put away ([VaultContent.dismissNotice]). Only on the
     * content the model hands now, and only while that same notice stands, so a Close kept from an earlier notice neither
     * reports nor puts away the one after it.
     *
     * The report comes first and the notice is put away only once it went through ([GuardedContent.closeNotice]): a
     * report that throws leaves the notice drawn and untold, so its Close still stands and the lines come again at the
     * next opening; a putting away that throws after the report leaves the notice drawn and told, and a second Close puts
     * it away (the content marks nothing twice).
     */
    fun dismissContentNotice(token: Long) {
        val c = model.content.value ?: return
        val shown = c.state.noticeToken
        if ((shown ?: IphoneVaultRows.NO_NOTICE_MARK) != token) return
        when {
            shown == null -> c.dismissNotice()
            c is GuardedContent -> c.closeNotice(shown)
            else -> {
                c.noticeShown(shown)
                c.dismissNotice()
            }
        }
    }

    /** The vault list's sort turns to the other one ([IphoneTrustModel.toggleListSort]). */
    fun toggleListSort() = model.toggleListSort()

    /** The list is cut to [kind] ("all", "login", "note" or "card") ([IphoneTrustModel.chooseListKind]). */
    fun chooseListKind(kind: String) = model.chooseListKind(kind)

    /** The list is cut to [vaultId] ("all" or a listed vault's id) ([IphoneTrustModel.chooseListVault]). */
    fun chooseListVault(vaultId: String) = model.chooseListVault(vaultId)

    /**
     * The Trash, from its press in Settings' first section ([IphoneTrustModel.openTrashAnswering]): the engine reads it
     * once ([VaultContent.openTrash]), only while the list or Settings stands. [answer] gets the engine's answer, or null
     * where nothing was launched.
     */
    fun openTrash(answer: (ActionResult?) -> Unit) = answerOnce(answer) { after -> model.openTrashAnswering(after) }

    /** The Trash's way back: what it read goes and the list stands again ([IphoneTrustModel.closeTrash]). */
    fun closeTrash() = model.closeTrash()

    /**
     * Restore on the Trash's entry [itemId] of the Trash's opening [opening] ([IphoneTrustModel.restoreFromTrashAnswering]):
     * the engine restores it only where that entry is listed in that opening and may be restored; null when nothing was
     * asked of the engine.
     */
    fun restoreFromTrash(itemId: String, opening: Any, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.restoreFromTrashAnswering(itemId, opening, after) }

    /**
     * Save it on the captured login [id] of the list's opening [opening] ([IphoneTrustModel.confirmPendingSaveAnswering]):
     * the content saves it only where the list of that opening stands and still lists it; null when nothing was asked.
     */
    fun confirmPendingSave(id: String, opening: Any, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.confirmPendingSaveAnswering(id, opening, after) }

    /**
     * Don't save it on the captured login [id] of the list's opening [opening]
     * ([IphoneTrustModel.discardPendingSaveAnswering]): the content drops it, under the same conditions as a save.
     */
    fun discardPendingSave(id: String, opening: Any, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.discardPendingSaveAnswering(id, opening, after) }

    /** Show its password on the captured login [id] of the list's opening [opening] ([IphoneTrustModel.showPendingSavePassword]). */
    fun showPendingSavePassword(id: String, opening: Any) = model.showPendingSavePassword(id, opening)

    /**
     * Undo on the login [id] that autofill saved by itself, on the list's opening [opening]
     * ([IphoneTrustModel.undoAppliedSaveAnswering]): the content takes it back only where the list of that opening stands
     * and still lists it; null when nothing was asked.
     */
    fun undoAppliedSave(id: String, opening: Any, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.undoAppliedSaveAnswering(id, opening, after) }

    /** Undo all on the list's opening [opening] ([IphoneTrustModel.undoAllAppliedSavesAnswering]); null when nothing was asked. */
    fun undoAllAppliedSaves(opening: Any, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.undoAllAppliedSavesAnswering(opening, after) }

    /** Done on the list's opening [opening] ([IphoneTrustModel.dismissAppliedSavesAnswering]); null when nothing was asked. */
    fun dismissAppliedSaves(opening: Any, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.dismissAppliedSavesAnswering(opening, after) }

    /**
     * Delete forever on the Trash's entry [itemId] of the opening [opening]: its second step stands in place
     * ([IphoneTrustModel.askPurgeFromTrash]), and nothing is deleted.
     */
    fun askPurgeFromTrash(itemId: String, opening: Any) = model.askPurgeFromTrash(itemId, opening)

    /** The second step's back: it goes and the entry stays ([IphoneTrustModel.keepInTrash]). */
    fun keepInTrash(itemId: String) = model.keepInTrash(itemId)

    /**
     * The second step's press for the entry [itemId] of the opening [opening] ([IphoneTrustModel.purgeFromTrashAnswering]):
     * the engine deletes it forever only where its second step stands; null when nothing was asked of the engine.
     */
    fun purgeFromTrash(itemId: String, opening: Any, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.purgeFromTrashAnswering(itemId, opening, after) }

    /**
     * Password health, from its press in Settings' first section: its page stands over Settings inside its sheet, or in
     * place of the list where no Settings stands ([IphoneTrustModel.openHealth]), only while the list or Settings stands
     * and nothing is busy; the content opens its health view ([VaultContent.openHealth]).
     */
    fun openHealth() = model.openHealth()

    /** The Password health page's way back: the content lets its view go and the list stands again ([IphoneTrustModel.closeHealth]). */
    fun closeHealth() = model.closeHealth()

    /** Check again on the Password health page ([IphoneTrustModel.refreshHealth]): only while it stands and nothing is busy. */
    fun refreshHealth() = model.refreshHealth()

    /** The Close of the Password health page's message ([IphoneTrustModel.dismissHealthMessage]). */
    fun dismissHealthMessage() = model.dismissHealthMessage()

    /**
     * Check for breaches on the Password health page ([IphoneTrustModel.checkBreachesAnswering]): the engine checks once
     * ([VaultContent.checkBreaches]), only while the page stands, nothing is busy, no scan runs and no check of this press
     * waits for its answer. [answer] gets the engine's answer, or null where nothing was launched.
     */
    fun checkBreaches(answer: (ActionResult?) -> Unit) = answerOnce(answer) { after -> model.checkBreachesAnswering(after) }

    /** The engine's message of the page's last breach check that was not done, for this opening of the page; null otherwise. */
    val healthBreachesSaid: String? get() = model.healthBreachesSaid

    /** Whether a check of the page's press waits for its answer. */
    val healthBreachesRuns: Boolean get() = model.healthBreachesRuns

    /** The part of the Password health page on show ([IphoneTrustModel.healthTab]): Passwords until another is chosen. */
    val healthTab: IphoneHealthTab get() = model.healthTab.value

    /** A tab of the Password health page ([IphoneTrustModel.chooseHealthTab]): only while the page stands. */
    fun chooseHealthTab(tab: IphoneHealthTab) = model.chooseHealthTab(tab)

    /**
     * Keep this one of a group of copies, its first press ([IphoneTrustModel.askKeepDuplicate]): it asks the engine
     * nothing and opens its question in place, the only one of the page.
     */
    fun askKeepDuplicate(signature: String, itemId: String) = model.askKeepDuplicate(signature, itemId)

    /** Merge of a group of copies, its first press ([IphoneTrustModel.askMergeDuplicates]): it asks nothing and opens its question in place. */
    fun askMergeDuplicates(signature: String) = model.askMergeDuplicates(signature)

    /** The Back of the open question of the copies ([IphoneTrustModel.closeDuplicateQuestion]): it closes and asks nothing. */
    fun closeDuplicateQuestion() = model.closeDuplicateQuestion()

    /**
     * The second press of the question [question] ([IphoneTrustModel.confirmDuplicateAnswering]): the engine keeps the
     * one copy or merges the group, only while that question is the one open. [answer] gets the engine's answer, or null
     * where nothing was launched.
     */
    fun confirmDuplicateQuestion(question: Any, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.confirmDuplicateAnswering(question, after) }

    /** Not duplicates of a group of copies ([IphoneTrustModel.markNotDuplicatesAnswering]), at once. [answer] as above. */
    fun markNotDuplicates(signature: String, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.markNotDuplicatesAnswering(signature, after) }

    /** Put back of a group marked as not duplicates ([IphoneTrustModel.restoreDuplicatesAnswering]), at once. [answer] as above. */
    fun restoreDuplicates(signature: String, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.restoreDuplicatesAnswering(signature, after) }

    /**
     * The choice to list the snoozed logins too ([IphoneTrustModel.setHealthShowSnoozed]): the content is told [show]
     * ([VaultContent.setHealthShowSnoozed]), only while the page stands. The choice's state is the view's alone.
     */
    fun setHealthShowSnoozed(show: Boolean) = model.setHealthShowSnoozed(show)

    /** Stop snoozing of a snoozed login ([IphoneTrustModel.unsnoozeLoginAnswering]), at once. [answer] as above. */
    fun unsnoozeLogin(itemId: String, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.unsnoozeLoginAnswering(itemId, after) }

    /** A check run over every listed login, or over those never checked ([IphoneTrustModel.startCheckRun]). */
    fun startCheckRun(neverCheckedOnly: Boolean) = model.startCheckRun(neverCheckedOnly)

    /** Check this login: a run of the one login [itemId] ([IphoneTrustModel.checkLogin]). */
    fun checkLogin(itemId: String) = model.checkLogin(itemId)

    /**
     * The password of the run's login for a copy ([IphoneTrustModel.healthPasswordToCopy]), asked through the ask and
     * handed to [given] once: a clip where it answers while the run stands, null otherwise.
     */
    fun healthPasswordToCopy(itemId: String, position: Int, mark: String, given: (IphoneClip?) -> Unit) =
        model.healthPasswordToCopy(itemId, position, mark, given)

    /**
     * The web address of the run's login to open ([IphoneTrustModel.healthSiteToOpen]), read at the tap; null where
     * nothing is to be opened.
     */
    fun healthSiteToOpen(itemId: String, position: Int): String? = model.healthSiteToOpen(itemId, position)

    /** The sign of the run's copy that the page shows, with its mark and clipboard time; null while none is. */
    val healthCopied: Any? get() = model.healthCopied

    /**
     * An answer of the check run on the login [itemId] at [position] ([IphoneTrustModel.recordCheckAnswering]), only while
     * the run stands on that login. [answer] gets the engine's answer, or null where nothing was launched.
     */
    fun recordCheck(itemId: String, position: Int, result: String, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.recordCheckAnswering(itemId, position, result, after) }

    /** Skip of the check run ([IphoneTrustModel.skipCheck]): it moves on and nothing is written. */
    fun skipCheck() = model.skipCheck()

    /** Stop of the check run ([IphoneTrustModel.stopCheckRun]). */
    fun stopCheckRun() = model.stopCheckRun()

    /** Keep it of the offer for the login [itemId] marked as gone ([IphoneTrustModel.keepGoneLoginAnswering]). [answer] as above. */
    fun keepGoneLogin(itemId: String, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.keepGoneLoginAnswering(itemId, after) }

    /** Move to trash of the offer for the login [itemId] marked as gone ([IphoneTrustModel.trashGoneLoginAnswering]). [answer] as above. */
    fun trashGoneLogin(itemId: String, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.trashGoneLoginAnswering(itemId, after) }

    /** Later of the offer for the login [itemId] that refused its password ([IphoneTrustModel.declineBadOfferAnswering]). [answer] as above. */
    fun declineBadOffer(itemId: String, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.declineBadOfferAnswering(itemId, after) }

    /** Open the item of the offer for the login [itemId] that refused its password ([IphoneTrustModel.openBadOffer]). */
    fun openBadOffer(itemId: String) = model.openBadOffer(itemId)

    /** Make a new password of the offer for the login [itemId] that refused its password ([IphoneTrustModel.makeBadOfferPassword]). */
    fun makeBadOfferPassword(itemId: String) = model.makeBadOfferPassword(itemId)

    /**
     * Show two-step sign-in on Settings' card ([IphoneTrustModel.openTwoStepAnswering]): the engine opens the two-step
     * screen, once, only while the Settings page stands with nothing over it, nothing is busy and no other open is
     * awaited; null when nothing was asked of the engine. It turns nothing on or off.
     */
    fun openTwoStep(answer: (PlainResult?) -> Unit) = answerOnce(answer) { after -> model.openTwoStepAnswering(after) }

    /** Close on Settings' card Two-step sign-in: the engine closes the two-step screen ([IphoneTrustModel.closeTwoStep]). */
    fun closeTwoStep() = model.closeTwoStep()

    /**
     * Turn off on Settings' card Two-step sign-in ([IphoneTrustModel.turnOffTwoStepAnswering]): the engine turns two-step
     * sign-in off with [code] and the master [password], once, only while the card stands open and on with no enrolment
     * and nothing is busy or awaited. [answer] gets the engine's answer, or null where nothing was asked of the engine.
     */
    fun turnOffTwoStepWithPassword(code: String, password: String, answer: (TwoStepResult?) -> Unit) =
        answerOnce(answer) { after -> model.turnOffTwoStepAnswering(code, password, after) }

    /**
     * Verify on Settings' card Two-step sign-in ([IphoneTrustModel.confirmTwoStepAnswering]): the engine confirms the set-up
     * [enrolment] with the first [code] from the authenticator app, once, only while that very enrolment stands on the open
     * card and nothing is busy or awaited. [answer] gets the engine's answer, or null where nothing was asked of the engine.
     */
    fun confirmTwoStep(enrolment: TwoStepEnrolment, code: String, answer: (TwoStepResult?) -> Unit) =
        answerOnce(answer) { after -> model.confirmTwoStepAnswering(enrolment, code, after) }

    /**
     * Turn on on Settings' card Two-step sign-in ([IphoneTrustModel.startTwoStepAnswering]): the engine starts a set-up
     * with the master [password], once, only while the card stands open and off with no enrolment and nothing is busy or
     * awaited. [answer] gets the engine's answer, or null where nothing was asked of the engine.
     */
    fun startTwoStep(password: String, answer: (TwoStepResult?) -> Unit) =
        answerOnce(answer) { after -> model.startTwoStepAnswering(password, after) }

    /**
     * Get a new key on Settings' card Two-step sign-in ([IphoneTrustModel.replaceTwoStepKeyAnswering]): the engine starts a
     * set-up of a new key with [code] and the master [password] while two-step sign-in stays on, once, only while the card
     * stands open and on with no enrolment and nothing is busy or awaited. [answer] gets the engine's answer, or null
     * where nothing was asked of the engine.
     */
    fun replaceTwoStepKey(code: String, password: String, answer: (TwoStepResult?) -> Unit) =
        answerOnce(answer) { after -> model.replaceTwoStepKeyAnswering(code, password, after) }

    /** The number of the set-up [enrolment] for its Verify press's id ([IphoneTrustModel.twoStepEnrolmentNumber]). */
    fun twoStepEnrolmentNumber(enrolment: TwoStepEnrolment): Long = model.twoStepEnrolmentNumber(enrolment)

    /** The closed press of Settings' card Change master password ([IphoneTrustModel.openPasswordChange]): nothing is asked. */
    fun openPasswordChange() = model.openPasswordChange()

    /** Close on Settings' card Change master password ([IphoneTrustModel.closePasswordChange]): nothing is asked. */
    fun closePasswordChange() = model.closePasswordChange()

    /**
     * The main press of Settings' card Change master password ([IphoneTrustModel.changeMasterPasswordAnswering]): the
     * engine changes the master password from [current] to [replacement], once, only while the card stands open and not
     * done and nothing is busy or awaited. [answer] gets the engine's answer, or null where nothing was asked of the
     * engine or the work ended without one.
     */
    fun changeMasterPassword(current: String, replacement: String, answer: (PasswordChangeResult?) -> Unit) =
        answerOnce(answer) { after -> model.changeMasterPasswordAnswering(current, replacement, after) }

    /**
     * The closed press of Settings' card Recovery ([IphoneTrustModel.openRecoveryAnswering]): the engine opens the
     * recovery screen, once, only while the card is offered and closed and nothing is busy or awaited. [answer] gets the
     * engine's answer, or null where nothing was asked of the engine. It changes nothing of the recovery.
     */
    fun openRecovery(answer: (PlainResult?) -> Unit) = answerOnce(answer) { after -> model.openRecoveryAnswering(after) }

    /** Close on Settings' card Recovery: the engine closes the recovery screen ([IphoneTrustModel.closeRecovery]). */
    fun closeRecovery() = model.closeRecovery()

    /**
     * Cancel under a live request on Settings' card Recovery ([IphoneTrustModel.cancelRecoveryRequestAnswering]): the
     * engine cancels the request standing now under the [number] its press was drawn with, once, only while the card is
     * open and nothing is busy or awaited. [answer] gets the engine's answer, or null where nothing was asked of the engine.
     */
    fun cancelRecoveryRequest(number: Long, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.cancelRecoveryRequestAnswering(number, after) }

    /** The number of the live request [request] for its press's id ([IphoneTrustModel.recoveryRequestNumber]). */
    fun recoveryRequestNumber(request: RecoveryRequestRow): Long = model.recoveryRequestNumber(request)

    /**
     * Turn off on Settings' card Recovery ([IphoneTrustModel.turnOffOperatorRecoveryAnswering]): the engine turns
     * recovery by the operator off for the recovery screen standing now with the master [password], once, only while the
     * card is open with no warning, the operator can recover the account and nothing is busy or awaited. [answer] gets
     * the engine's answer, or null where nothing was asked of the engine or the work ended without one.
     */
    fun turnOffOperatorRecovery(password: String, answer: (io.silencelen.andvari.core.app.RecoveryChangeResult?) -> Unit) =
        answerOnce(answer) { after -> model.turnOffOperatorRecoveryAnswering(password, after) }

    /**
     * Make a new kit on Settings' card Recovery ([IphoneTrustModel.makeRecoveryKitAnswering]): the engine makes a new
     * recovery kit with the master [password], once, only while the card is the one on show with no warning and nothing
     * is busy or awaited; the kit made is then drawn by its own page. [answer] gets the engine's answer, or null where
     * nothing was asked of the engine or the work ended without one.
     */
    fun makeRecoveryKit(password: String, answer: (io.silencelen.andvari.core.app.RecoveryChangeResult?) -> Unit) =
        answerOnce(answer) { after -> model.makeRecoveryKitAnswering(password, after) }

    /**
     * The choice on Settings' card Recovery ([IphoneTrustModel.openOperatorRecoveryWarning]): the engine shows the warning
     * that comes before operator recovery is turned on, for the recovery screen standing now, only while that screen
     * offers the choice and nothing is busy or awaited.
     */
    fun openOperatorRecoveryWarning() = model.openOperatorRecoveryWarning()

    /** The number of the warning [warning] for the ids of its rows ([IphoneTrustModel.recoveryWarningNumber]). */
    fun recoveryWarningNumber(warning: io.silencelen.andvari.core.app.OperatorRecoveryWarning): Long = model.recoveryWarningNumber(warning)

    /**
     * Turn on under the warning on Settings' card Recovery ([IphoneTrustModel.turnOnOperatorRecoveryAnswering]): the
     * engine turns recovery by the operator on with the master [password], once, only for the warning standing now under
     * the [number] its rows were drawn with, with [understood] (the tick at the tap) on, and while nothing is busy or
     * awaited. [answer] gets the engine's answer, or null where nothing was asked of the engine or the work ended without one.
     */
    fun turnOnOperatorRecovery(number: Long, understood: Boolean, password: String, answer: (io.silencelen.andvari.core.app.RecoveryChangeResult?) -> Unit) =
        answerOnce(answer) { after -> model.turnOnOperatorRecoveryAnswering(number, understood, password, after) }

    /**
     * Keep it private under the warning on Settings' card Recovery ([IphoneTrustModel.closeOperatorRecoveryWarning]): the
     * engine closes the warning standing now under [number], only while nothing is busy or awaited. Nothing changes.
     */
    fun closeOperatorRecoveryWarning(number: Long) = model.closeOperatorRecoveryWarning(number)

    /**
     * Turn on on Settings' card Quick unlock ([IphoneTrustModel.turnOnQuickUnlockAnswering]): the engine turns quick
     * unlock on with the setting standing now, once, only while it is off and nothing is busy or awaited. [answer] gets
     * the engine's answer, or null where nothing was asked of the engine or the work ended without one.
     */
    fun turnOnQuickUnlock(answer: (io.silencelen.andvari.core.app.QuickEnrolResult?) -> Unit) =
        answerOnce(answer) { after -> model.turnOnQuickUnlockAnswering(after) }

    /**
     * Not now on Settings' card Quick unlock ([IphoneTrustModel.quickUnlockNotNow]): the engine puts the offer off, only
     * while it is off and offered now and nothing is busy or awaited.
     */
    fun quickUnlockNotNow() = model.quickUnlockNotNow()

    /**
     * Turn off on Settings' card Quick unlock ([IphoneTrustModel.turnOffQuickUnlock]): the engine turns quick unlock off,
     * only while it is on and nothing is busy or awaited.
     */
    fun turnOffQuickUnlock() = model.turnOffQuickUnlock()

    /**
     * Turn on on the quick-unlock question in front of the vault's list ([IphoneTrustModel.turnOnQuickUnlockInFrontAnswering]):
     * the question goes and the engine turns quick unlock on with the setting standing now, once, only while it is off,
     * the question stands and nothing is busy or awaited. [answer] gets the engine's answer, or null where nothing was
     * asked of the engine or the work ended without one.
     */
    fun turnOnQuickUnlockInFront(answer: (io.silencelen.andvari.core.app.QuickEnrolResult?) -> Unit) =
        answerOnce(answer) { after -> model.turnOnQuickUnlockInFrontAnswering(after) }

    /**
     * Not now on the quick-unlock question in front of the vault's list ([IphoneTrustModel.quickUnlockNotNowInFront]): the
     * question goes and the engine puts the offer off for good, only while it is off, the question stands and nothing is
     * busy or awaited.
     */
    fun quickUnlockNotNowInFront() = model.quickUnlockNotNowInFront()

    /**
     * Open AutoFill settings on Settings' card AutoFill ([IphoneTrustModel.openAutofillSettings]): an ask of the phone, not
     * of the engine, which the phone takes from the model and answers ([IphoneTrustModel.takeAutofillSettingsAsk]).
     */
    fun openAutofillSettings() = model.openAutofillSettings()

    /**
     * A choice of Settings' part Appearance ([IphoneTrustModel.chooseAppearance]): the phone keeps [appearance] as this
     * device's own, the engine is asked nothing; the chosen one again writes nothing.
     */
    fun chooseAppearance(appearance: IphoneAppearance) = model.chooseAppearance(appearance)

    /** The question of the copies open on the page, while its group and member are in the view; null otherwise. */
    val healthDuplicateAsked: Any? get() = model.healthDuplicateAsked

    /**
     * Sync now, the run of the vault list's pull to sync ([IphoneRowList.refresh], [IphoneTrustModel.syncNowAnswering]):
     * the engine syncs once ([VaultContent.refresh]),
     * only while nothing is busy and no other sync of this press runs. [answer] gets the engine's answer, or null where
     * nothing was launched.
     */
    fun syncNow(answer: (ActionResult?) -> Unit) = answerOnce(answer) { after -> model.syncNowAnswering(after) }

    /**
     * Settings on the vault's list: its page stands in place of the list ([IphoneTrustModel.openSettings]), only while
     * the list stands and nothing is busy. Nothing is asked of the engine.
     */
    fun openSettings() = model.openSettings()

    /** The Settings page's way back: the list stands again as it was ([IphoneTrustModel.closeSettings]). */
    fun closeSettings() = model.closeSettings()

    /**
     * Try again on the first notice that old data is still on this device, or on Settings' note of it
     * ([IphoneTrustModel.retryOldData]): the engine deletes the old stores once more, as Android's press asks it, only
     * while the notice stands or the Settings page stands with the note on show, and the engine is not busy; otherwise
     * nothing is asked.
     */
    fun retryOldDataRemoval() = model.retryOldData()

    /**
     * Continue on the first notice that old data is still on this device ([IphoneTrustModel.acknowledgeOldData]): the
     * engine is told the person was told of the notice on show, once, only while that notice stands and the engine is
     * not busy; otherwise nothing is asked.
     */
    fun acknowledgeOldData() = model.acknowledgeOldData()

    /**
     * Sharing, from its press in Settings' first section: its page of the shared vaults, read only, stands over Settings
     * inside its sheet, or in place of the list where no Settings stands ([IphoneTrustModel.openSharing]), only while the
     * list or Settings stands and nothing is busy. Nothing is asked of the engine.
     */
    fun openSharing() = model.openSharing()

    /** The Sharing page's way back: the list stands again as it was ([IphoneTrustModel.closeSharing]). */
    fun closeSharing() = model.closeSharing()

    /**
     * Create a shared vault on the Sharing page ([IphoneTrustModel.createSharedVaultAnswering]): the engine creates one
     * this account owns, once, named [name] trimmed, only while the page stands with no other page over it, nothing is
     * busy, the name is not blank and no other create runs for this content. [answer] gets the engine's answer while the
     * page still stands as it was asked, or null where nothing was asked or the answer came late.
     */
    fun createSharedVault(name: String, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.createSharedVaultAnswering(name, after) }

    /** Whether a create of a shared vault runs for the content handed now ([IphoneTrustModel.sharingCreating]). */
    val sharingCreating: Boolean get() = model.sharingCreating()

    /**
     * Whether the Sharing page's create, and its answers to a shared vault offered to this account, may be pressed now
     * ([IphoneTrustModel.sharingCreateFree]).
     */
    val sharingCreateFree: Boolean get() = model.sharingCreateFree()

    /**
     * Accept, above the vault's pages, the shared vault offered by [prompt], the very prompt object the press was drawn
     * from ([IphoneTrustModel.answerIncomingVaultAnswering]): once, only while that object stands, a page that draws the
     * prompts stands, nothing is busy and no other ask of those prompts or of the Sharing page runs. [answer] gets the
     * engine's answer while the content it was asked in is still handed, or null where nothing was asked or the answer
     * came late.
     */
    fun acceptIncomingVault(prompt: AccountPrompt.IncomingVault, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.answerIncomingVaultAnswering(prompt, true, after) }

    /** Decline, above the vault's pages, the shared vault offered by [prompt], as [acceptIncomingVault] accepts it. */
    fun declineIncomingVault(prompt: AccountPrompt.IncomingVault, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.answerIncomingVaultAnswering(prompt, false, after) }

    /** The number of [prompt] for its rows' ids above the vault's pages ([IphoneTrustModel.incomingNumber]). */
    fun incomingNumber(prompt: AccountPrompt.IncomingVault): Long = model.incomingNumber(prompt)

    /**
     * Compare codes for the new key that [prompt] names, the very prompt object the press was drawn from
     * ([IphoneTrustModel.openCompareForNewKeyAnswering]): once, by the same rule as [acceptIncomingVault]. [answer] gets
     * the engine's answer, or null where nothing was asked or the answer came late.
     */
    fun compareNewKey(prompt: AccountPrompt.KeyChanged, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.openCompareForNewKeyAnswering(prompt, after) }

    /** The number of [prompt] for its rows' ids above the vault's pages ([IphoneTrustModel.keyChangedNumber]). */
    fun keyChangedNumber(prompt: AccountPrompt.KeyChanged): Long = model.keyChangedNumber(prompt)

    /**
     * Cancel, above the vault's pages, the request [row] of the recovery request [prompt], the very objects the press
     * was drawn from ([IphoneTrustModel.cancelPromptedRecoveryRequestAnswering]): once, only while that prompt stands
     * with that row in it, a page that draws the prompts stands, nothing is busy and no other ask of those prompts, of
     * the Sharing page or of Settings' card Recovery runs. [answer] gets the engine's answer, or null where nothing was
     * asked or the answer came late.
     */
    fun cancelPromptedRecoveryRequest(prompt: AccountPrompt.RecoveryRequest, row: RecoveryRequestRow, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.cancelPromptedRecoveryRequestAnswering(prompt, row, after) }

    /**
     * This was me on the recovery request [prompt], the very prompt object the press was drawn from
     * ([IphoneTrustModel.recoveryRequestWasMeAnswering]): once, by the same rule as [cancelPromptedRecoveryRequest].
     * [answer] gets DONE once the engine took it, or null where nothing was asked.
     */
    fun recoveryRequestWasMe(prompt: AccountPrompt.RecoveryRequest, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.recoveryRequestWasMeAnswering(prompt, after) }

    /**
     * The way to Settings' recovery screen under the recovery request [prompt], the very prompt object the press was
     * drawn from ([IphoneTrustModel.openRecoveryFromPromptAnswering]): the Settings page stands, and the engine opens the
     * recovery screen once, as the card's own press does, only while that object stands and offers the way, the card is
     * not open, the person can stand on the Settings page and no other ask of the prompts, of the Sharing page or of
     * the card runs. [answer] gets the engine's answer, or null where nothing was asked.
     */
    fun openRecoveryFromPrompt(prompt: AccountPrompt.RecoveryRequest, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.openRecoveryFromPromptAnswering(prompt, after) }

    /** The number of [prompt] for its rows' ids above the vault's pages ([IphoneTrustModel.recoveryPromptNumber]). */
    fun recoveryPromptNumber(prompt: AccountPrompt.RecoveryRequest): Long = model.recoveryPromptNumber(prompt)

    /** The number of the request [row] for its rows' ids under its prompt ([IphoneTrustModel.recoveryPromptRowNumber]). */
    fun recoveryPromptRowNumber(row: RecoveryRequestRow): Long = model.recoveryPromptRowNumber(row)

    /**
     * Turn off ([keep] false) or Keep ([keep] true) on the changed recovery key [prompt] above the vault's pages, the very
     * prompt object the press was drawn from, with the master [password] typed in that prompt's own field
     * ([IphoneTrustModel.answerRecoveryKeyChangedAnswering]): once, only while that object stands on a copy that is not
     * stopped, [password] is not empty, a page that draws the prompts stands, nothing is busy and no other ask of those
     * prompts, of the Sharing page or of Settings' card Recovery runs. [answer] gets the engine's answer, or null where
     * nothing was asked or the answer came late.
     */
    fun answerRecoveryKeyChanged(prompt: AccountPrompt.RecoveryKeyChanged, keep: Boolean, password: String, answer: (io.silencelen.andvari.core.app.RecoveryChangeResult?) -> Unit) =
        answerOnce(answer) { after -> model.answerRecoveryKeyChangedAnswering(prompt, keep, password, after) }

    /**
     * Later on the changed recovery key [prompt] ([IphoneTrustModel.recoveryKeyChangedLaterAnswering]): it sends nothing;
     * once, by the same rule as [answerRecoveryKeyChanged] but for the field, also on a stopped copy. [answer] gets DONE
     * once the engine took it, or null where nothing was asked.
     */
    fun recoveryKeyChangedLater(prompt: AccountPrompt.RecoveryKeyChanged, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.recoveryKeyChangedLaterAnswering(prompt, after) }

    /**
     * Keep ([keep] true) or Turn off ([keep] false) on Keep that [prompt] above the vault's pages, with the master
     * [password] typed in that prompt's own field ([IphoneTrustModel.answerKeepOperatorRecoveryAnswering]): once, by the
     * same rule as [answerRecoveryKeyChanged].
     */
    fun answerKeepOperatorRecovery(prompt: AccountPrompt.KeepOperatorRecovery, keep: Boolean, password: String, answer: (io.silencelen.andvari.core.app.RecoveryChangeResult?) -> Unit) =
        answerOnce(answer) { after -> model.answerKeepOperatorRecoveryAnswering(prompt, keep, password, after) }

    /**
     * Not now on Keep that [prompt] ([IphoneTrustModel.keepOperatorRecoveryNotNowAnswering]): it sends nothing; once, by
     * the same rule as [recoveryKeyChangedLater].
     */
    fun keepOperatorRecoveryNotNow(prompt: AccountPrompt.KeepOperatorRecovery, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.keepOperatorRecoveryNotNowAnswering(prompt, after) }

    /**
     * The number of a changed recovery key or of a Keep that [prompt] for its rows' ids above the vault's pages
     * ([IphoneTrustModel.operatorPromptNumber]).
     */
    fun operatorPromptNumber(prompt: AccountPrompt): Long = model.operatorPromptNumber(prompt)

    /**
     * Use these on this device on the list of people [prompt] above the vault's pages, the very prompt object the press
     * was drawn from ([IphoneTrustModel.usePeopleAnswering]): once, with the people of that object's list ticked now, in
     * the list's order; only while that object stands, at least one person is ticked, a page that draws the prompts
     * stands, nothing is busy and no other ask of those prompts, of the Sharing page or of Settings' card Recovery runs.
     * [answer] gets the engine's answer, or null where nothing was asked or the answer came late.
     */
    fun usePeople(prompt: AccountPrompt.PeopleList, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.usePeopleAnswering(prompt, after) }

    /**
     * Later on the list of people [prompt] ([IphoneTrustModel.peopleLaterAnswering]): it sends no id; once, by the same
     * rule as [usePeople] but for the ticks. [answer] gets DONE once the engine took it, or null where nothing was asked.
     */
    fun peopleLater(prompt: AccountPrompt.PeopleList, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.peopleLaterAnswering(prompt, after) }

    /** The number of the list of people [prompt] for its rows' ids above the vault's pages ([IphoneTrustModel.peopleListNumber]). */
    fun peopleListNumber(prompt: AccountPrompt.PeopleList): Long = model.peopleListNumber(prompt)

    /**
     * Use on this device on a person another of the account's devices made, the very prompt object the press was drawn
     * from ([IphoneTrustModel.useOnThisDeviceAnswering]): that person's key becomes trusted on this device. Once; only
     * while that object stands, a page that draws the prompts stands, nothing is busy and no other ask of those
     * prompts, of the Sharing page or of Settings' card Recovery runs. [answer] gets the engine's answer, or null where
     * nothing was asked or the answer came late.
     */
    fun useOnThisDevice(prompt: AccountPrompt.NewPerson, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.useOnThisDeviceAnswering(prompt, after) }

    /**
     * Don't use on that person [prompt] ([IphoneTrustModel.dontUseOnThisDeviceAnswering]): nothing is sent and the
     * prompt does not return for that person on this device; once, by the same rule as [useOnThisDevice]. [answer] gets
     * DONE once the engine took it, or null where nothing was asked.
     */
    fun dontUseOnThisDevice(prompt: AccountPrompt.NewPerson, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.dontUseOnThisDeviceAnswering(prompt, after) }

    /** The number of the person [prompt] for its rows' ids above the vault's pages ([IphoneTrustModel.personPromptNumber]). */
    fun personPromptNumber(prompt: AccountPrompt.NewPerson): Long = model.personPromptNumber(prompt)

    /**
     * Try again on a connection whose answer could not be posted, the very prompt object the press was drawn from
     * ([IphoneTrustModel.retryConnectionAnswering]): the same answer is posted once more. Only where it can be sent
     * again, while that object stands, a page that draws the prompts stands, nothing is busy and no other ask of those
     * prompts, of the Sharing page or of Settings' card Recovery runs. Where this phone keeps no name, the question for
     * the name opens first and nothing is posted until it is answered. [answer] gets the engine's answer, or null where
     * nothing was posted yet or the answer came late.
     */
    fun retryConnection(prompt: AccountPrompt.ConnectionNotMade, answer: (ConnectResult?) -> Unit) =
        answerOnce(answer) { after -> model.retryConnectionAnswering(prompt, after) }

    /**
     * Drop the connection [prompt] ([IphoneTrustModel.dropConnectionAnswering]): nothing is sent and the prompt closes;
     * once, by the same rule as [retryConnection] but for the name. [answer] gets DONE once the engine took it, or null
     * where nothing was asked.
     */
    fun dropConnection(prompt: AccountPrompt.ConnectionNotMade, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.dropConnectionAnswering(prompt, after) }

    /** The number of the connection [prompt] for its rows' ids above the vault's pages ([IphoneTrustModel.connectionPromptNumber]). */
    fun connectionPromptNumber(prompt: AccountPrompt.ConnectionNotMade): Long = model.connectionPromptNumber(prompt)

    /** The number of [notice] for its rows' ids above the vault's list ([IphoneTrustModel.moveStoredNumber]). */
    fun moveStoredNumber(notice: io.silencelen.andvari.core.app.MoveStoredNotice): Long = model.moveStoredNumber(notice)

    /** The number of [note] for its rows' ids above the vault's list ([IphoneTrustModel.moveNoteNumber]). */
    fun moveNoteNumber(note: io.silencelen.andvari.core.app.MoveNote): Long = model.moveNoteNumber(note)

    /** The number of [notice] for its rows' ids above the vault's list ([IphoneTrustModel.waitingNoticeNumber]). */
    fun waitingNoticeNumber(notice: io.silencelen.andvari.core.app.WaitingNotice): Long = model.waitingNoticeNumber(notice)

    /**
     * Restore, on the Sharing page, the deleted shared vault [vaultId] ([IphoneTrustModel.restoreVaultAnswering]): once,
     * with the row that stands for it now, only while that row offers the restore, the page stands with no other page
     * over it, nothing is busy and no other ask of the page runs. [answer] gets the engine's answer while the page still
     * stands as it was asked, or null where nothing was asked or the answer came late.
     */
    fun restoreVault(vaultId: String, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.restoreVaultAnswering(vaultId, after) }

    /** Delete, on the Sharing page, the shared vault [vaultId] ([IphoneTrustModel.deleteVaultAnswering]), as [restoreVault] restores one. */
    fun deleteVault(vaultId: String, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.deleteVaultAnswering(vaultId, after) }

    /**
     * The press Leave this vault on the Sharing page ([IphoneTrustModel.leaveVault]): the question before leaving opens
     * for the shared vault [vaultId], only while the row that stands for it now offers leaving, the page stands alone,
     * nothing is busy and no ask of the page runs. Nothing is left yet; the engine is asked nothing.
     */
    fun leaveVault(vaultId: String) = model.leaveVault(vaultId)

    /**
     * The yes of the question before leaving ([IphoneTrustModel.confirmLeaveVaultAnswering]): [vaultId] is left once,
     * with the row that stands for it now, only while the question stands open for that vault, its hold is over, that
     * row still offers leaving, the page stands alone, nothing is busy and no ask of the page runs. [answer] gets the
     * engine's answer while the page still stands as it was asked, or null where nothing was asked or the answer came late.
     */
    fun confirmLeaveVault(vaultId: String, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.confirmLeaveVaultAnswering(vaultId, after) }

    /** The cancel of the question before leaving [vaultId]: it closes, and nothing is asked ([IphoneTrustModel.cancelLeaveVault]). */
    fun cancelLeaveVault(vaultId: String) = model.cancelLeaveVault(vaultId)

    /** The vault whose question before leaving stands on the Sharing page, or null ([IphoneTrustModel.leaveVaultAsked]). */
    val leaveAsked: String? get() = model.leaveVaultAsked()

    /**
     * Become the owner, on the Sharing page, of the shared vault [vaultId] whose ownership is offered to this account
     * ([IphoneTrustModel.acceptOwnershipAnswering]), as [restoreVault] restores one, and only while the offer that stands
     * ends at [expiresAtMs], the end of the offer the press was drawn for.
     */
    fun acceptOwnership(vaultId: String, expiresAtMs: Long, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.acceptOwnershipAnswering(vaultId, expiresAtMs, after) }

    /**
     * Cancel, on the Sharing page, the ownership offer this account made for the shared vault [vaultId]
     * ([IphoneTrustModel.cancelOfferAnswering]), as [acceptOwnership] accepts one.
     */
    fun cancelOffer(vaultId: String, expiresAtMs: Long, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.cancelOfferAnswering(vaultId, expiresAtMs, after) }

    /**
     * Copy, on the Sharing page, the items of the shared vault [vaultId] into the personal vault
     * ([IphoneTrustModel.saveItemsElsewhereAnswering]): with the row that stands for it now, only while that row offers the
     * copy, the page stands with no other page over it, nothing is busy and no other ask of the page runs. Where Android
     * asks first about that row, the question opens for the vault and nothing is asked of the engine. [answer] gets the
     * engine's answer while the page still stands as it was asked, or null where nothing was asked or the answer came late.
     */
    fun saveItemsElsewhere(vaultId: String, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.saveItemsElsewhereAnswering(vaultId, after) }

    /** The yes of the question before a copy of [vaultId]'s items ([IphoneTrustModel.confirmSaveItemsElsewhereAnswering]), as [saveItemsElsewhere] copies them. */
    fun confirmSaveItemsElsewhere(vaultId: String, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.confirmSaveItemsElsewhereAnswering(vaultId, after) }

    /** The cancel of the question before a copy of [vaultId]'s items: it closes, and nothing is copied ([IphoneTrustModel.cancelSaveItemsElsewhere]). */
    fun cancelSaveItemsElsewhere(vaultId: String) = model.cancelSaveItemsElsewhere(vaultId)

    /** Whether the engine offers the acts on a change that waits ([IphoneTrustModel.waitingActs]); without them the change is its lines only. */
    val waitingChangeActs: Boolean get() = model.waitingActs() != null

    /** The number of [change] for the ids of its presses on the Sharing page ([IphoneTrustModel.waitingChangeNumber]). */
    fun waitingChangeNumber(change: io.silencelen.andvari.core.app.WaitingChange): Long = model.waitingChangeNumber(change)

    /** What is said under [vaultId]'s row for the last act on its change that waits, or null ([IphoneTrustModel.waitingChangeSaid]). */
    fun waitingChangeSaid(vaultId: String): Said? = model.waitingChangeSaid(vaultId)

    /**
     * Withdraw, or Keep the vault for a deletion, on the Sharing page, the change that waits of the number [number]
     * ([IphoneTrustModel.withdrawWaitingAnswering]): once, with that very change object, only while it stands on its
     * vault's row and the row offers it, the page stands with no other page over it, nothing is busy and no other ask of
     * the page runs. [answer] gets the engine's answer while the page still stands as it was asked, or null where nothing
     * was asked or the answer came late.
     */
    fun withdrawWaiting(number: Long, answer: (io.silencelen.andvari.core.app.WaitingResult?) -> Unit) =
        answerOnce(answer) { after -> model.withdrawWaitingAnswering(number, after) }

    /** Delete it now, for the deletion that waits of the number [number] ([IphoneTrustModel.deleteWaitingNowAnswering]), as [withdrawWaiting] withdraws one. */
    fun deleteWaitingNow(number: Long, answer: (io.silencelen.andvari.core.app.WaitingResult?) -> Unit) =
        answerOnce(answer) { after -> model.deleteWaitingNowAnswering(number, after) }

    /**
     * Close the move stopped on the frozen old vault [vaultId], on the Sharing page
     * ([IphoneTrustModel.closeFrozenMoveAnswering]; nothing is sent): once, with the row that stands for it now, only
     * while that row offers it, the engine offers the act, the page stands with no other page over it, nothing is busy
     * and no other ask of the page runs. [answer] gets the engine's answer while the page still stands as it was asked,
     * or null where nothing was asked or the answer came late.
     */
    fun closeFrozenMove(vaultId: String, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.closeFrozenMoveAnswering(vaultId, after) }

    /**
     * Confirm on this device, on the row of the shared vault [vaultId] ([IphoneTrustModel.confirmVaultSenderAnswering]):
     * once, with the contact that row holds now, only while it names the person [userId] the press was drawn for, the
     * page stands with no other page over it, nothing is busy and no other ask of the page runs. [answer] as [closeFrozenMove].
     */
    fun confirmVaultSender(vaultId: String, userId: String, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.confirmVaultSenderAnswering(vaultId, userId, after) }

    /** What the top of the Sharing page says for acts whose vault's row is gone, by vault id ([IphoneTrustModel.sharingSaidAbove]). */
    fun sharingSaidAbove(): List<Pair<String, Said>> = model.sharingSaidAbove()

    /** The vault whose question before a copy of its items stands on the Sharing page, or null ([IphoneTrustModel.saveElsewhereAsked]). */
    val saveElsewhereAsked: String? get() = model.saveElsewhereAsked()

    /**
     * The press Remove from this device on the Sharing page ([IphoneTrustModel.removeFromThisDevice]): the question before
     * the removal opens for the shared vault [vaultId], only while the row that stands for it now offers the removal, the
     * page stands alone and no ask of the page runs. Nothing is removed yet; the engine is asked nothing.
     */
    fun removeFromThisDevice(vaultId: String) = model.removeFromThisDevice(vaultId)

    /**
     * The yes of the question before a removal ([IphoneTrustModel.confirmRemoveFromThisDevice]): this device's copy of
     * [vaultId] is removed once, with the row that stands for it now, only while the question stands open for that vault,
     * its hold is over, that row still offers the removal and would lose no more changes than [lost] (the count the
     * question showed when this yes was drawn), the page stands alone and no ask of the page runs. A fault is contained
     * as a plain act's is.
     */
    fun confirmRemoveFromThisDevice(vaultId: String, lost: Int) = model.confirmRemoveFromThisDevice(vaultId, lost)

    /** The cancel of the question before a removal of [vaultId]'s copy: it closes, and nothing is removed ([IphoneTrustModel.cancelRemoveFromThisDevice]). */
    fun cancelRemoveFromThisDevice(vaultId: String) = model.cancelRemoveFromThisDevice(vaultId)

    /** The vault whose question before a removal from this device stands on the Sharing page, or null ([IphoneTrustModel.removeFromThisDeviceAsked]). */
    val removeAsked: String? get() = model.removeFromThisDeviceAsked()

    /**
     * The press Members on the Sharing page ([IphoneTrustModel.openMembersAnswering]): the engine opens the members of the
     * shared vault [vaultId], once, with the row that stands for it now, only while that row offers the press, the page
     * stands with no other page over it, nothing is busy and no other ask of the page runs. [answer] gets the engine's
     * answer while the page still stands as it was asked, or null where nothing was asked or the answer came late.
     */
    fun openMembers(vaultId: String, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.openMembersAnswering(vaultId, after) }

    /** Close under a vault's members on the Sharing page: the engine's members screen closes ([IphoneTrustModel.closeMembersOnSharing]). */
    fun closeMembers() = model.closeMembersOnSharing()

    /** The model's own number of [row]'s member, for the ids of its press and question ([IphoneTrustModel.memberNumber]). */
    fun memberNumber(row: MemberRow): Long = model.memberNumber(row)

    /**
     * The press Change role of the member whose number is [number] ([IphoneTrustModel.changeRoleOnSharing]): the question
     * before the change opens in the press's place, with the role the member would hold. The engine is asked nothing.
     */
    fun changeRole(number: Long) = model.changeRoleOnSharing(number)

    /**
     * The question's yes ([IphoneTrustModel.confirmRoleChangeAnswering]): the engine changes the role of the member whose
     * number is [number] to the role the question named, once, with the member row that stands now, only after the hold
     * and while every look of the question still holds. [answer] gets the engine's answer while the page still stands as
     * it was asked, or null where nothing was asked or the answer came late.
     */
    fun confirmRoleChange(number: Long, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.confirmRoleChangeAnswering(number, after) }

    /** The question's cancel: the question before a role change closes, and nothing is asked ([IphoneTrustModel.cancelRoleChange]). */
    fun cancelRoleChange(number: Long) = model.cancelRoleChange(number)

    /** The member's number and the role named by the question before a role change that stands, or null ([IphoneTrustModel.roleChangeAsked]). */
    val roleChangeAsked: Pair<Long, MemberRole>? get() = model.roleChangeAsked()

    /**
     * The press Remove of the member whose number is [number] ([IphoneTrustModel.removeMemberOnSharing]): the question
     * before the removal opens in the press's place, with the engine's warning. The engine is asked nothing.
     */
    fun removeMember(number: Long) = model.removeMemberOnSharing(number)

    /**
     * The question's yes ([IphoneTrustModel.confirmRemoveMemberAnswering]): the engine removes the member whose number is
     * [number], once, with the member row that stands now, only after the hold and while every look of the question still
     * holds. [answer] gets the engine's answer while the page still stands as it was asked, or null where nothing was
     * asked or the answer came late.
     */
    fun confirmRemoveMember(number: Long, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.confirmRemoveMemberAnswering(number, after) }

    /** The question's cancel: the question before a removal closes, and nothing is asked ([IphoneTrustModel.cancelRemoveMember]). */
    fun cancelRemoveMember(number: Long) = model.cancelRemoveMember(number)

    /**
     * Move everything, in the question before the removal of the member whose number is [number]
     * ([IphoneTrustModel.moveEverythingRemovingAnswering]): the question closes and the engine opens the move's page for
     * that member, once, only while [drawn] (the member row the press was drawn with) is still the row that stands now and
     * nothing is busy. Nobody is removed until the move runs. [answer] gets the engine's answer while the page still
     * stands as it was asked, or null where nothing was asked or the answer came late.
     */
    fun moveEverythingRemoving(number: Long, drawn: MemberRow, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.moveEverythingRemovingAnswering(number, drawn, after) }

    /** The number of the member whose question before a removal stands, or null ([IphoneTrustModel.memberRemoveAsked]). */
    val memberRemoveAsked: Long? get() = model.memberRemoveAsked()

    /**
     * Remove from the list for a member whose account the operator deleted ([IphoneTrustModel.unlistMemberAnswering]):
     * the engine removes that member, once, with the member row that stands now, only while it is still so deleted; no
     * question and no hold come first. [answer] gets the engine's answer while the page still stands as it was asked, or
     * null where nothing was asked or the answer came late.
     */
    fun unlistMember(number: Long, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.unlistMemberAnswering(number, after) }

    /**
     * The press Make owner of the member whose number is [number] ([IphoneTrustModel.makeOwnerOnSharing]): the question
     * before the offer of the ownership opens in the press's place. The engine is asked nothing.
     */
    fun makeOwner(number: Long) = model.makeOwnerOnSharing(number)

    /**
     * The question's yes ([IphoneTrustModel.confirmOwnershipOfferAnswering]): the engine offers the ownership to the member
     * whose number is [number], once, with the member row that stands now, only after the hold and while every look of the
     * question still holds. [answer] gets the engine's answer while the page still stands as it was asked, or null where
     * nothing was asked or the answer came late.
     */
    fun confirmOwnershipOffer(number: Long, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.confirmOwnershipOfferAnswering(number, after) }

    /** The question's cancel: the question before an offer of the ownership closes, and nothing is asked ([IphoneTrustModel.cancelOwnershipOffer]). */
    fun cancelOwnershipOffer(number: Long) = model.cancelOwnershipOffer(number)

    /** The number of the member whose question before an offer of the ownership stands, or null ([IphoneTrustModel.ownershipOfferAsked]). */
    val ownershipOfferAsked: Long? get() = model.ownershipOfferAsked()

    /** The number of [warning], the engine's warning before a share, for its rows' ids on the Sharing page ([IphoneTrustModel.warningNumber]). */
    fun warningNumber(warning: UncomparedShareWarning): Long = model.warningNumber(warning)

    /**
     * The warning of number [number] was drawn on the Sharing page ([IphoneTrustModel.warningDrawnOnSharing]): its hold
     * counts from its first drawing.
     */
    fun warningDrawn(number: Long) = model.warningDrawnOnSharing(number)

    /**
     * Share now under the warning ([IphoneTrustModel.confirmUncomparedShareAnswering]): the engine releases the one share
     * the standing warning of number [number] names, once, with that very warning, only after the hold and while every
     * look still holds. [answer] gets the engine's answer while the page still stands as it was asked, or null where
     * nothing was asked or the answer came late.
     */
    fun confirmUncomparedShare(number: Long, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.confirmUncomparedShareAnswering(number, after) }

    /** Cancel under the warning: the engine drops the standing warning of number [number] ([IphoneTrustModel.cancelUncomparedShareOnSharing]). */
    fun cancelUncomparedShare(number: Long) = model.cancelUncomparedShareOnSharing(number)

    /**
     * The press under a vault's members that opens the account's contacts ([IphoneTrustModel.addSomeoneAnswering]): the
     * engine opens them, once, only while the members list stands and can be managed, the contacts are not open, no
     * other ask of the page runs, and the page stands with no other page over it and nothing busy. [answer] gets the
     * engine's answer while the page still stands as it was asked, or null where nothing was asked or the answer came late.
     */
    fun addSomeone(answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.addSomeoneAnswering(after) }

    /** The number of [contact] under the members list of vault [vaultId], for the id of its press ([IphoneTrustModel.contactNumber]). */
    fun contactNumber(vaultId: String, contact: ContactRow): Long = model.contactNumber(vaultId, contact)

    /**
     * The press that adds the contact of number [number] to the vault as a reader ([IphoneTrustModel.addContactAnswering]):
     * after the hold since its first drawing, the engine is asked once with the members screen and the contact row that
     * stand now, only while every look still holds. [answer] gets the engine's answer while the page still stands as it
     * was asked, or null where nothing was asked or the answer came late.
     */
    fun addContact(number: Long, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.addContactAnswering(number, after) }

    /**
     * Rename under a shared vault on the Sharing page ([IphoneTrustModel.openRename]): the name field opens for
     * [vaultId], in place of any other vault's, only while its row offers the rename and the page stands alone with
     * nothing busy. Nothing is asked of the content.
     */
    fun openRename(vaultId: String) = model.openRename(vaultId)

    /** The way out of [vaultId]'s name field: it closes with what was said under it ([IphoneTrustModel.cancelRename]). */
    fun cancelRename(vaultId: String) = model.cancelRename(vaultId)

    /**
     * Save name under [vaultId]'s open field ([IphoneTrustModel.renameVaultAnswering]): the content renames the vault
     * to [name] as typed, once, only while that field is open, the vault's row still offers the rename, the page stands
     * alone with nothing busy and no other ask of the page runs. [answer] gets the content's answer while the field
     * still stands as it was asked, or null where nothing was asked or the answer came late.
     */
    fun renameVault(vaultId: String, name: String, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.renameVaultAnswering(vaultId, name, after) }

    /** The vault whose name field stands open on the Sharing page, or null ([IphoneTrustModel.renameOpen]). */
    val renameOpen: String? get() = model.renameOpen()

    /** What the content answered the last Save name of the open field, when it was not done, or null ([IphoneTrustModel.renameSaid]). */
    val renameSaid: ActionResult? get() = model.renameSaid()

    /**
     * The press that reads the shared vaults this account deleted recently, on the Sharing page
     * ([IphoneTrustModel.openDeletedVaultsAnswering]): the content reads them once, only while the page is the one drawn,
     * nothing is busy, no other ask of the page runs and no name field stands open. [answer] gets the content's answer
     * while the page still stands as it was asked, or null where nothing was asked or the answer came late.
     */
    fun openDeletedVaults(answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.openDeletedVaultsAnswering(after) }

    /** Back on the open list of recently deleted shared vaults ([IphoneTrustModel.closeDeletedVaultsOnSharing]). */
    fun closeDeletedVaults() = model.closeDeletedVaultsOnSharing()

    /**
     * Restore on the open list of recently deleted shared vaults ([IphoneTrustModel.restoreDeletedVaultAnswering]): the
     * engine is handed the entry the list holds for [vaultId] at the tap, once, as the page's other answers are asked.
     * [answer] gets the engine's answer while the page still stands as it was asked, or null where nothing was asked.
     */
    fun restoreDeletedVault(vaultId: String, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.restoreDeletedVaultAnswering(vaultId, after) }

    /** The open list of recently deleted shared vaults on the Sharing page, or null while it is closed ([IphoneTrustModel.deletedVaultsShown]). */
    val deletedVaults: List<DeletedVaultView>? get() = model.deletedVaultsShown()

    /** What the content said when it did not open the list, or null ([IphoneTrustModel.deletedVaultsSaid]). */
    val deletedVaultsSaid: String? get() = model.deletedVaultsSaid()

    /** Whether this device may restore a deleted shared vault now, as Android offers Restore ([IphoneTrustModel.deletedVaultsRestoreOffered]). */
    val deletedVaultsRestoreOffered: Boolean get() = model.deletedVaultsRestoreOffered()

    /**
     * Move everything to a new vault, under [vaultId] on the Sharing page ([IphoneTrustModel.openMoveEverythingAnswering]):
     * the engine opens the move's page for the row that stands for that vault at the tap, only while it offers the move
     * and the page stands alone with nothing busy. [answer] gets the engine's answer while the page still stands as it
     * was asked, or null where nothing was asked or the answer came late.
     */
    fun openMoveEverything(vaultId: String, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.openMoveEverythingAnswering(vaultId, after) }

    /** A move asked from the move's page runs now, its page standing or not ([IphoneTrustModel.moveRuns]). */
    val moveRuns: Boolean get() = model.moveRuns()

    /** Close on the move's page of the opening [number] ([IphoneTrustModel.closeMoveEverythingOnPage]), not while it runs. */
    fun closeMoveEverything(number: Long) = model.closeMoveEverythingOnPage(number)

    /**
     * The main way on of the move's page of the opening [number] ([IphoneTrustModel.moveEverythingAnswering]): with the
     * typed [name] and the user ids [ticks] the form held ticked at the tap. [answer] gets the engine's answer while the
     * opening still stands, or null where nothing ran or the answer came late.
     */
    fun moveEverything(number: Long, name: String, ticks: Set<String>, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.moveEverythingAnswering(number, name, ticks, after) }

    /**
     * Continue on the page of a link opened while signed in ([IphoneTrustModel.acknowledgeOpenedKeyChange]): the engine
     * goes on past the changed key of [opened], only while that very link stands on its page and nothing is busy.
     */
    fun acknowledgeKeyChange(opened: OpenedInvite.KeyChanged) = model.acknowledgeOpenedKeyChange(opened)

    /**
     * The way out of the page of a link opened while signed in ([IphoneTrustModel.dismissOpenedOnPage]): the engine puts
     * the link away, sending nothing, only while [opened] itself stands on its page and nothing is busy.
     */
    fun dismissOpened(opened: OpenedInvite) = model.dismissOpenedOnPage(opened)

    /**
     * Connect on the page of a link opened while signed in ([IphoneTrustModel.connectOpenedOnPage]): the engine is asked
     * once, only while [opened] itself stands on its page, nothing is busy and no connect of it is awaited; where this
     * phone keeps no name, the question for the name opens first and nothing is asked. [done] is called once, when the
     * connect ended or nothing was asked.
     */
    fun connectOpened(opened: OpenedInvite.Connect, done: () -> Unit) = model.connectOpenedOnPage(opened, done)

    /**
     * The name typed into the question for the name ([IphoneTrustModel.giveOwnName]), only while [ask] itself is the
     * question open and nothing is busy.
     */
    fun giveOwnName(ask: NameAsk, name: String) = model.giveOwnNameAsked(ask, name)

    /** Cancel on the question for the name ([IphoneTrustModel.dropNameAsk]), only while [ask] itself is the one open. */
    fun dropNameAsk(ask: NameAsk) = model.dropNameAskAsked(ask)

    /**
     * The confirm of the Trust Gate of a link opened while signed in ([IphoneTrustModel.confirmOpenedGateOnPage]): the
     * engine pins that server, asked once, only while [opened] itself stands on its page, nothing is busy and no confirm
     * of it is awaited. [done] is called once, when the confirm ended or nothing was asked.
     */
    fun confirmOpenedGate(opened: OpenedInvite.TrustGate, done: () -> Unit) = model.confirmOpenedGateOnPage(opened, done)

    /**
     * The switch on the page of a link opened for another server ([IphoneTrustModel.switchOpenedOnPage]): the first step
     * of the switch's question held open, only while [opened] itself stands on its drawn page, unlocked, nothing is busy
     * and no switch or other end is under way. Nothing waiting: it switches; changes waiting: the second question opens.
     */
    fun switchOpened(opened: OpenedInvite.OtherInstance) = model.switchOpenedOnPage(opened)

    /**
     * The yes of the switch's second question ([IphoneTrustModel.confirmSwitchOnPage]): under the same rule as
     * [switchOpened], and only once that step has been on show for its hold.
     */
    fun confirmSwitch(opened: OpenedInvite.OtherInstance) = model.confirmSwitchOnPage(opened)

    /** The way back from the switch's second question to its page ([IphoneTrustModel.backFromSwitchOnPage]); nothing is asked. */
    fun backFromSwitch(opened: OpenedInvite.OtherInstance) = model.backFromSwitchOnPage(opened)

    /**
     * The presses that add a contact of one drawing of the members list, by their contacts' numbers
     * ([IphoneTrustModel.addPressesDrawn]): each asks only once it has stood for its contact for the hold.
     */
    fun addDrawn(numbers: List<Long>) = model.addPressesDrawn(numbers)

    /** The number of [contact] in the Sharing page's group of contacts to compare, for the id of its press ([IphoneTrustModel.compareContactNumber]). */
    fun compareNumber(contact: ContactRow): Long = model.compareContactNumber(contact)

    /**
     * Compare codes on the Sharing page ([IphoneTrustModel.openCompareAnswering]): the engine opens the comparison with
     * the contact of number [number] as the snapshot lists it now, once, only while the page stands with nothing over
     * it and nothing busy, no other ask of the page runs, no warning before a share stands and that contact is still
     * offered; a number that names nobody now opens nothing. [answer] gets the engine's answer while the page still
     * stands as it was asked, or null where nothing was asked or the answer came late.
     */
    fun openCompare(number: Long, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.openCompareAnswering(number, after) }

    /**
     * Whether the presses of the page of the account's people may be pressed now ([IphoneTrustModel.peopleFree]): that
     * page stands with nothing over it, nothing is busy and no ask of the page runs.
     */
    val peopleFree: Boolean get() = model.peopleFree()

    /**
     * The Sharing page's press People ([IphoneTrustModel.openPeopleAnswering]): the engine opens the account's contacts,
     * once, only while the page stands alone with nothing busy, no ask of the page runs and neither the contacts nor a
     * vault's members are open; they are drawn as a page of their own ([IphonePeopleRows]). [answer] gets the engine's
     * answer while the page still stands as it was asked, or null where nothing was asked or the answer came late.
     */
    fun openPeople(answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.openPeopleAnswering(after) }

    /**
     * Close on the page of the people ([IphoneTrustModel.closePeopleOnPage]): the engine closes the contacts and the
     * Sharing page stands again, only while that page may be pressed ([peopleFree]). Nothing is answered.
     */
    fun closePeople() = model.closePeopleOnPage()

    /**
     * Confirm on this device, on the page of the people ([IphoneTrustModel.confirmContactAnswering]): the engine makes the
     * person [userId] current on this device, with the row the contacts list for that person at the tap, once, only
     * while that person is listed and not current here and the page may be pressed ([peopleFree]). [answer] gets the
     * engine's answer while the page still stands as it was asked, or null where nothing was asked or the answer came late.
     */
    fun confirmOnThisDevice(userId: String, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.confirmContactAnswering(userId, after) }

    /**
     * Remove this person, on the page of the people ([IphoneTrustModel.removeContactAnswering]): the engine removes the
     * person [userId] from the account, with the row the contacts list for that person at the tap, once, at the tap, as
     * on Android, only while that person is listed and the page may be pressed ([peopleFree]). Vaults already shared with
     * them are not touched. [answer] is handed as [confirmOnThisDevice] hands it.
     */
    fun removeContact(userId: String, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.removeContactAnswering(userId, after) }

    /**
     * Review the list, on the page of the people ([IphoneTrustModel.reviewPeopleOnPage]): the engine raises the list of
     * people again, as a plain act, only while the contacts that stand say they were not reviewed and the page may be
     * pressed ([peopleFree]). Nothing is answered.
     */
    fun reviewPeople() = model.reviewPeopleOnPage()

    /**
     * Verify on the page of a comparison of codes ([IphoneTrustModel.verifyCompareAnswering]): the engine is handed
     * [digits] as typed with the comparison that stands now, once, only while that page is drawn, its comparison is the
     * one of [userId] and of number [number], its codes are ready, nothing is busy, no Verify is awaited and [digits] is
     * six ASCII digits once its spaces are taken out. [answer] gets the engine's answer, or null where nothing was asked.
     */
    fun verifyCompare(userId: String, number: Long, digits: String, answer: (ComparisonResult?) -> Unit) =
        answerOnce(answer) { after -> model.verifyCompareAnswering(userId, number, digits, after) }

    /**
     * Close on the page of a comparison of codes ([IphoneTrustModel.closeCompareOnPage]): the engine closes it, only while
     * that page is drawn and its comparison is the one of [userId] and of number [number], with nothing busy.
     */
    fun closeCompare(userId: String, number: Long) = model.closeCompareOnPage(userId, number)

    /**
     * A vault's choice on the import's page ([IphoneTrustModel.setImportVaultAnswering]): the engine plans the import again
     * for [vaultId], once, only where the import offers that vault and no other ask of the page runs; null when nothing
     * was asked of the engine.
     */
    fun setImportVault(vaultId: String, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.setImportVaultAnswering(vaultId, after) }

    /**
     * The import's run on its page ([IphoneTrustModel.confirmImportAnswering]): the engine sends the planned items, once,
     * only where the import can run and no other ask of the page runs; null when nothing was asked of the engine.
     */
    fun confirmImport(answer: (ActionResult?) -> Unit) = answerOnce(answer) { after -> model.confirmImportAnswering(after) }

    /** Cancel or Close on the import's page: the engine closes the import ([IphoneTrustModel.closeImport]). */
    fun closeImport() = model.closeImport()

    /**
     * Import, from its press in Settings' first section: the import's first page stands over Settings inside its sheet,
     * or in place of the list where no Settings stands ([IphoneTrustModel.openImportSource]), only while the list or
     * Settings stands, something can be saved and nothing is busy. Nothing is asked of the engine.
     */
    fun openImportSource() = model.openImportSource()

    /** The way back of the import's first page: the list stands again as it was ([IphoneTrustModel.closeImportSource]). */
    fun closeImportSource() = model.closeImportSource()

    /** Open or hide the export steps on the import's first page ([IphoneTrustModel.toggleImportHelp]). */
    fun toggleImportHelp() = model.toggleImportHelp()

    /**
     * A file read whole on the import's first page ([IphoneTrustModel.importCsvAnswering]): the engine reads it and plans
     * its import, once, only while that page stands and no other file is being handed; [bytes] hold only zeros once the
     * work ended, and at once where nothing was launched. [answer] gets the engine's answer, or null where none came.
     */
    fun importCsv(bytes: ByteArray, answer: (ActionResult?) -> Unit) = answerOnce(answer) { after -> model.importCsvAnswering(bytes, after) }

    /** A file past the import's room: said on the import's first page ([IphoneTrustModel.importTooLarge]). */
    fun importTooLarge() = model.importTooLarge()

    /** A file that could not be read: said on the import's first page ([IphoneTrustModel.importNotRead]). */
    fun importNotRead() = model.importNotRead()

    /**
     * A press of Settings' section Vault backup ([IphoneTrustModel.openExportAnswering]): the engine opens an export of
     * [kind], once, only while the Settings page stands, nothing is busy, no export is open and no other opening is
     * awaited; null when nothing was asked of the engine.
     */
    fun openExport(kind: io.silencelen.andvari.core.app.ExportKind, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.openExportAnswering(kind, after) }

    /** A vault's choice on the export's page ([IphoneTrustModel.setExportVault]): [included] is whether it goes in. */
    fun setExportVault(vaultId: String, included: Boolean) = model.setExportVault(vaultId, included)

    /** Cancel on the export's page: the engine closes the export ([IphoneTrustModel.closeExport]). */
    fun closeExport() = model.closeExport()

    /**
     * The export's save press, for a CSV ([IphoneTrustModel.exportCsvAnswering]): the engine makes the file once, with
     * [acknowledged] as the cells' tick and [plaintextAcknowledged] as the plain-text warning's tick, for the export's
     * opening [opening]; [answer] gets the one file to hand the phone, or null where nothing was made or nothing is to be
     * handed. Its end is told to the engine by the file itself.
     */
    fun saveExportCsv(acknowledged: Boolean, plaintextAcknowledged: Boolean, opening: Int, answer: (IphoneFile?) -> Unit) =
        answerOnce(answer) { after -> model.exportCsvAnswering(acknowledged, plaintextAcknowledged, opening, after) }

    /** A backup's tick for attached files ([IphoneTrustModel.setExportAttachments]): [include] is whether they go in. */
    fun setExportAttachments(include: Boolean) = model.setExportAttachments(include)

    /**
     * The export's save press, for a backup ([IphoneTrustModel.exportBackupAnswering]): the engine makes the file once
     * from [passphrase] and [confirm] as typed, for the export's opening [opening]; [answer] gets the one file to hand the
     * phone, or null where nothing was made or nothing is to be handed. Its end is told to the engine by the file itself.
     */
    fun saveExportBackup(passphrase: String, confirm: String, opening: Int, answer: (IphoneFile?) -> Unit) =
        answerOnce(answer) { after -> model.exportBackupAnswering(passphrase, confirm, opening, after) }

    /**
     * Delete account on Settings' card ([IphoneTrustModel.openDeletionAnswering]): the engine opens the deletion, once,
     * only while the Settings page stands, nothing is busy and no other open is awaited; null when nothing was asked of
     * the engine. It deletes nothing.
     */
    fun openDeletion(answer: (PlainResult?) -> Unit) = answerOnce(answer) { after -> model.openDeletionAnswering(after) }

    /** Close on Settings' card Delete account: the engine closes the deletion ([IphoneTrustModel.closeDeletion]). */
    fun closeDeletion() = model.closeDeletion()

    /**
     * The delete press of Settings' open card ([IphoneTrustModel.deleteAccountAnswering]): the account's deletion, asked
     * once, with [typedEmail] as typed, [password], and [code] while the card's code field stands (else null), only while
     * everything the model reads at the press allows it; [answer] gets the deletion's answer, or null when nothing was
     * asked or the work ended without one.
     */
    fun deleteAccount(typedEmail: String, password: String, code: String?, answer: (DeletionResult?) -> Unit) =
        answerOnce(answer) { after -> model.deleteAccountAnswering(typedEmail, password, code, after) }

    /**
     * Check on Settings' card after a deletion of unknown outcome ([IphoneTrustModel.checkDeletionAnswering]): the engine
     * asks the server whether the account still exists, once, only while everything the model reads at the press allows
     * it; [answer] gets the check's answer, or null when nothing was asked or the work ended without one. It deletes
     * nothing.
     */
    fun checkDeletion(answer: (PlainResult?) -> Unit) = answerOnce(answer) { after -> model.checkDeletionAnswering(after) }

    /**
     * Your devices on Settings' card ([IphoneTrustModel.openDevicesAnswering]): the engine opens the devices screen, once,
     * only while the Settings page stands with nothing over it, nothing is busy and no ask of the card is awaited; null
     * when nothing was asked of the engine.
     */
    fun openDevices(answer: (PlainResult?) -> Unit) = answerOnce(answer) { after -> model.openDevicesAnswering(after) }

    /** Close on Settings' card Your devices: the engine closes the devices screen ([IphoneTrustModel.closeDevices]). */
    fun closeDevices() = model.closeDevices()

    /** The number of [row]'s device for the id of its press on Settings' card Your devices ([IphoneTrustModel.deviceNumber]). */
    fun deviceNumber(row: DeviceRow): Long = model.deviceNumber(row)

    /**
     * Sign this device out on Settings' card Your devices ([IphoneTrustModel.revokeDeviceAnswering]): the engine signs
     * out the standing device of [number] with the master [password], once, only while the card stands open, that
     * device is not this one and nothing is busy or awaited. [answer] gets the engine's answer, or null where nothing
     * was asked of the engine.
     */
    fun revokeDevice(number: Long, password: String, answer: (ProofResult?) -> Unit) =
        answerOnce(answer) { after -> model.revokeDeviceAnswering(number, password, after) }

    /**
     * Turn on or off, as [next] says, the setting that new devices must be linked, on Settings' card Your devices
     * ([IphoneTrustModel.setRequireLinkAnswering]): the engine sets it with the master [password], once, only while the
     * card stands open, the standing screen offers that choice and nothing is busy or awaited. [answer] gets the engine's
     * answer, or null where nothing was asked of the engine.
     */
    fun setRequireLink(next: Boolean, password: String, answer: (ProofResult?) -> Unit) =
        answerOnce(answer) { after -> model.setRequireLinkAnswering(next, password, after) }

    /**
     * Add a device on Settings' card Your devices ([IphoneTrustModel.startDeviceLinkAnswering]): the engine starts a
     * device link, once, only while the card stands open, no link stands and nothing is busy or awaited. [answer] gets
     * the engine's answer, or null where nothing was asked of the engine.
     */
    fun startDeviceLink(answer: (PlainResult?) -> Unit) = answerOnce(answer) { after -> model.startDeviceLinkAnswering(after) }

    /**
     * Cancel on the page of the device link of [number] ([IphoneTrustModel.cancelDeviceLinkAnswering]): the engine
     * cancels the running link, once, only while that link's page stands and the engine is not busy. [answer] gets the
     * engine's answer, or null where nothing was asked of the engine.
     */
    fun cancelDeviceLink(number: Long, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.cancelDeviceLinkAnswering(number, after) }

    /** Done or Close on the page of the approved or ended device link of [number] ([IphoneTrustModel.dismissDeviceLink]). */
    fun dismissDeviceLink(number: Long) = model.dismissDeviceLink(number)

    /**
     * The way back from a device link's page ([IphoneTrustModel.leaveDeviceLink]): a running link is cancelled, then
     * closed where that ended it; an approved step a late cancel left stays.
     */
    fun leaveDeviceLink() = model.leaveDeviceLink()

    /**
     * Verify on the page of the device link of [number] ([IphoneTrustModel.submitDeviceDigitsAnswering]): the engine
     * takes [digits] exactly as typed, once, only while that link stands on its step of the digits and the text is
     * ready. [answer] gets the engine's answer, or null where nothing was asked of the engine.
     */
    fun submitDeviceDigits(number: Long, digits: String, answer: (DigitsResult?) -> Unit) =
        answerOnce(answer) { after -> model.submitDeviceDigitsAnswering(number, digits, after) }

    /**
     * Approve on the page of the device link of [number] ([IphoneTrustModel.approveDeviceLinkAnswering]): the engine
     * approves the new device with the master [password] exactly as typed, once, only while that link stands on its step
     * of approval and the password is not empty. [answer] gets the engine's answer, or null where nothing was asked of
     * the engine.
     */
    fun approveDeviceLink(number: Long, password: String, answer: (ProofResult?) -> Unit) =
        answerOnce(answer) { after -> model.approveDeviceLinkAnswering(number, password, after) }

    /**
     * Make the kit again on its step NOT_MADE ([IphoneTrustModel.retryKitAnswering]): the engine takes the master
     * [password] exactly as typed, once, only while [kit] is the kit on show and stands on that step. [answer] gets the
     * engine's answer, or null where nothing was asked of the engine.
     */
    fun retryKit(kit: KitScreen, password: String, answer: (KitConfirmResult?) -> Unit) =
        answerOnce(answer) { after -> model.retryKitAnswering(kit, password, after) }

    /** Show the kit again over the background's cover ([IphoneTrustModel.uncoverKit]); nothing over the fault's. */
    fun uncoverKit() = model.uncoverKit()

    /** Go on from the reveal of [kit] to its confirming ([IphoneTrustModel.proceedKitToConfirm]): once, for the kit under the clock. */
    fun proceedKitToConfirm(kit: KitScreen) = model.proceedKitToConfirm(kit)

    /**
     * Confirm [kit] with the [groups] typed back, in the order of its groups to type ([IphoneTrustModel.confirmTypedKit]):
     * each goes into the model's hold exactly as typed, spaces and case and all, and the engine is asked once with them.
     * Nothing is asked unless [kit] stands on its confirm step, the engine is not busy, and every group holds more than
     * spaces; the hold takes nothing then. The hold keeps none of them after the ask: its fields are emptied at once, and
     * the text the engine was handed is the work's own.
     */
    fun confirmKit(kit: KitScreen, groups: List<String>) {
        if (kit.step != KitStep.CONFIRM || snapshot.busy) return
        if (groups.size != kit.groupsToType.size || groups.any { it.isBlank() }) return
        val hold = model.kitHold
        hold.startTyping(kit)
        try {
            for (i in groups.indices) hold.type(kit, i, groups[i].toCharArray())
            model.confirmTypedKit(kit)
        } finally {
            for (i in groups.indices) hold.type(kit, i, CharArray(0))
        }
    }

    /** From the confirming of [kit] back to its reveal ([IphoneTrustModel.showKitAgain]): once, for the kit under the clock. */
    fun showKitAgain(kit: KitScreen) = model.showKitAgain(kit)

    /** Show the own page of the item [itemId] ([IphoneTrustModel.openItem]): only while the open content has that item. */
    fun openItem(itemId: String) = model.openItem(itemId)

    /** Leave the item's own page for the list ([IphoneTrustModel.closeItem]). */
    fun closeItem() = model.closeItem()

    /**
     * Delete on the page of the item [itemId]: the question opens in place ([IphoneTrustModel.askDeleteItem]), every
     * other question closes, and nothing is deleted.
     */
    fun askDeleteItem(itemId: String) = model.askDeleteItem(itemId)

    /** Keep, the question's no: it closes and the item stays ([IphoneTrustModel.keepItem]). */
    fun keepItem(itemId: String) = model.keepItem(itemId)

    /**
     * The question's yes, for the item [itemId] of the page built in [opening] ([IphoneTrustModel.deleteItemAnswering]):
     * the engine deletes it only where that item is on show in that opening, its question stands and no delete runs;
     * null when nothing was asked of the engine.
     */
    fun deleteItem(itemId: String, opening: Any, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.deleteItemAnswering(itemId, opening, after) }

    /**
     * Remove passkey on the page of the login [itemId]: the question opens in place
     * ([IphoneTrustModel.askRemovePasskey]), every other question closes, and nothing is removed.
     */
    fun askRemovePasskey(itemId: String) = model.askRemovePasskey(itemId)

    /** Keep, the passkey question's no: it closes and the passkey stays ([IphoneTrustModel.keepPasskey]). */
    fun keepPasskey(itemId: String) = model.keepPasskey(itemId)

    /**
     * The passkey question's yes, for the login [itemId] of the page built in [opening]
     * ([IphoneTrustModel.removePasskeyAnswering]): the content removes its passkey only where that login is on show in
     * that opening, its question stands and no removal runs; null when nothing was asked of the content.
     */
    fun removePasskey(itemId: String, opening: Any, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.removePasskeyAnswering(itemId, opening, after) }

    /**
     * The earlier versions of the item [itemId] on the page built in [opening] ([IphoneTrustModel.openItemHistoryAnswering]):
     * the engine reads them only where that item is on show in that opening; null when nothing was asked of the engine.
     */
    fun openItemHistory(itemId: String, opening: Any, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.openItemHistoryAnswering(itemId, opening, after) }

    /** Hide the earlier versions on the page of the item [itemId] ([IphoneTrustModel.closeItemHistory]). */
    fun closeItemHistory(itemId: String) = model.closeItemHistory(itemId)

    /**
     * Restore on the page of the item [itemId], for its earlier version [rev]: the question opens in place
     * ([IphoneTrustModel.askRestoreVersion]), every other question closes, and nothing is restored.
     */
    fun askRestoreVersion(itemId: String, rev: Long) = model.askRestoreVersion(itemId, rev)

    /** The restore question's no: it closes and nothing is restored ([IphoneTrustModel.keepVersion]). */
    fun keepVersion(itemId: String) = model.keepVersion(itemId)

    /**
     * The restore question's yes, for the version [rev] of the item [itemId] on the page built in [opening]
     * ([IphoneTrustModel.restoreVersionAnswering]): the engine restores it only where the question stands for that very
     * version; null when nothing was asked of the engine.
     */
    fun restoreVersion(itemId: String, opening: Any, rev: Long, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.restoreVersionAnswering(itemId, opening, rev, after) }

    /**
     * Show the password the earlier version [rev] of the item [itemId] held, on its page
     * ([IphoneTrustModel.showVersionPassword]): read once from the engine, only where that version holds one.
     */
    fun showVersionPassword(itemId: String, rev: Long) = model.showVersionPassword(itemId, rev)

    /** Hide the password of the earlier version [rev] of the item [itemId] again ([IphoneTrustModel.hideVersionPassword]). */
    fun hideVersionPassword(itemId: String, rev: Long) = model.hideVersionPassword(itemId, rev)

    /**
     * Move or copy on the page of the item [itemId]: its choices of another vault open there
     * ([IphoneTrustModel.openMoveChoices]); nothing is asked of the engine.
     */
    fun openMoveChoices(itemId: String) = model.openMoveChoices(itemId)

    /**
     * Back on the choices [choices] of the page of the item [itemId]: an unfinished move or copy is cancelled and they
     * close ([IphoneTrustModel.closeMoveChoices]).
     */
    fun closeMoveChoices(itemId: String, choices: Any) = model.closeMoveChoices(itemId, choices)

    /**
     * Copy, or where [move] move, the item [itemId] to the vault [targetVaultId] from the choices [choices] open on its
     * page ([IphoneTrustModel.moveOrCopyAnswering]): the engine is asked only where those very choices stand and offer
     * that vault; null when nothing was asked of the engine.
     */
    fun moveOrCopyItem(itemId: String, choices: Any, targetVaultId: String, move: Boolean, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.moveOrCopyAnswering(itemId, choices, targetVaultId, move, after) }

    /**
     * Save a copy of the file [attachmentId] of the item [itemId] from the opening [opening] of its page
     * ([IphoneTrustModel.saveItemFileAnswering]): [answer] gets the one file to hand the phone, or null where nothing is
     * to be handed (nothing asked, a message said, an answer the page may no longer show).
     */
    fun saveItemFile(itemId: String, opening: Any, attachmentId: String, answer: (IphoneFile?) -> Unit) =
        answerOnce(answer) { after -> model.saveItemFileAnswering(itemId, opening, attachmentId, after) }

    /**
     * Remove of the file [attachmentId] in the editor [editor], of an item or of a new item
     * ([IphoneTrustModel.removeEditorFile]): asked of the engine only while that editor stands with its files open and
     * nothing is busy.
     */
    fun removeEditorFile(editor: Long, attachmentId: String) = model.removeEditorFile(editor, attachmentId)

    /** The line said about the files of the editor [editor], where one is held ([IphoneTrustModel.editorFilesSaid]); null otherwise. */
    fun editorFilesSaid(editor: Long): String? = model.editorFilesSaid(editor)

    /**
     * A file read whole for the editor [editor] ([IphoneTrustModel.addEditorFileAnswering]): the engine adds it only while
     * that editor stands with its files open; [bytes] hold only zeros once the add ended or was refused. [answer] gets the
     * engine's answer, or null where nothing was launched.
     */
    fun addEditorFile(editor: Long, name: String, bytes: ByteArray, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.addEditorFileAnswering(editor, name, bytes, after) }

    /** A file of [size] bytes, too large for the editor [editor]: why is said in place ([IphoneTrustModel.editorFileTooLarge]). */
    fun editorFileTooLarge(editor: Long, size: Long) = model.editorFileTooLarge(editor, size)

    /** A file that could not be read for the editor [editor]: said in place ([IphoneTrustModel.editorFileNotRead]). */
    fun editorFileNotRead(editor: Long) = model.editorFileNotRead(editor)

    /**
     * Edit on the page of the item [itemId] ([IphoneTrustModel.openItemEditor]): an editor of a new number stands in
     * place of the page's rows, every other question closes, and nothing of the item changes.
     */
    fun openItemEditor(itemId: String) = model.openItemEditor(itemId)

    /** The editor's way back: its question for leaving opens and nothing closes ([IphoneTrustModel.askLeaveItemEditor]). */
    fun askLeaveItemEditor(itemId: String, editor: Long) = model.askLeaveItemEditor(itemId, editor)

    /**
     * An input of the editor [editor], of an item or of a new item, changed, as Swift tells it with nothing of the text:
     * the first change tells the content the editor holds work not saved yet ([IphoneTrustModel.editorChanged]).
     */
    internal fun editorChanged(editor: Long) = model.editorChanged(editor)

    /** Keep editing, the question's no: it closes and the editor stays ([IphoneTrustModel.keepItemEditor]). */
    fun keepItemEditor(itemId: String, editor: Long) = model.keepItemEditor(itemId, editor)

    /** The question's yes: the editor closes and the item's page is drawn again ([IphoneTrustModel.leaveItemEditor]). */
    fun leaveItemEditor(itemId: String, editor: Long) = model.leaveItemEditor(itemId, editor)

    /**
     * The editor's save on the page of the item [itemId] built in [opening] ([IphoneTrustModel.saveItemAnswering]): only
     * by the editor of the number [editor] standing there, with [name] as typed and a login's fields as [typed] gives
     * them, by field; a login's field counts only where that editor handed out its start or its text is not empty, and
     * every other value stays the item's own. [answer] gets the engine's answer, or null where nothing was launched.
     */
    fun saveItem(itemId: String, opening: Any, editor: Long, name: String, typed: Map<IphoneTrustModel.EditField, String>, answer: (ActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.saveItemAnswering(itemId, opening, editor, name, typed, after) }

    /**
     * The Generate press under a login's password in the editor of the number [editor] on the page of the item [itemId]
     * built in [opening], with the field's text as [typed] ([IphoneTrustModel.generateInItemEditor]): true where a
     * password was made, which the field's next ask hands out once.
     */
    fun generateInItemEditor(itemId: String, opening: Any, editor: Long, typed: String): Boolean =
        model.generateInItemEditor(itemId, opening, editor, typed)

    /**
     * The Show press under a kept secret [field] in the editor of the number [editor] on the page of the item [itemId]
     * built in [opening] ([IphoneTrustModel.showInItemEditor]): the secret comes through the ask; [answered] hears true
     * where it was held for the field's next ask.
     */
    fun showInItemEditor(itemId: String, opening: Any, editor: Long, field: IphoneTrustModel.EditField, answered: (Boolean) -> Unit) =
        model.showInItemEditor(itemId, opening, editor, field, answered)

    /**
     * A kind's press of the bar's New menu: the editor of a new item of [kind] stands in place of the list, with a new
     * number ([IphoneTrustModel.openAddingItem]).
     */
    fun openAddingItem(kind: String) = model.openAddingItem(kind)

    /**
     * The choice of [vaultId] in the new item's editor of the number [editor] ([IphoneTrustModel.chooseAddingVault]):
     * held only while that editor stands and the vault is among those offered for a new item now.
     */
    fun chooseAddingVault(editor: Long, vaultId: String) = model.chooseAddingVault(editor, vaultId)

    /** The new item's editor's way back: its question for leaving opens and nothing closes ([IphoneTrustModel.askLeaveAddingItem]). */
    fun askLeaveAddingItem(editor: Long) = model.askLeaveAddingItem(editor)

    /** Keep editing, the question's no: it closes and the editor stays ([IphoneTrustModel.keepAddingItem]). */
    fun keepAddingItem(editor: Long) = model.keepAddingItem(editor)

    /** The question's yes: the new item's editor closes with nothing saved and the list stands ([IphoneTrustModel.leaveAddingItem]). */
    fun leaveAddingItem(editor: Long) = model.leaveAddingItem(editor)

    /**
     * The new item's editor's save, of the editor of the number [editor] built in [opening], with [name] and the kind's
     * fields [typed] as typed, a field not in [typed] as the empty text ([IphoneTrustModel.saveAddingItemAnswering]): a
     * new item, saved once, into the vault the person chose or else the personal one. [answer] gets the engine's answer,
     * or null where nothing was launched.
     */
    fun saveAddingItem(
        opening: Any,
        editor: Long,
        name: String,
        typed: Map<IphoneTrustModel.EditField, String>,
        answer: (ActionResult?) -> Unit,
    ) = answerOnce(answer) { after -> model.saveAddingItemAnswering(opening, editor, name, typed, after) }

    /**
     * The Generate press under the password of the new login's editor of the number [editor] built in [opening], with the
     * field's text as [typed] ([IphoneTrustModel.generateInAddingItem]): true where a password was made, which the
     * field's next ask hands out once ([addingPasswordStart]).
     */
    fun generateInAddingItem(opening: Any, editor: Long, typed: String): Boolean = model.generateInAddingItem(opening, editor, typed)

    /**
     * The start of the password of the new item's editor of the number [editor] built in [opening]
     * ([IphoneTrustModel.addingPasswordStart]): the password its Generate press made, once; null otherwise.
     */
    fun addingPasswordStart(opening: Any, editor: Long): String? = model.addingPasswordStart(opening, editor)

    /**
     * Show the secret [field] of the item [itemId] on its page ([IphoneTrustModel.showSecret]): only while that item is on
     * show in the vault's current opening; the engine is asked once.
     */
    fun showSecret(itemId: String, field: SecretField) = model.showSecret(itemId, field)

    /** Hide the secret [field] of the item [itemId] again ([IphoneTrustModel.hideSecret]). */
    fun hideSecret(itemId: String, field: SecretField) = model.hideSecret(itemId, field)

    /**
     * Show the one-time code of the item [itemId] on its page ([IphoneTrustModel.showCode]): only while that item is on
     * show in the vault's current opening, and only through the ask.
     */
    fun showCode(itemId: String) = model.showCode(itemId)

    /** Hide the one-time code of the item [itemId] again ([IphoneTrustModel.hideCode]). */
    fun hideCode(itemId: String) = model.hideCode(itemId)

    /**
     * The sign-out's confirmation, as the model makes it ([IphoneTrustModel.signOutAsk]): closed until the screen calls
     * its [SignOutAsk.open]. Its steps ([SignOutAsk.confirm], [SignOutAsk.back], [SignOutAsk.sendFirst],
     * [SignOutAsk.tryAgain], [SignOutAsk.close]) are plain already and are called on it.
     */
    fun askSignOut(): SignOutAsk = model.signOutAsk()

    /**
     * A new sign-out's confirmation, opened as the one ask ([SignOutAsk.open]); its state is [signOutAskShown]. Never the
     * switch to another server's invitation: while that one is open, it stays as it is and nothing else opens.
     */
    fun openSignOutAsk() {
        if (model.signOutAskOpenNow?.switching == true) return
        model.signOutAsk().open()
    }

    /**
     * The sign-out button of the confirmation held open ([SignOutAsk.confirm]); nothing while none is open. On the second
     * step it does nothing until that step has been on show for [IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS]
     * ([IphoneTrustModel.signOutSecondYesHoldOver]), so the second touch of a double tap does not confirm the loss.
     */
    fun confirmSignOutAsk() {
        val ask = model.signOutAskOpenNow ?: return
        // The switch to another server's invitation has its own yes on that link's page; the plain yes never switches.
        if (ask.switching) return
        if (model.signOutAskShown.value.step == SignOutStep.SECOND && !model.signOutSecondYesHoldOver()) return
        ask.confirm()
    }

    /** The person backs out of the confirmation held open ([SignOutAsk.close]); nothing while none is open. */
    fun closeSignOutAsk() {
        model.signOutAskOpenNow?.close()
    }

    /** "Try sending them first" in the confirmation held open ([SignOutAsk.sendFirst]); nothing while none is open. */
    fun sendFirstBeforeSignOut() {
        model.signOutAskOpenNow?.sendFirst()
    }

    /**
     * The backup press of the confirmation held open: where it still offers the backup file ([SignOutAsk.backupHolds]),
     * the backup export opens as Settings' own Backup press opens it ([openExport]), and that opening closes the
     * confirmation with Settings' other questions; nothing is signed out or deleted, and the confirmation does not come
     * back when the export closes. Nothing while none is open or it no longer offers it; [answer] gets null then.
     */
    fun backupBeforeSignOut(answer: (ActionResult?) -> Unit) {
        if (model.signOutAskOpenNow?.backupHolds() != true) return answer(null)
        openExport(io.silencelen.andvari.core.app.ExportKind.BACKUP, answer)
    }

    /** The opening tried again from the confirmation held open ([SignOutAsk.tryAgain]); nothing while none is open. */
    fun tryOpeningBeforeSignOut() {
        model.signOutAskOpenNow?.tryAgain()
    }

    // ---- forgetting an earlier account on this device, offered on a refused screen ----

    /** "Forget the earlier account on this device" on the offer on show: its second step, nothing forgotten yet. */
    fun askToForgetEarlierAccount() {
        model.askToForgetEarlierAccount()
    }

    /** Cancel on the offer on show: from the second step back to the offer, from the offer away. */
    fun keepEarlierAccount() {
        model.keepEarlierAccount()
    }

    /**
     * The second step's button: does nothing until the second step has been asked for
     * [IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS] ago ([IphoneTrustModel.earlierForgetHoldOver]), so the second touch
     * of a double tap does not forget; then the forgetting of the confirmation on show, once.
     */
    fun forgetEarlierAccount() {
        if (!model.earlierForgetHoldOver()) return
        model.forgetEarlierAccount()
    }

    // ---- forgetting an account whose deletion got no answer, offered on the lock screen and the first screen ----

    /** The offer pressed: the question opens for the engine's check on show ([IphoneTrustModel.askToForgetUnknownDeletion]). Nothing is forgotten. */
    fun askToForgetUnknownDeletion() = model.askToForgetUnknownDeletion()

    /** The person backs out of that question: nothing is forgotten. */
    fun keepUnknownDeletion() = model.keepUnknownDeletion()

    /**
     * The question's yes for [ask], the state the row was drawn from ([IphoneTrustModel.forgetUnknownAnswering]): nothing
     * until that state has been on show for [IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS], and only for the check it was
     * opened for; then the forgetting, once. Null when nothing was asked of the engine.
     */
    fun forgetUnknownDeletion(ask: ForgetUnknownAsk, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.forgetUnknownAnswering(ask, after) }

    // ---- the Links page ----

    /**
     * The Sharing page's press that opens the account's links ([IphoneTrustModel.openLinksAnswering]): the engine opens
     * them once, only while the page stands alone, nothing is busy and no ask of the page runs. [answer] gets the engine's
     * answer while the page still stands as it was asked, or null where nothing was asked or the answer came late.
     */
    fun openLinks(answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.openLinksAnswering(after) }

    /** Whether the Links page's presses may be pressed ([IphoneTrustModel.linksFree]). */
    val linksFree: Boolean get() = model.linksFree()

    /** Revoke of the open link of id [linkId] as the snapshot lists it at the tap ([IphoneTrustModel.revokeLinkAnswering]). */
    fun revokeLink(linkId: String, answer: (PlainResult?) -> Unit) =
        answerOnce(answer) { after -> model.revokeLinkAnswering(linkId, after) }

    /**
     * A link someone sent, scanned or pasted on the Links page, handed to the engine as from [source]
     * ([IphoneTrustModel.openSentLinkAnswering]): only an invite is acted on; a device link and a recovery kit are refused
     * and start nothing. [answer] gets the engine's answer, or null where nothing was asked or the answer came late.
     */
    fun openSentLink(payload: String, source: PayloadSource, answer: (InviteResult?) -> Unit) =
        answerOnce(answer) { after -> model.openSentLinkAnswering(payload, source, after) }

    /** The number of the Links page's opening drawn now, for the ids of the rows that open a link ([IphoneTrustModel.linksOpening]). */
    val linksOpening: Long get() = model.linksOpening()

    /** The model's number of the waiting share [share], for its rows' ids ([IphoneTrustModel.linksShareNumber]). */
    fun linksShareNumber(share: PendingShareRow): Long = model.linksShareNumber(share)

    /** Share now of the waiting share of number [number] as the snapshot lists it at the tap ([IphoneTrustModel.releaseShareAnswering]). */
    fun releaseShare(number: Long, answer: (VaultActionResult?) -> Unit) =
        answerOnce(answer) { after -> model.releaseShareAnswering(number, after) }

    /** Close on the Links page: the engine's links screen closes ([IphoneTrustModel.closeLinksOnPage]). */
    fun closeLinks() = model.closeLinksOnPage()

    /** The lifetime chosen on the Links page for a link to make, in minutes ([IphoneTrustModel.linksMinutes]). */
    val linksMinutes: Int get() = model.linksMinutes()

    /** Choose the lifetime of [minutes] for a link to make ([IphoneTrustModel.chooseLinksMinutes]). */
    fun chooseLinksMinutes(minutes: Int) = model.chooseLinksMinutes(minutes)

    /** The model's number of the account's vault [vaultId] on the Links page, for its rows' ids ([IphoneTrustModel.linksVaultNumber]). */
    fun linksVaultNumber(vaultId: String): Long = model.linksVaultNumber(vaultId)

    /** The role the vault of number [number] would give while drawn [ticked] ([IphoneTrustModel.linksVaultRole]). */
    fun linksVaultRole(number: Long, ticked: Boolean): MemberRole? = model.linksVaultRole(number, ticked)

    /** Switch the role of the ticked vault of number [number] ([IphoneTrustModel.switchLinksVaultRole]). */
    fun switchLinksVaultRole(number: Long) = model.switchLinksVaultRole(number)

    /** Whether Close on the Links page may be pressed ([IphoneTrustModel.linksClosable]). */
    val linksClosable: Boolean get() = model.linksClosable()

    /**
     * Make on the Links page: a connect link of what the page shows at the tap, [ticked] reading the form's tick of each
     * vault by its number ([IphoneTrustModel.makeConnectLinkAnswering]).
     */
    fun makeConnectLink(ticked: (Long) -> Boolean, answer: (IntentResult?) -> Unit) =
        answerOnce(answer) { after -> model.makeConnectLinkAnswering(ticked, after) }

    /** The invitation press on the Links page: an invitation of the in-person lifetime ([IphoneTrustModel.makeInvitationAnswering]). */
    fun makeInvitation(answer: (IntentResult?) -> Unit) =
        answerOnce(answer) { after -> model.makeInvitationAnswering(after) }

    // ---- what a screen draws: each the model's value as it stands ----

    val snapshot: AppSnapshot get() = model.snapshots.value
    val said: Said? get() = model.said.value
    val wentWrong: WentWrong? get() = model.wentWrong.value
    val content: VaultContent? get() = model.content.value
    val contentState: ContentState? get() = model.contentState.value
    val itemOnShow: IphoneTrustModel.ItemOnShow? get() = model.itemOnShow.value
    val savedSignInUnreadable: Boolean get() = model.savedSignInUnreadable.value
    val kitCovered: Boolean get() = model.kitCovered.value
    val kitCoveredByFault: Boolean get() = model.kitCoveredByFault.value
    val kitIdleWarning: CopyLine? get() = model.kitIdleWarning.value
    val keepScreenOn: Boolean get() = model.keepScreenOn.value
    val kitRefusal: KitRefusal? get() = model.kitRefusal.value
    val signInCodeSpent: Boolean get() = model.signInCodeSpent.value
    val removeHeldAsked: Boolean get() = model.removeHeldAsked.value
    val signOutAskShown: SignOutAskState get() = model.signOutAskShown.value
    val forgetUnknownAsked: ForgetUnknownAsk? get() = model.forgetUnknownAsked.value
    val forgetUnknownCheck: ForgetUnknownDeletion? get() = model.forgetUnknownCheck()
    val forgetServerAsked: IphoneTrustModel.ForgetServerAsk? get() = model.forgetServerAsked.value
    val forgetOtherServerAsked: IphoneTrustModel.ForgetOtherServerAsk? get() = model.forgetOtherServerAsked.value
    val nameAsk: NameAsk? get() = model.nameAsk.value

    /** The answer whose line, with its way out, the frame draws on the screen of [s] ([IphoneFrameRows.saidResult]). */
    internal fun frameSaidResult(s: AppSnapshot): IntentResult? = IphoneFrameRows.saidResult(model, s)

    // ---- one answer for every call ----

    /**
     * Ask through [ask], which hands the model the callback for the answer and returns the job it launched (null or a
     * finished job when nothing was launched). [answer] is called once: with the answer, or with null once the job ends
     * without one, or at once when nothing was launched. The job ends on the model's scope, after the answer if there
     * was one, so a null never follows an answer.
     */
    private fun <R : Any> answerOnce(answer: (R?) -> Unit, ask: ((R) -> Unit) -> Job?) {
        val once = Once(model, answer)
        val job = try {
            ask { once.give(it) }
        } catch (t: Throwable) {
            once.give(null)
            throw t
        }
        if (job == null) once.give(null) else job.invokeOnCompletion { once.give(null) }
    }

    /**
     * A callback that is called at most once. A fault the callback throws is contained as the model contains one: said
     * above the screen, never thrown into the model's scope or into Swift.
     */
    private class Once<R>(private val model: IphoneTrustModel, private val answer: (R?) -> Unit) {
        private var given = false

        fun give(r: R?) {
            if (given) return
            given = true
            try {
                answer(r)
            } catch (t: Throwable) {
                if (t is CancellationException || !Contained.isFault(t)) throw t
                model.fault(null)
            }
        }
    }
}
