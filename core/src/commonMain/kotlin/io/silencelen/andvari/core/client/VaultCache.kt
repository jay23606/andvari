package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import kotlinx.serialization.builtins.ListSerializer

/** A decrypted item held in the client (plaintext lives only in memory). */
data class VaultItem(
    val itemId: String,
    val vaultId: String,
    val rev: Long,
    val updatedAt: Long,
    val doc: ItemDoc,
)

/** Item history (feature): a decrypted archived version of an item. Plaintext lives only in memory. */
data class DecryptedItemVersion(
    val rev: Long,
    val archivedAt: Long,
    val doc: ItemDoc,
)

/**
 * Item undelete (feature): a tombstoned item paired with its last archived version decrypted for
 * display (doc=null when nothing readable remains — still restorable by identity, just unnamed).
 * Plaintext lives only in memory.
 */
data class DeletedItemView(
    val itemId: String,
    val vaultId: String,
    val deletedAt: Long,
    val doc: ItemDoc?,
    /** Not read yet: this device never held the item and has not fetched its last version; [doc] is null until it does. */
    val notRead: Boolean = false,
)

/**
 * One soft-hidden removed vault in the holding area (spec 03 §11 / design §6): the vault
 * row, the retained grant blob (normative — held ciphertext is dead bytes without it),
 * the ciphertext item snapshot, and the PARKED mutations replayed on restore/re-add (F21).
 * Ciphertext-only by construction (every field is server-visible wire material — the
 * decrypted name is NEVER stored here; it is re-derived via Account.peekVaultName), so the
 * durable SQLite impl may persist it without widening the spec 02 §8 at-rest surface.
 * [expungeAt]: purgeAt for verified deletes (the server erases then), else +30 days.
 */
@kotlinx.serialization.Serializable
data class HeldVaultRecord(
    val vault: WireVault,
    val grant: WireGrant?,
    val items: List<WireItem>,
    val reason: String, // removed | left | deleted | transferred
    val verified: Boolean,
    val purgeAt: Long?,
    val deleteId: String?,
    val parked: List<Mutation>,
    val expungeAt: Long,
    /**
     * Sharing review 2026-11 (item 6): how the removal's proof checked on this device, so "Recently removed" can say it:
     * a [io.silencelen.andvari.core.crypto.RemovalProof.Verdict] name for a removal or a leave, `VALID` or `ANOMALY` for
     * a delete. Null on an entry kept before this was recorded.
     */
    val proof: String? = null,
)

/**
 * One landing of a held-newer conflict copy as kept ([VaultCache.heldCopyLanding]): the copy's id, its state, the item it
 * names, and the held version it is bound to ("" for one kept before landings were bound, which counts for none).
 */
data class HeldCopyLanding(val copyId: String, val state: String, val itemId: String, val version: String)

/**
 * One mark that a held-newer conflict copy was given up, as kept ([VaultCache.heldCopyGivenUp]): the copy's id, the item
 * it names, and the held version it is bound to.
 */
data class HeldCopyGivenUp(val copyId: String, val itemId: String, val version: String)

/**
 * One conflict copy source as kept ([VaultCache.itemCopySourcesKept]): the held version [row], under [key], the mark id of
 * that version ([ConflictCopy.markId]), or its item's own id for a record a build that kept one source per item wrote.
 * The copy id kept for it sits under the same key ([VaultCache.heldCopyId]).
 */
data class KeptCopySource(val key: String, val row: WireItem)

/**
 * Offline persistence port for the client (spec 02 §8). The durable impl is
 * [SqliteVaultCache] (commonMain, every native client): it stores item envelopes,
 * grant/vault rows, the sync cursor, and the outbound queue — all ciphertext or
 * server-visible metadata (⊆ the spec 02 §5 table); the decrypted working set stays
 * in memory in every impl. [InMemoryVaultCache] remains for tests and web parity.
 *
 * Grants/vaults/items are pull DELTAS over one global rev (spec 03 §4): a client
 * that persists its cursor MUST persist them too, or discard the cursor.
 */
interface VaultCache {
    /**
     * Whether the outbound queue survives the process (audit 2026-09-13 H17/H18 — the web
     * store's `cache.durable` twin). The SQLite impl answers true; the in-memory impl —
     * desktop's consent-unanswered default and the org-forbid mode on both natives —
     * answers false, and there a queued row is process memory that lock, quit or Android's
     * lock-on-background frees. [SyncEngine.saveWithUploads] reads this to decide whether an
     * offline save may honestly be reported as QUEUED: the "your save is queued and will
     * finish when you're connected" sentence must NEVER be rendered over a queue that dies
     * with the session, and a non-durable engine therefore surfaces the transport failure
     * instead (the editor stays open; the user knows nothing was saved).
     */
    val durable: Boolean get() = false

    fun cursor(): Long

    /**
     * The cursor as kept, for a test that must tell a cursor it cannot read from none: 0 where none is kept, null where
     * what is kept is not a whole number of at least 0 ([cursor] reads such a value as 0). Needs no key.
     */
    fun cursorRead(): Long? = cursor()

    fun setCursor(rev: Long)

    /**
     * [wire] = the server envelope persisted at rest; [item] = the decrypted in-memory
     * view (null when decryption failed or the vault key is unavailable — the envelope
     * is still persisted and retried on the next hydrate, e.g. after an app upgrade or
     * a later-opened shared grant).
     */
    fun upsertItem(wire: WireItem, item: VaultItem?)
    fun deleteItem(itemId: String)
    fun allItems(): List<VaultItem>
    fun getItem(itemId: String): VaultItem?

    /** All persisted ciphertext envelopes — cold-start rehydration input. */
    fun envelopes(): List<WireItem>

    /** The persisted ciphertext envelope of [itemId], or null when none is kept. */
    fun envelope(itemId: String): WireItem? = envelopes().firstOrNull { it.itemId == itemId }

    fun upsertGrant(grant: WireGrant)
    fun grants(): List<WireGrant>
    fun upsertVault(vault: WireVault)
    fun vaults(): List<WireVault>

    /** removedGrants (spec 03 §4): purge the grant, the vault row, and all its items. */
    fun dropVault(vaultId: String)

    /**
     * Wipes items/envelopes/grants/vaults and resets the cursor to 0. PRESERVES the
     * queue (spec 03 §4: the offline queue survives a 410 resync and replays on top).
     */
    fun clear()

    /** Runs [block] atomically where the impl can (single SQLite tx); default = plain call. */
    fun atomically(block: () -> Unit) = block()

    /**
     * Drop the in-memory decrypted working set WITHOUT touching the durable rows —
     * used to reconcile the live view back to disk after a rolled-back [atomically]
     * (the DB is consistent; the caller re-decrypts from [envelopes]).
     */
    fun evictDecrypted() {}

    fun close() {}

    /** Durable outbound queue — mutations survive restart until the server confirms. */
    fun enqueue(mutation: Mutation)

    /** Enqueue (FIFO) order, EXCLUDING staged-denied rows — flushQueue must never re-push
     *  a mutation the server already definitively denied. */
    fun pending(): List<Mutation>

    /** Remove a queue row (any state — pending or staged-denied). */
    fun dequeue(mutationId: String)

    /** Drop queued mutations targeting [vaultId], staged or not (revoked-membership purge,
     *  spec 03 §4 — the lifecycle path first folds them into HeldVaultRecord.parked). */
    fun dropPending(vaultId: String)

    /**
     * Durably mark a queue row as STAGED-DENIED (spec 03 §11 / F21): the server denied it,
     * so it must never be re-pushed as-is, but its fate — parked into the holding area
     * (vault went in-grace) vs. genuinely dropped (real permission denial) — is decided
     * only by a later fresh pull. The durable state closes the crash window between the
     * denial and that pull: process death must not destroy a parkable edit.
     */
    fun markStagedDenied(mutationId: String)

    /** All staged-denied rows (FIFO) — reloaded into the engine's staging map on hydrate. */
    fun stagedDenied(): List<Mutation>

    /**
     * Every queue row, pending and staged-denied together, in enqueue order; the flag is true for a staged-denied row.
     * The one order across both, which [pending] and [stagedDenied] each give only for their own rows.
     */
    fun queueInOrder(): List<Pair<Mutation, Boolean>>

    // ---- vault lifecycle (spec 03 §11): holding area + replay-protection state ----
    // Durable impls persist all of this (the holding area must survive a process restart
    // to keep its ≤7d/30d retention promise; the seq/deleteId sets are replay defenses
    // that lose their meaning if forgotten). None of it is wiped by [clear] — like the
    // queue, it is safety state that must survive a 410 resync.

    /** Insert or replace one held (soft-hidden) vault. */
    fun putHeld(held: HeldVaultRecord)
    fun getHeld(vaultId: String): HeldVaultRecord?
    fun heldVaults(): List<HeldVaultRecord>
    fun removeHeld(vaultId: String)

    /**
     * Take the changes [mutationIds] out of the parked list of [vaultId]'s held record, wherever this cache keeps that
     * record: a cache whose holding area hides a record it keeps (a vault kept in place, taken away) reaches that one too.
     * The record is rewritten only when it parks one of them; the rest of it stays as it was, and it stays when its list
     * is left empty.
     */
    fun dropParked(vaultId: String, mutationIds: Set<String>) {
        val h = getHeld(vaultId) ?: return
        val parked = h.parked.filter { it.mutationId !in mutationIds }
        if (parked.size != h.parked.size) putHeld(h.copy(parked = parked))
    }

    /**
     * Take the item [itemId] out of the items of [vaultId]'s held record where this cache keeps that record in place (the
     * vault kept in place, taken away), and nowhere else: the pull calls it for each deletion it is served. Those items
     * stand for the vault's rows across a process end, and a retake keeps them while the vault has no row left, so a
     * deleted item left in them would be put back, its flagged row with it, when the vault is put back. A record that is
     * shown is never touched (a served deletion is recorded with it instead), and nothing else in the record changes: a
     * person's parked put of the item stays parked, and once the vault is put back it goes as on the live road (back in
     * the queue, sent over the deletion, the item brought back and the person told once). This default does nothing: a
     * plain cache keeps no record in place.
     */
    fun dropInPlaceItem(vaultId: String, itemId: String) {}

    /** deleteIds consumed by a verified restore — a later tombstone bearing one is stale. */
    fun addConsumedDeleteId(deleteId: String)
    fun isConsumedDeleteId(deleteId: String): Boolean

    /** Highest transfer seq VERIFIED for a vault (offer/accept replay floor, design §3). */
    /**
     * Small per-account client state that must survive a restart and a resync [clear] (security review
     * 2026-10, root cause A, A5): the account-state high-water seq and local copy (the copy is the
     * UVK-sealed blob, never plaintext), and the personal vault id this device last used (§8.5).
     * Defaults keep an implementation that persists nothing working: it then behaves like a new device.
     */
    fun clientState(key: String): String? = null
    fun setClientState(key: String, value: String?) {}

    /**
     * A family of client-state entries, one per thing, so that no one value grows with the number of things (a record
     * of many items is kept one entry per item): every entry whose key starts with [prefix], ordered by key, with its
     * value. An implementation that keeps [clientState] keeps these with it, in the same transaction ([atomically]).
     */
    fun clientStates(prefix: String): List<Pair<String, String>>

    /** Remove every client-state entry whose key starts with [prefix] (the family [clientStates] reads). */
    fun clearClientStates(prefix: String)

    fun lastVerifiedTransferSeq(vaultId: String): Long
    fun setLastVerifiedTransferSeq(vaultId: String, seq: Long)

    // ---- removal proofs v2 (security review 2026-10, root cause A §6.2/§6.3; branch A7) ----
    // Both ride [clientState], so they share the cache's transaction ([atomically]: the consumed record lands in the
    // SAME transaction that moves the vault to the holding area), survive a restart, and survive a resync [clear].
    // Neither is ever written from a server value.

    /** This device's consumed removal nonces, by vaultId (never shrinks; only a namespace purge removes it). A
     *  [TrustRecords.ConsumedNonce] JSON record (A10); the pre-A10 line record migrates on first read. */
    fun consumedNonces(): Map<String, List<ConsumedNonce>> {
        val out = LinkedHashMap<String, MutableList<ConsumedNonce>>()
        for (n in consumedNonceRows()) out.getOrPut(n.vaultId) { mutableListOf() }.add(ConsumedNonce(n.nonce, n.issuedAt))
        return out
    }

    private fun consumedNonceRows(): List<TrustRecords.ConsumedNonce> =
        TrustRecords.load(CONSUMED_NONCES_KEY, ::clientState, ::setClientState, TrustRecords::decodeConsumedNonces, TrustRecords::encodeConsumedNonces)

    /** Record one consumed `(vaultId, nonce, issuedAt)`. Idempotent. */
    fun addConsumedNonce(vaultId: String, nonce: String, issuedAt: Long) {
        val rows = consumedNonceRows()
        if (rows.any { it.vaultId == vaultId && it.nonce == nonce }) return
        setClientState(CONSUMED_NONCES_KEY, TrustRecords.encodeConsumedNonces(rows + TrustRecords.ConsumedNonce(vaultId, nonce, issuedAt)))
    }

    /** The device-local wall-clock time this device last saw [vaultId] go from not-live to live (§6.3 step 6). */
    fun liveSince(vaultId: String): Long? = clientState(LIVE_SINCE_PREFIX + vaultId)?.toLongOrNull()

    fun setLiveSince(vaultId: String, at: Long?) = setClientState(LIVE_SINCE_PREFIX + vaultId, at?.toString())

    // ---- item home (security review 2026-10, root cause A §5.1 INV-HOME; branch A1b) ----
    // Both ride [clientState]: they share the pull's transaction ([atomically]), survive a restart, and survive a resync
    // [clear] (a server-triggered 410 wipes the row stores, never the homes). A home is written from the FIRST envelope
    // this device applied for an itemId, or by this device's own first seal of a new itemId; never overwritten after.

    /** The vaultId of the first envelope this device applied for [itemId] (null: none yet). */
    fun itemHome(itemId: String): String? = clientState(ITEM_HOME_PREFIX + itemId)

    /** Record [itemId]'s home. Callers only ever write a home that is absent ([ItemHome.admit] / [ItemHome.seal]). */
    fun setItemHome(itemId: String, vaultId: String) = setClientState(ITEM_HOME_PREFIX + itemId, vaultId)

    // ---- the per-item counter's marks (spec 02 §3 `itemV`) ----
    // One entry per item, beside the homes and for the same reasons: they share the pull's transaction ([atomically]),
    // survive a restart and a resync [clear], and go only with the cache itself. They hold item ids and small whole
    // numbers, never a secret. Read and written through [io.silencelen.andvari.core.client.items.ItemCounter], the one
    // helper both item engines use.

    /** This device's high-water mark for [itemId] (`v`, or `v:d` while the item stands deleted); null: none kept. */
    fun itemMark(itemId: String): String? = clientState(ITEM_V_PREFIX + itemId)

    /** Record [itemId]'s mark ([itemMark]'s form); null forgets it. */
    fun setItemMark(itemId: String, value: String?) = setClientState(ITEM_V_PREFIX + itemId, value)

    /**
     * The row of [itemId] set aside: served below the mark while this device held no version of it. Kept as served,
     * never applied, listed, opened or filled; null when none.
     */
    fun itemAside(itemId: String): WireItem? = clientState(ITEM_V_ASIDE_PREFIX + itemId)?.let {
        runCatching { quarantineJson.decodeFromString(WireItem.serializer(), it) }.getOrNull()
    }

    /** Keep [wire] as [itemId]'s row set aside, in place of any earlier one; null drops it. */
    fun setItemAside(itemId: String, wire: WireItem?) =
        setClientState(ITEM_V_ASIDE_PREFIX + itemId, wire?.let { quarantineJson.encodeToString(WireItem.serializer(), it) })

    /** Every row set aside ([itemAside]), ordered by item id; one that does not read is left out. */
    fun itemsAside(): List<WireItem> =
        clientStates(ITEM_V_ASIDE_PREFIX).mapNotNull { runCatching { quarantineJson.decodeFromString(WireItem.serializer(), it.second) }.getOrNull() }

    /**
     * The live row of [itemId] this device kept deleted: served at or below the mark of an item that stands deleted
     * here. Kept as served (its rev is the base of a restore made on this device); never applied; null when none.
     */
    fun itemKeptDeleted(itemId: String): WireItem? = clientState(ITEM_V_REVIVAL_PREFIX + itemId)?.let {
        runCatching { quarantineJson.decodeFromString(WireItem.serializer(), it) }.getOrNull()
    }

    /** Keep [wire] as [itemId]'s live row kept deleted, in place of any earlier one; null drops it. */
    fun setItemKeptDeleted(itemId: String, wire: WireItem?) =
        setClientState(ITEM_V_REVIVAL_PREFIX + itemId, wire?.let { quarantineJson.encodeToString(WireItem.serializer(), it) })

    /** Every live row kept deleted ([itemKeptDeleted]), ordered by item id; one that does not read is left out. */
    fun itemsKeptDeleted(): List<WireItem> =
        clientStates(ITEM_V_REVIVAL_PREFIX).mapNotNull { runCatching { quarantineJson.decodeFromString(WireItem.serializer(), it.second) }.getOrNull() }

    /**
     * The first conflict copy source [itemId] keeps, in kept order ([itemCopySourcesKept]); null when it keeps none. A
     * source is a version of the item this device held when a row below its mark came with the conflict flag: its blob and
     * `updatedAt` are the held envelope's (the time dates the copy); its `rev` is the flagged row's, which names the copy's
     * id.
     */
    fun itemCopySource(itemId: String): WireItem? = itemCopySourcesOf(itemId).firstOrNull()?.row

    /**
     * Every conflict copy source of [itemId] dropped, every version, with the copy id kept beside each ([heldCopyId]), in
     * one transaction: also a record kept under the item's own id that does not read. Where [wire] is given it is then the
     * item's one source, kept under the item's own id as a build that kept one source per item kept it, and moved to its
     * mark id by the next engine that reads it ([moveItemCopySources]).
     */
    fun setItemCopySource(itemId: String, wire: WireItem?) = atomically {
        for (s in itemCopySourcesOf(itemId)) dropItemCopySource(s.key)
        dropItemCopySource(itemId)
        if (wire != null) setClientState(ITEM_V_COPY_PREFIX + itemId, quarantineJson.encodeToString(WireItem.serializer(), wire))
    }

    /**
     * Every conflict copy source kept, one per held version: each under the mark id of its version
     * ([io.silencelen.andvari.core.client.ConflictCopy.markId]), or under its item's own id where a build that kept one
     * source per item wrote it and no engine has moved it yet. In kept order: the source's rev (the flagged row's; revs only
     * grow, so this is the order the versions were displaced in), then its held time, then its key. A record that does not
     * read is left out, never deleted.
     */
    fun itemCopySourcesKept(): List<KeptCopySource> =
        clientStates(ITEM_V_COPY_PREFIX).mapNotNull { (key, value) ->
            runCatching { KeptCopySource(key.removePrefix(ITEM_V_COPY_PREFIX), quarantineJson.decodeFromString(WireItem.serializer(), value)) }.getOrNull()
        }.sortedWith(compareBy<KeptCopySource>({ it.row.rev }, { it.row.updatedAt }, { it.key }))

    /** The conflict copy sources [itemId] keeps ([itemCopySourcesKept]), in kept order. */
    fun itemCopySourcesOf(itemId: String): List<KeptCopySource> = itemCopySourcesKept().filter { it.row.itemId == itemId }

    /** Every conflict copy source kept ([itemCopySourcesKept]), in kept order. */
    fun itemCopySources(): List<WireItem> = itemCopySourcesKept().map { it.row }

    /** Keep [wire], a held version of its item, as a conflict copy source of its own under its mark id [markId]. */
    fun keepItemCopySource(markId: String, wire: WireItem) =
        setClientState(ITEM_V_COPY_PREFIX + markId, quarantineJson.encodeToString(WireItem.serializer(), wire))

    /**
     * Drop the conflict copy source kept under [key] and the copy id kept beside it ([heldCopyId]), in one transaction:
     * that version only; the item's other sources stay.
     */
    fun dropItemCopySource(key: String) = atomically {
        setClientState(ITEM_V_COPY_PREFIX + key, null)
        setClientState(ITEM_V_COPY_ID_PREFIX + key, null)
    }

    /**
     * Each conflict copy source kept under a key that is not its own mark id ([markIdOf]; a build that kept one source per
     * item wrote it under the item's id) moved to its mark id, each move in one transaction, with the copy id kept beside
     * it ([heldCopyId]) where that id was kept for the source's own rev; an id kept for another rev decides nothing and
     * goes with the move. A source already kept under that mark id is the same version: it stays as it is. A record that
     * does not read stays where it is. Landings, given-up marks and job records are keyed by the copy's id and bound to the
     * version, so nothing else moves. Answers how many moved.
     */
    fun moveItemCopySources(markIdOf: (WireItem) -> String): Int {
        var moved = 0
        for ((key, value) in clientStates(ITEM_V_COPY_PREFIX)) {
            val from = key.removePrefix(ITEM_V_COPY_PREFIX)
            val wire = runCatching { quarantineJson.decodeFromString(WireItem.serializer(), value) }.getOrNull() ?: continue
            val to = runCatching { markIdOf(wire) }.getOrNull() ?: continue
            if (to == from) continue
            atomically {
                val id = clientState(ITEM_V_COPY_ID_PREFIX + from)
                if (clientState(ITEM_V_COPY_PREFIX + to) == null) setClientState(ITEM_V_COPY_PREFIX + to, value)
                if (id != null && id.substringBefore(LANDING_ITEM_MARK) == wire.rev.toString() && clientState(ITEM_V_COPY_ID_PREFIX + to) == null) {
                    setClientState(ITEM_V_COPY_ID_PREFIX + to, id)
                }
                setClientState(ITEM_V_COPY_PREFIX + from, null)
                setClientState(ITEM_V_COPY_ID_PREFIX + from, null)
            }
            moved++
        }
        return moved
    }

    /**
     * The live row of [itemId] served while it could not be judged against this device's mark (its vault's key was not
     * readable, or the row did not open) when a held envelope of the item or the mark had to be kept: kept as served,
     * never applied, listed, opened or filled until it is judged once the vault reads again; null when none.
     */
    fun itemUnjudged(itemId: String): WireItem? = clientState(ITEM_V_UNJUDGED_PREFIX + itemId)?.let {
        runCatching { quarantineJson.decodeFromString(WireItem.serializer(), it) }.getOrNull()
    }

    /** Keep [wire] as [itemId]'s row waiting to be judged, in place of any earlier one; null drops it. */
    fun setItemUnjudged(itemId: String, wire: WireItem?) =
        setClientState(ITEM_V_UNJUDGED_PREFIX + itemId, wire?.let { quarantineJson.encodeToString(WireItem.serializer(), it) })

    /** Every row waiting to be judged ([itemUnjudged]), ordered by item id; one that does not read is left out. */
    fun itemsUnjudged(): List<WireItem> =
        clientStates(ITEM_V_UNJUDGED_PREFIX).mapNotNull { runCatching { quarantineJson.decodeFromString(WireItem.serializer(), it.second) }.getOrNull() }

    /** Drop the rows waiting to be judged ([itemUnjudged]) of [vaultId]: its rows left this device. */
    fun dropItemsUnjudgedIn(vaultId: String) {
        for (u in itemsUnjudged()) if (u.vaultId == vaultId) setItemUnjudged(u.itemId, null)
    }

    /**
     * The flagged rows this device held when a pull replaced each (served its item deleted, or a live row of it at
     * another revision) while its vault did not read, every one kept ([setItemReplacedFlagged]): one entry per item and
     * revision ([replacedFlaggedKey]), ordered by key, so the rows of one item come together; one that does not read is
     * left out. Each is kept as held, the envelope as served and nothing opened, while a queued put made over it (from
     * its revision) waits, so that once the vault reads, a clear of its flag the sync queued on its own is still told
     * from a change of the person's by content.
     */
    fun itemsReplacedFlagged(): List<WireItem> =
        clientStates(ITEM_REPLACED_FLAGGED_PREFIX).mapNotNull { runCatching { quarantineJson.decodeFromString(WireItem.serializer(), it.second) }.getOrNull() }

    /**
     * Keep [wire], a flagged row of [itemId], as replaced ([itemsReplacedFlagged]) under its own revision, beside every
     * other row of the item kept and never in place of one: a pull's write and a carry's alike. A row of the item at the
     * same revision takes that one entry. A row leaves only by [dropItemReplacedFlagged].
     */
    fun setItemReplacedFlagged(itemId: String, wire: WireItem) =
        setClientState(replacedFlaggedKey(itemId, wire.rev), quarantineJson.encodeToString(WireItem.serializer(), wire))

    /** Drop the replaced flagged row of [itemId] kept at [rev] ([setItemReplacedFlagged]); the item's other rows stay. */
    fun dropItemReplacedFlagged(itemId: String, rev: Long) = setClientState(replacedFlaggedKey(itemId, rev), null)

    /**
     * Where the conflict copy [copyId] of the held version bound as [version] ([itemCopySource],
     * [io.silencelen.andvari.core.client.items.ConflictCopyFiles.heldVersion]) stands once it is on the server:
     * [COPY_LANDED] (it landed whole; older-won is still to be said), [COPY_LANDED_LEFT_OUT] (it landed without some of
     * its files: its files-left-out notice tells it, and older-won does not count it) or [COPY_SAID] (nothing more is to
     * be said); null before it lands, while the copy's job is the record that it waits. Written with the job's end, kept
     * after the source is dropped so that the item's flag clear knows the copy is on the server, and dropped once the
     * item no longer carries the flag here, or once the item's source is another version ([dropHeldCopyRecords]). A
     * landing counts only for the version it is bound to: one bound to another version, or to none (kept before landings
     * were bound), answers null here.
     */
    fun heldCopyLanding(copyId: String, version: String): String? = heldCopyLandingRecord(copyId)?.takeIf { it.version == version }?.state

    /** The landing kept under [copyId] ([heldCopyLanding]), whatever version it is bound to; null when none. */
    fun heldCopyLandingRecord(copyId: String): HeldCopyLanding? = clientState(ITEM_V_COPY_PUT_PREFIX + copyId)?.let { landingOf(copyId, it) }

    /**
     * Record [state] ([heldCopyLanding]) for the copy [copyId] of the item [itemId], bound to the held version [version]:
     * `state|itemId|version`, ids and the binding only.
     */
    fun setHeldCopyLanding(copyId: String, itemId: String, version: String, state: String) =
        setClientState(ITEM_V_COPY_PUT_PREFIX + copyId, state + LANDING_ITEM_MARK + itemId + LANDING_ITEM_MARK + version)

    /** Every landing kept ([heldCopyLanding]), ordered by copy id. */
    fun heldCopyLandings(): List<HeldCopyLanding> = clientStates(ITEM_V_COPY_PUT_PREFIX).map { (key, value) ->
        landingOf(key.removePrefix(ITEM_V_COPY_PUT_PREFIX), value)
    }

    /**
     * A landing as kept: `state|itemId|version`. One kept before landings were bound (`state|itemId`) reads with the
     * version "", which no held version is: it counts for none.
     */
    private fun landingOf(copyId: String, value: String): HeldCopyLanding {
        val parts = value.split(LANDING_ITEM_MARK, limit = 3)
        return HeldCopyLanding(copyId, parts[0], parts.getOrElse(1) { "" }, parts.getOrElse(2) { "" })
    }

    /**
     * The mark that the held-newer copy [copyId] was given up, made for the held version it is bound to: kept under the
     * copy's id, and under the id the item and the flagged rev give, so that it holds across a restart. It counts for a
     * copy only where it is bound to that copy's own held version ([heldCopyGivenUpFor]); null when none is kept.
     */
    fun heldCopyGivenUp(copyId: String): HeldCopyGivenUp? = clientState(ITEM_V_COPY_GIVEN_UP_PREFIX + copyId)?.let { givenUpOf(copyId, it) }

    /** Whether a given-up mark ([heldCopyGivenUp]) bound to the held version [version] is kept under [copyId]. */
    fun heldCopyGivenUpFor(copyId: String, version: String): Boolean = heldCopyGivenUp(copyId)?.version == version

    /** Keep the given-up mark ([heldCopyGivenUp]) of [copyId] for the item [itemId], bound to [version]: `itemId|version`. */
    fun setHeldCopyGivenUp(copyId: String, itemId: String, version: String) =
        setClientState(ITEM_V_COPY_GIVEN_UP_PREFIX + copyId, itemId + LANDING_ITEM_MARK + version)

    /** Every given-up mark kept ([heldCopyGivenUp]), ordered by copy id. */
    fun heldCopyGivenUps(): List<HeldCopyGivenUp> = clientStates(ITEM_V_COPY_GIVEN_UP_PREFIX).map { (key, value) ->
        givenUpOf(key.removePrefix(ITEM_V_COPY_GIVEN_UP_PREFIX), value)
    }

    private fun givenUpOf(copyId: String, value: String): HeldCopyGivenUp =
        HeldCopyGivenUp(copyId, value.substringBefore(LANDING_ITEM_MARK), value.substringAfter(LANDING_ITEM_MARK, ""))

    /**
     * The landings ([heldCopyLanding]) and given-up marks ([heldCopyGivenUp]) kept for [itemId]'s held-newer copies
     * dropped, in one transaction: every one bound to a version not in [keep], or to none.
     */
    fun dropHeldCopyRecords(itemId: String, keep: Set<String> = emptySet()) = atomically {
        for (l in heldCopyLandings()) if (l.itemId == itemId && l.version !in keep) setClientState(ITEM_V_COPY_PUT_PREFIX + l.copyId, null)
        for (g in heldCopyGivenUps()) if (g.itemId == itemId && g.version !in keep) setClientState(ITEM_V_COPY_GIVEN_UP_PREFIX + g.copyId, null)
    }

    /**
     * Keep [wire], a held version of [itemId], as a conflict copy source of its own under its mark id [markId], beside every
     * source the item keeps ([keepItemCopySource]); the item's landings and given-up marks made for a version not in
     * [keep] (the versions the item keeps from now on, this one among them), or for none, go in the same transaction
     * ([dropHeldCopyRecords]).
     */
    fun setNewItemCopySource(itemId: String, markId: String, wire: WireItem, keep: Set<String>) = atomically {
        keepItemCopySource(markId, wire)
        dropHeldCopyRecords(itemId, keep)
    }

    /**
     * The id the conflict copy of the source kept under [key] ([itemCopySourcesKept]: its mark id, or its item's id for a
     * record of the earlier form) takes, where the source's rev is [rev]: kept beside the source when its job is made,
     * before the copy's put leaves, and read without a key. It is the id the item and that rev give (`ConflictCopy.id`),
     * or a fresh one where this device held a row under that id that is not the version held. Null when none is kept for
     * a source of that rev; dropped with the source. It holds ids and a rev only, `rev|copyId`. Two versions of one item
     * kept at once each have their own. Where the key is present the copy's job record is the truth: an engine drops this
     * record where it disagrees with that job, and it decides nothing the job contradicts.
     */
    fun heldCopyId(key: String, rev: Long): String? = clientState(ITEM_V_COPY_ID_PREFIX + key)?.let { kept ->
        kept.substringAfter(LANDING_ITEM_MARK, "").takeIf { it.isNotEmpty() && kept.substringBefore(LANDING_ITEM_MARK) == rev.toString() }
    }

    /** Keep [copyId] as the id of the copy of the source kept under [key], whose rev is [rev] ([heldCopyId]). */
    fun setHeldCopyId(key: String, rev: Long, copyId: String) =
        setClientState(ITEM_V_COPY_ID_PREFIX + key, rev.toString() + LANDING_ITEM_MARK + copyId)

    /** Drop the id kept for the copy of the source kept under [key] ([heldCopyId]). */
    fun dropHeldCopyId(key: String) = setClientState(ITEM_V_COPY_ID_PREFIX + key, null)

    /** Served rows refused by INV-HOME (newest last, at most [QUARANTINE_CAP]): ciphertext, never applied, never listed,
     *  searched, exported or filled. Kept for diagnosis only. Each row is an entry of its own ([QUARANTINE_PREFIX]), so
     *  that no stored value grows with the number of rows; rows the older single list ([QUARANTINE_KEY]) still holds
     *  come first. A row that does not read is left out. */
    fun quarantined(): List<WireItem> {
        val listed = clientState(QUARANTINE_KEY)?.let {
            runCatching { quarantineJson.decodeFromString(ListSerializer(WireItem.serializer()), it) }.getOrNull()
        }.orEmpty()
        return listed + clientStates(QUARANTINE_PREFIX).mapNotNull { runCatching { quarantineJson.decodeFromString(WireItem.serializer(), it.second) }.getOrNull() }
    }

    /** Quarantine one refused row (the newest copy per (itemId, vaultId, rev) wins; the list is capped). */
    fun quarantine(wire: WireItem) {
        val rows = (quarantined().filterNot { it.itemId == wire.itemId && it.vaultId == wire.vaultId && it.rev == wire.rev } + wire).takeLast(QUARANTINE_CAP)
        atomically {
            clearClientStates(QUARANTINE_PREFIX)
            setClientState(QUARANTINE_KEY, null)
            rows.forEachIndexed { n, w -> setClientState(quarantineKey(n), quarantineJson.encodeToString(WireItem.serializer(), w)) }
        }
    }

    companion object {
        const val CONSUMED_NONCES_KEY = "lifecycle.consumed"
        const val LIVE_SINCE_PREFIX = "lifecycle.liveSince."
        const val ITEM_HOME_PREFIX = "item.home."

        /** The per-item counter's marks, one entry per item ([itemMark]). */
        const val ITEM_V_PREFIX = "item.v."

        /** Rows set aside below the mark with nothing held ([itemAside]). */
        const val ITEM_V_ASIDE_PREFIX = "item.aside."

        /** Rows served while they could not be judged, waiting for their vault to read again ([itemUnjudged]). */
        const val ITEM_V_UNJUDGED_PREFIX = "item.unjudged."

        /**
         * Flagged rows a pull replaced while their vault did not read, each kept while a put made over it waits
         * ([itemsReplacedFlagged]), one entry per item and revision ([replacedFlaggedKey]).
         */
        const val ITEM_REPLACED_FLAGGED_PREFIX = "item.replacedflagged."

        /** The key of [itemId]'s replaced flagged row kept at [rev]: `item.replacedflagged.<itemId>.<rev>`. */
        fun replacedFlaggedKey(itemId: String, rev: Long): String = "$ITEM_REPLACED_FLAGGED_PREFIX$itemId.$rev"

        /** Live rows of items kept deleted ([itemKeptDeleted]). */
        const val ITEM_V_REVIVAL_PREFIX = "item.keptdeleted."

        /** The held versions a conflict copy is made from, one per version, by the version's mark id ([itemCopySourcesKept]). */
        const val ITEM_V_COPY_PREFIX = "item.copysource."

        /** Where each conflict copy of a held version stands once it is on the server, by the copy's id ([heldCopyLanding]). */
        const val ITEM_V_COPY_PUT_PREFIX = "item.copyput."

        /** The id each conflict copy of a held version takes, under its source's key ([heldCopyId]). */
        const val ITEM_V_COPY_ID_PREFIX = "item.copyid."

        /** The marks that a conflict copy of a held version was given up, by the copy's id ([heldCopyGivenUp]). */
        const val ITEM_V_COPY_GIVEN_UP_PREFIX = "item.copygivenup."

        /** [heldCopyLanding]: the copy landed whole. */
        const val COPY_LANDED = "landed"

        /** [heldCopyLanding]: the copy landed without some of its files. */
        const val COPY_LANDED_LEFT_OUT = "landed-left-out"

        /** [heldCopyLanding]: nothing more is to be said of the copy. */
        const val COPY_SAID = "said"

        /**
         * Between a landing's state, the item it names and the version it is bound to ([setHeldCopyLanding]), and between
         * the parts of the other records of a held version's copy; never in a state, an id or a binding.
         */
        const val LANDING_ITEM_MARK = "|"
        const val QUARANTINE_KEY = "item.quarantine"

        /** The keys of the quarantined rows, one each ([quarantineKey]); no other key starts with it. */
        const val QUARANTINE_PREFIX = "item.quarantine."

        /** The key of the [n]th quarantined row, numbered so that the keys' order is the rows' order. */
        fun quarantineKey(n: Int): String = QUARANTINE_PREFIX + n.toString().padStart(9, '0')
        const val QUARANTINE_CAP = 256
        private val quarantineJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}

/** In-memory cache — no persistence across process death. */
class InMemoryVaultCache : VaultCache {
    private var cursor = 0L
    private val items = LinkedHashMap<String, VaultItem>()
    private val wire = LinkedHashMap<String, WireItem>()
    private val grantRows = LinkedHashMap<String, WireGrant>()
    private val vaultRows = LinkedHashMap<String, WireVault>()
    private val queue = LinkedHashMap<String, Mutation>()

    override fun cursor(): Long = cursor
    override fun setCursor(rev: Long) { cursor = rev }

    override fun upsertItem(wire: WireItem, item: VaultItem?) {
        this.wire[wire.itemId] = wire
        if (item != null) items[wire.itemId] = item else items.remove(wire.itemId)
    }

    override fun deleteItem(itemId: String) { items.remove(itemId); wire.remove(itemId) }
    override fun allItems(): List<VaultItem> = items.values.toList()
    override fun getItem(itemId: String): VaultItem? = items[itemId]
    override fun envelopes(): List<WireItem> = wire.values.toList()
    override fun envelope(itemId: String): WireItem? = wire[itemId]

    override fun upsertGrant(grant: WireGrant) { grantRows[grant.vaultId] = grant }
    override fun grants(): List<WireGrant> = grantRows.values.toList()
    override fun upsertVault(vault: WireVault) { vaultRows[vault.vaultId] = vault }
    override fun vaults(): List<WireVault> = vaultRows.values.toList()

    override fun dropVault(vaultId: String) {
        grantRows.remove(vaultId)
        vaultRows.remove(vaultId)
        items.values.filter { it.vaultId == vaultId }.map { it.itemId }.forEach { items.remove(it) }
        wire.values.filter { it.vaultId == vaultId }.map { it.itemId }.forEach { wire.remove(it) }
    }

    override fun clear() {
        items.clear(); wire.clear(); grantRows.clear(); vaultRows.clear(); cursor = 0
    }

    private val clientStateMap = HashMap<String, String>()
    override fun clientState(key: String): String? = clientStateMap[key]
    override fun setClientState(key: String, value: String?) {
        if (value == null) clientStateMap.remove(key) else clientStateMap[key] = value
    }

    override fun clientStates(prefix: String): List<Pair<String, String>> =
        clientStateMap.entries.filter { it.key.startsWith(prefix) }.map { it.key to it.value }.sortedBy { it.first }

    override fun clearClientStates(prefix: String) {
        clientStateMap.keys.removeAll { it.startsWith(prefix) }
    }

    override fun evictDecrypted() { items.clear() } // envelopes (wire) retained for re-decrypt

    override fun enqueue(mutation: Mutation) {
        queue[mutation.mutationId] = mutation
        stagedIds.remove(mutation.mutationId) // re-enqueue returns a row to the pushable state
    }
    override fun pending(): List<Mutation> = queue.values.filter { it.mutationId !in stagedIds }
    override fun dequeue(mutationId: String) { queue.remove(mutationId); stagedIds.remove(mutationId) }
    override fun dropPending(vaultId: String) {
        queue.values.filter { it.vaultId == vaultId }.map { it.mutationId }.forEach { queue.remove(it); stagedIds.remove(it) }
    }
    override fun markStagedDenied(mutationId: String) { if (mutationId in queue) stagedIds.add(mutationId) }
    override fun stagedDenied(): List<Mutation> = queue.values.filter { it.mutationId in stagedIds }
    override fun queueInOrder(): List<Pair<Mutation, Boolean>> = queue.values.map { it to (it.mutationId in stagedIds) }

    // ---- vault lifecycle (spec 03 §11) — session-scoped here (no persistence), which is
    // acceptable ONLY where this impl is used: tests, and the policy-forbids-durable-cache
    // mode where NOTHING may persist anyway (spec 02 §8). The SQLite impl is durable.
    private val held = LinkedHashMap<String, HeldVaultRecord>()
    private val consumedDeleteIds = HashSet<String>()
    private val transferSeq = HashMap<String, Long>()
    private val stagedIds = HashSet<String>()

    override fun putHeld(held: HeldVaultRecord) { this.held[held.vault.vaultId] = held }
    override fun getHeld(vaultId: String): HeldVaultRecord? = held[vaultId]
    override fun heldVaults(): List<HeldVaultRecord> = held.values.toList()
    override fun removeHeld(vaultId: String) { held.remove(vaultId) }
    override fun addConsumedDeleteId(deleteId: String) { consumedDeleteIds.add(deleteId) }
    override fun isConsumedDeleteId(deleteId: String): Boolean = deleteId in consumedDeleteIds
    override fun lastVerifiedTransferSeq(vaultId: String): Long = transferSeq[vaultId] ?: 0L
    override fun setLastVerifiedTransferSeq(vaultId: String, seq: Long) { transferSeq[vaultId] = seq }
}
