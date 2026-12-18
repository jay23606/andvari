package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.CsvImport
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.client.DecryptedItemVersion
import io.silencelen.andvari.core.client.DeletedItemView
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.items.CopySize
import io.silencelen.andvari.core.client.items.DeletedVault
import io.silencelen.andvari.core.client.items.QuotaRoom
import io.silencelen.andvari.core.client.items.TrashActionDone
import io.silencelen.andvari.core.client.items.VaultClosedReason
import io.silencelen.andvari.core.model.wire.QuotaUse
import io.silencelen.andvari.core.client.items.HeldCopied
import io.silencelen.andvari.core.client.items.HeldPick
import io.silencelen.andvari.core.client.items.HeldRescue
import io.silencelen.andvari.core.client.items.HeldVaultView
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.MovePlan
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.NewAttachment
import io.silencelen.andvari.core.client.items.SavedItem
import io.silencelen.andvari.core.client.items.SyncReport
import io.silencelen.andvari.core.client.items.VaultView
import io.silencelen.andvari.core.client.items.Written

/**
 * What [ContentController] needs of the item plane: the members of [ItemEngine] it calls, with the engine's own
 * names and answers. [EngineContentSource] forwards to an engine; [FakeVaultContent] has an in-memory one. The
 * contract is the engine's KDoc.
 */
internal interface ContentSource {
    /** Traffic and writes are over for good (a forked pin); reading goes on. */
    val halted: Boolean

    /**
     * The copy stopped at a jump of the server's change counter ([ItemEngine.stoppedAtJump]): [halted] too, and its
     * backup screen says so in place of the line that the server could not be reached. False by default.
     */
    val restoredStop: Boolean get() = false
    val personalVaultId: String?

    /** Rebuild the working set from this device's copy; sends nothing. */
    suspend fun hydrate()
    fun items(): List<VaultItem>
    fun item(itemId: String): VaultItem?

    /**
     * [ItemEngine.open]: the whole document of [itemId] for one use, where [items] and [item] may hold closed forms
     * ([io.silencelen.andvari.core.client.ItemClosed]). A source that holds whole documents answers [item].
     */
    fun open(itemId: String): VaultItem? = item(itemId)
    fun pendingSyncItemIds(): Set<String>

    /** [ItemEngine.refusedChanges]; a source that sets no refused change aside has none. */
    fun refusedChanges(): List<VaultItem> = emptyList()

    /** [ItemEngine.keptRefusedChanges]: of [refusedChanges], those refused for good and kept; none by default. */
    fun keptRefusedChanges(): List<VaultItem> = emptyList()

    /**
     * [ItemEngine.openRefusedChanges]: [refusedChanges] whole, for one use, where that list may hold closed forms. A
     * source that holds whole documents answers [refusedChanges].
     */
    fun openRefusedChanges(): List<VaultItem> = refusedChanges()

    /** [ItemEngine.openKeptRefusedChanges]: [keptRefusedChanges] whole, for one use, as [openRefusedChanges]. */
    fun openKeptRefusedChanges(): List<VaultItem> = keptRefusedChanges()

    /** [ItemEngine.queueRowsOf]; a source with no durable queue rows to tell apart has none. */
    fun queueRowsOf(itemId: String): List<io.silencelen.andvari.core.client.items.QueueRow> = emptyList()

    /**
     * The items whose change this device sent and the server refused for good since the last call, with the refusal
     * ([io.silencelen.andvari.core.client.items.ItemEngine.takeRefusedForGood]); emptied by the call.
     */
    fun takeRefusedForGood(): Map<String, io.silencelen.andvari.core.client.items.ItemFailure>

    /** Asked before every drain of the queue ([io.silencelen.andvari.core.client.items.BeforeDrain]); null: nothing asked. */
    var beforeDrain: io.silencelen.andvari.core.client.items.BeforeDrain?

    /**
     * [ItemEngine.sealedAgainWatch]: told when a waiting row is sealed again under its own change id, with the envelope
     * it carried and the one it carries now. A source that never seals a waiting row again tells nothing.
     */
    var sealedAgainWatch: ((from: String, to: String) -> Unit)?
        get() = null
        set(value) {}
    fun vaults(): List<VaultView>
    fun notices(): List<ItemNotice>
    fun dismissNotice(id: String)

    /** Notices an earlier opening of this account carried across its close ([UnsavedAtLock.takeNotices]), said again here. */
    fun sayAgain(notices: List<ItemNotice>) {}
    suspend fun sync(): ItemResult<SyncReport>
    suspend fun save(
        itemId: String?,
        doc: ItemDoc,
        vaultId: String?,
        uploads: List<NewAttachment>,
        onProgress: ((done: Int, total: Int) -> Unit)?,
        draftItemId: String?,
        baseItemRev: Long?,
        /** [ItemEngine.save]'s: told when the put is handed to the queue. */
        onQueued: (() -> Unit)? = null,
        /** [ItemEngine.save]'s: the change id the put goes under; null, a fresh one. */
        mutationId: String? = null,
        /** [ItemEngine.save]'s: the save counts only once the server took it; nothing waits in a queue for it. */
        mustReachServer: Boolean = false,
    ): ItemResult<SavedItem>
    suspend fun remove(itemId: String): ItemResult<Written>

    /** [ItemEngine.sealedPut]; a source without the engine's seal seals nothing. */
    fun sealedPut(mutationId: String, itemId: String, doc: ItemDoc, vaultId: String, baseItemRev: Long, isNew: Boolean, top: Long? = null): ItemResult<io.silencelen.andvari.core.model.wire.Mutation> =
        ItemResult.Failed(io.silencelen.andvari.core.client.items.ItemFailure.NotAllowed(io.silencelen.andvari.core.client.items.ItemRefusal.VAULT_NOT_OPEN))
    suspend fun uploadEncryptedAttachment(attachmentId: String, itemId: String, vaultId: String, sealed: ByteArray): ItemResult<Unit>
    suspend fun downloadAttachment(ref: AttachmentRef): ItemResult<ByteArray>
    suspend fun itemVersions(itemId: String, vaultId: String): ItemResult<List<DecryptedItemVersion>>

    /**
     * [ItemEngine.openItemVersion]: the archived version [rev] of [itemId] whole for one use, where [itemVersions] may
     * hand back closed forms; null when it is not held.
     */
    fun openItemVersion(itemId: String, vaultId: String, rev: Long): ItemDoc?

    /**
     * [ItemEngine.versionDocForRestore]: the version with every file ref the server still holds (each other one is
     * checked before the put); throws [io.silencelen.andvari.core.client.items.VersionRestoreStopped] when that cannot
     * be told, and nothing is sent.
     */
    suspend fun versionDocForRestore(itemId: String, version: ItemDoc): ItemDoc
    suspend fun deletedItems(): ItemResult<List<DeletedItemView>>
    /**
     * A trash row's document whole for a restore: read when the trash's opening did not ([DeletedItemView.notRead]), and
     * opened again when the row holds a closed form.
     */
    suspend fun deletedItemDoc(row: DeletedItemView): ItemResult<ItemDoc?>
    suspend fun restoreDeleted(itemId: String, vaultId: String, doc: ItemDoc): ItemResult<Unit>

    /** [ItemEngine.keptDeletedFilesLeftOut]: the files the last [restoreDeleted] left out; a source that leaves none out, 0. */
    val keptDeletedFilesLeftOut: Int get() = 0

    /** [ItemEngine.trashFilesLeftOut] and [ItemEngine.trashFilesNamed] of the last [restoreDeleted]; a source that leaves none out, 0. */
    val trashFilesLeftOut: Int get() = 0
    val trashFilesNamed: Int get() = 0
    suspend fun purgeDeleted(itemId: String, vaultId: String): ItemResult<Unit>
    /** Trash actions answered as done, kept for the next whole read of the trash where the account's data is kept. */
    fun recordTrashAction(done: TrashActionDone)
    fun trashActionsDone(): List<TrashActionDone>
    fun clearTrashActionsDone()
    /** The app interface's mark on a vault closed for writing ([ItemEngine.markClosedForWriting]); null clears it. */
    fun markClosedForWriting(vaultId: String, reason: VaultClosedReason?)
    fun closedForWriting(vaultId: String): VaultClosedReason?
    suspend fun deletedVaults(): ItemResult<List<DeletedVault>>
    fun planMove(itemId: String, targetVaultId: String, deleteSource: Boolean): ItemResult<MovePlan>
    suspend fun runMove(plan: MovePlan, onProgress: ((done: Int, total: Int) -> Unit)?, finalSync: Boolean): ItemResult<Unit>
    suspend fun rescueToPersonal(vaultId: String, onProgress: ((done: Int, total: Int) -> Unit)?): ItemResult<Int>
    suspend fun rescueHeldToPersonal(vaultId: String, onProgress: ((done: Int, total: Int) -> Unit)?): ItemResult<HeldRescue>
    /** [ItemEngine.heldDocsToBring]. */
    fun heldDocsToBring(fromVaultId: String, targetVaultId: String, picks: List<HeldPick>): List<ItemDoc>
    /** [ItemEngine.bringHeldInto]. */
    suspend fun bringHeldInto(
        fromVaultId: String,
        targetVaultId: String,
        picks: List<HeldPick>,
        onMade: (HeldCopied) -> Unit,
        onProgress: ((done: Int, total: Int) -> Unit)?,
        onDeleted: (io.silencelen.andvari.core.client.items.HeldDeleted) -> Unit,
    ): ItemResult<List<HeldCopied>>
    fun heldVaults(): List<HeldVaultView>
    fun heldItems(vaultId: String): List<VaultItem>
    /**
     * [ItemEngine.openHeldItem]: one held item whole, for one use, where [heldItems] may hold closed forms. A source that
     * holds whole documents answers from [heldItems].
     */
    fun openHeldItem(vaultId: String, itemId: String): VaultItem? = heldItems(vaultId).firstOrNull { it.itemId == itemId }
    /** [ItemEngine.heldDocsToRescue]; a source with no parked changes and no record of copies made copies its held items. */
    fun heldDocsToRescue(vaultId: String): List<ItemDoc> = heldItems(vaultId).map { it.doc }
    /** [ItemEngine.vaultDeleted]; a source without the engine's log knows of no deletion. */
    fun vaultDeleted(vaultId: String): Boolean = false
    fun removeFromDevice(vaultId: String): ItemResult<Unit>
    suspend fun renameVault(vaultId: String, newName: String): ItemResult<Unit>
    fun envelopes(): List<SyncItem>
    suspend fun breachRange(prefix: String): ItemResult<String>
    fun importProjections(vaultId: String?): ItemResult<CsvImport.ImportProjections>
    /**
     * [onStopped]: what an import that did not land whole came to, heard before the failure is answered. [onAnswered]:
     * once every batch was answered, the ids of the planned items the server did not take; the import's own report names
     * them, so they raise no notice of their own ([io.silencelen.andvari.core.client.items.ItemEngine.importAll]).
     */
    suspend fun importAll(
        items: List<CsvImport.PlannedItem>,
        onProgress: ((done: Int, total: Int) -> Unit)?,
        vaultId: String?,
        onAnswered: (refused: Set<String>) -> Unit,
        onStopped: (io.silencelen.andvari.core.client.items.ImportStopped) -> Unit,
    ): ItemResult<Unit>

    // ---- the account's own use and limits (spec 03 §14.4) ----
    fun quota(): QuotaUse?
    suspend fun roomFor(size: CopySize): ItemResult<QuotaRoom>
    fun importSize(items: List<CsvImport.PlannedItem>): CopySize
    fun copySize(docs: List<ItemDoc>, fileMaxBytes: Long, newVaultName: String?): CopySize
}

/** [ContentSource] over the item engine of the new session. */
internal class EngineContentSource(private val engine: ItemEngine) : ContentSource {
    override val halted: Boolean get() = engine.halted
    override val restoredStop: Boolean get() = engine.stoppedAtJump
    override val personalVaultId: String? get() = engine.personalVaultId
    override suspend fun hydrate() = engine.hydrate()
    override fun items(): List<VaultItem> = engine.items()
    override fun item(itemId: String): VaultItem? = engine.item(itemId)
    override fun open(itemId: String): VaultItem? = engine.open(itemId)
    override fun pendingSyncItemIds(): Set<String> = engine.pendingSyncItemIds()
    override fun refusedChanges(): List<VaultItem> = engine.refusedChanges()
    override fun keptRefusedChanges(): List<VaultItem> = engine.keptRefusedChanges()
    override fun openRefusedChanges(): List<VaultItem> = engine.openRefusedChanges()
    override fun openKeptRefusedChanges(): List<VaultItem> = engine.openKeptRefusedChanges()
    override fun queueRowsOf(itemId: String): List<io.silencelen.andvari.core.client.items.QueueRow> = engine.queueRowsOf(itemId)
    override fun takeRefusedForGood(): Map<String, io.silencelen.andvari.core.client.items.ItemFailure> = engine.takeRefusedForGood()
    override var beforeDrain: io.silencelen.andvari.core.client.items.BeforeDrain?
        get() = engine.beforeDrain
        set(value) { engine.beforeDrain = value }
    override var sealedAgainWatch: ((from: String, to: String) -> Unit)?
        get() = engine.sealedAgainWatch
        set(value) { engine.sealedAgainWatch = value }
    override fun vaults(): List<VaultView> = engine.vaults()
    override fun notices(): List<ItemNotice> = engine.notices()
    override fun dismissNotice(id: String) = engine.dismissNotice(id)
    override fun sayAgain(notices: List<ItemNotice>) = engine.sayAgain(notices)
    override suspend fun sync(): ItemResult<SyncReport> = engine.sync()
    override suspend fun save(
        itemId: String?,
        doc: ItemDoc,
        vaultId: String?,
        uploads: List<NewAttachment>,
        onProgress: ((done: Int, total: Int) -> Unit)?,
        draftItemId: String?,
        baseItemRev: Long?,
        onQueued: (() -> Unit)?,
        mutationId: String?,
        mustReachServer: Boolean,
    ): ItemResult<SavedItem> = engine.save(itemId, doc, vaultId, uploads, onProgress, draftItemId, baseItemRev, onQueued, mutationId, mustReachServer)
    override suspend fun remove(itemId: String): ItemResult<Written> = engine.remove(itemId)
    override fun sealedPut(mutationId: String, itemId: String, doc: ItemDoc, vaultId: String, baseItemRev: Long, isNew: Boolean, top: Long?) =
        engine.sealedPut(mutationId, itemId, doc, vaultId, baseItemRev, isNew, top)
    override suspend fun uploadEncryptedAttachment(attachmentId: String, itemId: String, vaultId: String, sealed: ByteArray): ItemResult<Unit> =
        engine.uploadEncryptedAttachment(attachmentId, itemId, vaultId, sealed)
    override suspend fun downloadAttachment(ref: AttachmentRef): ItemResult<ByteArray> = engine.downloadAttachment(ref)
    override suspend fun itemVersions(itemId: String, vaultId: String): ItemResult<List<DecryptedItemVersion>> = engine.itemVersions(itemId, vaultId)
    override fun openItemVersion(itemId: String, vaultId: String, rev: Long): ItemDoc? = engine.openItemVersion(itemId, vaultId, rev)
    override suspend fun versionDocForRestore(itemId: String, version: ItemDoc): ItemDoc = engine.versionDocForRestore(itemId, version)
    override suspend fun deletedItems(): ItemResult<List<DeletedItemView>> = engine.deletedItems()
    override suspend fun deletedItemDoc(row: DeletedItemView): ItemResult<ItemDoc?> = engine.deletedItemDoc(row.itemId, row.vaultId, row.deletedAt)
    override suspend fun restoreDeleted(itemId: String, vaultId: String, doc: ItemDoc): ItemResult<Unit> = engine.restoreDeleted(itemId, vaultId, doc)
    override val keptDeletedFilesLeftOut: Int get() = engine.keptDeletedFilesLeftOut
    override val trashFilesLeftOut: Int get() = engine.trashFilesLeftOut
    override val trashFilesNamed: Int get() = engine.trashFilesNamed
    override suspend fun purgeDeleted(itemId: String, vaultId: String): ItemResult<Unit> = engine.purgeDeleted(itemId, vaultId)
    override fun recordTrashAction(done: TrashActionDone) = engine.recordTrashAction(done)
    override fun trashActionsDone(): List<TrashActionDone> = engine.trashActionsDone()
    override fun clearTrashActionsDone() = engine.clearTrashActionsDone()
    override fun markClosedForWriting(vaultId: String, reason: VaultClosedReason?) = engine.markClosedForWriting(vaultId, reason)
    override fun closedForWriting(vaultId: String): VaultClosedReason? = engine.closedForWriting(vaultId)
    override suspend fun deletedVaults(): ItemResult<List<DeletedVault>> = engine.deletedVaults()
    override fun planMove(itemId: String, targetVaultId: String, deleteSource: Boolean): ItemResult<MovePlan> = engine.planMove(itemId, targetVaultId, deleteSource)
    override suspend fun runMove(plan: MovePlan, onProgress: ((done: Int, total: Int) -> Unit)?, finalSync: Boolean): ItemResult<Unit> =
        engine.runMove(plan, onProgress, finalSync)
    override suspend fun rescueToPersonal(vaultId: String, onProgress: ((done: Int, total: Int) -> Unit)?): ItemResult<Int> = engine.rescueToPersonal(vaultId, onProgress)
    override suspend fun rescueHeldToPersonal(vaultId: String, onProgress: ((done: Int, total: Int) -> Unit)?): ItemResult<HeldRescue> =
        engine.rescueHeldToPersonal(vaultId, onProgress)
    override fun heldDocsToBring(fromVaultId: String, targetVaultId: String, picks: List<HeldPick>): List<ItemDoc> =
        engine.heldDocsToBring(fromVaultId, targetVaultId, picks)
    override suspend fun bringHeldInto(
        fromVaultId: String,
        targetVaultId: String,
        picks: List<HeldPick>,
        onMade: (HeldCopied) -> Unit,
        onProgress: ((done: Int, total: Int) -> Unit)?,
        onDeleted: (io.silencelen.andvari.core.client.items.HeldDeleted) -> Unit,
    ): ItemResult<List<HeldCopied>> = engine.bringHeldInto(fromVaultId, targetVaultId, picks, onMade, onProgress, onDeleted)
    override fun heldVaults(): List<HeldVaultView> = engine.heldVaults()
    override fun heldItems(vaultId: String): List<VaultItem> = engine.heldItems(vaultId)
    override fun openHeldItem(vaultId: String, itemId: String): VaultItem? = engine.openHeldItem(vaultId, itemId)
    override fun heldDocsToRescue(vaultId: String): List<ItemDoc> = engine.heldDocsToRescue(vaultId)
    override fun vaultDeleted(vaultId: String): Boolean = engine.vaultDeleted(vaultId)
    override fun removeFromDevice(vaultId: String): ItemResult<Unit> = engine.removeFromDevice(vaultId)
    override suspend fun renameVault(vaultId: String, newName: String): ItemResult<Unit> = engine.renameVault(vaultId, newName)
    override fun envelopes(): List<SyncItem> = engine.envelopes()
    override suspend fun breachRange(prefix: String): ItemResult<String> = engine.breachRange(prefix)
    override fun importProjections(vaultId: String?): ItemResult<CsvImport.ImportProjections> = engine.importProjections(vaultId)
    override suspend fun importAll(
        items: List<CsvImport.PlannedItem>,
        onProgress: ((done: Int, total: Int) -> Unit)?,
        vaultId: String?,
        onAnswered: (refused: Set<String>) -> Unit,
        onStopped: (io.silencelen.andvari.core.client.items.ImportStopped) -> Unit,
    ): ItemResult<Unit> = engine.importAll(items, onProgress, vaultId, onStopped, onAnswered)
    override fun quota(): QuotaUse? = engine.quota()
    override suspend fun roomFor(size: CopySize): ItemResult<QuotaRoom> = engine.roomFor(size)
    override fun importSize(items: List<CsvImport.PlannedItem>): CopySize = engine.importSize(items)
    override fun copySize(docs: List<ItemDoc>, fileMaxBytes: Long, newVaultName: String?): CopySize = engine.copySize(docs, fileMaxBytes, newVaultName)
}
