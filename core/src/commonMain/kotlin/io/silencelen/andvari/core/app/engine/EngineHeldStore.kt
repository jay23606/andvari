package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault

/**
 * The held store of one account (spec 02 section 10.6: a server can never make a device drop a held copy): a file apart
 * from the account's copy, holding only held copies, as the holding area holds them (each vault's sealed items, its grant,
 * the changes parked with it and the day it is kept until; nothing of it in plain text). A server's rule that forbids the
 * offline copy removes the copy and never this store:
 *
 * - Before the copy goes, its held copies are carried here, and so is every vault the server stopped serving that the
 *   copy keeps in place, taken away and read-only (a withheld vault): it becomes a held copy with 30 days.
 * - While the rule forbids, the account's openings are in memory; their holding area is this store
 *   ([HeldBackedCache]), so a held copy made then (a vault the server stops serving later) is at rest at once.
 * - When a rule allows the copy again, the copy at rest takes its held copies back and this store goes.
 * - The person's own end (a sign-out, the account's deletion, forgetting the server or the earlier account) takes it.
 *
 * It opens only inside an opening of the account, which under the rule is one the server answered: the keys a held copy
 * needs are not kept on the device then. A device state mark says that a store is kept, so nothing is made to read one.
 */
internal object EngineHeldStore {
    /** Kept in the held store beside a held copy made from a withheld vault: it goes again if the vault is served again. */
    const val WITHHELD_PREFIX = "held.withheld."

    /** Kept in a copy at rest beside a held copy it took back from the held store ([takeBack]). */
    const val REOPENS_PREFIX = ItemStore.HELD_REOPENS_PREFIX

    fun fileName(app: EngineAppApi, origin: String, userId: String): String = ItemCacheNames.heldFileName(app.crypto, origin, userId)

    private fun markKey(origin: String, userId: String): String = "ovh.held.store|$origin|$userId"

    /** A held store is kept for [userId] at [origin] (or may be: the mark is set before the file is made). */
    fun kept(app: EngineAppApi, origin: String, userId: String): Boolean = app.engine.state.get(markKey(origin, userId)) == "1"

    /** A held store is about to be made for [userId] at [origin]: marked first, so a stop after it leaves it found. */
    fun mark(app: EngineAppApi, origin: String, userId: String) = app.engine.state.set(markKey(origin, userId), "1")

    /**
     * [block] over the held store of [userId] at [origin], closed after it. Where none is kept: null, nothing made, unless
     * [make]; then the mark is set first, so a stop between leaves the file found by the person's own end.
     */
    fun <T> using(app: EngineAppApi, origin: String, userId: String, make: Boolean, block: (VaultCache) -> T): T? {
        val files = app.engine.cacheFiles ?: return null
        if (!kept(app, origin, userId)) {
            if (!make) return null
            mark(app, origin, userId)
        }
        val store = files.open(fileName(app, origin, userId), userId)
        try {
            return block(store)
        } finally {
            runCatching { store.close() }
        }
    }

    /** The held copies the store keeps, as they are at rest (none where it is not kept). */
    fun records(app: EngineAppApi, origin: String, userId: String): List<HeldVaultRecord> =
        runCatching { using(app, origin, userId, make = false) { it.heldVaults() } }.getOrNull().orEmpty()

    /**
     * How many held copies the store keeps, and how many changes are parked with them. A record kept only for changes
     * parked for items the server deleted ([keptForParkedOnly]) is no held copy: its vault is not under "Recently
     * removed". Its changes count among the parked ones.
     */
    fun counts(app: EngineAppApi, origin: String, userId: String): Pair<Int, Int> {
        val all = runCatching { using(app, origin, userId, make = false) { s -> s.heldVaults().map { it to keptForParkedOnly(s, it) } } }.getOrNull().orEmpty()
        return all.count { !it.second } to all.sumOf { it.first.parked.size }
    }

    /**
     * [r] in the store [s] is kept only for changes parked for items the server deleted: it carries the mark of such a
     * record, it is not a withheld vault's, it holds no items, and every change parked with it is for an item whose
     * deletion was served.
     */
    private fun keptForParkedOnly(s: VaultCache, r: HeldVaultRecord): Boolean {
        val id = r.vault.vaultId
        if (s.clientState(ItemStore.HELD_PARKED_ONLY_PREFIX + id) != "1") return false
        if (s.clientState(WITHHELD_PREFIX + id) == "1") return false
        if (r.items.isNotEmpty() || r.parked.isEmpty()) return false
        val deleted = s.clientState(ItemStore.HELD_DELETED_PREFIX + id)?.split(',')?.toSet().orEmpty()
        return r.parked.all { it.itemId in deleted }
    }

    /** The vaults of [copy] kept in place but taken away (withheld by the server): never the personal vault. */
    fun takenAway(copy: VaultCache): List<String> =
        copy.vaults().filter { it.type != PERSONAL && copy.clientState(ItemStore.TAKEN_AWAY_PREFIX + it.vaultId) == "1" }.map { it.vaultId }

    /**
     * A held copy of the withheld vault [vaultId] made from what [copy] keeps of it: its sealed items, its grant, the
     * changes of it that wait (queued or refused and kept: never sent now) and 30 days from [now]. A held copy made of it
     * before ([prior]) keeps its day and its parked changes.
     */
    fun withheldRecord(copy: VaultCache, vaultId: String, now: Long, prior: HeldVaultRecord?): HeldVaultRecord {
        val vault: WireVault = copy.vaults().firstOrNull { it.vaultId == vaultId } ?: prior?.vault ?: WireVault(vaultId, "shared", 0, "", 0)
        val items: List<WireItem> = copy.envelopes().filter { it.vaultId == vaultId && !it.deleted }
        val grant: WireGrant? = copy.grants().firstOrNull { it.vaultId == vaultId } ?: prior?.grant
        val parked: List<Mutation> = (prior?.parked.orEmpty() + copy.stagedDenied().filter { it.vaultId == vaultId } + copy.pending().filter { it.vaultId == vaultId })
            .distinctBy { it.mutationId }
        return HeldVaultRecord(
            vault, grant, items.ifEmpty { prior?.items.orEmpty() }, WITHHELD_REASON, false, null, null, parked,
            prior?.expungeAt ?: (now + ItemEngine.HOLDING_MS),
        )
    }

    /**
     * Before the rule's removal deletes [copy]: its held copies, and its withheld vaults as held copies, are written to the
     * held store (a copy written before stays, the copy's own record wins; a day is never changed). True when everything
     * was written to a store that lasts, or there was nothing to write; false when the copy's held copies could not be
     * read (what they hold cannot be told, so nothing may go), when the store could not be written, or when the platform
     * handed one in memory only (it would go with the process): the copy then stays as it is.
     *
     * The replaced flagged rows the copy keeps of every carried vault ([VaultCache.itemsReplacedFlagged]) are read with the
     * records and written to the store before them: a put parked in a record comes back to a queue with the row it was made
     * over beside it, so the settle judges it before it is sent. A stop part way leaves rows with no record (a settle drops
     * a row no put waits over), never a record without its rows.
     */
    fun carry(app: EngineAppApi, origin: String, userId: String, copy: VaultCache): Boolean {
        val read = runCatching {
            val held = copy.heldVaults().map { h -> h to HELD_STATES.associateWith { p -> copy.clientState(p + h.vault.vaultId) } }
            val parkedOnly = held.mapNotNullTo(HashSet()) { (h, _) -> h.vault.vaultId.takeIf { copy.clientState(ItemStore.HELD_PARKED_ONLY_PREFIX + it) == "1" } }
            Triple(held, takenAway(copy).map { id -> withheldRecord(copy, id, app.engine.clock(), null) }, parkedOnly)
        }.getOrNull() ?: return false
        val (held, withheld, parkedOnly) = read
        if (held.isEmpty() && withheld.isEmpty()) return true
        val carried = held.mapTo(HashSet()) { (h, _) -> h.vault.vaultId }.also { ids -> withheld.mapTo(ids) { it.vault.vaultId } }
        val rows = runCatching { copy.itemsReplacedFlagged().filter { it.vaultId in carried } }.getOrNull() ?: return false
        return runCatching {
            using(app, origin, userId, make = true) { store ->
                // Written only where it lasts: a store in memory is no keep, and the copy must not go for it.
                if (!store.durable) return@using false
                for (row in rows) store.setItemReplacedFlagged(row.itemId, row)
                for ((h, states) in held) {
                    val id = h.vault.vaultId
                    store.putHeld(h)
                    store.setClientState(WITHHELD_PREFIX + id, null)
                    for ((p, value) in states) store.setClientState(p + id, value)
                    // The mark of a record kept only for parked changes goes with it where it is set ([counts] reads it),
                    // and one left in the store for a record that no longer is one goes; nothing is written otherwise.
                    val mark = ItemStore.HELD_PARKED_ONLY_PREFIX + id
                    if (id in parkedOnly) store.setClientState(mark, "1") else if (store.clientState(mark) != null) store.setClientState(mark, null)
                }
                for (w in withheld) {
                    val id = w.vault.vaultId
                    // Carried before (an earlier removal, or this one's count): its day and its parked changes stay.
                    val prior = store.getHeld(id)
                    store.putHeld(if (prior == null) w else w.copy(parked = (prior.parked + w.parked).distinctBy { it.mutationId }, expungeAt = prior.expungeAt))
                    store.setClientState(WITHHELD_PREFIX + id, "1")
                }
                true
            } == true
        }.getOrDefault(false)
    }

    /**
     * A copy at rest again (a rule allows it): the held copies the store keeps go back into its holding area (a vault it
     * keeps in place stays as the copy has it; the changes parked with it still come back), then the store goes. Nothing
     * is lost on a failure: the store stays and the next opening at rest tries again. Every held copy taken back is marked
     * in the copy ([reopensHeld]), whatever made it (a withheld vault, or a vault its owner deleted while the rule forbade
     * the copy): each opening hands the keys its vault row and grant as stored, as an opening under the rule does. It stays
     * read-only and nothing is sent for it.
     *
     * Its writes into the copy are one write ([VaultCache.atomically]: one transaction in the copy at rest), and within it
     * each record is written after its record of served deletions and its mark, so even a store without transactions never
     * holds a record without them: a stop or a failure part way leaves at most a record of served deletions or a mark with
     * no record beside it, which nothing reads as one (a new holding resets both), and the store, deleted only after every
     * write, is taken back again at the next opening.
     *
     * The replaced flagged rows the store keeps ([VaultCache.itemsReplacedFlagged]) are written into the copy first, in
     * the same write and beside the copy's own rows, under their own revisions ([VaultCache.setItemReplacedFlagged]): a
     * put a record parks comes back with the row it was made over, so the copy's settle judges it before it is sent.
     *
     * Only into a copy that lasts: a platform may hand the copy in memory although the opening was meant to be at rest (the
     * computer's "Keep me signed in" read again as off, or unreadable, between the engine's read and the file's opening).
     * Taken back there, the held copies and their parked changes would go with the process once the store is deleted, so
     * nothing is done and the store stays as it is, still counted; the next opening with a copy that lasts takes it back.
     */
    fun takeBack(app: EngineAppApi, origin: String, userId: String, copy: VaultCache) {
        if (!copy.durable) return
        if (!kept(app, origin, userId)) return
        val done = runCatching {
            using(app, origin, userId, make = false) { store ->
                val live = copy.vaults().mapTo(HashSet()) { it.vaultId }
                val records = store.heldVaults()
                copy.atomically {
                    for (row in store.itemsReplacedFlagged()) copy.setItemReplacedFlagged(row.itemId, row)
                    for (h in records) takeBackOne(store, copy, h, h.vault.vaultId in live)
                }
            }
            true
        }.getOrDefault(false)
        if (done) delete(app, origin, userId)
    }

    /** [takeBack] of the held store's record [h] into [copy]; [live]: the copy keeps its vault live. */
    private fun takeBackOne(store: VaultCache, copy: VaultCache, h: HeldVaultRecord, live: Boolean) {
        val id = h.vault.vaultId
        val deletedKey = ItemStore.HELD_DELETED_PREFIX + id
        val markKey = ItemStore.HELD_PARKED_ONLY_PREFIX + id
        val marked = store.clientState(markKey) == "1"
        val prior = copy.getHeld(id)
        if (prior != null) {
            // The copy holds a record for the vault already (its own, made since, or one an earlier take-back wrote before
            // a stop): the record stays the copy's, and the changes parked in the store come into it after the copy's own,
            // each once by its id. The two records of served deletions become one, and the store's mark of a record kept
            // only for parked changes is kept. Nothing parked goes with the store.
            val deleted = deletedUnion(copy.clientState(deletedKey), store.clientState(deletedKey))
            if (deleted != copy.clientState(deletedKey)) copy.setClientState(deletedKey, deleted)
            if (marked && copy.clientState(markKey) != "1") copy.setClientState(markKey, "1")
            val parked = (prior.parked + h.parked).distinctBy { it.mutationId }
            if (parked.size != prior.parked.size) copy.putHeld(prior.copy(parked = parked))
            return
        }
        if (live) {
            // A vault the copy keeps live stays as the copy has it, but the changes parked with its held copy exist nowhere
            // else: they come into the copy as a record of those changes alone (no items), with its record of served
            // deletions, and the copy's next pull sends what may be sent and keeps the rest parked and counted.
            if (h.parked.isEmpty()) return
            copy.setClientState(deletedKey, store.clientState(deletedKey))
            if (marked) copy.setClientState(markKey, "1")
            copy.putHeld(h.copy(items = emptyList()))
            return
        }
        for (p in HELD_STATES) copy.setClientState(p + id, store.clientState(p + id))
        copy.setClientState(REOPENS_PREFIX + id, "1")
        copy.putHeld(h)
    }

    /** Two records of served deletions (item ids, comma-separated) as one: each id once, [a]'s first; null where both are empty. */
    fun deletedUnion(a: String?, b: String?): String? =
        (a.orEmpty().split(',') + b.orEmpty().split(',')).filter { it.isNotEmpty() }.distinct().joinToString(",").ifEmpty { null }

    /** Every change parked in the store (none where it is not kept). A store that cannot be read throws. */
    fun parked(app: EngineAppApi, origin: String, userId: String): List<Mutation> =
        using(app, origin, userId, make = false) { s -> s.heldVaults().flatMap { it.parked } }.orEmpty()

    /**
     * The held copies, by vault, that an opening over [cache] hands the keys as stored (the vault row and the grant, still
     * wrapped; the log engine's own rules decide): every one under a rule that forbids the copy ([HeldBackedCache]), and one
     * of a withheld vault that a copy at rest took back ([takeBack]). Null where there is none.
     */
    fun reopensHeld(cache: VaultCache): ((String) -> Boolean)? {
        if (cache is HeldBackedCache) return { true }
        val marked = runCatching { cache.clientStates(REOPENS_PREFIX) }.getOrNull().orEmpty()
            .filter { it.second == "1" }.mapTo(HashSet()) { it.first.removePrefix(REOPENS_PREFIX) }
        return if (marked.isEmpty()) null else { id -> id in marked }
    }

    /** The held store goes (the person's own end, or its copies went back into the copy): true once it is gone. */
    fun delete(app: EngineAppApi, origin: String, userId: String): Boolean {
        val files = app.engine.cacheFiles ?: return true
        if (!kept(app, origin, userId)) return true
        val gone = runCatching { files.delete(fileName(app, origin, userId)) }.getOrDefault(false)
        if (gone) app.engine.state.set(markKey(origin, userId), null)
        return gone
    }

    /**
     * The cache of an opening in memory while the server's rule forbids the offline copy (or was never read): [live] in
     * memory, its holding area in the held store.
     */
    fun over(app: EngineAppApi, origin: String, userId: String, live: VaultCache): VaultCache =
        if (app.engine.cacheFiles == null) live else HeldBackedCache(app, origin, userId, live)

    /** The reason a held copy made from a withheld vault carries (the server took it away). */
    private const val WITHHELD_REASON = "removed"

    private const val PERSONAL = "personal"

    /**
     * The records kept beside a held copy, by vault, that go with it wherever it is written: the holding area's own, and
     * the mark of a held copy that a copy at rest took back ([takeBack]), so it opens again after
     * every rule that forbids the copy and allows it again, not only the first.
     */
    private val HELD_STATES = listOf(ItemStore.HELD_DELETED_PREFIX, ItemStore.HELD_COPIED_PREFIX, REOPENS_PREFIX)
}

/**
 * [EngineHeldStore.over]: the live vaults in [live] (memory), the holding area in the account's held store at rest, opened
 * once something is kept there. A vault the server stops serving that the opening keeps in place, taken away, is written to
 * the held store at once as a held copy; it shows as held only while it is not kept in place taken away. The replaced
 * flagged rows go with the held copies whose parked puts were made over them: kept in the held store beside a record of
 * their vault, read from both ([itemsReplacedFlagged]).
 */
internal class HeldBackedCache(
    private val app: EngineAppApi,
    private val origin: String,
    private val userId: String,
    private val live: VaultCache,
) : VaultCache by live {
    private var opened: VaultCache? = null

    private fun store(make: Boolean): VaultCache? {
        opened?.let { return it }
        val files = app.engine.cacheFiles ?: return null
        if (!EngineHeldStore.kept(app, origin, userId)) {
            if (!make) return null
            // Marked before the file is made; the store stays open from here on, until this opening closes.
            EngineHeldStore.mark(app, origin, userId)
        }
        return files.open(EngineHeldStore.fileName(app, origin, userId), userId).also { opened = it }
    }

    /**
     * The vault is kept in place in [live], taken away (withheld): its held copy at rest is not shown as held. A vault the
     * server serves again is not taken away: its held copy shows, so the pull that serves it puts its parked changes back in
     * the queue.
     */
    private fun inPlace(vaultId: String): Boolean =
        live.vaults().any { it.vaultId == vaultId } && live.clientState(ItemStore.TAKEN_AWAY_PREFIX + vaultId) == "1"

    /**
     * A held copy made from a vault this opening holds (a departure moves it to the holding area) is a new holding: a
     * withheld mark and a mark to open again of an earlier one go. Any other write rewrites the held copy kept (a change
     * parked with it, a carry across a lock): its marks stay, so it still opens once a rule allows a copy again.
     *
     * The replaced flagged rows [live] keeps of the vault are written to the store first ([keepRowsOf]), then the record:
     * a put parked with the record is judged against the row it was made over wherever the record is read, across a
     * process end too, and a stop between the two leaves rows with no record (a settle drops a row no put waits over),
     * never a record without its rows.
     */
    override fun putHeld(held: HeldVaultRecord) {
        val s = store(make = true) ?: return live.putHeld(held)
        val id = held.vault.vaultId
        keepRowsOf(s, id)
        s.putHeld(held)
        if (live.vaults().any { it.vaultId == id }) {
            s.setClientState(EngineHeldStore.WITHHELD_PREFIX + id, null)
            s.setClientState(EngineHeldStore.REOPENS_PREFIX + id, null)
        }
    }

    override fun getHeld(vaultId: String): HeldVaultRecord? = if (inPlace(vaultId)) null else store(make = false)?.getHeld(vaultId)

    override fun heldVaults(): List<HeldVaultRecord> {
        val s = store(make = false) ?: return emptyList()
        return s.heldVaults().filter { !inPlace(it.vault.vaultId) }
    }

    /**
     * The changes parked with the held copies [heldVaults] does not show (their vaults kept in place, taken away): they are
     * in the held store all the same, and an own end that removes the store removes them.
     */
    fun parkedInPlace(): List<Mutation> {
        val s = store(make = false) ?: return emptyList()
        return s.heldVaults().filter { inPlace(it.vault.vaultId) }.flatMap { it.parked }
    }

    override fun removeHeld(vaultId: String) {
        val s = store(make = false) ?: return
        s.removeHeld(vaultId)
        s.setClientState(EngineHeldStore.WITHHELD_PREFIX + vaultId, null)
        s.setClientState(EngineHeldStore.REOPENS_PREFIX + vaultId, null)
    }

    /**
     * [VaultCache.dropParked] on the held store's record of [vaultId], shown or kept in place (taken away), written as the
     * store keeps it, its marks unchanged: a change taken out of the queue for good leaves the snapshot of a vault taken
     * away too, so that snapshot never puts it back in the queue after a process end.
     */
    override fun dropParked(vaultId: String, mutationIds: Set<String>) {
        val s = store(make = false) ?: return live.dropParked(vaultId, mutationIds)
        s.dropParked(vaultId, mutationIds)
    }

    /**
     * [VaultCache.dropInPlaceItem] on the held store's record of [vaultId], only while the vault is kept in place, taken
     * away ([inPlace]): [itemId] leaves the record's items, written through the store's own putHeld as [dropParked] writes,
     * so no withheld or reopens mark changes. The record is rewritten only when it holds the item, and nothing else in it
     * changes. A retake keeps the record's items while the vault has no row left live ([EngineHeldStore.withheldRecord]),
     * so a deleted item left there would be put back by the reinstate after a process end, still flagged, and a clear made
     * from that row would undo the deletion. The parked list is not touched: a person's parked put of the item stays
     * parked, goes back in the queue when the vault is put back, and goes as on the live road. A shown record is never
     * touched, and with no held store there is no record in place.
     */
    override fun dropInPlaceItem(vaultId: String, itemId: String) {
        if (!inPlace(vaultId)) return
        val s = store(make = false) ?: return
        val h = s.getHeld(vaultId) ?: return
        val items = h.items.filter { it.itemId != itemId }
        if (items.size != h.items.size) s.putHeld(h.copy(items = items))
    }

    /**
     * The replaced flagged rows ([VaultCache.itemsReplacedFlagged]) of [live] and of the held store, each key
     * ([VaultCache.replacedFlaggedKey]) once, [live]'s first. A row travels with the puts parked over it, so the settle,
     * the hold of a put made over a kept row and a carry read it wherever the record that parks those puts is kept.
     */
    override fun itemsReplacedFlagged(): List<WireItem> {
        val s = store(make = false) ?: return live.itemsReplacedFlagged()
        return (live.itemsReplacedFlagged() + s.itemsReplacedFlagged()).distinctBy { VaultCache.replacedFlaggedKey(it.itemId, it.rev) }
    }

    /**
     * A replaced flagged row is written to the held store where the store keeps a record of the row's vault, shown or kept
     * in place (taken away), so it lasts as long as the puts parked there; to [live] otherwise.
     */
    override fun setItemReplacedFlagged(itemId: String, wire: WireItem) {
        val s = store(make = false)
        if (s != null && s.getHeld(wire.vaultId) != null) s.setItemReplacedFlagged(itemId, wire) else live.setItemReplacedFlagged(itemId, wire)
    }

    /** A replaced flagged row leaves [live] and the held store alike. */
    override fun dropItemReplacedFlagged(itemId: String, rev: Long) {
        live.dropItemReplacedFlagged(itemId, rev)
        store(make = false)?.dropItemReplacedFlagged(itemId, rev)
    }

    /** Copy the replaced flagged rows [live] keeps of [vaultId] into the held store [s], each under its own revision. */
    private fun keepRowsOf(s: VaultCache, vaultId: String) {
        for (row in live.itemsReplacedFlagged()) if (row.vaultId == vaultId) s.setItemReplacedFlagged(row.itemId, row)
    }

    private fun held(key: String): Boolean = key.startsWith(HELD_PREFIX)

    override fun clientState(key: String): String? = if (held(key)) store(make = false)?.clientState(key) else live.clientState(key)

    override fun setClientState(key: String, value: String?) {
        if (held(key)) {
            (store(make = value != null) ?: return).setClientState(key, value)
            return
        }
        // A vault taken away is held at rest first, before the opening marks it so: a held write that fails leaves the
        // vault as it was. One served again is marked first, then its held copy goes.
        val away = key.startsWith(ItemStore.TAKEN_AWAY_PREFIX)
        if (away && value == "1") withheld(key.removePrefix(ItemStore.TAKEN_AWAY_PREFIX), true)
        live.setClientState(key, value)
        if (away && value != "1") withheld(key.removePrefix(ItemStore.TAKEN_AWAY_PREFIX), false)
    }

    /**
     * A vault kept in place, taken away ([on]), is held at rest at once; served again, that held copy goes. A record
     * kept only for changes parked for items the server deleted ([ItemStore.HELD_PARKED_ONLY_PREFIX]) before the vault
     * was taken away keeps those changes when it is served again: they exist nowhere else, so they stay parked and
     * counted, and the record is again kept only for them.
     *
     * Taken away, the replaced flagged rows [live] keeps of the vault are written to the store before the record
     * ([keepRowsOf]), as [putHeld] writes them: the puts the record snapshots from the queue come back after a process end
     * with the rows they were made over.
     */
    private fun withheld(vaultId: String, on: Boolean) {
        if (on) {
            if (live.vaults().none { it.vaultId == vaultId && it.type != "personal" }) return
            val s = store(make = true) ?: return
            keepRowsOf(s, vaultId)
            s.putHeld(EngineHeldStore.withheldRecord(live, vaultId, app.engine.clock(), s.getHeld(vaultId)))
            s.setClientState(EngineHeldStore.WITHHELD_PREFIX + vaultId, "1")
        } else {
            val s = store(make = false) ?: return
            if (s.clientState(EngineHeldStore.WITHHELD_PREFIX + vaultId) == "1") {
                val r = s.getHeld(vaultId)
                val deleted = s.clientState(ItemStore.HELD_DELETED_PREFIX + vaultId)?.split(',')?.toSet().orEmpty()
                val keep = if (r != null && s.clientState(ItemStore.HELD_PARKED_ONLY_PREFIX + vaultId) == "1") {
                    r.parked.filter { it.itemId in deleted }
                } else {
                    emptyList()
                }
                if (keep.isEmpty()) {
                    s.removeHeld(vaultId)
                    if (s.clientState(ItemStore.HELD_PARKED_ONLY_PREFIX + vaultId) != null) s.setClientState(ItemStore.HELD_PARKED_ONLY_PREFIX + vaultId, null)
                } else {
                    s.putHeld(r!!.copy(items = emptyList(), parked = keep))
                }
                s.setClientState(EngineHeldStore.WITHHELD_PREFIX + vaultId, null)
            }
        }
    }

    override fun clientStates(prefix: String): List<Pair<String, String>> =
        if (held(prefix)) store(make = false)?.clientStates(prefix).orEmpty() else live.clientStates(prefix)

    override fun clearClientStates(prefix: String) {
        if (held(prefix)) store(make = false)?.clearClientStates(prefix) else live.clearClientStates(prefix)
    }

    override fun close() {
        runCatching { opened?.close() }
        opened = null
        live.close()
    }

    private companion object {
        const val HELD_PREFIX = "held."
    }
}
