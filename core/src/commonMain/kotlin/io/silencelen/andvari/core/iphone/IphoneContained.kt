package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentContent
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.CredentialIdentity
import io.silencelen.andvari.core.app.ExportFile
import io.silencelen.andvari.core.app.FillCard
import io.silencelen.andvari.core.app.FillCredential
import io.silencelen.andvari.core.app.FillLogin
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.OneTimeCode
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.VaultChoiceView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.crypto.KeysGoneException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * Work a lock overtook: once a lock or the end of the session wipes the account's keys, the shared code refuses
 * anything more built from them with [KeysGoneException]. Its intents answer that as "not done" or STALE; an exception
 * that reaches the app anyway is not a crash, not a failure and never a wrong password: it is the lock. Nothing of it is
 * kept or logged, not even its class (the work's kind would say what the person was doing).
 */
internal object Overtaken {
    /** Whether [t], or one of its causes, is the shared code's "the keys are gone". */
    fun isLock(t: Throwable): Boolean {
        var c: Throwable? = t
        var depth = 0
        while (c != null && depth++ < 8) {
            if (c is KeysGoneException) return true
            c = c.cause
        }
        return false
    }

    /** [block]'s value, or [locked]'s when a lock overtook it. Anything else is not swallowed. */
    inline fun <T> orLocked(locked: () -> T, block: () -> T): T = try {
        block()
    } catch (t: Throwable) {
        if (!isLock(t)) throw t
        locked()
    }
}

/**
 * As [launch], for work a lock can overtake: a [KeysGoneException] ends [block] and runs [onLock] instead of taking
 * the app down. A cancellation propagates as before. Anything else is a fault the app contains: [onFault] runs, and
 * nothing of the exception is kept.
 */
internal fun CoroutineScope.launchOvertakable(
    onLock: () -> Unit = {},
    onFault: () -> Unit,
    block: suspend CoroutineScope.() -> Unit,
): Job = launch {
    try {
        block()
    } catch (t: Throwable) {
        when {
            Overtaken.isLock(t) -> onLock()
            Contained.isFault(t) -> onFault()
            else -> throw t
        }
    }
}

/**
 * An exception that escapes the shared code's work must never take the app down or leave it unusable. One vault's data
 * could make the shared code throw; whatever the cause, the model catches it where it starts the work, says so with
 * one of its own lines ([ModelLine.WENT_WRONG], [ModelLine.VAULT_WENT_WRONG]), and every other vault and the rest of the
 * app go on. Nothing of the exception is kept, shown or logged: not its message, not its class (either can quote what
 * it was working on, a decrypted value included).
 *
 * Two things are never contained: a cancellation (it is how work ends) and the shared code's "the keys are gone"
 * ([Overtaken]), which is the lock and is said as the lock.
 */
object Contained {
    /** Whether [t] is a fault to contain: neither a cancellation nor the lock. */
    internal fun isFault(t: Throwable): Boolean = t !is CancellationException && !Overtaken.isLock(t)

    /**
     * The answer a contained fault gives where the caller waits for an [ActionResult]: failed, never "done". Its message
     * is empty, since the model holds no sentence: [IphoneTrustModel.containedLine] names the line a screen says for it.
     * This one object, so that it is told from any failure the engine answers.
     */
    internal val FAILED: ActionResult = ActionResult.Failed("")

    /** The answer a contained fault gives for an attachment's read: no file, and an empty error ([FAILED]'s rule). */
    internal val ATTACHMENT_FAILED: AttachmentContent = AttachmentContent("", null, "")

    /**
     * For a scope whose work is the shared code's (the engine's own scope): an exception that escapes a coroutine there
     * is contained and [onFault] runs, never a crash. The lock that escapes is the lock: nothing more is said.
     */
    fun handler(onFault: () -> Unit): CoroutineExceptionHandler =
        CoroutineExceptionHandler { _, t -> if (isFault(t)) onFault() }
}

/**
 * The open vault's content as the iPhone's screens reach it: every call goes to [inner], and a fault that escapes one is
 * contained. A call that answers an [ActionResult] answers [Contained.FAILED], said in place by the screen that asked;
 * any other call answers its "nothing" (no detail, no list, no code) and the fault is said once above the screen
 * ([onFault]). The next call is made afresh: nothing is marked broken, so one vault's fault leaves every other vault
 * working.
 *
 * Once the model hands another content, or none (a lock, a sign-out, another account), this one is [retire]d: every
 * call answers its "nothing" (an act: not done) without reaching [inner], so a screen that kept it gets nothing more of
 * that opening. Its state is then the empty one, whatever [inner] still holds: the flow it hands ([states], its own,
 * fed from [inner] while it is live) goes to the empty state at the retiring, and so does every listener registered
 * through it, once; a listener registered afterwards is handed nothing, and its close does nothing to [inner].
 *
 * Never contained: the lock ([Overtaken]) and a cancellation, which propagate as before. The state, its flow, observe
 * and close are not contained: on a live content they reach [inner] as before.
 */
internal class GuardedContent(
    val inner: VaultContent,
    /**
     * The opening this content belongs to: one per unlock of one account ([IphoneTrustModel.content]). The same object
     * when the shared code composes the same account's vault again while it stays open, so the screens keep what is on
     * show and what was typed; a new one after any lock, sign-out or other account.
     */
    val opening: Any = Any(),
    private val onFault: (vaultId: String?) -> Unit,
) : VaultContent by inner {
    /** Set by the model when it hands this content no more. */
    var retired: Boolean = false
        private set

    fun retire() {
        retired = true
        shown?.value = NOTHING_SHOWN
        val handed = watchers.values.toList()
        watchers.clear()
        for (w in handed) w(NOTHING_SHOWN)
        feed?.let {
            feed = null
            it.close()
        }
    }

    /** The flow this content hands ([states]): made at its first use, fed from [inner] while live. */
    private var shown: MutableStateFlow<ContentState>? = null

    /** The one subscription to [inner] that feeds [shown] and [watchers]. */
    private var feed: Subscription? = null

    /** The listeners registered through this content ([observe]), by their subscription's key. */
    private val watchers = LinkedHashMap<Int, (ContentState) -> Unit>()
    private var nextWatcher = 0

    private fun shownStates(): MutableStateFlow<ContentState> {
        shown?.let { return it }
        if (retired) return MutableStateFlow(NOTHING_SHOWN).also { shown = it }
        val flow = MutableStateFlow(inner.state)
        shown = flow
        feed = inner.observe { s ->
            // A content under it that still hands states after the retiring hands them to nobody here.
            if (retired) return@observe
            flow.value = s
            for (w in watchers.values.toList()) w(s)
        }
        return flow
    }

    override val state: ContentState get() = if (retired) NOTHING_SHOWN else inner.state

    override val states: StateFlow<ContentState> get() = shownStates()

    override fun observe(listener: (ContentState) -> Unit): Subscription {
        if (retired) return NO_SUBSCRIPTION
        val flow = shownStates()
        val key = nextWatcher++
        watchers[key] = listener
        listener(flow.value)
        return object : Subscription {
            override fun close() {
                watchers.remove(key)
            }
        }
    }

    /** A retired content's close does nothing: what it was made over is the engine's to close. */
    override fun close() {
        if (retired) return
        inner.close()
    }

    internal companion object {
        /** The state of a retired content: no item, no vault, no notice, nothing under way. */
        val NOTHING_SHOWN: ContentState = ContentState(
            revision = 0L,
            items = emptyList(),
            query = "",
            vaults = emptyList(),
            vaultNotices = emptyList(),
            sync = VaultSyncState.NOT_YET,
            queued = 0,
            serverStopped = false,
            syncing = false,
            busy = false,
            error = null,
            notice = null,
            trash = null,
            history = null,
            attachmentDraft = null,
            upload = null,
            held = emptyList(),
            copying = null,
            csvImport = null,
            exporting = null,
            health = null,
            pendingSaves = emptyList(),
            appliedSaves = emptyList(),
            deletedVaults = null,
            space = null,
            storage = null,
            noticeKind = null,
            lockCut = emptyList(),
            noticeToken = null,
        )

        /** The subscription a retired content hands: it holds nothing, so closing it does nothing. */
        val NO_SUBSCRIPTION: Subscription = object : Subscription {
            override fun close() = Unit
        }
    }

    private inline fun <T> quiet(vaultId: String?, fallback: T, block: () -> T): T {
        if (retired) return fallback
        return try {
            block()
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            onFault(vaultId)
            fallback
        }
    }

    private inline fun act(block: () -> ActionResult): ActionResult {
        if (retired) return ActionResult.NotDone(null)
        return try {
            block()
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            Contained.FAILED
        }
    }

    private inline fun unit(vaultId: String? = null, block: () -> Unit) = quiet(vaultId, Unit, block)

    override fun setQuery(query: String) = unit { inner.setQuery(query) }
    override fun itemDetail(itemId: String): ItemDetail? = quiet(null, null) { inner.itemDetail(itemId) }
    override fun revealSecret(itemId: String, field: SecretField): String? = quiet(null, null) { inner.revealSecret(itemId, field) }
    override fun keptLoginForm(itemId: String): LoginInput? = quiet(null, null) { inner.keptLoginForm(itemId) }
    override fun keptCardForm(itemId: String): CardInput? = quiet(null, null) { inner.keptCardForm(itemId) }
    override fun keptNoteForm(itemId: String): NoteInput? = quiet(null, null) { inner.keptNoteForm(itemId) }
    override fun passwordHistory(itemId: String): List<Long> = quiet(null, emptyList()) { inner.passwordHistory(itemId) }
    override fun previousPassword(itemId: String, index: Int): String? = quiet(null, null) { inner.previousPassword(itemId, index) }
    override fun oneTimeCode(itemId: String): OneTimeCode? = quiet(null, null) { inner.oneTimeCode(itemId) }
    override fun generatePassword(settings: GeneratorSettings): String = quiet(null, "") { inner.generatePassword(settings) }
    override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult = act { inner.saveLogin(itemId, input, vaultId) }
    override suspend fun saveCard(itemId: String?, input: CardInput, vaultId: String?): ActionResult = act { inner.saveCard(itemId, input, vaultId) }
    override fun cardNumberWarning(number: String): String? = quiet(null, null) { inner.cardNumberWarning(number) }
    override fun cardBrandOf(number: String): String? = quiet(null, null) { inner.cardBrandOf(number) }
    override fun cardExpiry(itemId: String): io.silencelen.andvari.core.app.content.CardExpiryView? = quiet(null, null) { inner.cardExpiry(itemId) }
    override fun itemHealth(): Map<String, io.silencelen.andvari.core.app.content.ItemHealthLine> = quiet(null, emptyMap()) { inner.itemHealth() }
    override fun loginAges(): Map<String, io.silencelen.andvari.core.app.content.LoginAgeLine> = quiet(null, emptyMap()) { inner.loginAges() }
    override suspend fun saveNote(itemId: String?, input: NoteInput, vaultId: String?): ActionResult = act { inner.saveNote(itemId, input, vaultId) }
    override suspend fun deleteItem(itemId: String): ActionResult = act { inner.deleteItem(itemId) }
    override fun vaultsForNewItems(): List<VaultChoiceView> = quiet(null, emptyList()) { inner.vaultsForNewItems() }
    override fun vaultName(vaultId: String): String? = quiet(vaultId, null) { inner.vaultName(vaultId) }
    override fun dismissVaultNotice(id: String) = unit { inner.dismissVaultNotice(id) }
    override fun openAttachmentDraft(itemId: String?) = unit { inner.openAttachmentDraft(itemId) }
    override fun closeAttachmentDraft() = unit { inner.closeAttachmentDraft() }
    override fun editorUnsaved(unsaved: Boolean) = unit { inner.editorUnsaved(unsaved) }
    override suspend fun addAttachment(name: String, bytes: ByteArray): ActionResult = act { inner.addAttachment(name, bytes) }
    override fun removeAttachment(attachmentId: String) = unit { inner.removeAttachment(attachmentId) }
    override suspend fun readAttachment(itemId: String, attachmentId: String): AttachmentContent {
        if (retired) return Contained.ATTACHMENT_FAILED
        return try {
            inner.readAttachment(itemId, attachmentId)
        } catch (t: Throwable) {
            if (!Contained.isFault(t)) throw t
            Contained.ATTACHMENT_FAILED
        }
    }
    override suspend fun openTrash(): ActionResult = act { inner.openTrash() }
    override fun closeTrash() = unit { inner.closeTrash() }
    override suspend fun restoreFromTrash(itemId: String): ActionResult = act { inner.restoreFromTrash(itemId) }
    override suspend fun purgeFromTrash(itemId: String): ActionResult = act { inner.purgeFromTrash(itemId) }
    override suspend fun openDeletedVaults(): ActionResult = act { inner.openDeletedVaults() }
    override fun closeDeletedVaults() = unit { inner.closeDeletedVaults() }
    override suspend fun openItemHistory(itemId: String): ActionResult = act { inner.openItemHistory(itemId) }
    override fun closeItemHistory() = unit { inner.closeItemHistory() }
    override fun historyPassword(itemId: String, rev: Long): String? = quiet(null, null) { inner.historyPassword(itemId, rev) }
    override suspend fun restoreItemVersion(itemId: String, rev: Long): ActionResult = act { inner.restoreItemVersion(itemId, rev) }
    override fun moveTargets(itemId: String): List<VaultChoiceView> = quiet(null, emptyList()) { inner.moveTargets(itemId) }
    override fun canMoveOut(itemId: String): Boolean = quiet(null, false) { inner.canMoveOut(itemId) }
    override fun cancelMove(itemId: String) = unit { inner.cancelMove(itemId) }
    override suspend fun moveOrCopyItem(itemId: String, targetVaultId: String, move: Boolean): ActionResult = act { inner.moveOrCopyItem(itemId, targetVaultId, move) }
    override suspend fun saveVaultItemsToPersonal(vaultId: String): ActionResult = act { inner.saveVaultItemsToPersonal(vaultId) }
    override fun heldItems(vaultId: String): List<ItemSummary> = quiet(vaultId, emptyList()) { inner.heldItems(vaultId) }
    override fun removeFromDevice(vaultId: String): ActionResult = act { inner.removeFromDevice(vaultId) }
    override suspend fun renameSharedVault(vaultId: String, name: String): ActionResult = act { inner.renameSharedVault(vaultId, name) }
    override fun openHealth() = unit { inner.openHealth() }
    override fun closeHealth() = unit { inner.closeHealth() }
    override fun refreshHealth() = unit { inner.refreshHealth() }
    override fun setHealthShowSnoozed(show: Boolean) = unit { inner.setHealthShowSnoozed(show) }
    override fun dismissHealthMessage() = unit { inner.dismissHealthMessage() }
    override suspend fun checkBreaches(): ActionResult = act { inner.checkBreaches() }
    override suspend fun mergeDuplicates(signature: String): ActionResult = act { inner.mergeDuplicates(signature) }
    override suspend fun keepDuplicate(signature: String, keepId: String): ActionResult = act { inner.keepDuplicate(signature, keepId) }
    override suspend fun markNotDuplicates(signature: String): ActionResult = act { inner.markNotDuplicates(signature) }
    override suspend fun restoreDuplicates(signature: String): ActionResult = act { inner.restoreDuplicates(signature) }
    override fun startCheckRun(neverCheckedOnly: Boolean) = unit { inner.startCheckRun(neverCheckedOnly) }
    override fun checkLogin(itemId: String) = unit { inner.checkLogin(itemId) }
    override fun skipCheck() = unit { inner.skipCheck() }
    override fun stopCheckRun() = unit { inner.stopCheckRun() }
    override suspend fun recordCheck(itemId: String, result: String): ActionResult = act { inner.recordCheck(itemId, result) }
    override suspend fun unsnoozeLogin(itemId: String): ActionResult = act { inner.unsnoozeLogin(itemId) }
    override suspend fun trashGoneLogin(): ActionResult = act { inner.trashGoneLogin() }
    override fun keepGoneLogin() = unit { inner.keepGoneLogin() }
    override fun answerBadOffer(opening: Boolean) = unit { inner.answerBadOffer(opening) }
    override suspend fun importCsv(bytes: ByteArray): ActionResult = act { inner.importCsv(bytes) }
    override suspend fun setImportVault(vaultId: String): ActionResult = act { inner.setImportVault(vaultId) }
    override suspend fun confirmImport(): ActionResult = act { inner.confirmImport() }
    override fun closeImport() = unit { inner.closeImport() }
    override suspend fun openExport(kind: io.silencelen.andvari.core.app.ExportKind): ActionResult = act { inner.openExport(kind) }
    override fun setExportVault(vaultId: String, included: Boolean) = unit(vaultId) { inner.setExportVault(vaultId, included) }
    override fun setExportAttachments(include: Boolean) = unit { inner.setExportAttachments(include) }
    override fun closeExport() = unit { inner.closeExport() }
    override fun csvFile(acknowledged: Boolean, plaintextAcknowledged: Boolean): ExportFile? =
        quiet(null, null) { inner.csvFile(acknowledged, plaintextAcknowledged) }
    override suspend fun backupFile(passphrase: String, confirm: String): ExportFile? = quiet(null, null) { inner.backupFile(passphrase, confirm) }
    override suspend fun backupFileChars(passphrase: CharArray, confirm: CharArray): ExportFile? = quiet(null, null) { inner.backupFileChars(passphrase, confirm) }
    override suspend fun backupInto(passphrase: CharArray, confirm: CharArray, places: io.silencelen.andvari.core.client.BackupPlaces): io.silencelen.andvari.core.client.BackupScratch? =
        quiet(null, null) { inner.backupInto(passphrase, confirm, places) }
    override fun exportSaved(fileName: String, folder: String) = unit { inner.exportSaved(fileName, folder) }
    override fun exportNotSaved(written: Boolean) = unit { inner.exportNotSaved(written) }
    override fun fillLogins(hosts: List<String>): List<FillLogin> = quiet(null, emptyList()) { inner.fillLogins(hosts) }
    override fun fillMatches(itemId: String, identifiers: List<String>): Boolean = quiet(null, false) { inner.fillMatches(itemId, identifiers) }
    override fun fillCredential(itemId: String): FillCredential? = quiet(null, null) { inner.fillCredential(itemId) }
    override fun fillCards(): List<FillCard> = quiet(null, emptyList()) { inner.fillCards() }
    override fun fillCardField(itemId: String, field: String): String? = quiet(null, null) { inner.fillCardField(itemId, field) }
    override fun fillCredentialUnrecorded(itemId: String): FillCredential? = quiet(null, null) { inner.fillCredentialUnrecorded(itemId) }
    override fun fillCardFieldUnrecorded(itemId: String, field: String): String? = quiet(null, null) { inner.fillCardFieldUnrecorded(itemId, field) }
    override fun recordFillPicked(itemId: String): Boolean = quiet(null, false) { inner.recordFillPicked(itemId) }
    override fun recordFillPickedAt(itemId: String, pickedAtMs: Long): Boolean = quiet(null, false) { inner.recordFillPickedAt(itemId, pickedAtMs) }
    override fun credentialIdentities(): List<CredentialIdentity> = quiet(null, emptyList()) { inner.credentialIdentities() }
    override fun offerablePasskeys(rpId: String?): List<io.silencelen.andvari.core.app.PasskeyOffer> = quiet(null, emptyList()) { inner.offerablePasskeys(rpId) }
    override fun passkeyIdentities(): List<io.silencelen.andvari.core.app.PasskeyOffer> = quiet(null, emptyList()) { inner.passkeyIdentities() }
    override fun passkeyForSigning(itemId: String, credentialId: String): io.silencelen.andvari.core.client.PasskeyRecord? =
        quiet(null, null) { inner.passkeyForSigning(itemId, credentialId) }
    override suspend fun removePasskey(itemId: String): ActionResult = act { inner.removePasskey(itemId) }
    override fun passkeyExcludes(rpId: String): List<String> = quiet(null, emptyList()) { inner.passkeyExcludes(rpId) }
    override suspend fun savePasskey(record: io.silencelen.andvari.core.client.PasskeyRecord, siteUrl: String?, mustReachServer: Boolean): ActionResult =
        act { inner.savePasskey(record, siteUrl, mustReachServer) }
    override suspend fun readSaveQueue(): ActionResult = act { inner.readSaveQueue() }
    override fun pendingSavePassword(id: String): String? = quiet(null, null) { inner.pendingSavePassword(id) }
    override suspend fun confirmPendingSave(id: String): ActionResult = act { inner.confirmPendingSave(id) }
    override suspend fun discardPendingSave(id: String): ActionResult = act { inner.discardPendingSave(id) }
    override suspend fun undoAppliedSave(id: String): ActionResult = act { inner.undoAppliedSave(id) }
    override suspend fun undoAllAppliedSaves(): ActionResult = act { inner.undoAllAppliedSaves() }
    override suspend fun dismissAppliedSaves(): ActionResult = act { inner.dismissAppliedSaves() }
    override suspend fun refresh(): ActionResult = act { inner.refresh() }
    override suspend fun syncQuietly(): ActionResult = act { inner.syncQuietly() }
    // The records of saves and moves and the moves themselves: a retired content answers them as a closed one does
    // (nothing to tell, nothing done), without reaching the content under it.
    override fun keptSavesWaiting(): Int? = quiet(null, null) { inner.keptSavesWaiting() }
    override fun movesWaiting(): Int? = quiet(null, null) { inner.movesWaiting() }
    override fun markVaultClosedForWriting(vaultId: String, reason: io.silencelen.andvari.core.client.items.VaultClosedReason?) =
        unit(vaultId) { inner.markVaultClosedForWriting(vaultId, reason) }
    override suspend fun moveOrCopyItemWithId(itemId: String, targetVaultId: String, move: Boolean): io.silencelen.andvari.core.app.content.MoveMade =
        if (retired) {
            io.silencelen.andvari.core.app.content.MoveMade(ActionResult.NotDone(null), null)
        } else {
            quiet(null, io.silencelen.andvari.core.app.content.MoveMade(Contained.FAILED, null)) { inner.moveOrCopyItemWithId(itemId, targetVaultId, move) }
        }
    override suspend fun bringHeldItemsInto(
        fromVaultId: String,
        targetVaultId: String,
        picks: List<io.silencelen.andvari.core.client.items.HeldPick>,
    ): io.silencelen.andvari.core.app.content.HeldBrought =
        if (retired) {
            io.silencelen.andvari.core.app.content.HeldBrought(ActionResult.NotDone(null), emptyList())
        } else {
            quiet(null, io.silencelen.andvari.core.app.content.HeldBrought(Contained.FAILED, emptyList())) { inner.bringHeldItemsInto(fromVaultId, targetVaultId, picks) }
        }
    override suspend fun spaceForMoveEverything(vaultId: String, newVaultName: String?, copiedItemIds: List<String>): io.silencelen.andvari.core.app.content.SpaceCheck? =
        quiet(vaultId, null) { inner.spaceForMoveEverything(vaultId, newVaultName, copiedItemIds) }
    override fun dismissError() = unit { inner.dismissError() }
    override fun dismissNotice() = unit { inner.dismissNotice() }
    override fun noticeShown(token: Long) = unit { inner.noticeShown(token) }

    /**
     * The person closed the notice drawn with [token]: it is reported shown ([VaultContent.noticeShown]) and, only once
     * that report went through, put away ([dismissNotice]). A report that throws is said once and leaves the notice
     * standing and untold, its Close still drawn; a putting away that throws after the report is said once and leaves it
     * standing and told, so the next Close puts it away and the content marks nothing twice.
     */
    internal fun closeNotice(token: Long) {
        val reported = quiet(null, false) {
            inner.noticeShown(token)
            true
        }
        if (reported) dismissNotice()
    }
}
