package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.ItemClosed
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import io.silencelen.andvari.core.model.wire.ItemUpload
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.SyncGrant
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncLogHead
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.trust.TrustGrammar

/** One vault in the holding area (spec 02 §10.6): ciphertext rows and the writes parked with them, never a name or a key. */
class HeldVault(
    val vault: SyncVault,
    val grant: SyncGrant?,
    val items: List<SyncItem>,
    /** A [VaultDeparture.code]. */
    val reason: String,
    val parked: List<Mutation>,
    val expungeAt: Long,
)

/**
 * [ItemEngine]'s view of the offline cache (spec 02 §8) in the `core/model/wire` row types. [VaultCache] and its
 * SQLite implementation are reused as they are; they are still typed over the pre-overhaul `core/model/Wire.kt` rows,
 * whose item, grant and mutation shapes are field-for-field the new ones, so this class is the one place the two meet.
 * When `Wire.kt` goes, [VaultCache] takes the new row types and this adapter becomes a pass-through.
 *
 * The one thing the old vault row cannot carry is the served log head: it is kept beside the row in the cache's
 * client state (`vault.loghead.<vaultId>`), which shares the pull's transaction.
 */
internal class ItemStore(val cache: VaultCache) {
    val durable: Boolean get() = cache.durable

    fun cursor(): Long = cache.cursor()

    /** The cursor as kept: 0 where none is kept, null where what is kept cannot be read ([VaultCache.cursorRead]). */
    fun cursorRead(): Long? = cache.cursorRead()
    fun setCursor(rev: Long) = cache.setCursor(rev)

    /**
     * The cache keeps [item] in its closed form only ([ItemClosed]): the whole document is opened per use from [row].
     */
    fun upsertItem(row: SyncItem, item: VaultItem?) =
        cache.upsertItem(row.cached(), item?.let { ItemClosed.close(it.doc).let { c -> if (c === it.doc) it else it.copy(doc = c) } })
    fun deleteItem(itemId: String) = cache.deleteItem(itemId)
    fun allItems(): List<VaultItem> = cache.allItems()
    fun getItem(itemId: String): VaultItem? = cache.getItem(itemId)
    fun envelopes(): List<SyncItem> = cache.envelopes().map { it.wire() }
    fun envelope(itemId: String): SyncItem? = cache.envelope(itemId)?.wire()

    // ---- the per-item counter's kept rows ([ItemCounter]; the marks themselves are read through it) ----

    /** The row of [itemId] set aside below its mark with nothing held ([VaultCache.itemAside]). */
    fun aside(itemId: String): SyncItem? = cache.itemAside(itemId)?.wire()
    fun setAside(row: SyncItem) = cache.setItemAside(row.itemId, row.cached())
    fun asideRows(): List<SyncItem> = cache.itemsAside().map { it.wire() }

    /** The live row of [itemId] kept deleted ([VaultCache.itemKeptDeleted]). */
    fun keptDeleted(itemId: String): SyncItem? = cache.itemKeptDeleted(itemId)?.wire()
    fun setKeptDeleted(row: SyncItem) = cache.setItemKeptDeleted(row.itemId, row.cached())
    fun dropKeptDeleted(itemId: String) = cache.setItemKeptDeleted(itemId, null)
    fun keptDeletedRows(): List<SyncItem> = cache.itemsKeptDeleted().map { it.wire() }

    /** The first held version a conflict copy of [itemId] is made from, in kept order ([VaultCache.itemCopySource]). */
    fun copySource(itemId: String): SyncItem? = cache.itemCopySource(itemId)?.wire()

    /** Every source of [itemId] dropped, every version ([VaultCache.setItemCopySource]); [row], where given, is then its one source. */
    fun setCopySource(itemId: String, row: SyncItem?) = cache.setItemCopySource(itemId, row?.cached())

    /**
     * [row] kept as a copy source of its own under its mark id [markId], beside the item's other sources; the item's
     * records of versions not in [keep] go with that ([VaultCache.setNewItemCopySource]).
     */
    fun setNewCopySource(itemId: String, markId: String, row: SyncItem, keep: Set<String>) = cache.setNewItemCopySource(itemId, markId, row.cached(), keep)
    fun copySources(): List<SyncItem> = cache.itemCopySources().map { it.wire() }

    /** A conflict copy source as kept ([VaultCache.itemCopySourcesKept]): [row] under [key]. */
    class KeptSource(val key: String, val row: SyncItem)

    /** Every conflict copy source kept, with its key, in kept order ([VaultCache.itemCopySourcesKept]). */
    fun keptCopySources(): List<KeptSource> = cache.itemCopySourcesKept().map { KeptSource(it.key, it.row.wire()) }

    /** The row of [itemId] served while it could not be judged, waiting for its vault to read ([VaultCache.itemUnjudged]). */
    fun unjudged(itemId: String): SyncItem? = cache.itemUnjudged(itemId)?.wire()
    fun setUnjudged(itemId: String, row: SyncItem?) = cache.setItemUnjudged(itemId, row?.cached())
    fun unjudgedRows(): List<SyncItem> = cache.itemsUnjudged().map { it.wire() }

    /**
     * The flagged rows a pull replaced while their vault did not read ([VaultCache.itemsReplacedFlagged]): each kept under
     * its own revision, beside the item's other rows, and dropped on its own.
     */
    fun setReplacedFlagged(itemId: String, row: SyncItem) = cache.setItemReplacedFlagged(itemId, row.cached())
    fun dropReplacedFlagged(itemId: String, rev: Long) = cache.dropItemReplacedFlagged(itemId, rev)
    fun replacedFlaggedRows(): List<SyncItem> = cache.itemsReplacedFlagged().map { it.wire() }

    fun upsertGrant(grant: SyncGrant) = cache.upsertGrant(grant.cached())
    fun grants(): List<SyncGrant> = cache.grants().map { it.wire() }

    fun upsertVault(vault: SyncVault) {
        cache.upsertVault(WireVault(vault.vaultId, vault.type, vault.rev, vault.metaBlob, vault.createdAt))
        cache.setClientState(LOG_HEAD_PREFIX + vault.vaultId, vault.logHead?.let { "${it.seq}:${it.hash}" })
    }

    fun vaults(): List<SyncVault> = cache.vaults().map { it.wire(servedHead(it.vaultId)) }
    fun vault(vaultId: String): SyncVault? = cache.vaults().firstOrNull { it.vaultId == vaultId }?.let { it.wire(servedHead(vaultId)) }

    private fun servedHead(vaultId: String): SyncLogHead? = cache.clientState(LOG_HEAD_PREFIX + vaultId)?.let { text ->
        val seq = text.substringBefore(':').toLongOrNull() ?: return@let null
        SyncLogHead(seq, text.substringAfter(':'))
    }

    /** Drop a vault's rows from the live view: its grant, its vault row, its items, the trash's kept envelopes and its rows waiting to be judged. */
    fun dropVault(vaultId: String) {
        cache.dropVault(vaultId)
        cache.dropItemsUnjudgedIn(vaultId)
        cache.setClientState(LOG_HEAD_PREFIX + vaultId, null)
        forgetTrashedIn(vaultId)
    }

    // ---- the trash's kept envelopes ----
    // When a tombstone is applied, the last envelope this device held of the item (ciphertext, as the cache held it) is
    // kept in the client state, so the trash's row opens from it with no call. They share the pull's transaction, survive
    // a restart and a resync's [clear], and go with the cache when the account leaves the device. At most
    // [TRASH_KEEP_MAX], the oldest kept dropped first; pruned against every whole read of the trash.

    /**
     * Keep [rows] (live envelopes being tombstoned) for the trash; a newer one of the same item replaces the older. The
     * envelope of an item this device keeps deleted while the server holds a live row of it ([VaultCache.itemKeptDeleted])
     * is never pruned by the cap and does not count toward it: its trash row opens from it, and without it that row would
     * open the older live row instead of the version deleted here.
     */
    fun keepTrashed(rows: List<SyncItem>) {
        val keep = rows.filter { !it.deleted && it.blob != null }
        if (keep.isEmpty()) return
        val newIds = keep.mapTo(LinkedHashSet()) { it.itemId }
        val ids = trashedIds().filterNot { it in newIds } + newIds
        val pruned: Set<String> = if (ids.size <= TRASH_KEEP_MAX) {
            emptySet()
        } else {
            val keptDeleted = cache.itemsKeptDeleted().mapTo(HashSet()) { it.itemId }
            val prunable = ids.filter { it !in keptDeleted }
            val over = prunable.size - TRASH_KEEP_MAX
            if (over > 0) prunable.take(over).toHashSet() else emptySet()
        }
        for (id in pruned) cache.setClientState(TRASH_PREFIX + id, null)
        for (row in keep) cache.setClientState(TRASH_PREFIX + row.itemId, trashJson.encodeToString(WireItem.serializer(), row.cached()))
        setTrashedIds(if (pruned.isEmpty()) ids else ids.filterNot { it in pruned })
    }

    /** The envelope kept of [itemId] when it was tombstoned here; null when none (never held, dropped, or unreadable). */
    fun trashed(itemId: String): SyncItem? = cache.clientState(TRASH_PREFIX + itemId)?.let {
        runCatching { trashJson.decodeFromString(WireItem.serializer(), it) }.getOrNull()?.wire()
    }

    /** The items whose envelope is kept, oldest kept first. */
    fun trashedIds(): List<String> = cache.clientState(TRASH_INDEX)?.split(',')?.filter { it.isNotEmpty() }.orEmpty()

    /** Remove the kept envelopes of [itemIds]. */
    fun forgetTrashed(itemIds: Collection<String>) {
        if (itemIds.isEmpty()) return
        val gone = itemIds.toHashSet()
        val ids = trashedIds()
        if (ids.none { it in gone }) return
        for (id in ids) if (id in gone) cache.setClientState(TRASH_PREFIX + id, null)
        setTrashedIds(ids.filterNot { it in gone })
    }

    /** Remove every kept envelope of [vaultId] (and any that no longer reads as an envelope). */
    fun forgetTrashedIn(vaultId: String) {
        forgetTrashed(trashedIds().filter { id -> trashed(id)?.vaultId.let { it == null || it == vaultId } })
    }

    private fun setTrashedIds(ids: List<String>) = cache.setClientState(TRASH_INDEX, ids.joinToString(",").ifEmpty { null })

    // ---- trash actions the server answered as done, kept until the next whole read of the trash checks them ----
    // Ids, a flag, the server's deletion time and whether the device saw the item live: no name, nothing secret.

    /** Add [done], replacing an earlier record of the same item; at most [TRASH_DONE_MAX], the oldest dropped first. */
    fun recordTrashDone(done: TrashActionDone) {
        val all = trashDone().filterNot { it.itemId == done.itemId } + done
        setTrashDone(all.takeLast(TRASH_DONE_MAX))
    }

    /** What [recordTrashDone] kept, oldest first; a line that does not read is dropped. */
    fun trashDone(): List<TrashActionDone> = cache.clientState(TRASH_DONE)?.split(',')?.mapNotNull { line ->
        val p = line.split(';')
        val deletedAt = p.getOrNull(2)?.toLongOrNull()
        if (p.size != 4 || !TrustGrammar.isUuid(p[0]) || deletedAt == null) null
        else TrashActionDone(p[0], restored = p[1] == "r", deletedAt = deletedAt, seenLive = p[3] == "1")
    }.orEmpty()

    fun clearTrashDone() = cache.setClientState(TRASH_DONE, null)

    // ---- vaults the app interface closed for writing: vault id and reason, nothing secret ----

    /** Every vault closed for writing here, with its reason; an entry that does not read is dropped. */
    fun writeClosed(): Map<String, VaultClosedReason> = cache.clientState(WRITE_CLOSED)?.split(',')?.mapNotNull { e ->
        val id = e.substringBefore(':')
        val reason = VaultClosedReason.entries.firstOrNull { it.name == e.substringAfter(':', "") }
        if (TrustGrammar.isUuid(id) && reason != null) id to reason else null
    }?.toMap().orEmpty()

    fun setWriteClosed(marks: Map<String, VaultClosedReason>) =
        cache.setClientState(WRITE_CLOSED, marks.entries.joinToString(",") { "${it.key}:${it.value.name}" }.ifEmpty { null })

    private fun setTrashDone(all: List<TrashActionDone>) = cache.setClientState(
        TRASH_DONE,
        all.joinToString(",") { "${it.itemId};${if (it.restored) "r" else "p"};${it.deletedAt};${if (it.seenLive) "1" else "0"}" }.ifEmpty { null },
    )

    /** Wipe rows and cursor for a resync; the queue, the holding area, the item homes and the client state stay. */
    fun clear() = cache.clear()
    fun atomically(block: () -> Unit) = cache.atomically(block)
    fun evictDecrypted() = cache.evictDecrypted()
    fun close() = cache.close()

    fun enqueue(m: Mutation) = cache.enqueue(m.cached())
    fun pending(): List<Mutation> = cache.pending().map { it.wire() }
    fun dequeue(mutationId: String) = cache.dequeue(mutationId)
    fun dropPending(vaultId: String) = cache.dropPending(vaultId)
    fun markStagedDenied(mutationId: String) = cache.markStagedDenied(mutationId)
    fun stagedDenied(): List<Mutation> = cache.stagedDenied().map { it.wire() }
    fun queueInOrder(): List<Pair<Mutation, Boolean>> = cache.queueInOrder().map { (m, staged) -> m.wire() to staged }

    /**
     * The set-aside rows ([markStagedDenied]) that the server refused for good and that are kept, never judged again and
     * never sent again: their mutation ids. Client state, so it shares the queue's transaction and survives a restart;
     * an id that is no longer set aside in the queue is not one of them.
     */
    fun keptRefused(): Set<String> {
        val ids = cache.clientState(KEPT_REFUSED)?.split(',')?.filterTo(LinkedHashSet()) { it.isNotEmpty() }.orEmpty()
        if (ids.isEmpty()) return ids
        val setAside = cache.stagedDenied().mapTo(HashSet()) { it.mutationId }
        return ids.filterTo(LinkedHashSet()) { it in setAside }
    }

    fun setKeptRefused(mutationIds: Collection<String>) =
        cache.setClientState(KEPT_REFUSED, mutationIds.joinToString(",").ifEmpty { null })

    fun putHeld(h: HeldVault) = cache.putHeld(
        HeldVaultRecord(
            vault = WireVault(h.vault.vaultId, h.vault.type, h.vault.rev, h.vault.metaBlob, h.vault.createdAt), grant = h.grant?.cached(),
            items = h.items.map { it.cached() }, reason = h.reason, verified = true, purgeAt = null, deleteId = null,
            parked = h.parked.map { it.cached() }, expungeAt = h.expungeAt,
        ),
    )

    fun getHeld(vaultId: String): HeldVault? = cache.getHeld(vaultId)?.wire()
    fun heldVaults(): List<HeldVault> = cache.heldVaults().map { it.wire() }

    /**
     * Take [mutationIds] out of the parked list of [vaultId]'s held record ([VaultCache.dropParked]), a record
     * [heldVaults] does not show included (the held store's snapshot of a vault kept in place, taken away).
     */
    fun dropParked(vaultId: String, mutationIds: Set<String>) = cache.dropParked(vaultId, mutationIds)

    /**
     * Take [itemId] out of the items of [vaultId]'s held record kept in place ([VaultCache.dropInPlaceItem]): the held
     * store's snapshot of a vault kept in place, taken away, which [heldVaults] does not show. The pull calls it for each
     * deletion it is served, so that snapshot never brings the deleted item's row back after a process end. A person's
     * parked put of the item stays parked, and goes as on the live road once the vault is put back.
     */
    fun dropInPlaceItem(vaultId: String, itemId: String) = cache.dropInPlaceItem(vaultId, itemId)

    /**
     * [vaultId]'s held copy keeps, of its parked changes, only those named in [mutationIds], and none of its items (they
     * came back); the rest of its record (its day, its proof, its record of served deletions) stays as it was.
     */
    fun keepParkedOnly(vaultId: String, mutationIds: Set<String>) {
        val r = cache.getHeld(vaultId) ?: return
        cache.putHeld(r.copy(items = emptyList(), parked = r.parked.filter { it.mutationId in mutationIds }))
        markParkedOnly(vaultId)
    }

    /** [vaultId]'s held record is kept only for its parked changes while the vault is live again ([parkedOnly]). */
    fun markParkedOnly(vaultId: String) = cache.setClientState(HELD_PARKED_ONLY_PREFIX + vaultId, "1")

    /** [vaultId] is held again as a whole (it left once more): its record is no longer kept only for parked changes. */
    fun clearParkedOnly(vaultId: String) {
        if (cache.clientState(HELD_PARKED_ONLY_PREFIX + vaultId) != null) cache.setClientState(HELD_PARKED_ONLY_PREFIX + vaultId, null)
    }

    /** [parkedOnlyIn] this store's cache. */
    fun parkedOnly(vaultId: String): Boolean = parkedOnlyIn(cache, vaultId)

    /**
     * [vaultId]'s held copy, unless its record is kept only for changes parked for items the server deleted while the
     * vault is live again ([parkedOnly]): then null, and the vault is read as the live vault it is.
     */
    fun heldNow(vaultId: String): HeldVault? = getHeld(vaultId)?.takeIf { !parkedOnly(vaultId) }

    /**
     * Remove [vaultId]'s held copy, and with it its record of served deletions ([heldDeleted]), of copies made
     * ([heldCopied]), its mark to open again ([HELD_REOPENS_PREFIX]) and its mark of a record kept only for parked changes.
     */
    fun removeHeld(vaultId: String) {
        cache.removeHeld(vaultId)
        setHeldDeleted(vaultId, emptyList())
        setHeldCopied(vaultId, null)
        cache.setClientState(HELD_REOPENS_PREFIX + vaultId, null)
        clearParkedOnly(vaultId)
    }

    // ---- the items of a held copy already copied into the personal vault ----
    // For [vaultId]'s held copy: each item whose copy into the personal vault was confirmed, with the id of that copy, and
    // each item whose deletion a copy carried (no copy id), under the holding they were made in ([HeldCopies.holding]).
    // Ids only, nothing secret. In the client state, written in the same transaction as the held copy's parked changes,
    // so they survive a restart; they go with the copy ([removeHeld]) and a new copy starts without them.

    /** The record; an entry that is not an item id (with a copy id or none) is dropped. */
    fun heldCopied(vaultId: String): HeldCopies? {
        val raw = cache.clientState(HELD_COPIED_PREFIX + vaultId) ?: return null
        val copies = LinkedHashMap<String, String>()
        for (entry in raw.substringAfter(';', "").split(',')) {
            val itemId = entry.substringBefore('=')
            val copyId = entry.substringAfter('=', "")
            if (TrustGrammar.isUuid(itemId) && (copyId.isEmpty() || TrustGrammar.isUuid(copyId))) copies[itemId] = copyId
        }
        return HeldCopies(raw.substringBefore(';'), copies)
    }

    fun setHeldCopied(vaultId: String, record: HeldCopies?) = cache.setClientState(
        HELD_COPIED_PREFIX + vaultId,
        record?.let { r -> r.holding + ";" + r.copies.entries.joinToString(",") { "${it.key}=${it.value}" } },
    )

    /**
     * What rescues of a held copy saved during one [holding] (a [VaultDeparture.code]): each saved item's id with the id
     * of its copy in the personal vault, or an empty id where the rescue carried the item's deletion and made no copy.
     */
    class HeldCopies(val holding: String, val copies: Map<String, String>)

    // ---- the deletions served for a held copy's items (spec 02 §10.6) ----
    // The ids of items of [vaultId]'s held copy whose deletion a pull served while the copy was held, each taken out again
    // when a live row of the item is served. Ids only, nothing secret. In the client state, so they share the pull's
    // transaction and survive a restart and a resync's [clear]; they go with the copy ([removeHeld]). The copy itself
    // keeps every item; only putting the vault back leaves these out.

    /** The recorded ids; an entry that is no id is dropped. */
    fun heldDeleted(vaultId: String): Set<String> =
        cache.clientState(HELD_DELETED_PREFIX + vaultId)?.split(',')?.filterTo(LinkedHashSet()) { TrustGrammar.isUuid(it) }.orEmpty()

    fun setHeldDeleted(vaultId: String, itemIds: Collection<String>) =
        cache.setClientState(HELD_DELETED_PREFIX + vaultId, itemIds.joinToString(",").ifEmpty { null })

    fun itemHome(itemId: String): String? = cache.itemHome(itemId)
    fun setItemHome(itemId: String, vaultId: String) = cache.setItemHome(itemId, vaultId)
    fun quarantined(): List<SyncItem> = cache.quarantined().map { it.wire() }
    fun quarantine(row: SyncItem) = cache.quarantine(row.cached())

    private fun HeldVaultRecord.wire() = HeldVault(vault.wire(null), grant?.wire(), items.map { it.wire() }, reason, parked.map { it.wire() }, expungeAt)

    private fun SyncItem.cached() = WireItem(itemId, vaultId, rev, createdAt, updatedAt, deleted, conflict, formatVersion, attachmentIds, blob)
    private fun WireItem.wire() = SyncItem(itemId, vaultId, rev, createdAt, updatedAt, deleted, conflict, formatVersion, attachmentIds, blob)
    private fun SyncGrant.cached() = WireGrant(vaultId, userId, role, wrappedVk, rev, null, signedGrant)
    private fun WireGrant.wire() = SyncGrant(vaultId, userId, role, wrappedVk, rev, signedGrant)
    private fun WireVault.wire(head: SyncLogHead?) = SyncVault(vaultId, type, rev, metaBlob, createdAt, head)
    private fun Mutation.cached() = io.silencelen.andvari.core.model.Mutation(
        mutationId, op, itemId, vaultId, baseItemRev, item?.let { io.silencelen.andvari.core.model.ItemUpload(it.formatVersion, it.attachmentIds, it.blob) },
    )
    private fun io.silencelen.andvari.core.model.Mutation.wire() =
        Mutation(mutationId, op, itemId, vaultId, baseItemRev, item?.let { ItemUpload(it.formatVersion, it.attachmentIds, it.blob) })

    /**
     * The server took [vaultId] away with no verified reason (spec 03 §4): a denial staged meanwhile is replayed when
     * the vault comes back, never judged final. Client state, so it survives a restart with the staged rows.
     */
    fun setTakenAway(vaultId: String, on: Boolean) = cache.setClientState(TAKEN_AWAY_PREFIX + vaultId, if (on) "1" else null)
    fun takenAway(vaultId: String): Boolean = cache.clientState(TAKEN_AWAY_PREFIX + vaultId) == "1"

    // ---- the stop at a jump of the server's change counter ----

    /**
     * The mark of a copy that stopped at a jump of the server's counter: the device's cursor and the number served, as
     * "cursor served"; null when this copy never stopped. Client state, so it shares the cache's transaction, survives a
     * restart and a resync's [clear], and goes with the cache when the copy is deleted. Nothing clears it otherwise. Two
     * numbers only.
     */
    fun restoredStop(): String? = cache.clientState(RESTORED_STOP)
    fun setRestoredStop(cursor: Long, served: Long) = cache.setClientState(RESTORED_STOP, "$cursor $served")

    // ---- conflict copies of items with files, and the bodies of a save's own uploads, kept at rest ----
    // Each a record the engine sealed with the account's local seal (VaultKeySource.sealLocal), base64, one entry per
    // thing so that no one value holds more than one file. Client state: they share the cache's transaction, survive a
    // restart and a resync's [clear], and go with the cache when the account leaves this device.

    /**
     * One kept conflict-copy job as stored: its copy id, the [owner] account named in the clear beside its seal (null on a
     * record that names none, kept before owners were named), and the sealed record.
     */
    class ConflictJobRecord(val copyId: String, val owner: String?, val text: String)

    /** Every kept conflict-copy job, of every owner, as stored. */
    fun conflictJobRecords(): List<ConflictJobRecord> = cache.clientStates(CC_JOB_PREFIX).map { (key, text) ->
        val rest = key.removePrefix(CC_JOB_PREFIX)
        ConflictJobRecord(rest.substringBefore(OWNER_MARK), ownerOf(rest), text)
    }

    fun setConflictJobRecord(copyId: String, owner: String, record: String?) = cache.setClientState(jobKey(copyId, owner), record)

    /**
     * Whether the job record of [copyId] kept for [owner] is a held-newer copy's ([ConflictCopyFiles.Road.HELD_NEWER]),
     * as kept in the clear beside it: only that, nothing about the item. Read only where the sealed record does not open.
     */
    fun conflictJobHeldNewer(copyId: String, owner: String): Boolean = cache.clientState(roadKey(copyId, owner)) == ConflictCopyFiles.Road.HELD_NEWER.wire

    fun setConflictJobHeldNewer(copyId: String, owner: String, heldNewer: Boolean) =
        cache.setClientState(roadKey(copyId, owner), if (heldNewer) ConflictCopyFiles.Road.HELD_NEWER.wire else null)

    /** The kept body of the copy [copyId]'s file [newId] kept for [owner], as stored; null when none is kept. */
    fun conflictBody(copyId: String, newId: String, owner: String): String? = cache.clientState(bodyKey(copyId, newId, owner))
    fun setConflictBody(copyId: String, newId: String, owner: String, record: String?) = cache.setClientState(bodyKey(copyId, newId, owner), record)

    /**
     * The job record of [copyId] kept for [owner], what is kept beside it, and every body kept for it removed: call inside [atomically] to remove
     * them together. A record of another owner, or of none, stays.
     */
    fun dropConflictJob(copyId: String, owner: String) {
        cache.setClientState(jobKey(copyId, owner), null)
        cache.setClientState(roadKey(copyId, owner), null)
        for ((key, _) in cache.clientStates("$CC_BODY_PREFIX$copyId.")) if (ownerOf(key) == owner) cache.setClientState(key, null)
    }

    /** The kept body of a save's own upload [attachmentId], as stored; null when none is kept. */
    fun uploadBody(attachmentId: String): String? = cache.clientState(UPLOAD_BODY_PREFIX + attachmentId)
    fun setUploadBody(attachmentId: String, record: String?) = cache.setClientState(UPLOAD_BODY_PREFIX + attachmentId, record)

    /** The ids of every save's upload whose body is kept. */
    fun uploadBodyIds(): List<String> = cache.clientStates(UPLOAD_BODY_PREFIX).map { it.first.removePrefix(UPLOAD_BODY_PREFIX) }

    /**
     * The marked revision of [itemId] this device saw at its last sync, where the flagged row's document was the version
     * it displaced (a second clear's flag); null when none is kept. A revision only: nothing of the item's content.
     */
    fun markSeen(itemId: String): Long? = cache.clientState(MARK_SEEN_PREFIX + itemId)?.toLongOrNull()
    fun setMarkSeen(itemId: String, rev: Long?) = cache.setClientState(MARK_SEEN_PREFIX + itemId, rev?.toString())

    /** The items whose marked revision [markSeen] keeps. */
    fun markSeenIds(): List<String> = cache.clientStates(MARK_SEEN_PREFIX).map { it.first.removePrefix(MARK_SEEN_PREFIX) }

    internal companion object {
        /**
         * A conflict-copy job: `item.ccjob.<copyId>@<owner>`, the owner account in the clear beside the seal (a record
         * kept before owners were named is `item.ccjob.<copyId>`: it names none).
         */
        const val CC_JOB_PREFIX = "item.ccjob."

        /** A kept body of a conflict copy's file: `item.ccbody.<copyId>.<newId>@<owner>` (or with no owner, as a job). */
        const val CC_BODY_PREFIX = "item.ccbody."

        /** Beside a job record, in the clear: whether it is a held-newer copy's, `item.ccroad.<copyId>@<owner>`. */
        const val CC_ROAD_PREFIX = "item.ccroad."

        /** Between a kept record's ids and the owner it names; never in an id. */
        private const val OWNER_MARK = '@'

        private fun jobKey(copyId: String, owner: String) = "$CC_JOB_PREFIX$copyId$OWNER_MARK$owner"

        private fun roadKey(copyId: String, owner: String) = "$CC_ROAD_PREFIX$copyId$OWNER_MARK$owner"

        private fun bodyKey(copyId: String, newId: String, owner: String) = "$CC_BODY_PREFIX$copyId.$newId$OWNER_MARK$owner"

        /** The owner a kept record's name carries; null where it names none. */
        private fun ownerOf(name: String): String? = name.substringAfter(OWNER_MARK, "").ifEmpty { null }

        /** A kept body of a save's own upload, until the put naming it is answered: `item.upbody.<attachmentId>`. */
        const val UPLOAD_BODY_PREFIX = "item.upbody."

        /** The marked revision an item's flag was seen at, at the last sync ([markSeen]): `item.markseen.<itemId>`. */
        const val MARK_SEEN_PREFIX = "item.markseen."

        const val RESTORED_STOP = "restore.stopped"
        const val KEPT_REFUSED = "queue.kept-refused"
        const val LOG_HEAD_PREFIX = "vault.loghead."
        const val TAKEN_AWAY_PREFIX = "vault.takenaway."
        const val TRASH_PREFIX = "trash.kept."
        const val TRASH_INDEX = "trash.kept"
        const val TRASH_DONE = "trash.done"
        const val WRITE_CLOSED = "vault.writeclosed"
        const val HELD_DELETED_PREFIX = "held.deleted."
        const val HELD_COPIED_PREFIX = "held.copied."

        /** Beside a held copy a copy at rest took back from the account's held store: it opens through its stored rows. */
        const val HELD_REOPENS_PREFIX = "held.reopens."

        /**
         * Beside a held record a take-back kept only for changes parked for items the server deleted, while its vault is
         * live again ([keepParkedOnly]): the vault is read as live, and the record only keeps those changes, counted and
         * never sent.
         */
        const val HELD_PARKED_ONLY_PREFIX = "held.parkedonly."

        /**
         * [vaultId]'s held record in [cache] is kept only for changes parked for items the server deleted, while the vault
         * is live again: marked so, the vault served in [cache], no items held, and every parked change of an item whose
         * deletion was served. A mark left where that no longer holds (the vault left again, a change of another kind
         * parked with it) is not one.
         */
        fun parkedOnlyIn(cache: VaultCache, vaultId: String): Boolean {
            if (cache.clientState(HELD_PARKED_ONLY_PREFIX + vaultId) != "1") return false
            if (cache.vaults().none { it.vaultId == vaultId }) return false
            val r = cache.getHeld(vaultId) ?: return false
            val deleted = cache.clientState(HELD_DELETED_PREFIX + vaultId)?.split(',')?.toSet().orEmpty()
            return r.items.isEmpty() && r.parked.isNotEmpty() && r.parked.all { it.itemId in deleted }
        }

        /** The most trash actions kept for their check. */
        const val TRASH_DONE_MAX = 200

        /** The most envelopes kept for the trash; the oldest kept goes first beyond it. */
        const val TRASH_KEEP_MAX = 500
        private val trashJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}
