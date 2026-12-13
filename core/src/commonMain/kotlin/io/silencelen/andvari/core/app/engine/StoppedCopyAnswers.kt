package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.*
import io.silencelen.andvari.core.client.net.CopyStopMark
import io.silencelen.andvari.core.model.wire.AdminPolicy
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/**
 * The one place where an intent answers the stopped server's own refusal ([Trouble.SERVER_STOPPED]): [body] runs with a
 * [CopyStopMark], which the rule of a stopped copy ticks when it refuses one of the intent's requests
 * ([io.silencelen.andvari.core.client.net.StoppedCopyRule]). Where it was ticked and the intent did not do what it was
 * called for, the intent answers its own result type's [Trouble.SERVER_STOPPED] member, whatever its flow made of the
 * refusal. An intent that was done stays done (a page that opened from what this device holds).
 */
internal suspend inline fun <reified R> stopAnswered(crossinline body: suspend () -> R): R where R : Enum<R>, R : IntentResult {
    val mark = CopyStopMark(currentCoroutineContext()[CopyStopMark])
    val r = withContext(mark) { body() }
    return if (mark.refused && !r.done) troubleOf(Trouble.SERVER_STOPPED) else r
}

// The parts of the app interface whose intents can send, each behind [stopAnswered]. Every other member goes through
// to the part as it is. The instance and the devices, whose parts their own tests read as themselves, wrap their
// intents in [stopAnswered] where they are written.

internal class StopAnsweredKit(private val inner: KitApi) : KitApi by inner {
    override suspend fun confirmKit(screen: KitScreen, typedGroups: List<String>) = stopAnswered { inner.confirmKit(screen, typedGroups) }
    override suspend fun retryKit(screen: KitScreen, password: String) = stopAnswered { inner.retryKit(screen, password) }
}

internal class StopAnsweredContacts(private val inner: ContactsApi) : ContactsApi by inner {
    override suspend fun openContacts() = stopAnswered { inner.openContacts() }
    override suspend fun removeContact(contact: ContactRow) = stopAnswered { inner.removeContact(contact) }
    override suspend fun useOnThisDevice(prompt: AccountPrompt.NewPerson) = stopAnswered { inner.useOnThisDevice(prompt) }
    override suspend fun confirmOnThisDevice(contact: ContactRow) = stopAnswered { inner.confirmOnThisDevice(contact) }
    override suspend fun usePeople(prompt: AccountPrompt.PeopleList, userIds: List<String>) = stopAnswered { inner.usePeople(prompt, userIds) }
    override suspend fun openCompare(contact: ContactRow) = stopAnswered { inner.openCompare(contact) }
    override suspend fun openCompareForNewKey(prompt: AccountPrompt.KeyChanged) = stopAnswered { inner.openCompareForNewKey(prompt) }
    override suspend fun openCompareForIncoming(prompt: AccountPrompt.IncomingVault) = stopAnswered { inner.openCompareForIncoming(prompt) }
    override suspend fun submitComparison(screen: CompareScreen.Ready, digits: String) = stopAnswered { inner.submitComparison(screen, digits) }
}

internal class StopAnsweredLinks(private val inner: LinksApi) : LinksApi by inner {
    override suspend fun openLinks() = stopAnswered { inner.openLinks() }
    override suspend fun createConnectLink(shares: List<ShareChoice>, minutes: Int) = stopAnswered { inner.createConnectLink(shares, minutes) }
    override suspend fun createInvitation(minutes: Int) = stopAnswered { inner.createInvitation(minutes) }
    override suspend fun revokeLink(link: OwnLinkRow) = stopAnswered { inner.revokeLink(link) }
    override suspend fun releaseShare(share: PendingShareRow) = stopAnswered { inner.releaseShare(share) }
    override suspend fun openInvite(payload: String, source: PayloadSource) = stopAnswered { inner.openInvite(payload, source) }
    override suspend fun connect(prompt: OpenedInvite.Connect) = stopAnswered { inner.connect(prompt) }
    override suspend fun confirmOpenedGate(prompt: OpenedInvite.TrustGate) = stopAnswered { inner.confirmOpenedGate(prompt) }
    override suspend fun retryConnection(prompt: AccountPrompt.ConnectionNotMade) = stopAnswered { inner.retryConnection(prompt) }
    override suspend fun switchInstance(prompt: OpenedInvite.OtherInstance) = stopAnswered { inner.switchInstance(prompt) }
    override suspend fun switchInstanceConfirmed(prompt: OpenedInvite.OtherInstance, check: SignOutCheck) = stopAnswered { inner.switchInstanceConfirmed(prompt, check) }
}

/** The shared vaults, with the waiting changes and the move notes the same part answers. */
internal class StopAnsweredVaults(private val inner: EngineSharedVaults) : SharedVaultsApi by inner, WaitingChanges by inner, MoveNotes by inner {
    override suspend fun createVault(name: String) = stopAnswered { inner.createVault(name) }
    override suspend fun renameVault(vault: SharedVaultRow, name: String) = stopAnswered { inner.renameVault(vault, name) }
    override suspend fun openMembers(vault: SharedVaultRow) = stopAnswered { inner.openMembers(vault) }
    override suspend fun addMember(screen: MembersScreen, contact: ContactRow, role: MemberRole) = stopAnswered { inner.addMember(screen, contact, role) }
    override suspend fun confirmUncomparedShare(warning: UncomparedShareWarning) = stopAnswered { inner.confirmUncomparedShare(warning) }
    override suspend fun changeRole(member: MemberRow, role: MemberRole) = stopAnswered { inner.changeRole(member, role) }
    override suspend fun removeMember(member: MemberRow) = stopAnswered { inner.removeMember(member) }
    override suspend fun leaveVault(vault: SharedVaultRow) = stopAnswered { inner.leaveVault(vault) }
    override suspend fun offerOwnership(member: MemberRow) = stopAnswered { inner.offerOwnership(member) }
    override suspend fun cancelOffer(vault: SharedVaultRow) = stopAnswered { inner.cancelOffer(vault) }
    override suspend fun acceptOwnership(vault: SharedVaultRow) = stopAnswered { inner.acceptOwnership(vault) }
    override suspend fun deleteVault(vault: SharedVaultRow) = stopAnswered { inner.deleteVault(vault) }
    override suspend fun restoreVault(vault: SharedVaultRow) = stopAnswered { inner.restoreVault(vault) }
    override suspend fun restoreDeletedVault(vault: DeletedVaultView) = stopAnswered { inner.restoreDeletedVault(vault) }
    override suspend fun acceptIncoming(prompt: AccountPrompt.IncomingVault) = stopAnswered { inner.acceptIncoming(prompt) }
    override suspend fun declineIncoming(prompt: AccountPrompt.IncomingVault) = stopAnswered { inner.declineIncoming(prompt) }
    override suspend fun saveItemsElsewhere(vault: SharedVaultRow, toVaultId: String?) = stopAnswered { inner.saveItemsElsewhere(vault, toVaultId) }
    override suspend fun openMoveEverything(vault: SharedVaultRow) = stopAnswered { inner.openMoveEverything(vault) }
    override suspend fun openMoveEverythingRemoving(member: MemberRow) = stopAnswered { inner.openMoveEverythingRemoving(member) }
    override suspend fun bringLateIntoMove(notice: MoveStoredNotice) = stopAnswered { inner.bringLateIntoMove(notice) }
    override suspend fun moveEverything(screen: MoveEverythingScreen, name: String) = stopAnswered { inner.moveEverything(screen, name) }
    override suspend fun withdrawWaiting(change: WaitingChange) = stopAnswered { inner.withdrawWaiting(change) }
    override suspend fun deleteWaitingNow(change: WaitingChange) = stopAnswered { inner.deleteWaitingNow(change) }
}

internal class StopAnsweredRecovery(private val inner: RecoveryApi) : RecoveryApi by inner {
    override suspend fun openRecovery() = stopAnswered { inner.openRecovery() }
    override suspend fun turnOnOperatorRecovery(warning: OperatorRecoveryWarning, understood: Boolean, password: String) =
        stopAnswered { inner.turnOnOperatorRecovery(warning, understood, password) }
    override suspend fun turnOffOperatorRecovery(screen: RecoveryScreen, password: String) = stopAnswered { inner.turnOffOperatorRecovery(screen, password) }
    override suspend fun makeKit(password: String) = stopAnswered { inner.makeKit(password) }
    override suspend fun cancelRecoveryRequest(request: RecoveryRequestRow) = stopAnswered { inner.cancelRecoveryRequest(request) }
    override suspend fun answerRecoveryKeyChanged(prompt: AccountPrompt.RecoveryKeyChanged, keep: Boolean, password: String) =
        stopAnswered { inner.answerRecoveryKeyChanged(prompt, keep, password) }
    override suspend fun answerKeepOperatorRecovery(prompt: AccountPrompt.KeepOperatorRecovery, keep: Boolean, password: String) =
        stopAnswered { inner.answerKeepOperatorRecovery(prompt, keep, password) }
}

internal class StopAnsweredSettings(private val inner: AccountSettingsApi) : AccountSettingsApi by inner {
    override suspend fun changeMasterPassword(current: String, replacement: String) = stopAnswered { inner.changeMasterPassword(current, replacement) }
    override suspend fun openDeletion() = stopAnswered { inner.openDeletion() }
    override suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?) =
        stopAnswered { inner.deleteAccount(screen, typedEmail, password, code) }
    override suspend fun checkDeletion(screen: DeletionScreen) = stopAnswered { inner.checkDeletion(screen) }
    override suspend fun openTwoStep() = stopAnswered { inner.openTwoStep() }
    override suspend fun startTwoStep(screen: TwoStepScreen, password: String) = stopAnswered { inner.startTwoStep(screen, password) }
    override suspend fun confirmTwoStep(enrolment: TwoStepEnrolment, code: String) = stopAnswered { inner.confirmTwoStep(enrolment, code) }
    override suspend fun turnOffTwoStep(screen: TwoStepScreen, code: String) = stopAnswered { inner.turnOffTwoStep(screen, code) }
    override suspend fun turnOffTwoStepWithPassword(screen: TwoStepScreen, code: String, password: String) =
        stopAnswered { inner.turnOffTwoStepWithPassword(screen, code, password) }
    override suspend fun replaceTwoStepKey(screen: TwoStepScreen, code: String, password: String) = stopAnswered { inner.replaceTwoStepKey(screen, code, password) }
}

/** The operator's console: refused over a stopped copy like every other ask. */
internal class StopAnsweredOperator(private val inner: OperatorApi) : OperatorApi by inner {
    override suspend fun openConsole() = stopAnswered { inner.openConsole() }
    override suspend fun refreshConsole() = stopAnswered { inner.refreshConsole() }
    override suspend fun finishServerSetup(password: String) = stopAnswered { inner.finishServerSetup(password) }
    override suspend fun disableAccount(userId: String, why: DisableWhy, password: String) = stopAnswered { inner.disableAccount(userId, why, password) }
    override suspend fun enableAccount(userId: String, password: String) = stopAnswered { inner.enableAccount(userId, password) }
    override suspend fun deleteAccount(userId: String, password: String) = stopAnswered { inner.deleteAccount(userId, password) }
    override suspend fun deleteAccountFor(userId: String, why: OperatorDeleteWhy, password: String) = stopAnswered { inner.deleteAccountFor(userId, why, password) }
    override suspend fun openAccountDevices(userId: String) = stopAnswered { inner.openAccountDevices(userId) }
    override suspend fun revokeAccountDevice(deviceId: String, password: String) = stopAnswered { inner.revokeAccountDevice(deviceId, password) }
    override suspend fun setAccountQuota(userId: String, limits: QuotaLimits, password: String) = stopAnswered { inner.setAccountQuota(userId, limits, password) }
    override suspend fun savePolicy(policy: AdminPolicy, password: String) = stopAnswered { inner.savePolicy(policy, password) }
    override suspend fun loadAudit(sinceMs: Long, type: String?, userId: String?) = stopAnswered { inner.loadAudit(sinceMs, type, userId) }
    override suspend fun downloadEscrow(userId: String, password: String) = stopAnswered { inner.downloadEscrow(userId, password) }
    override suspend fun fulfilRecovery(requestId: String, sealedAnswer: String, password: String) = stopAnswered { inner.fulfilRecovery(requestId, sealedAnswer, password) }
    override suspend fun renameInstance(name: String, password: String) = stopAnswered { inner.renameInstance(name, password) }
    override suspend fun moveInstance(origin: String, password: String) = stopAnswered { inner.moveInstance(origin, password) }
    override suspend fun changeRecoveryKey(recoveryFingerprint: String, rotationStatement: String?, password: String) =
        stopAnswered { inner.changeRecoveryKey(recoveryFingerprint, rotationStatement, password) }
    override suspend fun removeRecoveryKey(password: String) = stopAnswered { inner.removeRecoveryKey(password) }
}
